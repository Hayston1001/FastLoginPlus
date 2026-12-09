/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import org.slf4j.Logger;

import com.github.games647.fastlogin.core.UpdateChecker;
import com.github.games647.fastlogin.core.antibot.AntiBotService;
import com.github.games647.fastlogin.core.storage.SQLStorage;

import io.javalin.Javalin;
import io.javalin.http.staticfiles.Location;
import io.javalin.config.RoutesConfig;
import io.javalin.http.HttpResponseException;
import io.javalin.http.TooManyRequestsResponse;
import io.javalin.http.UnauthorizedResponse;
import io.javalin.json.JavalinJackson;

import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jdk8.Jdk8Module;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

/**
 * Embedded HTTP server for the FastLoginPlus web management panel.
 *
 * <p>Provides REST API endpoints for player management, anti-bot statistics,
 * and a static web frontend. Authentication is handled via Bearer token.</p>
 */
public class WebServer {

    private static final int RATE_LIMIT_PER_SECOND = 10;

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
    private Javalin app;

    // Audit trail for panel moderation actions: entries are localized through
    // the plugin message source when one is wired (platforms pass
    // core::getMessage) and written to the plugin log by default.
    private java.util.function.Function<String, String> auditMessages;
    private java.util.function.Consumer<String> auditSink;

    // The active bearer token; swapped only after a new one is durably
    // persisted, so a failed write keeps the old token valid.
    private volatile String currentToken;
    private TokenRotator tokenRotator;
    private final Object rotateLock = new Object();

    // Simple per-IP rate limiting
    private final ConcurrentHashMap<String, RateCounter> rateLimiters = new ConcurrentHashMap<>();

    public WebServer(Logger log, SQLStorage storage, AntiBotService antiBot,
                     String pluginVersion, java.nio.file.Path pluginFolder) {
        this.log = log;
        this.storage = storage;
        this.antiBot = antiBot;
        this.pluginVersion = pluginVersion;
        this.pluginFolder = pluginFolder;
        this.auditSink = line -> log.info("{}", line);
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

        // A blank host does not bind "all interfaces": the JDK resolves an empty
        // hostname to the loopback address, so it is silently identical to the
        // config default. Fall back to that default explicitly (with a warning,
        // like other invalid config values) instead of relying on JDK quirks.
        if (host != null && host.isBlank()) {
            log.warn("web.host is empty - falling back to 127.0.0.1 (local access "
                    + "only). Use '::' for all interfaces or '0.0.0.0' for IPv4 only.");
            host = "127.0.0.1";
        }
        app = Javalin.create(config -> {
            // Serve static files from classpath
            config.staticFiles.add("/web", Location.CLASSPATH);

            // Configure Jackson for proper Instant/UUID serialization
            config.jsonMapper(new JavalinJackson().updateMapper(mapper -> {
                mapper.registerModule(new JavaTimeModule());
                mapper.registerModule(new Jdk8Module());
                mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
            }));

            if (corsAllowedOrigins != null && !corsAllowedOrigins.isEmpty()) {
                // Opt-in CORS whitelist. anyHost() would let any web page read
                // the whole admin API cross-origin. Origins without a scheme get
                // http:// prefixed by Javalin's default rule scheme.
                config.bundledPlugins.enableCors(cors -> cors.addRule(rule -> {
                    for (String origin : corsAllowedOrigins) {
                        rule.allowHost(origin);
                    }
                }));
            }

            // Defense-in-depth response headers
            config.routes.before(ctx -> {
                ctx.header("X-Content-Type-Options", "nosniff");
                ctx.header("X-Frame-Options", "DENY");
                ctx.header("Content-Security-Policy",
                        "default-src 'self'; img-src 'self' data:; "
                                + "style-src 'self' 'unsafe-inline'; script-src 'self'");
            });

            // Authentication middleware
            config.routes.before(ctx -> {
                String path = ctx.path();
                if (!path.startsWith("/api/")) {
                    return;
                }

                // Rate limit BEFORE the token check (the public language API
                // counts too) so brute forcing and endpoint hammering are
                // throttled alike.
                // Throwing is what actually interrupts the Javalin pipeline —
                // only writing a status and returning does not stop the endpoint
                // handler from running and overwriting the body.
                String clientIp = normalizeIp(ctx.ip());
                if (!checkRateLimit(clientIp)) {
                    throw new TooManyRequestsResponse("Too many requests");
                }

                // Skip the token check for the public language API: both the
                // metadata endpoint (/api/lang) and the packs (/api/lang/{code})
                if (path.equals("/api/lang") || path.startsWith("/api/lang/")) {
                    return;
                }
                // Constant-time comparison - a plain String.equals() on the
                // Authorization header leaks the token prefix through timing.
                if (!authMatches(ctx.header("Authorization"))) {
                    throw new UnauthorizedResponse("Unauthorized");
                }
            });

            // Render thrown HttpResponseExceptions as a stable
            // {"error": "<message>"} JSON body. Javalin's default error format is
            // {"title": ...}, which would break the dashboard's logout handling
            // (it relies on a 401 status) and the frontend's data.error display
            // for 429s.
            config.routes.exception(HttpResponseException.class, (ex, ctx) -> ctx
                    .status(ex.getStatus())
                    .json(java.util.Collections.singletonMap("error", ex.getMessage())));

            // Register API routes — Javalin 7 requires upfront registration in the
            // config block; routes cannot be added after create()
            registerRoutes(config.routes);
        });

        // Start server
        app.start(host, port);
        log.info("Web management panel started on {}:{}", host, port);
    }

