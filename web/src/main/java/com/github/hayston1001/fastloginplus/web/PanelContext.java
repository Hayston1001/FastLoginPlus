/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

import com.sun.net.httpserver.HttpExchange;

/**
 * One request/response pair of the embedded management panel.
 *
 * <p>Handlers read parameters and write their result through this class, so
 * they do not depend on the HTTP server implementation. The JDK
 * {@code HttpServer} dispatcher creates one instance per request, hands it to
 * the matching route and sends the buffered response afterwards.</p>
 */
public final class PanelContext {

    private final HttpExchange exchange;
    private final String method;
    private final String path;
    private final Map<String, String> queryParams;
    private Map<String, String> pathParams = Collections.emptyMap();
    private String body = "";

    private int status = 200;
    private String contentType;
    private byte[] responseBody = new byte[0];
    private final Map<String, String> responseHeaders = new LinkedHashMap<>();
    private boolean deferred;
    private boolean completed;
    private Runnable deferredFinisher;

    PanelContext(HttpExchange exchange, String method, String path) {
        this.exchange = exchange;
        this.method = method;
        this.path = path;
        this.queryParams = parseQuery(exchange.getRequestURI().getRawQuery());
    }

    /**
     * The request method, with {@code HEAD} normalized to {@code GET}.
     *
     * @return the method
     */
    public String method() {
        return method;
    }

    /**
     * The decoded request path, without a trailing slash.
     *
     * @return the path
     */
    public String path() {
        return path;
    }

    /**
     * The address of the requesting client.
     *
     * @return the client address as text
     */
    public String ip() {
        return exchange.getRemoteAddress().getAddress().getHostAddress();
    }

    /**
     * Read a request header.
     *
     * @param name the header name (case-insensitive)
     * @return the first value, or {@code null}
     */
    public String header(String name) {
        return exchange.getRequestHeaders().getFirst(name);
    }

    /**
     * Read a query parameter.
     *
     * @param name the parameter name
     * @return the decoded first value, or {@code null}
     */
    public String queryParam(String name) {
        return queryParams.get(name);
    }

    /**
     * Read a path parameter captured by the route pattern.
     *
     * @param name the parameter name
     * @return the decoded value, or {@code null}
     */
    public String pathParam(String name) {
        return pathParams.get(name);
    }

    void setPathParams(Map<String, String> params) {
        this.pathParams = params;
    }

    /**
     * The request body, already read with the size limit applied.
     *
     * @return the body as UTF-8 text (empty when there is none)
     */
    public String body() {
        return body;
    }

    void setBody(String body) {
        this.body = body == null ? "" : body;
    }

    /**
     * Set the response status.
     *
     * @param value the HTTP status code
     * @return this context
     */
    public PanelContext status(int value) {
        this.status = value;
        return this;
    }

    /**
     * Add a response header.
     *
     * @param name  the header name
     * @param value the header value
     * @return this context
     */
    public PanelContext header(String name, String value) {
        responseHeaders.put(name, value);
        return this;
    }

    /**
     * Set the response content type.
     *
     * @param value the media type
     * @return this context
     */
    public PanelContext contentType(String value) {
        this.contentType = value;
        return this;
    }

    /**
     * Serialize a value as the JSON response body.
     *
     * @param value the value to write
     * @return this context
     */
    public PanelContext json(Object value) {
        this.contentType = "application/json";
        this.responseBody = JsonCodec.write(value).getBytes(StandardCharsets.UTF_8);
        return this;
    }

    /**
     * Set a plain text response body.
     *
     * @param text the body text
     * @return this context
     */
    public PanelContext result(String text) {
        this.responseBody = text.getBytes(StandardCharsets.UTF_8);
        return this;
    }

    /**
     * Set a binary response body.
     *
     * @param bytes the body bytes
     * @return this context
     */
    public PanelContext bytes(byte[] bytes) {
        this.responseBody = bytes;
        return this;
    }

    /**
     * Discard a partially built response after an error, keeping the headers
     * that were already set (security headers).
     *
     * @return this context
     */
    PanelContext resetResponse() {
        this.status = 200;
        this.contentType = null;
        this.responseBody = new byte[0];
        return this;
    }

    int status() {
        return status;
    }

    void setDeferredFinisher(Runnable finisher) {
        synchronized (this) {
            this.deferredFinisher = finisher;
        }
    }

    /**
     * Mark this request as answered asynchronously. The dispatcher will keep
     * the exchange open until {@link #completeDeferred(Consumer)} sends the
     * response.
     *
     * @return true when the request can still be deferred
     */
    boolean defer() {
        synchronized (this) {
            if (completed) {
                return false;
            }
            deferred = true;
            return true;
        }
    }

    boolean isDeferred() {
        synchronized (this) {
            return deferred;
        }
    }

    boolean isCompleted() {
        synchronized (this) {
            return completed;
        }
    }

    void markCompleted() {
        synchronized (this) {
            completed = true;
        }
    }

    /**
     * Build and send the response from an asynchronous completion path.
     *
     * @param writer writes the response fields on this context
     */
    void completeDeferred(Consumer<PanelContext> writer) {
        Runnable finisher;
        synchronized (this) {
            if (!deferred || completed) {
                return;
            }
            writer.accept(this);
            completed = true;
            finisher = deferredFinisher;
        }
        if (finisher != null) {
            finisher.run();
        }
    }

    void send(boolean includeBody) throws IOException {
        for (Map.Entry<String, String> header : responseHeaders.entrySet()) {
            exchange.getResponseHeaders().set(header.getKey(), header.getValue());
        }
        if (contentType != null) {
            exchange.getResponseHeaders().set("Content-Type", contentType);
        }

        long declaredLength = responseBody.length == 0 ? -1 : responseBody.length;
        if (status == 204 || status == 304) {
            declaredLength = -1;
        }
        exchange.sendResponseHeaders(status, declaredLength);
        if (includeBody && declaredLength > 0) {
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(responseBody);
            }
        }
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> params = new LinkedHashMap<>();
        for (String pair : rawQuery.split("&")) {
            int equals = pair.indexOf('=');
            String key = equals < 0 ? pair : pair.substring(0, equals);
            String value = equals < 0 ? "" : pair.substring(equals + 1);
            params.putIfAbsent(decodeQueryPart(key), decodeQueryPart(value));
        }
        return params;
    }

    private static String decodeQueryPart(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            return value;
        }
    }
}
