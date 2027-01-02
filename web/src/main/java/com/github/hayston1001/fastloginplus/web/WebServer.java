/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.slf4j.Logger;

import com.github.games647.fastlogin.core.UpdateChecker;
import com.github.games647.fastlogin.core.antibot.AntiBotService;
import com.github.games647.fastlogin.core.storage.SQLStorage;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * Embedded HTTP server for the FastLoginPlus web management panel.
 *
 * <p>Provides REST API endpoints for player management, anti-bot statistics,
 * and a static web frontend. Authentication is handled via Bearer token.</p>
 *
 * <p>Built on the JDK {@link HttpServer}: the panel needs no third-party HTTP
 * framework, so nothing beyond the plugin itself has to be bundled.</p>
 */
public class WebServer {

    private static final int RATE_LIMIT_PER_SECOND = 10;

    // Panel request bodies are small JSON documents (the largest is a ban
    // request); anything above this limit is refused before it is read whole.
    static final int MAX_REQUEST_BODY_BYTES = 64 * 1024;

    // Bounded request handling: a fixed pool serves the panel. One request may
    // wait for a platform toggle confirmation without starving the others. The
    // queue is bounded too, so a flood of connections cannot grow memory: once
    // it is full, the JDK server closes the rejected connection.
    private static final int WORKER_THREADS = 4;
    static final int MAX_QUEUED_REQUESTS = 64;

    private final Logger log;
    private final SQLStorage storage;
    private final AntiBotService antiBot;
    private final String pluginVersion;
    private final java.nio.file.Path pluginFolder;
    // Default panel language from the `web.lang` config key; browsers without a
    // saved preference start with it (they may still switch languages in the UI)
    private volatile String panelLang = "en";
    // Where this panel runs: "server" for a standalone server, "proxy" for a
    // proxy network. Exposed on GET /api/status so the UI can label the
    // online-list scope.
    private volatile String onlineScope = "server";
    // How long a toggle request waits for its platform confirmation before the
    // API reports 202 pending. Package-private setter for tests.
    private volatile long toggleConfirmWaitMs = PlayerApiHandler.TOGGLE_CONFIRM_WAIT_MS;
    private Supplier<List<String>> onlinePlayersSupplier;
    private UpdateChecker updateChecker;
    private PremiumToggleListener premiumToggleListener;
    private PremiumDeleteListener premiumDeleteListener;

    private volatile HttpServer server;
    private volatile ExecutorService executor;
    private volatile ScheduledThreadPoolExecutor toggleWaitScheduler;
    private volatile boolean stopping;
    private final Object deferredLock = new Object();
    private final Set<PanelContext> pendingDeferred = new HashSet<>();
    private final PlayerOperationCoordinator operationCoordinator = new PlayerOperationCoordinator();
    private final List<Route> routes = new ArrayList<>();
    private volatile List<String> corsAllowedOrigins = Collections.emptyList();

    // Audit trail for panel moderation actions: entries are localized through
    // the plugin message source when one is wired (platforms pass
    // core::getMessage) and written to the plugin log by default.
    private java.util.function.Function<String, String> auditMessages;
    private java.util.function.Consumer<String> auditSink;
    private final PanelLogWindow logWindow;

    // The active bearer token; swapped only after a new one is durably
    // persisted, so a failed write keeps the old token valid.
    private volatile String currentToken;
    private TokenRotator tokenRotator;
    private final Object rotateLock = new Object();

    // Bounded per-IP rate limiting (access order = least recently used first)
    private final Object rateLimiterLock = new Object();
    private final LinkedHashMap<String, RateCounter> rateLimiters =
            new LinkedHashMap<>(16, 0.75f, true);

    public WebServer(Logger log, SQLStorage storage, AntiBotService antiBot,
                     String pluginVersion, java.nio.file.Path pluginFolder) {
        this.log = log;
        this.storage = storage;
        this.antiBot = antiBot;
        this.pluginVersion = pluginVersion;
        this.pluginFolder = pluginFolder;
        this.auditSink = line -> log.info("{}", line);
        this.logWindow = new PanelLogWindow(System::nanoTime, line -> log.warn("{}", line));
    }

    /**
     * Set the supplier that provides the list of currently online player names.
     *
     * <p>Each platform (Bukkit, BungeeCord, Velocity) injects its own implementation
     * when starting the web server.</p>
     *
     * @param supplier a function returning online player names
     */
    public void setOnlinePlayersSupplier(Supplier<List<String>> supplier) {
        this.onlinePlayersSupplier = supplier;
    }

    public void setUpdateChecker(UpdateChecker checker) {
        this.updateChecker = checker;
    }

    /**
     * Set the callback invoked when premium status is toggled via the WebUI.
     *
     * <p>Platform code should implement this to kick the player
     * (per {@code kick-toggle} config) and fire toggle events.</p>
     *
     * @param listener the callback, or {@code null} to disable
     */
    public void setPremiumToggleListener(PremiumToggleListener listener) {
        this.premiumToggleListener = listener;
    }