    /**
     * Stop the HTTP server gracefully.
     */
    public void stop() {
        if (app != null) {
            app.stop();
            log.info("Web management panel stopped");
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
        return app == null ? -1 : app.port();
    }


    /**
     * Register all API routes on the given router.
     *
     * <p>Javalin 7 requires routes to be registered upfront inside the
     * {@code Javalin.create()} config block, so the router is passed in
     * instead of being accessed through the app field.</p>
     *
     * @param routes the Javalin router configuration from the config block
     */
    private void registerRoutes(RoutesConfig routes) {
        // Language API
        routes.get("/api/lang/{code}", ctx -> {
            LangApiHandler handler = new LangApiHandler(log, pluginFolder);
            handler.handle(ctx);
        });

        // Online players API
        routes.get("/api/online", ctx -> {
            OnlineApiHandler handler = new OnlineApiHandler(storage, onlinePlayersSupplier);
            handler.handle(ctx);
        });

        // Player database API
        routes.get("/api/players", ctx -> {
            PlayerApiHandler handler = new PlayerApiHandler(storage);
            handler.handleList(ctx);
        });

        routes.get("/api/players/{name}", ctx -> {
            PlayerApiHandler handler = new PlayerApiHandler(storage);
            handler.handleGet(ctx);
        });

        routes.put("/api/players/{name}/premium", ctx -> {
            PlayerApiHandler handler = new PlayerApiHandler(storage, premiumToggleListener,
                    toggleConfirmWaitMs);
            handler.handleSetPremium(ctx, true);
        });

        routes.put("/api/players/{name}/cracked", ctx -> {
            PlayerApiHandler handler = new PlayerApiHandler(storage, premiumToggleListener,
                    toggleConfirmWaitMs);
            handler.handleSetPremium(ctx, false);
        });

        routes.delete("/api/players/{name}", ctx -> {
            PlayerApiHandler handler = new PlayerApiHandler(storage);
            handler.handleDelete(ctx);
        });

        // Anti-bot API
        routes.get("/api/antibot/stats", ctx -> antiBotHandler().handleStats(ctx));

        routes.get("/api/antibot/bans", ctx -> antiBotHandler().handleListBans(ctx));

        routes.post("/api/antibot/ban", ctx -> antiBotHandler().handleBan(ctx));

        routes.delete("/api/antibot/ban/{ip}", ctx -> antiBotHandler().handleUnban(ctx));

        // Panel token rotation
        routes.post("/api/token/rotate", this::handleRotate);

        // Server status API
        routes.get("/api/status", ctx -> {
            StatusApiHandler handler = new StatusApiHandler(pluginVersion, storage, antiBot,
                    onlinePlayersSupplier, onlineScope);
            handler.handle(ctx, updateChecker == null ? null : updateChecker.getLatestVersion());
        });

        // Panel language metadata (public, like /api/lang/{code}) — the frontend reads
        // `default` as the initial language when the browser has no saved preference, wiring
        // the `web.lang` config key to the panel
        routes.get("/api/lang", ctx -> ctx.json(java.util.Collections.singletonMap("default", panelLang)));
    }

    /**
     * Create an anti-bot API handler wired to this panel's audit trail.
     *
     * @return the handler for one request
     */
    private AntiBotApiHandler antiBotHandler() {
        return new AntiBotApiHandler(antiBot, new AuditLog(auditSink, auditMessages));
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
     * @param ctx the Javalin context
     */
    private void handleRotate(io.javalin.http.Context ctx) {
        AuditLog audit = new AuditLog(auditSink, auditMessages);
        if (tokenRotator == null) {
            audit.tokenRotateFailed("no-rotator");
            ctx.status(503).json(rotationFailure("no-rotator", "Token rotation is not available"));
            return;
        }

        String newToken;
        try {
            newToken = rotateToken(ctx.header("Authorization"));
        } catch (IOException ioEx) {
            log.warn("Panel token rotation could not be persisted: {}", ioEx.getMessage());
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
        java.util.Map<String, Object> body = new java.util.HashMap<>();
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

    private static java.util.Map<String, Object> rotationFailure(String reason, String error) {
        java.util.Map<String, Object> body = new java.util.HashMap<>();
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
    // table (computeIfAbsent alone would grow without bound)
    static final long SWEEP_INTERVAL_NANOS = java.util.concurrent.TimeUnit.MINUTES.toNanos(1);
    static final long IDLE_SWEEP_NANOS = java.util.concurrent.TimeUnit.MINUTES.toNanos(5);
    // Protection mode - above this many tracked IPs, entries are evicted after
    // only one minute of inactivity
    static final int MAX_TRACKED_IPS = 10_000;

    private volatile long nextSweepNanos = System.nanoTime() + SWEEP_INTERVAL_NANOS;

    /**
     * Get the number of per-IP rate-limit entries currently tracked.
     *
     * <p>Package-private - used by tests to verify the sweep logic.</p>
     *
     * @return the number of tracked IPs
     */
    int trackedIpCount() {
        return rateLimiters.size();
    }

    boolean checkRateLimit(String ip) {  // package-private for tests
        sweepRateLimiters(System.nanoTime());

        RateCounter counter = rateLimiters.computeIfAbsent(ip, k -> new RateCounter());
        return counter.tryAcquire();
    }

    /**
     * Evict idle per-IP rate-limit entries.
     *
     * <p>Sweeps run at most once per sweep interval; when the table grows
     * beyond {@link #MAX_TRACKED_IPS} (a multi-IP flood), the idle threshold
     * tightens to one minute so the table shrinks instead of leaking.</p>
     *
     * @param nowNanos the current monotonic time (injected for tests)
     */
    void sweepRateLimiters(long nowNanos) {
        if (nowNanos - nextSweepNanos < 0) {
            return;
        }

        nextSweepNanos = nowNanos + SWEEP_INTERVAL_NANOS;

        long idleThreshold = rateLimiters.size() > MAX_TRACKED_IPS
                ? java.util.concurrent.TimeUnit.MINUTES.toNanos(1)
                : IDLE_SWEEP_NANOS;
        rateLimiters.values().removeIf(counter -> counter.isIdle(nowNanos, idleThreshold));
    }

    /**
     * Per-IP counter that allows up to {@link #RATE_LIMIT_PER_SECOND}
     * requests per second.
     */
    private static final class RateCounter {
        // Monotonic clock (nanoTime) - a wall-clock rollback (NTP) can no
        // longer make active IPs receive endless 429s
        private long windowStartNanos = System.nanoTime();
        private volatile long lastAccessNanos = System.nanoTime();
        private int count;

        /**
         * Try to record a request in the current one-second window.
         *
         * <p>Synchronized: without it the check-then-act on
         * count/windowStart let concurrent requests slip past the window reset
         * and under-count.</p>
         *
         * @return true if the request is within the rate limit
         */
        synchronized boolean tryAcquire() {
            long now = System.nanoTime();
            lastAccessNanos = now;

            if (now - windowStartNanos >= 1_000_000_000L) {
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
}
