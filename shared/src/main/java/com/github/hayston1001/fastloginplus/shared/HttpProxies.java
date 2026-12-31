/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.shared;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** One rotation per FLP instance. An invalid list must never enable direct requests. */
public final class HttpProxies extends ProxySelector {

    private final boolean required;
    private final List<Proxy> routes;
    private int index;

    public HttpProxies(List<?> entries, Consumer<String> warn) {
        required = !entries.isEmpty();
        Set<Proxy> parsed = new LinkedHashSet<>();
        for (Object entry : entries) {
            try {
                URI uri = URI.create("http://" + String.valueOf(entry).trim());
                if (uri.getHost() == null || uri.getUserInfo() != null || !uri.getRawPath().isEmpty()
                        || uri.getQuery() != null || uri.getFragment() != null
                        || uri.getPort() < 1 || uri.getPort() > 65535) {
                    throw new IllegalArgumentException();
                }
                InetSocketAddress address = InetSocketAddress.createUnresolved(uri.getHost(), uri.getPort());
                parsed.add(new Proxy(Proxy.Type.HTTP, address));
            } catch (IllegalArgumentException invalid) {
                warn.accept("Invalid proxies entry; expected host:port with port 1..65535");
            }
        }
        routes = new ArrayList<>(parsed);
        if (required && routes.isEmpty()) {
            warn.accept("No valid HTTP proxies; outbound HTTP and HTTPS requests are blocked");
        }
    }

    public boolean required() {
        return required;
    }

    @Override
    public synchronized List<Proxy> select(URI uri) {
        if (routes.isEmpty()) {
            return required ? Collections.emptyList() : Collections.singletonList(Proxy.NO_PROXY);
        }
        Proxy proxy = routes.get(index);
        index = (index + 1) % routes.size();
        return Collections.singletonList(proxy);
    }

    @Override
    public void connectFailed(URI uri, SocketAddress address, IOException failure) {
        // Each selection already advances to the next proxy.
    }

    public HttpURLConnection open(URL url) throws IOException {
        if (!required) {
            return (HttpURLConnection) url.openConnection();
        }
        List<Proxy> selected = select(URI.create(url.toExternalForm()));
        if (selected.isEmpty()) {
            throw new IOException("No valid HTTP proxy configured");
        }
        return (HttpURLConnection) url.openConnection(selected.get(0));
    }
}