    /**
     * Set the callback invoked after a cracked record is deleted via the
     * WebUI so the platform can fire its premium toggle event.
     *
     * @param listener the callback, or {@code null} to disable
     */
    public void setPremiumDeleteListener(PremiumDeleteListener listener) {
        this.premiumDeleteListener = listener;
    }

    /**
     * Set the default panel language served as metadata on {@code GET /api/lang}.
     *
     * <p>Platform code reads the {@code web.lang} config key and passes it here
     * before {@link #start(String, int, String, List)}. Browsers that have never
     * picked a language in the panel start with this value; a user's own choice
     * (persisted in localStorage) always wins.</p>
     *
     * @param lang the default language code, or null/blank for English
     */
    public void setPanelLang(String lang) {
        this.panelLang = (lang == null || lang.isBlank()) ? "en" : lang.trim();
    }

    /**
     * Set where the panel runs so {@code GET /api/status} can report it.
     *
     * @param scope {@code "server"} for a standalone server, {@code "proxy"}
     *              for a proxy network; anything else falls back to server
     */
    public void setOnlineScope(String scope) {
        this.onlineScope = "proxy".equals(scope) ? "proxy" : "server";
    }

    /**
     * Override the toggle confirmation wait window.
     *
     * <p>Package-private so tests can use a short window instead of the
     * production five seconds.</p>
     *
     * @param waitMs the wait window in milliseconds
     */
    void setToggleConfirmWaitMs(long waitMs) {
        this.toggleConfirmWaitMs = waitMs;
    }

    /**
     * Set the message source used to localize panel audit log entries.
     *
     * <p>Platform code passes the core message lookup (e.g.
     * {@code core::getMessage}) so audit lines follow the configured language
     * ({@code messages_en.yml}/{@code messages_zh.yml}). Without a source the
     * built-in English defaults are used.</p>
     *
     * @param messages message lookup keyed like the message files
     */
    public void setAuditMessages(java.util.function.Function<String, String> messages) {
        this.auditMessages = messages;
    }

    /**
     * Set the sink that receives formatted panel audit log entries.
     *
     * <p>Defaults to the plugin log; package-private so tests can record
     * entries instead of reading log output.</p>
     *
     * @param sink the audit sink
     */
    void setAuditSink(java.util.function.Consumer<String> sink) {
        this.auditSink = sink;
    }

    /**
     * Set the rotator that generates and durably persists a new panel token.
     *
     * <p>Platform code passes {@code core::rotateWebToken}. Without a rotator
     * the rotation endpoint answers 503 instead of losing the token.</p>
     *
     * @param rotator the token rotator
     */
    public void setTokenRotator(TokenRotator rotator) {
        this.tokenRotator = rotator;
    }

    /**
     * Start the HTTP server with no extra CORS origins (same-origin only).
     *
     * @param host  the host to bind to ({@code null} for all interfaces; a blank
     *         value falls back to the default local binding {@code 127.0.0.1})
     * @param port  the port to listen on
     * @param token the Bearer token for authentication
     */
    public void start(String host, int port, String token) {
        start(host, port, token, java.util.Collections.emptyList());
    }

    /**
     * Start the HTTP server.
     *
     * @param host                the host to bind to ({@code null} for all interfaces; a blank
     *                             value falls back to the default local binding {@code 127.0.0.1})
     * @param port                the port to listen on
     * @param token               the Bearer token for authentication
     * @param corsAllowedOrigins  extra browser origins allowed by CORS; the
     *                            panel is same-origin, so an empty list (the
     *                            default) registers no CORS at all
     */
    public void start(String host, int port, String token,
                      List<String> corsAllowedOrigins) {

        this.currentToken = token;
        this.corsAllowedOrigins = normalizeOrigins(corsAllowedOrigins);

        // A blank host does not bind "all interfaces": the JDK resolves an empty
        // hostname to the loopback address, so it is silently identical to the
        // config default. Fall back to that default explicitly (with a warning,
        // like other invalid config values) instead of relying on JDK quirks.
        if (host != null && host.isBlank()) {
            log.warn("web.host is empty - falling back to 127.0.0.1 (local access "
                    + "only). Use '::' for all interfaces or '0.0.0.0' for IPv4 only.");
            host = "127.0.0.1";
        }

        routes.clear();
        registerRoutes();

        InetSocketAddress address = host == null
                ? new InetSocketAddress(port)
                : new InetSocketAddress(host, port);
        HttpServer created;
        try {
            created = HttpServer.create(address, 0);
        } catch (IOException e) {
            throw new IllegalStateException("Web management panel could not bind " + address, e);
        }

        ExecutorService workers = newExecutor();
        ScheduledThreadPoolExecutor timer = newToggleWaitScheduler();
        try {
            created.setExecutor(workers);
            created.createContext("/", this::dispatch);
            logWindow.start();
            timer.scheduleWithFixedDelay(() -> logWindow.flush(false), 1, 1, TimeUnit.SECONDS);
            created.start();
        } catch (RuntimeException e) {
            created.stop(0);
            workers.shutdownNow();
            timer.shutdownNow();
            throw e;
        }

        this.server = created;
        this.executor = workers;
        this.toggleWaitScheduler = timer;
        this.stopping = false;
        log.info("Web management panel started on {}:{}", host, port);
    }

    /**
     * Stop the HTTP server gracefully.
     *
     * <p>Workers can be inside non-interruptible storage calls. The panel must
     * not return while such a worker is still using the storage, because the
     * platform closes the database pool immediately after this method.</p>
     */
    public void stop() {
        HttpServer current = server;
        if (current != null) {
            server = null;

            List<PanelContext> pending;
            synchronized (deferredLock) {
                stopping = true;
                pending = new ArrayList<>(pendingDeferred);
                pendingDeferred.clear();
            }

            ScheduledThreadPoolExecutor timer = toggleWaitScheduler;
            toggleWaitScheduler = null;
            if (timer != null) {
                timer.shutdownNow();
            }

            // Close responses that were deferred to a platform toggle wait.
            // The HTTP server is stopped only after the workers finish, so
            // in-flight exchanges can still send their final response.
            for (PanelContext pendingCtx : pending) {
                pendingCtx.completeDeferred(ctx -> ctx.status(503)
                        .json(error("Web panel stopped")));
            }

            ExecutorService workers = executor;
            executor = null;
            if (workers != null) {
                shutdownWorkers(workers);
            }
            current.stop(0);
            logWindow.flush(true);
            operationCoordinator.clear();
            log.info("Web management panel stopped");
        }
    }

    private void shutdownWorkers(ExecutorService workers) {
        // Let active requests send their response first and discard queued
        // work. Only interrupt after a short grace window; interrupting a
        // worker that is writing its response closes the HTTP connection.
        workers.shutdown();
        if (workers instanceof ThreadPoolExecutor) {
            ((ThreadPoolExecutor) workers).getQueue().clear();
        }
        boolean graceInterrupted = false;
        try {
            if (workers.awaitTermination(2, TimeUnit.SECONDS)) {
                return;
            }
        } catch (InterruptedException e) {
            graceInterrupted = true;
        }
        workers.shutdownNow();
        awaitWorkers(workers);
        if (graceInterrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private void awaitWorkers(ExecutorService workers) {
        boolean interrupted = false;
        long nextNotice = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        try {
            while (true) {
                try {
                    if (workers.awaitTermination(1, TimeUnit.SECONDS)) {
                        return;
                    }
                    long now = System.nanoTime();
                    if (now - nextNotice >= 0) {
                        log.warn("Waiting for web panel workers to finish before shutdown");
                        nextNotice = now + TimeUnit.SECONDS.toNanos(5);
                    }
                } catch (InterruptedException e) {
                    interrupted = true;
                    workers.shutdownNow();
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Get the actual port the running HTTP server is bound to.
     *
     * <p>Mainly used with an ephemeral port ({@code 0}) to discover the
     * randomly assigned port, e.g. from tests.</p>
     *
     * @return the bound port, or {@code -1} if the server was never created
     */
    public int port() {
        HttpServer current = server;
        return current == null ? -1 : current.getAddress().getPort();
    }

    private static ThreadFactory threadFactory() {
        return threadFactory("FLP-WebPanel-");
    }

    private static ThreadFactory threadFactory(String prefix) {
        AtomicInteger counter = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    static ScheduledThreadPoolExecutor newToggleWaitScheduler() {
        ScheduledThreadPoolExecutor scheduler = new ScheduledThreadPoolExecutor(1,
                threadFactory("FLP-WebPanel-Timer-"));
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        scheduler.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
        return scheduler;
    }

    /**
     * Create the bounded worker pool.
     *
     * <p>The JDK server closes a connection whose exchange is rejected, so a
     * full queue sheds load instead of growing without bound.</p>
     *
     * @return the executor for one panel instance
     */
    static ThreadPoolExecutor newExecutor() {
        return new ThreadPoolExecutor(WORKER_THREADS, WORKER_THREADS, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(MAX_QUEUED_REQUESTS), threadFactory());
    }

    // ---- routing ---------------------------------------------------------

    private void registerRoutes() {
        // Language API
        route("GET", "/api/lang/{code}", ctx ->
                new LangApiHandler(log, pluginFolder, logWindow).handle(ctx));

        // Online players API
        route("GET", "/api/online", ctx ->
                new OnlineApiHandler(storage, onlinePlayersSupplier).handle(ctx));

        // Player database API
        route("GET", "/api/players", ctx -> new PlayerApiHandler(storage).handleList(ctx));
        route("GET", "/api/players/{name}", ctx -> new PlayerApiHandler(storage).handleGet(ctx));
        route("PUT", "/api/players/{name}/premium", ctx -> playerApiHandler(ctx, true).handleSetPremium(ctx, true));
        route("PUT", "/api/players/{name}/cracked", ctx -> playerApiHandler(ctx, true).handleSetPremium(ctx, false));
        route("DELETE", "/api/players/{name}", ctx -> playerApiHandler(ctx, false).handleDelete(ctx));

        // Anti-bot API
        route("GET", "/api/antibot/stats", ctx -> antiBotHandler(ctx).handleStats(ctx));
        route("GET", "/api/antibot/bans", ctx -> antiBotHandler(ctx).handleListBans(ctx));
        route("POST", "/api/antibot/ban", ctx -> antiBotHandler(ctx).handleBan(ctx), true);
        route("DELETE", "/api/antibot/ban/{ip}", ctx -> antiBotHandler(ctx).handleUnban(ctx));

        // Panel token rotation
        route("POST", "/api/token/rotate", this::handleRotate);

        // Server status API
        route("GET", "/api/status", ctx -> new StatusApiHandler(pluginVersion, storage, antiBot,
                onlinePlayersSupplier, onlineScope)
                .handle(ctx, updateChecker == null ? null : updateChecker.getLatestVersion()));

        // Panel language metadata (public, like /api/lang/{code}) - the frontend reads
        // `default` as the initial language when the browser has no saved preference,
        // wiring the `web.lang` config key to the panel
        route("GET", "/api/lang", ctx ->
                ctx.json(Collections.singletonMap("default", panelLang)));
    }

    private void route(String method, String pattern, RouteHandler handler) {
        route(method, pattern, handler, false);
    }

    private void route(String method, String pattern, RouteHandler handler, boolean readsBody) {
        routes.add(new Route(method, splitPath(pattern), handler, readsBody));
    }

    private AuditLog auditFor(PanelContext ctx) {
        return new AuditLog(auditSink, auditMessages, logWindow, normalizeIp(ctx.ip()));
    }

    private PlayerApiHandler playerApiHandler(PanelContext ctx, boolean toggleRoute) {
        AuditLog audit = auditFor(ctx);
        return new PlayerApiHandler(storage,
                toggleRoute ? premiumToggleListener : null,
                toggleConfirmWaitMs,
                toggleRoute ? null : premiumDeleteListener,
                audit,
                toggleRoute ? toggleWaitScheduler : null,
                operationCoordinator);
    }

    /**
     * Handle one HTTP exchange: security headers, CORS, rate limit and token
     * check for the API, then the matching route or a static panel file.
     *
     * @param exchange the JDK exchange
     */
    private void dispatch(HttpExchange exchange) {
        String requestMethod = exchange.getRequestMethod().toUpperCase(Locale.ROOT);
        boolean head = "HEAD".equals(requestMethod);
        String method = head ? "GET" : requestMethod;
        PanelContext ctx = null;
        boolean clientAborted = false;
        boolean deferred = false;
        try {
            String[] segments = decodeSegments(splitPath(exchange.getRequestURI().getRawPath()));
            String path = "/" + String.join("/", segments);

            ctx = new PanelContext(exchange, method, path);
            final PanelContext requestCtx = ctx;
            final boolean includeBody = !head;
            requestCtx.setDeferredFinisher(() -> {
                synchronized (deferredLock) {
                    pendingDeferred.remove(requestCtx);
                }
                try {
                    requestCtx.send(includeBody);
                } catch (IOException e) {
                    httpFailure("response send", e);
                } finally {
                    exchange.close();
                }
            });
            applySecurityHeaders(ctx);
            applyCors(ctx);

            if ("OPTIONS".equals(requestMethod)) {
                handleOptions(ctx);
                return;
            }

            if (path.startsWith("/api/")) {
                // Rate limit BEFORE the token check (the public language API
                // counts too) so brute forcing and endpoint hammering are
                // throttled alike.
                String clientIp = normalizeIp(ctx.ip());
                if (!checkRateLimit(clientIp)) {
                    ctx.status(429).json(error("Too many requests"));
                    return;
                }

                // Skip the token check for the public language API: both the
                // metadata endpoint (/api/lang) and the packs (/api/lang/{code}).
                // Constant-time comparison - a plain String.equals() on the
                // Authorization header leaks the token prefix through timing.
                if (!path.equals("/api/lang") && !path.startsWith("/api/lang/")
                        && !authMatches(ctx.header("Authorization"))) {
                    logWindow.unauthorized(clientIp);
                    ctx.status(401).json(error("Unauthorized"));
                    return;
                }
            }

            RouteMatch match = findRoute(method, segments);
            if (match != null) {
                // Only routes that consume a body read it, and only after the
                // rate limit and token check. An unauthenticated request never
                // touches the body stream, so closing its exchange closes the
                // connection instead of draining a slowly sent body.
                if (match.route.readsBody) {
                    ctx.setBody(readBody(exchange));
                }
                ctx.setPathParams(match.params);
                match.route.handler.handle(ctx);
                if (ctx.isDeferred()) {
                    deferred = true;
                    boolean completeNow;
                    synchronized (deferredLock) {
                        completeNow = stopping;
                        if (!completeNow) {
                            pendingDeferred.add(ctx);
                        }
                    }
                    if (completeNow) {
                        ctx.completeDeferred(c -> c.status(503).json(error("Web panel stopped")));
                    } else if (ctx.isCompleted()) {
                        synchronized (deferredLock) {
                            pendingDeferred.remove(ctx);
                        }
                    }
                }
                return;
            }

            if (!path.startsWith("/api/") && "GET".equals(method)) {
                serveStatic(ctx, segments);
                return;
            }

            Set<String> allowed = allowedMethods(segments);
            if (!allowed.isEmpty()) {
                ctx.header("Allow", String.join(", ", allowed))
                        .status(405).json(error("Method not allowed"));
            } else {
                ctx.status(404).json(error("Not found"));
            }
        } catch (BodyTooLargeException e) {
            if (ctx != null) {
                ctx.resetResponse().status(413).json(error("Request body too large"));
            } else {
                sendFallback(exchange, 413, "Request body too large");
            }
        } catch (IOException e) {
            // The client disconnected before sending the whole request (or
            // while its body was read). That is not a server error, and there
            // is no one left to answer.
            clientAborted = true;
            httpFailure("request read", e);
        } catch (Throwable t) {
            httpFailure("request handling", t);
            if (ctx != null) {
                ctx.resetResponse().status(500).json(error("Internal error"));
            } else {
                sendFallback(exchange, 500, "Internal error");
            }
        } finally {
            if (!deferred) {
                if (ctx != null && !clientAborted) {
                    ctx.markCompleted();
                    try {
                        ctx.send(!head);
                    } catch (IOException e) {
                        httpFailure("response send", e);
                    }
                }
                exchange.close();
            }
        }
    }

    private void applySecurityHeaders(PanelContext ctx) {
        // Defense-in-depth response headers
        ctx.header("X-Content-Type-Options", "nosniff")
                .header("X-Frame-Options", "DENY")
                .header("Content-Security-Policy",
                        "default-src 'self'; img-src 'self' data:; "
                                + "style-src 'self' 'unsafe-inline'; script-src 'self'");
    }

    private void applyCors(PanelContext ctx) {
        String origin = ctx.header("Origin");
        if (origin != null && isAllowedOrigin(origin)) {
            ctx.header("Access-Control-Allow-Origin", origin)
                    .header("Vary", "Origin");
        }
    }

    private void handleOptions(PanelContext ctx) {
        if (corsAllowedOrigins.isEmpty()) {
            ctx.header("Allow", "GET, PUT, POST, DELETE")
                    .status(405).json(error("Method not allowed"));
            return;
        }
        String origin = ctx.header("Origin");
        String requestedMethod = ctx.header("Access-Control-Request-Method");
        if (origin == null || requestedMethod == null) {
            ctx.header("Allow", "GET, PUT, POST, DELETE")
                    .status(405).json(error("Method not allowed"));
            return;
        }
        if (!isAllowedOrigin(origin)) {
            ctx.status(403).json(error("Origin not allowed"));
            return;
        }
        String requestedHeaders = ctx.header("Access-Control-Request-Headers");
        ctx.status(204)
                .header("Access-Control-Allow-Methods", requestedMethod)
                .header("Access-Control-Allow-Headers", requestedHeaders == null
                        ? "Authorization, Content-Type" : requestedHeaders)
                .header("Access-Control-Max-Age", "3600");
    }

    private static List<String> normalizeOrigins(List<String> origins) {
        if (origins == null || origins.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> normalized = new ArrayList<>();
        for (String origin : origins) {
            if (origin == null || origin.isBlank()) {
                continue;
            }
            String value = origin.trim();
            // Origins without a scheme are treated as plain http.
            normalized.add(value.contains("://") ? value : "http://" + value);
        }
        return Collections.unmodifiableList(normalized);
    }

    private boolean isAllowedOrigin(String origin) {
        for (String allowed : corsAllowedOrigins) {
            if (allowed.equalsIgnoreCase(origin)) {
                return true;
            }
        }
        return false;
    }

    private RouteMatch findRoute(String method, String[] segments) {
        for (Route route : routes) {
            if (!route.method.equals(method)) {
                continue;
            }
            Map<String, String> params = route.match(segments);
            if (params != null) {
                return new RouteMatch(route, params);
            }
        }
        return null;
    }

    private Set<String> allowedMethods(String[] segments) {
        Set<String> methods = new LinkedHashSet<>();
        for (Route route : routes) {
            if (route.match(segments) != null) {
                methods.add(route.method);
            }
        }
        return methods;
    }

    private void serveStatic(PanelContext ctx, String[] segments) {
        StringBuilder resource = new StringBuilder("/web/");
        if (segments.length == 0) {
            resource.append("index.html");
        } else {
            for (String segment : segments) {
                if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)
                        || segment.indexOf('/') >= 0 || segment.indexOf('\\') >= 0
                        || segment.indexOf('\0') >= 0) {
                    ctx.status(404).json(error("Not found"));
                    return;
                }
                resource.append(segment).append('/');
            }
            resource.setLength(resource.length() - 1);
        }

        String name = resource.toString();
        try (InputStream stream = WebServer.class.getResourceAsStream(name)) {
            if (stream == null) {
                ctx.status(404).json(error("Not found"));
                return;
            }
            ctx.contentType(contentType(name)).bytes(stream.readAllBytes());
        } catch (IOException e) {
            httpFailure("asset read", e);
            ctx.status(500).json(error("Internal error"));
        }
    }

    private static String contentType(String name) {
        int dot = name.lastIndexOf('.');
        String extension = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
        switch (extension) {
            case "html":
                return "text/html; charset=utf-8";
            case "js":
                return "text/javascript; charset=utf-8";
            case "css":
                return "text/css; charset=utf-8";
            case "json":
                return "application/json";
            case "png":
                return "image/png";
            case "svg":
                return "image/svg+xml";
            case "ico":
                return "image/x-icon";
            default:
                return "application/octet-stream";
        }
    }

    private static String[] splitPath(String rawPath) {
        if (rawPath == null) {
            return new String[0];
        }
        String value = rawPath;
        while (value.startsWith("/")) {
            value = value.substring(1);
        }
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        if (value.isEmpty()) {
            return new String[0];
        }
        return value.split("/", -1);
    }

    private static String[] decodeSegments(String[] rawSegments) {
        String[] decoded = new String[rawSegments.length];
        for (int i = 0; i < rawSegments.length; i++) {
            decoded[i] = decodePathSegment(rawSegments[i]);
        }
        return decoded;
    }

    private static String decodePathSegment(String segment) {
        try {
            // URLDecoder treats '+' as a space (form encoding); a path segment
            // keeps a literal '+', so protect it before decoding.
            return URLDecoder.decode(segment.replace("+", "%2B"),
                    StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            return segment;
        }
    }

    private static Map<String, Object> error(String message) {
        return Collections.<String, Object>singletonMap("error", message);
    }

    /**
     * Answer an error when no context could be built (a failure before
     * request parsing finished).
     *
     * @param exchange the JDK exchange
     * @param status   the HTTP status
     * @param message  the error text
     */
    private static void sendFallback(HttpExchange exchange, int status, String message) {
        try {
            byte[] body = JsonCodec.write(error(message)).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            try (java.io.OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        } catch (IOException e) {
            // The connection is already broken; nothing left to report to.
        }
    }

    // ---- request body ----------------------------------------------------

    private static String readBody(HttpExchange exchange) throws IOException, BodyTooLargeException {
        String contentLength = exchange.getRequestHeaders().getFirst("Content-Length");
        long declared = -1;
        if (contentLength != null) {
            try {
                declared = Long.parseLong(contentLength.trim());
            } catch (NumberFormatException e) {
                declared = -1;
            }
            if (declared > MAX_REQUEST_BODY_BYTES) {
                throw new BodyTooLargeException();
            }
        }
        String transferEncoding = exchange.getRequestHeaders().getFirst("Transfer-Encoding");
        boolean chunked = transferEncoding != null
                && transferEncoding.toLowerCase(Locale.ROOT).contains("chunked");
        if (declared <= 0 && !chunked) {
            return "";
        }

        try (InputStream in = exchange.getRequestBody()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            long total = 0;
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > MAX_REQUEST_BODY_BYTES) {
                    throw new BodyTooLargeException();
                }
                out.write(buffer, 0, read);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private void httpFailure(String stage, Throwable error) {
        // Never use the raw URI, headers or exception message as a log key.
        String line = "[WebUI] HTTP " + stage + " failed: " + error.getClass().getName();
        if (error instanceof IOException) {
            if (logWindow.first(line, line, log::warn)) {
                log.warn("{}", line);
            }
        } else if (logWindow.first(line, line, log::error)) {
            log.error(line, error);
        }
    }

    private AntiBotApiHandler antiBotHandler(PanelContext ctx) {
        return new AntiBotApiHandler(antiBot, auditFor(ctx));
    }

    /**
     * Compare an Authorization header against the active bearer token.
     *
     * <p>Constant-time comparison - a plain String.equals() would leak the
     * token prefix through timing.</p>
     *
     * @param auth the raw Authorization header, or null
     * @return true when the header carries the active token
     */
    private boolean authMatches(String auth) {
        if (auth == null) {
            return false;
        }
        byte[] expected = ("Bearer " + currentToken).getBytes(StandardCharsets.UTF_8);
        byte[] provided = auth.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expected, provided);
    }

    /**
     * Handle POST /api/token/rotate.
     *
     * <p>Response states follow the panel result contract: 200
     * {@code state=success} with the new token (returned exactly once),
     * 409 {@code reason=superseded} when a concurrent rotation already
     * replaced the caller's token, 503 when no rotator is wired, 500
     * {@code reason=persist-failed} when the new token could not be written -
     * in that case the old token stays valid.</p>
     *
     * @param ctx the panel context
     */
    private void handleRotate(PanelContext ctx) {
        AuditLog audit = auditFor(ctx);
        if (tokenRotator == null) {
            audit.tokenRotateFailed("no-rotator");
            ctx.status(503).json(rotationFailure("no-rotator", "Token rotation is not available"));
            return;
        }

        String newToken;
        try {
            newToken = rotateToken(ctx.header("Authorization"));
        } catch (IOException ioEx) {
            httpFailure("token persistence", ioEx);
            audit.tokenRotateFailed("persist-failed");
            ctx.status(500).json(rotationFailure("persist-failed",
                    "The new token could not be saved; the old token stays valid"));
            return;
        }
        if (newToken == null) {
            audit.tokenRotateFailed("superseded");
            ctx.status(409).json(rotationFailure("superseded",
                    "The token was rotated by a concurrent request; use the latest token"));
            return;
        }

        audit.tokenRotated();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("state", "success");
        body.put("success", true);
        body.put("token", newToken);
        ctx.json(body);
    }

    /**
     * Rotate the active token.
     *
     * <p>Rotations are serialized and re-check the presented credential under
     * the lock: of two concurrent requests holding the same token exactly one
     * wins, the loser gets {@code null}. Requests that passed authentication
     * before the swap finish normally; later requests need the new token.</p>
     *
     * @param presented the raw Authorization header of the rotate request
     * @return the new token, or {@code null} when the presented token was
     *         already superseded
     * @throws IOException when the new token could not be persisted
     */
    String rotateToken(String presented) throws IOException {
        synchronized (rotateLock) {
            if (!authMatches(presented)) {
                return null;
            }
            String newToken = tokenRotator.rotate();
            currentToken = newToken;
            return newToken;
        }
    }

    private static Map<String, Object> rotationFailure(String reason, String error) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("state", "failed");
        body.put("success", false);
        body.put("reason", reason);
        body.put("error", error);
        return body;
    }

    /**
     * Normalize IPv4-mapped IPv6 addresses (e.g. "::ffff:192.168.1.1") to plain IPv4 ("192.168.1.1").
     * Pure IPv6 addresses are returned unchanged.
     *
     * @param ip the IP address string to normalize
     * @return the normalized IP address string
     */
    private static String normalizeIp(String ip) {
        if (ip != null && ip.startsWith("::ffff:")) {
            return ip.substring(7);
        }
        return ip;
    }

    // Periodic sweep cadence and idle threshold for the per-IP rate-limit
    // table. The table is also strictly capped on insertion; idle entries are
    // reclaimed before any active entry is considered.
    static final long RATE_WINDOW_NANOS = TimeUnit.SECONDS.toNanos(1);
    static final long SWEEP_INTERVAL_NANOS = TimeUnit.MINUTES.toNanos(1);
    static final long IDLE_SWEEP_NANOS = TimeUnit.MINUTES.toNanos(5);
    // Hard ceiling on tracked source addresses; LRU eviction keeps active
    // entries while preventing unbounded growth under a multi-IP flood.
    static final int MAX_TRACKED_IPS = 10_000;

    private long nextSweepNanos = System.nanoTime() + SWEEP_INTERVAL_NANOS;

    /**
     * Get the number of per-IP rate-limit entries currently tracked.
     *
     * <p>Package-private - used by tests to verify the sweep logic.</p>
     *
     * @return the number of tracked IPs
     */
    int trackedIpCount() {
        synchronized (rateLimiterLock) {
            return rateLimiters.size();
        }
    }

    boolean tracksIp(String ip) {
        synchronized (rateLimiterLock) {
            return rateLimiters.containsKey(ip);
        }
    }

    boolean checkRateLimit(String ip) {  // package-private for tests
        long nowNanos = System.nanoTime();
        synchronized (rateLimiterLock) {
            sweepRateLimitersLocked(nowNanos);
            RateCounter counter = rateLimiters.get(ip);
            if (counter == null) {
                evictForNewEntryLocked(nowNanos);
                counter = new RateCounter(nowNanos);
                rateLimiters.put(ip, counter);
            }
            return counter.tryAcquire(nowNanos);
        }
    }

    /**
     * Evict idle per-IP rate-limit entries.
     *
     * @param nowNanos the current monotonic time (injected for tests)
     */
    void sweepRateLimiters(long nowNanos) {
        synchronized (rateLimiterLock) {
            sweepRateLimitersLocked(nowNanos);
        }
    }

    private void sweepRateLimitersLocked(long nowNanos) {
        if (nowNanos - nextSweepNanos < 0) {
            return;
        }

        nextSweepNanos = nowNanos + SWEEP_INTERVAL_NANOS;

        long idleThreshold = rateLimiters.size() >= MAX_TRACKED_IPS
                ? TimeUnit.MINUTES.toNanos(1)
                : IDLE_SWEEP_NANOS;
        rateLimiters.entrySet().removeIf(entry -> entry.getValue().isIdle(nowNanos, idleThreshold));
    }

    /**
     * Make room for one new address while keeping the table strictly bounded.
     * In access order the least recently used entries come first, so expired
     * rate windows are reclaimed first and the oldest active entry is evicted
     * only when every tracked address is still active.
     *
     * @param nowNanos the current monotonic time
     */
    private void evictForNewEntryLocked(long nowNanos) {
        if (rateLimiters.size() < MAX_TRACKED_IPS) {
            return;
        }
        Iterator<Map.Entry<String, RateCounter>> iterator = rateLimiters.entrySet().iterator();
        while (iterator.hasNext() && rateLimiters.size() >= MAX_TRACKED_IPS) {
            Map.Entry<String, RateCounter> oldest = iterator.next();
            if (!oldest.getValue().isIdle(nowNanos, RATE_WINDOW_NANOS)) {
                break;
            }
            iterator.remove();
        }
        if (rateLimiters.size() >= MAX_TRACKED_IPS) {
            Iterator<Map.Entry<String, RateCounter>> lru = rateLimiters.entrySet().iterator();
            if (lru.hasNext()) {
                lru.next();
                lru.remove();
            }
        }
    }

    /**
     * Per-IP counter that allows up to {@link #RATE_LIMIT_PER_SECOND}
     * requests per second.
     */
    private static final class RateCounter {
        // Monotonic clock (nanoTime) - a wall-clock rollback (NTP) can no
        // longer make active IPs receive endless 429s
        private long windowStartNanos;
        private volatile long lastAccessNanos;
        private int count;

        private RateCounter(long nowNanos) {
            this.windowStartNanos = nowNanos;
            this.lastAccessNanos = nowNanos;
        }

        /**
         * Try to record a request in the current one-second window.
         *
         * @param now the current monotonic time
         * @return true if the request is within the rate limit
         */
        synchronized boolean tryAcquire(long now) {
            lastAccessNanos = now;

            if (now - windowStartNanos >= RATE_WINDOW_NANOS) {
                // New window
                count = 1;
                windowStartNanos = now;
                return true;
            }

            count++;
            return count <= RATE_LIMIT_PER_SECOND;
        }

        /**
         * Check whether this counter was not used recently.
         *
         * @param nowNanos  the current monotonic time
         * @param idleNanos the idle threshold
         * @return true if the entry is idle long enough to be evicted
         */
        boolean isIdle(long nowNanos, long idleNanos) {
            return nowNanos - lastAccessNanos >= idleNanos;
        }
    }

    /**
     * One registered route: method, pattern segments ({@code {name}} captures
     * a path parameter) and the handler.
     */
    private static final class Route {
        private final String method;
        private final String[] pattern;
        private final RouteHandler handler;
        private final boolean readsBody;

        private Route(String method, String[] pattern, RouteHandler handler, boolean readsBody) {
            this.method = method;
            this.pattern = pattern;
            this.handler = handler;
            this.readsBody = readsBody;
        }

        private Map<String, String> match(String[] segments) {
            if (pattern.length != segments.length) {
                return null;
            }
            Map<String, String> params = new LinkedHashMap<>();
            for (int i = 0; i < pattern.length; i++) {
                String part = pattern[i];
                if (part.startsWith("{") && part.endsWith("}")) {
                    params.put(part.substring(1, part.length() - 1), segments[i]);
                } else if (!part.equals(segments[i])) {
                    return null;
                }
            }
            return params;
        }
    }

    private static final class RouteMatch {
        private final Route route;
        private final Map<String, String> params;

        private RouteMatch(Route route, Map<String, String> params) {
            this.route = route;
            this.params = params;
        }
    }

    private interface RouteHandler {
        void handle(PanelContext ctx);
    }

    /**
     * Request body above {@link #MAX_REQUEST_BODY_BYTES}.
     */
    private static final class BodyTooLargeException extends Exception {
        private static final long serialVersionUID = 1L;
    }
}
