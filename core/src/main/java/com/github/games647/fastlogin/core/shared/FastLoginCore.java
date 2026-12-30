/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.shared;

import com.github.games647.fastlogin.protocol.ClaimKeys;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Proxy.Type;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.LongSupplier;

import org.slf4j.Logger;

import com.github.games647.craftapi.resolver.MojangResolver;
import com.github.games647.craftapi.resolver.http.RotatingProxySelector;
import com.github.games647.fastlogin.core.CommonUtil;
import com.github.games647.fastlogin.core.ProxyAgnosticMojangResolver;
import com.github.games647.fastlogin.core.antibot.AntiBotService;
import com.github.games647.fastlogin.core.antibot.IpBanManager;
import com.github.games647.fastlogin.core.antibot.PerIpRateLimiter;
import com.github.games647.fastlogin.core.antibot.RateLimiter;
import com.github.games647.fastlogin.core.antibot.TickingRateLimiter;
import com.github.games647.fastlogin.core.antibot.TrustedIpSet;
import com.github.games647.fastlogin.core.api.FastLoginProviderRegistry;
import com.github.games647.fastlogin.core.UpdateChecker;
import com.github.games647.fastlogin.core.hooks.AuthPlugin;
import com.github.games647.fastlogin.core.hooks.DefaultPasswordGenerator;
import com.github.games647.fastlogin.core.hooks.PasswordGenerator;
import com.github.games647.fastlogin.core.storage.MySQLStorage;
import com.github.games647.fastlogin.core.storage.SQLStorage;
import com.github.games647.fastlogin.core.storage.SQLiteStorage;
import com.github.hayston1001.fastloginplus.shared.config.ConfigurationFiles;
import com.github.hayston1001.fastloginplus.shared.config.ConfigRefresher;
import com.github.hayston1001.fastloginplus.shared.message.LanguageDirectory;
import com.github.hayston1001.fastloginplus.shared.message.LanguageFileKeys;
import com.github.hayston1001.fastloginplus.shared.message.LanguageMessages;
import com.github.hayston1001.fastloginplus.shared.message.PlayerLanguages;
import com.google.common.base.Ticker;
import com.zaxxer.hikari.HikariConfig;

import net.md_5.bungee.config.Configuration;
import net.md_5.bungee.config.ConfigurationProvider;
import net.md_5.bungee.config.YamlConfiguration;

/**
 * @param <P> GameProfile class
 * @param <C> CommandSender
 * @param <T> Plugin class
 */
public class FastLoginCore<P extends C, C, T extends PlatformPlugin<C>> {

    private static final long MAX_EXPIRE_RATE = 1_000_000;

    /** How often the settlement sweep looks for pending verifications. */
    private static final Duration VERIFICATION_SETTLEMENT_SWEEP = Duration.ofSeconds(5);

    /** How long one session-server reachability answer is reused. */
    static final long SESSION_PROBE_CACHE_MS = 60_000L;

    static final long VERIFICATION_GRACE_MS = 30_000L;

    private volatile PlayerLanguages localeMessages = PlayerLanguages.single(Collections.emptyMap());

    // One pending mark per case-insensitive name. Per-key compute operations
    // serialize settlement and success so a late success clears counted failures.
    private final ConcurrentMap<String, PendingVerification> pendingVerifications = new ConcurrentHashMap<>();
    private final LongSupplier verificationClock;

    // Settled definitive "not premium" verdicts — the only thing
    // that counts towards the same-name cracked observation. Bounded with a
    // long TTL: the confirmed observation itself lives in the storage row.
    private final ConcurrentMap<String, Integer> definiteFailures = CommonUtil.buildCache(
            Duration.ofHours(1), 10_000
    );

    // Session-server reachability probe (see SessionServerProbe);
    // created with the resolver in load()
    private SessionServerProbe sessionProbe;

    // The settlement sweep is a self-chaining delayed task (the same
    // idiom as the relay retry), started with the storage and stopped at close
    private volatile boolean settling;

    // one-time chat notices owed for a freshly confirmed same-name cracked
    // observation: queued at the first confirmation, delivered when
    // the player actually reaches the game — a login-phase connection cannot
    // see chat yet. The proxy's join task consumes it for proxy chat or hands
    // it to a capable Fabric backend for backend-local rendering. Keys are
    // names and an entry is only created
    // when the flag flips (one per name at a time, consumed at the first
    // completed join), so the map never expires — a player whose first attempt
    // died before joining still gets the notice on the next one. The size cap
    // is only a leak fuse for the theoretical flood of confirmed-but-never-
    // joining names; it should never trigger in practice.
    private final ConcurrentMap<String, Boolean> sameNameCrackedNotices = CommonUtil.buildCache(
            null, 100_000
    );

    // concurrent set: proxy-side plugin-message listeners run on Netty
    // event-loop threads of different players
    private final Collection<UUID> pendingConfirms = ConcurrentHashMap.newKeySet();
    private final T plugin;

    private MojangResolver resolver;

    private Configuration config;
    private ClaimKeys claimKeys;

    public ClaimKeys getClaimKeys() {
        return claimKeys;
    }

    public boolean loadSigningKey(java.util.function.Supplier<UUID> proxyId) {
        if (!config.getBoolean("identity-claim-secret", false)) {
            return true;
        }
        try {
            claimKeys = ClaimKeys.proxy(plugin.getPluginFolder(),
                    config.get("identity-claim-secret-directory", "secrets"), proxyId.get(), plugin.getLog()::warn);
            return true;
        } catch (IOException | RuntimeException failure) {
            plugin.getLog().error("FastLoginPlus is inactive. Check the proxy ID, identity-claim-secret-directory "
                    + "and the 32-byte Base64 secret. Existing files were not replaced. Failure: {}",
                    failure.getClass().getSimpleName());
            return false;
        }
    }

    public ClaimKeys loadVerificationKeys(Iterable<UUID> allowed) {
        if (!config.getBoolean("identity-claim-secret", false)) {
            return null;
        }
        return ClaimKeys.backend(plugin.getPluginFolder(), config.get("identity-claim-secret-directory", "secrets"),
                allowed, plugin.getLog()::error);
    }

    /**
     * Bundled template defaults, kept so a value of the wrong type can fall
     * back to the documented default instead of throwing.
     */
    private Configuration configDefaults;

    /** Typed values read once at load; the config object is not reloaded at runtime. */
    private boolean debugEnabled;
    private PlayerAddressLog addressLog = new PlayerAddressLog(false);
    private boolean secondAttemptCrackedEnabled;

    /**
     * Bundled config template resource name. Backends (bukkit/folia) use the
     * full "config.yml"; proxies (bungee/velocity) select the trimmed
     * "config-proxy.yml" before {@link #load()}.
     */
    private String configTemplate = "config.yml";
    private SQLStorage storage;
    private AntiBotService antiBot;
    private PasswordGenerator<P> passwordGenerator = new DefaultPasswordGenerator<>();
    private volatile AuthPlugin<P> authPlugin;
    private UpdateChecker updateChecker;

    public FastLoginCore(T plugin) {
        this(plugin, System::currentTimeMillis);
    }

    FastLoginCore(T plugin, LongSupplier verificationClock) {
        this.plugin = plugin;
        this.verificationClock = verificationClock;
        FastLoginProviderRegistry.attach(this);
    }

    /**
     * Auto-generate the web panel token when the panel is enabled but the
     * token is still empty.
     *
     * @param config the configuration to inspect and update
     * @return the generated token, or {@code null} when no token was generated
     */
    private String maybeGenerateWebToken(Configuration config) {
        if (!config.getBoolean("web.enabled", false)) {
            return null;
        }

        String token = config.getString("web.token");
        if (token != null && !token.isEmpty()) {
            return null;
        }

        token = generateRandomToken();
        config.set("web.token", token);
        // the token is deliberately not logged at INFO; admins read it from config.yml
        plugin.getLog().debug("Web panel token auto-generated");
        return token;
    }

    /**
     * Report whether the generated token survived the configuration refresh.
     *
     * @param generatedWebToken the generated token, or null if none was generated
     */
    private void checkGeneratedWebToken(String generatedWebToken) {
        // only claim the token was saved when it actually survived the
        // template refresh (a proxy template without a web section used to
        // drop it silently)
        if (generatedWebToken != null) {
            if (generatedWebToken.equals(config.getString("web.token"))) {
                plugin.getLog().info("Token has been saved to config.yml");
            } else {
                plugin.getLog().warn("Generated web panel token could not be written to config.yml");
            }
        }
    }

    public void load() {
        try {
            loadConfiguration();
        } catch (IOException | RuntimeException failure) {
            config = null;
            configDefaults = null;
            FastLoginProviderRegistry.detach(this);
            plugin.getLog().error("Failed to load config.yml; FastLoginPlus cannot start", failure);
            return;
        }

        initializeServices();
    }

    private void loadConfiguration() throws IOException {
        saveDefaultFile("config.yml", configTemplate);
        config = loadFile("config.yml");
        if (!(config.get("identity-claim-secret", false) instanceof Boolean)) {
            throw new IOException("identity-claim-secret must be true or false");
        }
        if (config.getBoolean("identity-claim-secret", false)
                && !(config.get("identity-claim-secret-directory", "secrets") instanceof String)) {
            throw new IOException("identity-claim-secret-directory must be a path");
        }
        // Refreshing a malformed section could replace it with the empty prefix on the next start.
        if (!SQLStorage.isValidTablePrefix(config.get("table-prefix", null))
                || !DatabaseCredentials.canRefresh(config)) {
            return;
        }
        if (config.getSection("anti-bot").getKeys().contains("action")) {
            plugin.getLog().warn("anti-bot.action is no longer supported; anti-bot always blocks");
        }

        // Auto-generate the web panel token if empty (before ConfigRefresher so it gets persisted)
        String generatedWebToken = maybeGenerateWebToken(config);

        // Restore canonical comments and key order from the bundled template,
        // while preserving all user-modified values.
        try {
            List<String> templateLines = ConfigRefreshAdapter.readTemplateLines(
                    getClass().getClassLoader(), configTemplate);
            if (templateLines != null) {
                ConfigRefresher.refresh(plugin.getPluginFolder().resolve("config.yml"),
                        templateLines, ConfigRefreshAdapter.flattenConfig(config));
            }
        } catch (IOException ioEx) {
            plugin.getLog().warn("Could not refresh config.yml from template", ioEx);
            // non-fatal: continue with the config as-is
        }

        // Reload the refreshed config so the in-memory object matches the
        // canonical template structure (correct commenting, key order, etc.)
        config = loadFile("config.yml");
        checkGeneratedWebToken(generatedWebToken);
    }

    private void initializeServices() {
        // Read these once: typed helpers warn on a wrong type, and isDebug() is
        // called on hot logging paths where a warning per call would flood the log.
        debugEnabled = readBoolean("debug");
        addressLog = new PlayerAddressLog(readBoolean("log-player-ip"));
        secondAttemptCrackedEnabled = readBoolean("secondAttemptCracked");

        initializeLanguages(config.getString("language"));
        initializeNetworkServices();
    }

    void initializeLanguages(String language) {
        // the value is concatenated into a file path — reject
        // traversal/separator characters instead of writing outside the
        // plugin directory
        if (language == null || !language.matches("[a-zA-Z0-9_-]+")) {
            plugin.getLog().warn("Invalid language value '{}' — falling back to 'en'", language);
            language = "en";
        }
        Path root = plugin.getPluginFolder();
        LanguageDirectory.MESSAGES.migrate(root, plugin.getLog()::warn);
        LanguageDirectory.WEBUI.migrate(root, plugin.getLog()::warn);

        String bundledCode = PlayerLanguages.bundledCode(language);
        if (bundledCode != null && !Files.exists(
                LanguageDirectory.MESSAGES.resolve(root, "messages_" + language + ".yml"))) {
            language = bundledCode;
        }
        String messagesFile = "messages_" + language + ".yml";
        String defaultMessagesFile = "messages_en.yml";

        // Save all built-in language files so users can see what's available
        for (String code : PlayerLanguages.BUILT_IN) {
            saveDefaultFile(LanguageDirectory.MESSAGES.resolve(root, "messages_" + code + ".yml"),
                    "messages_" + code + ".yml");
        }

        // Save or additively upgrade built-in web panel language files. The disk
        // copy wins; only missing keys are added and the version marker is
        // raised. A failure must not disable the plugin.
        for (String code : PlayerLanguages.BUILT_IN) {
            String name = "webui_" + code + ".json";
            Path file = LanguageDirectory.WEBUI.resolve(root, name);
            if (!file.startsWith(LanguageDirectory.WEBUI.directory(root))) {
                continue;
            }
            try {
                String fallback = name.equals("webui_en.json") ? null : "webui_en.json";
                WebUiLanguageUpdater.update(file.getParent(), name, fallback, plugin.getLog());
            } catch (IOException ex) {
                plugin.getLog().error("Cannot update web panel language file {}", file, ex);
                saveDefaultFile(file, name);
            }
        }

        // Save the selected language file (falls back to English if not bundled)
        if (bundledCode == null) {
            saveDefaultFile(LanguageDirectory.MESSAGES.resolve(root, messagesFile), defaultMessagesFile);
        }

        // Upgrade from bundled selected-language values, with English only as fallback.
        Path selected = LanguageDirectory.MESSAGES.resolve(root, messagesFile);
        if (selected.startsWith(LanguageDirectory.MESSAGES.directory(root))) {
            appendMissingKeys(messagesFile, defaultMessagesFile);
        }

        // 3. Load language file with English as default fallback
        loadLanguageMessages(messagesFile, defaultMessagesFile,
                config != null && config.getBoolean("use-client-language", false));
    }

    private void initializeNetworkServices() {
        // Initialize the resolver based on the config parameter
        this.resolver = this.config.getBoolean("useProxyAgnosticResolver")
            ? new ProxyAgnosticMojangResolver() : new MojangResolver();

        // the reachability probe uses the session server of that resolver
        this.sessionProbe = new SessionServerProbe(resolver, SESSION_PROBE_CACHE_MS);

        antiBot = createAntiBotService(config.getSection("anti-bot"));
        // validate entries — a missing colon or non-numeric port
        // would otherwise crash the whole plugin startup
        Set<Proxy> proxies = new HashSet<>();
        for (String proxyEntry : config.getStringList("proxies")) {
            String[] parts = proxyEntry.split(":");
            if (parts.length != 2) {
                plugin.getLog().warn("Invalid proxies entry '{}' — expected host:port, skipping",
                        proxyEntry);
                continue;
            }
            try {
                proxies.add(new Proxy(Type.HTTP,
                        new InetSocketAddress(parts[0], Integer.parseInt(parts[1]))));
            } catch (NumberFormatException ex) {
                plugin.getLog().warn("Invalid proxies entry '{}' — port is not a number, skipping",
                        proxyEntry);
            }
        }

        Collection<InetAddress> addresses = new HashSet<>();
        for (String localAddress : config.getStringList("ip-addresses")) {
            try {
                addresses.add(InetAddress.getByName(localAddress.replace('-', '.')));
            } catch (UnknownHostException ex) {
                plugin.getLog().warn("Invalid ip-addresses entry '{}' — ignoring ({})",
                        localAddress, ex.getMessage());
            }
        }

        // the vendored craftapi honours this value now, so the old
        // "library ignores it, always 600" warning is gone.  Values outside 0..600 are clamped, and
        // 0 (never query Mojang directly) needs at least one proxy: without one every uncached
        // lookup would fail as rate-limited, i.e. every new premium player would be taken for cracked.
        int configuredLimit = config.getInt("mojang-request-limit", MojangResolver.MAX_NAME_REQUESTS_LIMIT);
        int mojangRequestLimit = Math.max(0,
                Math.min(MojangResolver.MAX_NAME_REQUESTS_LIMIT, configuredLimit));
        if (mojangRequestLimit != configuredLimit) {
            plugin.getLog().warn("mojang-request-limit {} is outside 0..{}, using {} instead",
                    configuredLimit, MojangResolver.MAX_NAME_REQUESTS_LIMIT, mojangRequestLimit);
        }

        if (mojangRequestLimit == 0 && proxies.isEmpty()) {
            plugin.getLog().warn("mojang-request-limit is 0 (never query Mojang directly) but no"
                    + " proxies are configured - using {} instead", MojangResolver.MAX_NAME_REQUESTS_LIMIT);
            mojangRequestLimit = MojangResolver.MAX_NAME_REQUESTS_LIMIT;
        }

        resolver.setMaxNameRequests(mojangRequestLimit);
        resolver.setProxySelector(new RotatingProxySelector(proxies));
        resolver.setOutgoingAddresses(addresses);

        if (config.getBoolean("check-update")) {
            String currentVersion = plugin.getClass().getPackage().getImplementationVersion();
            if (currentVersion == null) {
                currentVersion = "unknown";
            }
            updateChecker = new UpdateChecker(plugin.getLog(), currentVersion, isDebug());
        }
    }

    /**
     * Reads a boolean without a raw cast. A value of another type is reported
     * and replaced by the bundled template default; it never aborts startup.
     *
     * @param config the user configuration
     * @param defaults the bundled template defaults, may be null
     * @param key the config key
     * @param logger the logger for the type mismatch warning
     * @return the configured value or the template default
     */
    static boolean readBoolean(Configuration config, Configuration defaults, String key, Logger logger) {
        Object value = config.get(key);
        if (value instanceof Boolean) {
            return ((Boolean) value).booleanValue();
        }
        Object fallbackValue = defaults == null ? null : defaults.get(key);
        boolean fallback = fallbackValue instanceof Boolean
                ? ((Boolean) fallbackValue).booleanValue() : false;
        if (value != null) {
            logger.warn("Config '{}' must be a boolean but is {}; using default {}",
                    key, value.getClass().getSimpleName(), fallback);
        }
        return fallback;
    }

    /**
     * Reads an integer without a raw cast. Numeric strings and other types are
     * reported and replaced by the bundled template default.
     *
     * @param config the user configuration
     * @param defaults the bundled template defaults, may be null
     * @param key the config key
     * @param logger the logger for the type mismatch warning
     * @return the configured value or the template default
     */
    static int readInt(Configuration config, Configuration defaults, String key, Logger logger) {
        Object value = config.get(key);
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        Object fallbackValue = defaults == null ? null : defaults.get(key);
        int fallback = fallbackValue instanceof Number ? ((Number) fallbackValue).intValue() : 0;
        if (value != null) {
            logger.warn("Config '{}' must be a number but is {}; using default {}",
                    key, value.getClass().getSimpleName(), fallback);
        }
        return fallback;
    }

    /**
     * Reads a long without a raw cast. Numeric strings and other types are
     * reported and replaced by the bundled template default.
     *
     * @param config the user configuration
     * @param defaults the bundled template defaults, may be null
     * @param key the config key
     * @param logger the logger for the type mismatch warning
     * @return the configured value or the template default
     */
    static long readLong(Configuration config, Configuration defaults, String key, Logger logger) {
        Object value = config.get(key);
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        Object fallbackValue = defaults == null ? null : defaults.get(key);
        long fallback = fallbackValue instanceof Number ? ((Number) fallbackValue).longValue() : 0L;
        if (value != null) {
            logger.warn("Config '{}' must be a number but is {}; using default {}",
                    key, value.getClass().getSimpleName(), fallback);
        }
        return fallback;
    }

    /**
     * Reads a string without a raw cast. A non-string value is reported and
     * replaced by the bundled template default.
     *
     * @param config the user configuration
     * @param defaults the bundled template defaults, may be null
     * @param key the config key
     * @param logger the logger for the type mismatch warning
     * @return the configured value or the template default
     */
    static String readString(Configuration config, Configuration defaults, String key, Logger logger) {
        Object value = config.get(key);
        if (value instanceof String) {
            return (String) value;
        }
        Object fallbackValue = defaults == null ? null : defaults.get(key);
        String fallback = fallbackValue instanceof String ? (String) fallbackValue : "";
        if (value != null) {
            logger.warn("Config '{}' must be a string but is {}; using default '{}'",
                    key, value.getClass().getSimpleName(), fallback);
        }
        return fallback;
    }

    private boolean readBoolean(String key) {
        return readBoolean(config, configDefaults, key, plugin.getLog());
    }

    private int readInt(String key) {
        return readInt(config, configDefaults, key, plugin.getLog());
    }

    private String readString(String key) {
        return readString(config, configDefaults, key, plugin.getLog());
    }

    /**
     * Validate an anti-bot limit value: values below 1 either
     * dead-lock the check (limit 0 rejects everything) or are undefined —
     * fall back to the configured default instead.
     *
     * @param logger   the plugin logger
     * @param key      the config key (for the warning)
     * @param value    the configured value
     * @param fallback the default from the bundled config template
     * @return the validated value
     */
    static int validatedLimit(Logger logger, String key, int value, int fallback) {
        if (value < 1) {
            logger.warn("anti-bot.{} is {} — values below 1 break the check;"
                    + " falling back to {}", key, value, fallback);
            return fallback;
        }
        return value;
    }

    /**
     * Validate an anti-bot duration value: zero or negative
     * durations make the associated window/ban ineffective — fall back to the
     * configured default instead.
     *
     * @param logger     the plugin logger
     * @param key        the config key (for the warning)
     * @param valueMs    the configured value in milliseconds
     * @param fallbackMs the default from the bundled config template
     * @return the validated value
     */
    static long validatedDurationMs(Logger logger, String key, long valueMs, long fallbackMs) {
        if (valueMs <= 0) {
            logger.warn("anti-bot.{} is {}ms — non-positive durations break the"
                    + " check; falling back to {}ms", key, valueMs, fallbackMs);
            return fallbackMs;
        }
        return valueMs;
    }

    private AntiBotService createAntiBotService(Configuration botSection) {
        Ticker ticker = Ticker.systemTicker();
        boolean enabled = botSection.getBoolean("enabled");

        // --- global rate limiter ---
        RateLimiter globalLimiter;
        if (enabled) {
            int maxCon = validatedLimit(plugin.getLog(), "connections",
                    botSection.getInt("connections"), 600);
            long expireTime = validatedDurationMs(plugin.getLog(), "expire",
                    botSection.getLong("expire") * 60 * 1_000L, 600_000L);
            if (expireTime > MAX_EXPIRE_RATE) {
                plugin.getLog().warn("anti-bot.expire is capped at {} minutes (was {} minutes)"
                                + " — the internal rate limiter cannot track longer windows",
                        MAX_EXPIRE_RATE / 60_000, expireTime / 60_000);
                expireTime = MAX_EXPIRE_RATE;
            }
            globalLimiter = new TickingRateLimiter(ticker, maxCon, expireTime);
        } else {
            globalLimiter = () -> true;
        }

        // --- trusted IPs ---
        Set<InetAddress> trustedIps = new HashSet<>();
        for (String ip : botSection.getStringList("trusted-ips")) {
            try {
                trustedIps.add(InetAddress.getByName(ip));
            } catch (UnknownHostException ex) {
                plugin.getLog().warn("Invalid trusted-ips entry: {}", ip, ex);
            }
        }
        TrustedIpSet trustedIpSet = new TrustedIpSet(trustedIps);

        // --- per-IP rate limiter ---
        int burstLimit = validatedLimit(plugin.getLog(), "burst-limit",
                botSection.getInt("burst-limit"), 10);
        long burstWindowMs = validatedDurationMs(plugin.getLog(), "burst-window",
                botSection.getLong("burst-window") * 1_000L, 10_000L);
        int perIpConnLimit = validatedLimit(plugin.getLog(), "per-ip-connections",
                botSection.getInt("per-ip-connections"), 20);
        long perIpExpireMs = validatedDurationMs(plugin.getLog(), "per-ip-expire",
                botSection.getLong("per-ip-expire") * 60 * 1_000L, 300_000L);
        PerIpRateLimiter perIpLimiter = new PerIpRateLimiter(ticker, burstLimit, burstWindowMs,
                perIpConnLimit, perIpExpireMs);

        // --- IP ban manager ---
        long banDurationMs = validatedDurationMs(plugin.getLog(), "ban-duration",
                botSection.getLong("ban-duration") * 60 * 1_000L, 300_000L);
        IpBanManager ipBanManager = new IpBanManager(ticker);

        return new AntiBotService(plugin.getLog(), enabled, globalLimiter,
                trustedIpSet, ipBanManager, perIpLimiter, banDurationMs, ticker, addressLog);
    }

    private Configuration loadFile(String fileName) throws IOException {
        ConfigurationProvider configProvider = ConfigurationProvider.getProvider(YamlConfiguration.class);

        // Defaults come from the SELECTED template (config.yml on backends,
        // config-proxy.yml on proxies) so the in-memory config matches the
        // trimmed on-disk file — dropped backend-only keys must not sneak
        // back in via the full template's defaults.
        Configuration defaults;
        try (InputStream defaultStream = getClass().getClassLoader().getResourceAsStream(configTemplate)) {
            defaults = configProvider.load(defaultStream);
        }

        Path file = plugin.getPluginFolder().resolve(fileName);

        // The YAML loader merges explicit nulls with defaults and casts sections to the default type.
        // Only a missing key may inherit the default table; preserve malformed values for validation.
        String defaultPrefix = defaults.getString("table-prefix");
        defaults.set("table-prefix", null);
        // Keep explicit nulls and missing credentials distinct from the example values.
        defaults.set(DatabaseCredentials.SOURCE, null);
        defaults.set("username", null);
        defaults.set("password", null);
        Configuration loaded = ConfigurationFiles.load(file, defaults, configurationLoader(configProvider));
        if (!loaded.getKeys().contains(DatabaseCredentials.SOURCE)) {
            loaded.set(DatabaseCredentials.SOURCE, "config");
        }
        defaults.set("table-prefix", defaultPrefix);
        if (!loaded.getKeys().contains("table-prefix")) {
            loaded.set("table-prefix", defaultPrefix);
        }
        if (!(loaded.get("anti-bot") instanceof Configuration)) {
            plugin.getLog().warn("anti-bot must be a section; using the bundled defaults");
            loaded.set("anti-bot", defaults.getSection("anti-bot"));
        }
        configDefaults = defaults;
        return loaded;
    }

    public MojangResolver getResolver() {
        return resolver;
    }

    public SQLStorage getStorage() {
        return storage;
    }

    public T getPlugin() {
        return plugin;
    }

    public void sendLocaleMessage(String key, C receiver) {
        String message = getMessageFor(key, receiver);
        if (message != null) {
            plugin.sendMultiLineMessage(receiver, message);
        }
    }

    public String getMessage(String key) {
        return localeMessages.get(key, null);
    }

    public String getMessageFor(String key, C receiver) {
        PlayerLanguages current = localeMessages;
        return current.get(key, current.enabled() && receiver != null ? plugin.clientLanguage(receiver) : null);
    }

    public String getMessage(String key, String language) {
        return localeMessages.get(key, language);
    }

    public boolean usesClientLanguage() {
        return localeMessages.enabled();
    }

    // Floor for the HikariCP maxLifetime setting
    private static final long MIN_LIFETIME_MS = 300_000L;

    public boolean setupDatabase() {
        if (config == null) {
            return false;
        }
        String type = config.getString("driver");
        Object configuredPrefix = config.get("table-prefix", null);
        if (!SQLStorage.isValidTablePrefix(configuredPrefix)) {
            plugin.getLog().error("Invalid table-prefix in config.yml: quote up to 32 ASCII letters, digits "
                    + "or underscores. Use '' for the default table.");
            return false;
        }
        String prefix = (String) configuredPrefix;
        if (type.contains("sqlite") && prefix.regionMatches(true, 0, "sqlite_", 0, 7)) {
            plugin.getLog().error("Invalid table-prefix in config.yml: SQLite reserves names starting with sqlite_");
            return false;
        }

        HikariConfig databaseConfig = new HikariConfig();
        String database = config.getString("database");

        databaseConfig.setConnectionTimeout(config.getInt("timeout") * 1_000L);

        // HikariCP enforces a 30s minimum maxLifetime — values at
        // or near it retire every pooled connection almost immediately
        // (constant reconnect churn).  Clamp to a sane floor (0 = infinite,
        // which HikariCP supports and is left untouched).
        long lifetimeMs = config.getInt("lifetime") * 1_000L;
        if (lifetimeMs > 0 && lifetimeMs < MIN_LIFETIME_MS) {
            plugin.getLog().warn("Database lifetime is {}s — below the recommended minimum"
                            + " of {}s, causing constant connection churn; using {}s instead.",
                    lifetimeMs / 1_000, MIN_LIFETIME_MS / 1_000, MIN_LIFETIME_MS / 1_000);
            lifetimeMs = MIN_LIFETIME_MS;
        }
        databaseConfig.setMaxLifetime(lifetimeMs);

        if (type.contains("sqlite")) {
            storage = new SQLiteStorage(plugin, database, databaseConfig, prefix);
        } else {
            String host = readString("host");
            int port = readInt("port");
            boolean useSSL = readBoolean("useSSL");

            try {
                DatabaseCredentials.apply(config, plugin.getPluginFolder(), databaseConfig);
            } catch (IllegalArgumentException invalid) {
                plugin.getLog().error(invalid.getMessage());
                return false;
            }
            try {
                databaseConfig.addDataSourceProperty("sslMode", readString("sslMode"));
                MySQLStorage.configurePublicKey(databaseConfig, type,
                        readBoolean("allowPublicKeyRetrieval"), readString("ServerRSAPublicKeyFile"));
                MySQLStorage.configure(databaseConfig, type, host, port, database, useSSL);
                storage = new MySQLStorage(plugin, databaseConfig, prefix);
            } catch (RuntimeException ex) {
                plugin.getLog().error("Cannot open the list database. Check the JDBC driver, connection settings "
                        + "and TLS support (useSSL, sslMode).", ex);
                return false;
            }
        }

        try {
            storage.createTables();
            // config and storage are both in place now: align the stored
            // observation flags with the configured fallback semantics
            reconcileSameNameCracked();
            // the settlement sweep judges unverified attempts in time,
            // independent of when (or whether) the player reconnects
            startVerificationSettlement();
            return true;
        } catch (Exception ex) {
            plugin.getLog().warn("Failed to set up the database; FastLoginPlus cannot run without it", ex);
            // the HikariDataSource was already constructed — close it here so
            // the failure path releases it before the platform disables the
            // plugin (on Bukkit/Folia setEnabled(false) also runs onDisable)
            if (storage != null) {
                storage.close();
                storage = null;
            }
            return false;
        }
    }

    public Configuration getConfig() {
        return config;
    }

    private static String generateRandomToken() {
        java.security.SecureRandom random = new java.security.SecureRandom();
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    /**
     * Generate a new web panel token and persist it to config.yml atomically.
     *
     * <p>Only the {@code web.token} line is rewritten, so the template
     * comments and key order survive untouched. The new value is written to a
     * temporary file and moved over config.yml; on any failure nothing is
     * replaced and the old token stays valid on disk. The caller owns the
     * in-memory swap and must apply it only after this method returns.</p>
     *
     * @return the new token
     * @throws IOException when the new value cannot be persisted
     */
    public String rotateWebToken() throws IOException {
        if (config == null) {
            throw new IOException("Cannot rotate the web token without a loaded config.yml");
        }
        String newToken = generateRandomToken();
        Path configFile = plugin.getPluginFolder().resolve("config.yml");
        String content = new String(Files.readAllBytes(configFile), StandardCharsets.UTF_8);

        String[] lines = content.split("(?<=\\n)", -1);
        boolean inWebSection = false;
        boolean replaced = false;
        StringBuilder out = new StringBuilder(content.length() + 32);
        for (String line : lines) {
            String body = line;
            String terminator = "";
            if (body.endsWith("\r\n")) {
                terminator = "\r\n";
                body = body.substring(0, body.length() - 2);
            } else if (body.endsWith("\n")) {
                terminator = "\n";
                body = body.substring(0, body.length() - 1);
            }
            String trimmed = body.trim();
            if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                if (!Character.isWhitespace(body.charAt(0)) && trimmed.indexOf(':') > 0) {
                    // a top-level key starts a new section
                    inWebSection = trimmed.startsWith("web:");
                } else if (inWebSection && trimmed.startsWith("token:") && !replaced) {
                    String indent = body.substring(0, body.length() - body.trim().length());
                    out.append(indent).append("token: '").append(newToken).append('\'')
                            .append(terminator);
                    replaced = true;
                    continue;
                }
            }
            out.append(line);
        }
        if (!replaced) {
            throw new IOException("web.token line not found in config.yml");
        }

        Path tmpFile = configFile.resolveSibling("config.yml.tmp");
        Files.write(tmpFile, out.toString().getBytes(StandardCharsets.UTF_8));
        try {
            Files.move(tmpFile, configFile,
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ioEx) {
            try {
                Files.deleteIfExists(tmpFile);
            } catch (IOException ignored) {
                // best effort - the move failure is what gets reported
            }
            throw ioEx;
        }
        config.set("web.token", newToken);
        return newToken;
    }

    /**
     * Returns the bundled template defaults used by the tolerant readers.
     * Shared callers in this package pass both configurations to
     * {@link #readBoolean(Configuration, Configuration, String, Logger)} and
     * its siblings so a misconfigured value falls back to the shipped default.
     *
     * @return the bundled template defaults, or null before they are loaded
     */
    Configuration getConfigDefaults() {
        return configDefaults;
    }

    /**
     * Aligns the stored same-name cracked observations with the
     * configured {@code secondAttemptCracked} semantics.
     *
     * <p>The read side consults the config wherever the observation is used and
     * is authoritative ("switch off = as if never recorded"). This method is the
     * bookkeeping side: the config can change while the server is down, so there
     * is no runtime "changed true -&gt; false" event to catch — only reconciling
     * whenever config and storage are (re)initialized keeps the database
     * consistent, and keeps stale marks from resurfacing when an administrator
     * toggles the switch back and forth. With the fallback disabled the marks
     * are cleared ({@code SameNameCracked = 0}, only that column); with it
     * enabled nothing is touched.</p>
     */
    public void reconcileSameNameCracked() {
        reconcileSameNameCracked(storage, config != null && secondAttemptCrackedEnabled, plugin.getLog());
    }

    /**
     * Decision half of {@link #reconcileSameNameCracked()}, split out so the
     * "cleared when off, untouched when on" contract is unit-testable.
     *
     * @param storage the storage holding the observation flags, may be null
     * @param fallbackEnabled the configured {@code secondAttemptCracked} value
     * @param log the logger for the reconciliation report
     */
    public static void reconcileSameNameCracked(SQLStorage storage, boolean fallbackEnabled,
                                                org.slf4j.Logger log) {
        if (storage == null || fallbackEnabled) {
            return;
        }

        int cleared = storage.clearSameNameCrackedObservations();
        if (cleared > 0) {
            log.info("Cleared {} same-name cracked observation(s): secondAttemptCracked is disabled,"
                    + " such names verify again", cleared);
        }
    }

    public boolean isDebug() {
        return config != null && debugEnabled;
    }

    public PlayerAddressLog getAddressLog() {
        return addressLog;
    }

    public PasswordGenerator<P> getPasswordGenerator() {
        return passwordGenerator;
    }

    @SuppressWarnings("unused")
    public void setPasswordGenerator(PasswordGenerator<P> passwordGenerator) {
        this.passwordGenerator = passwordGenerator;
    }

    /**
     * Records a requested verification for settlement after the authentication grace period.
     * Repeated requests within one connection share the original start time.
     *
     * @param username exact login name of the attempt
     */
    public void markPendingVerification(String username) {
        pendingVerifications.putIfAbsent(attemptKey(username),
                new PendingVerification(verificationClock.getAsLong(), null));
    }

    /**
     * Binds a proxy attempt to its original connection, including the pre-player phase.
     * Reconnecting does not extend the grace period: the deadline stays at the
     * name's first unverified request, so repeatedly reconnecting cannot postpone
     * the settlement forever.
     *
     * <p>A connection that closes before a verdict is not discarded: a proxy performs
     * the verification itself, so its rejection reaches FLP only as a closed
     * connection. The attempt is settled like any other instead of guessing which
     * of rejection, cancellation and network loss produced the close.</p>
     *
     * @param username login name
     * @param owner connection identity token
     */
    public void markPendingVerification(String username, Object owner) {
        pendingVerifications.compute(attemptKey(username), (key, pending) -> {
            if (pending == null) {
                return new PendingVerification(verificationClock.getAsLong(), owner);
            }
            // a retry replaces the owner but keeps the first request's deadline
            return pending.owner == owner ? pending
                    : new PendingVerification(pending.startedAt, owner);
        });
    }

    /**
     * Records a definitive "not premium" verdict for the name: the
     * session server explicitly rejected the verification. This is the only
     * observation that counts towards the same-name cracked record.
     *
     * @param username exact login name that failed the verification
     */
    public void recordDefiniteFailure(String username) {
        pendingVerifications.compute(attemptKey(username), (key, pending) -> {
            definiteFailures.merge(key, 1, Integer::sum);
            return null;
        });
    }

    /**
     * Whether the given connection still owns the pending verification for the name.
     * A platform that must disconnect before its own login timeout can use this to
     * avoid kicking a connection whose attempt already ended or was replaced.
     *
     * @param username exact login name
     * @param owner connection identity token used when the attempt was marked
     * @return true if this connection still owns the pending attempt
     */
    public boolean hasPendingVerification(String username, Object owner) {
        PendingVerification pending = pendingVerifications.get(attemptKey(username));
        return pending != null && pending.owner == owner;
    }

    /**
     * Drops a pending verification without counting it: the caller obtained an
     * explicit "could not tell" verdict, such as an authentication outage.
     * A closed connection is not such a verdict and is settled normally.
     *
     * @param username exact login name whose attempt ended without a verdict
     */
    public void dropPendingVerification(String username) {
        pendingVerifications.remove(attemptKey(username));
    }

    /**
     * Settles one attempt as a definitive failure when the proxy reports that the
     * client answered encryption but no player was created. The count is applied
     * only while the attempt still belongs to that connection: a later attempt or
     * an already successful login is left untouched.
     *
     * @param username exact login name
     * @param owner connection identity token of the attempt
     * @return true when the matching attempt was still pending and was counted
     */
    public boolean settleVerificationAsFailure(String username, Object owner) {
        String key = attemptKey(username);
        boolean[] counted = {false};
        pendingVerifications.computeIfPresent(key, (pendingKey, pending) -> {
            if (pending.owner != owner) {
                return pending;
            }
            definiteFailures.merge(pendingKey, 1, Integer::sum);
            counted[0] = true;
            return null;
        });
        if (counted[0]) {
            plugin.getLog().warn("Premium verification for {} failed before the player was created: "
                    + "counted as a failed verification", key);
        }
        return counted[0];
    }

    /**
     * A passing verification refutes everything recorded for the name: the
     * pending mark and every counted failure.
     *
     * @param username exact login name that verified
     */
    public void resetVerificationState(String username) {
        pendingVerifications.compute(attemptKey(username), (key, pending) -> {
            definiteFailures.remove(key);
            return null;
        });
    }

    /**
     * How many definitive "not premium" verdicts were settled for the name
     * since the last passing verification. One is enough to confirm the
     * same-name cracked observation.
     *
     * @param username exact login name
     * @return the count of settled definitive failures
     */
    public int getDefiniteFailures(String username) {
        return definiteFailures.getOrDefault(attemptKey(username), 0);
    }

    /**
     * Settles pending verifications only after the authentication grace period.
     * An attempt that produced no verdict — the client failed verification,
     * cancelled, or its connection closed — is judged by a session-server
     * reachability probe at that moment: the server answers -> count one
     * definitive failure; it cannot be reached (an authentication outage) ->
     * drop the attempt without counting and without any action.
     *
     * <p>A closed connection is not treated as "could not tell": on a proxy the
     * service performs the verification itself, so a rejection and a player
     * leaving are both observed only as a closed connection. Distinguishing them
     * is not possible from FLP's side, so the attempt is settled uniformly.</p>
     */
    public void settlePendingVerifications() {
        long now = verificationClock.getAsLong();
        if (sessionProbe == null || pendingVerifications.values().stream().noneMatch(pending -> pending.isDue(now))) {
            return;
        }

        sessionProbe.tryReachable().ifPresent(reachable -> settlePendingVerifications(reachable, now));
    }

    /**
     * Settles only this name's previous attempt before routing a new connection.
     * An expired attempt is settled even when its connection has already closed.
     * An attempt still inside the grace period stays pending; the new connection
     * keeps its original deadline instead of starting a fresh one.
     *
     * @param username exact login name of the returning player
     */
    public void settlePendingVerification(String username) {
        String key = attemptKey(username);
        PendingVerification pending = pendingVerifications.get(key);
        if (pending != null) {
            long now = verificationClock.getAsLong();
            if (pending.isDue(now) && sessionProbe != null) {
                sessionProbe.tryReachable().ifPresent(reachable ->
                        settlePendingVerification(key, pending, reachable, now));
            }
        }
    }

    /**
     * Decision half of {@link #settlePendingVerifications()}, split out so the
     * counting rules are unit-testable without waiting for real time.
     *
     * @param sessionServerReachable whether the session server answered the probe
     */
    void settlePendingVerifications(boolean sessionServerReachable) {
        settlePendingVerifications(sessionServerReachable, verificationClock.getAsLong());
    }

    private void settlePendingVerifications(boolean sessionServerReachable, long now) {
        pendingVerifications.forEach((username, pending) ->
                settlePendingVerification(username, pending, sessionServerReachable, now));
    }

    private void settlePendingVerification(String username, PendingVerification attempt,
                                           boolean sessionServerReachable, long now) {
        pendingVerifications.computeIfPresent(username, (key, pending) -> {
            // A probe result for an old attempt must not consume a replacement.
            if (pending != attempt) {
                return pending;
            }
            if (!pending.isDue(now)) {
                return pending;
            }
            if (sessionServerReachable) {
                definiteFailures.merge(key, 1, Integer::sum);
                plugin.disconnectPendingVerification(key, pending.owner);
                plugin.getLog().warn("Premium verification for {} never completed while the session "
                        + "server answers: counted as a failed verification", key);
            } else {
                plugin.getLog().warn("Premium verification for {} never completed and the session "
                        + "server is unreachable: treated as an authentication outage, nothing recorded", key);
            }
            return null;
        });
    }

    private static final class PendingVerification {
        private final long startedAt;
        private final Object owner;

        private PendingVerification(long startedAt, Object owner) {
            this.startedAt = startedAt;
            this.owner = owner;
        }

        private boolean isDue(long now) {
            return now - startedAt >= VERIFICATION_GRACE_MS;
        }
    }

    /**
     * Starts the settlement sweep: a self-chaining delayed task, so the
     * settlement never degenerates into "when the player next connects".
     */
    public void startVerificationSettlement() {
        if (settling) {
            return;
        }

        settling = true;
        scheduleVerificationSettlement();
    }

    private void scheduleVerificationSettlement() {
        plugin.getScheduler().runAsyncDelayed(() -> {
            if (!settling) {
                return;
            }

            try {
                settlePendingVerifications();
            } catch (Exception ex) {
                plugin.getLog().warn("Failed to settle pending verifications", ex);
            }

            scheduleVerificationSettlement();
        }, VERIFICATION_SETTLEMENT_SWEEP);
    }

    private static String attemptKey(String username) {
        return username == null ? "" : username.toLowerCase(Locale.ROOT);
    }

    /**
     * Owes the name its one-time "recorded as cracked" chat notice: called when
     * the same-name cracked observation is confirmed for the first time.
     *
     * @param username exact login name
     */
    public void queueSameNameCrackedNotice(String username) {
        sameNameCrackedNotices.put(attemptKey(username), Boolean.TRUE);
    }

    /**
     * Whether the name still owes its one-time notice; the entry is consumed
     * either way so a notice is never delivered twice for one confirmation.
     *
     * @param username exact login name
     * @return true when the notice was queued and not yet delivered
     */
    public boolean consumeSameNameCrackedNotice(String username) {
        return sameNameCrackedNotices.remove(attemptKey(username)) != null;
    }

    /**
     * Checks pending notification work without consuming it during capability negotiation.
     *
     * @param username exact login name
     * @return whether the first-confirmation notice is still owed
     */
    public boolean hasSameNameCrackedNotice(String username) {
        return sameNameCrackedNotices.containsKey(attemptKey(username));
    }

    public Collection<UUID> getPendingConfirms() {
        return pendingConfirms;
    }

    public AuthPlugin<P> getAuthPluginHook() {
        return authPlugin;
    }

    public AntiBotService getAntiBotService() {
        return antiBot;
    }

    public UpdateChecker getUpdateChecker() {
        return updateChecker;
    }

    public int getUpdateCheckInterval() {
        if (config == null) {
            return 24;
        }
        Object value = config.get("update-check-interval");
        if (value instanceof Integer && (Integer) value > 0) {
            return (Integer) value;
        }
        int fallback = configDefaults == null ? 24 : configDefaults.getInt("update-check-interval", 24);
        plugin.getLog().warn("update-check-interval must be a positive integer; using {} hours", fallback);
        return fallback;
    }

    /**
     * Installs the authentication hook directly.
     *
     * @param authPlugin the authentication hook
     * @deprecated external plugins should register through
     *         {@link com.github.games647.fastlogin.core.api.FastLoginProviderRegistry#register(AuthPlugin)}
     *         instead, which reports whether the registration was accepted.
     */
    @Deprecated
    public void setAuthPluginHook(AuthPlugin<P> authPlugin) {
        this.authPlugin = authPlugin;
    }

    /**
     * Select which bundled template feeds config.yml generation and refresh.
     * Must be called before {@link #load()}.
     *
     * @param configTemplate resource name of the bundled template
     *                       (e.g. "config.yml", "config-proxy.yml")
     */
    public void setConfigTemplate(String configTemplate) {
        if (this.config != null) {
            throw new IllegalStateException(
                    "setConfigTemplate must be called before load()");
        }
        this.configTemplate = configTemplate;
    }

    public void saveDefaultFile(String fileName) {
        saveDefaultFile(fileName, fileName);
    }

    /**
     * Save a default file from the jar. If the file already exists, do nothing.
     * @param targetName the file name in the plugin folder
     * @param resourceFile the resource file name in the jar
     */
    public void saveDefaultFile(String targetName, String resourceFile) {
        saveDefaultFile(plugin.getPluginFolder().resolve(targetName), resourceFile);
    }

    private void saveDefaultFile(Path configFile, String resourceFile) {
        Path dataFolder = configFile.getParent();
        String targetName = configFile.getFileName().toString();

        try {
            Files.createDirectories(dataFolder);

            if (Files.notExists(configFile)) {
                try (InputStream defaultStream = getClass().getClassLoader().getResourceAsStream(resourceFile)) {
                    if (defaultStream != null) {
                        Files.copy(Objects.requireNonNull(defaultStream), configFile);
                        plugin.getLog().info("Created default file: {}", targetName);
                    } else {
                        plugin.getLog().warn("Bundled resource not found: {}", resourceFile);
                        // Only language files have an English fallback. A missing
                        // config template must not be replaced by a language file —
                        // let the subsequent load fail loudly instead.
                        if (targetName.startsWith("messages_") && !"messages_en.yml".equals(resourceFile)) {
                            saveDefaultFile(configFile, "messages_en.yml");
                        }
                    }
                }
            }
        } catch (IOException ioExc) {
            plugin.getLog().error("Cannot create plugin folder {}", dataFolder, ioExc);
        }
    }

    /**
     * Appends localized missing keys and refreshes untouched defaults from older message versions.
     * @param userFile the user's language file in the plugin folder (e.g. messages_zh.yml)
     * @param defaultFile the English fallback resource in the jar
     */
    private void appendMissingKeys(String userFile, String defaultFile) {
        Path file = LanguageDirectory.MESSAGES.resolve(plugin.getPluginFolder(), userFile);
        if (!Files.exists(file)) {
            return;
        }
        ConfigurationProvider provider = ConfigurationProvider.getProvider(YamlConfiguration.class);
        try (InputStream english = getClass().getClassLoader().getResourceAsStream(defaultFile);
             InputStream selected = getClass().getClassLoader().getResourceAsStream(userFile)) {
            if (english == null) {
                throw new IOException("Missing bundled English messages");
            }
            Configuration defaults = provider.load(new InputStreamReader(english, StandardCharsets.UTF_8));
            Configuration localized = selected == null ? defaults
                    : provider.load(new InputStreamReader(selected, StandardCharsets.UTF_8));
            updateLanguageFile(userFile, defaultFile, defaults, localized);
        } catch (IOException | RuntimeException failure) {
            plugin.getLog().error("Cannot upgrade language file {}; it will be ignored",
                    userFile, failure);
        }
    }

    private void updateLanguageFile(String userFile, String defaultFile, Configuration defaults,
                                    Configuration localized) throws IOException {
        Path file = LanguageDirectory.MESSAGES.resolve(plugin.getPluginFolder(), userFile);
        ConfigurationProvider provider = ConfigurationProvider.getProvider(YamlConfiguration.class);
        int userVersion;
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            userVersion = LanguageFileUpdater.version(provider.load(reader));
        }
        int currentVersion = LanguageFileUpdater.version(localized);
        Configuration previous = null;
        if (currentVersion > userVersion) {
            previous = loadMessageSnapshot(provider, userVersion, userFile, defaultFile);
            if (userVersion > 0 && previous == null) {
                plugin.getLog().warn("Cannot refresh {}: no snapshot for messages v{}", userFile, userVersion);
            }
        }
        LanguageFileUpdater.Result result = LanguageFileUpdater.update(
                file, defaults, localized, currentVersion, previous);
        if (result.added > 0) {
            plugin.getLog().info("Appended {} missing keys to {}", result.added, userFile);
        }
        if (result.refreshed > 0) {
            plugin.getLog().info("Refreshed {} unchanged message values to messages v{} in {}",
                    result.refreshed, currentVersion, userFile);
        }
        Set<String> knownKeys = new HashSet<>(defaults.getKeys());
        knownKeys.addAll(localized.getKeys());
        LanguageFileKeys.Diagnostics diagnostics = LanguageFileKeys.inspect(file, knownKeys);
        if (!diagnostics.missing().isEmpty()) {
            plugin.getLog().warn("Language file {} is missing {} message keys: {}", userFile,
                    diagnostics.missing().size(), String.join(", ", diagnostics.missing()));
        }
        if (!diagnostics.redundant().isEmpty()) {
            plugin.getLog().warn("Language file {} has {} message keys not in the bundled defaults "
                            + "(kept, not deleted): {}", userFile,
                    diagnostics.redundant().size(), String.join(", ", diagnostics.redundant()));
        }
    }

    private Configuration loadMessageSnapshot(ConfigurationProvider provider, int version,
                                              String userFile, String defaultFile) throws IOException {
        String archive = "messages/archive/" + version + "/";
        try (InputStream selected = getClass().getClassLoader().getResourceAsStream(archive + userFile)) {
            if (selected != null) {
                return provider.load(new InputStreamReader(selected, StandardCharsets.UTF_8));
            }
        }
        try (InputStream english = getClass().getClassLoader().getResourceAsStream(archive + defaultFile)) {
            return english == null ? null : provider.load(new InputStreamReader(english, StandardCharsets.UTF_8));
        }
    }

    /**
     * Loads the selected language and falls back to the bundled language when the user file
     * is missing or not valid YAML. A broken language file must not disable the plugin.
     *
     * @param messagesFile the user's language file name
     * @param defaultFile the English fallback resource in the jar
     */
    void loadLanguageMessages(String messagesFile, String defaultFile) {
        loadLanguageMessages(messagesFile, defaultFile, false);
    }

    void loadLanguageMessages(String messagesFile, String defaultFile, boolean detect) {
        Path file = LanguageDirectory.MESSAGES.resolve(plugin.getPluginFolder(), messagesFile);
        try {
            ConfigurationProvider provider = ConfigurationProvider.getProvider(YamlConfiguration.class);
            Configuration defaults;
            try (InputStream input = getClass().getClassLoader().getResourceAsStream(defaultFile)) {
                if (input == null) {
                    throw new IOException("Missing bundled language defaults: " + defaultFile);
                }
                defaults = provider.load(input);
            }
            Configuration bundled = loadBundledLanguage(messagesFile, defaults, provider);
            ConfigurationFiles.Loader<Configuration> loader = new BungeeConfigurationLoader(provider) {
                @Override
                public Configuration load(Reader reader, Configuration fallback) throws IOException {
                    Configuration loaded = super.load(reader, fallback);
                    // Rendering validates message types before publishing any locale state.
                    renderLanguageMessages(loaded);
                    return loaded;
                }
            };
            LanguageMessages.Result<Configuration> result = LanguageMessages.loadWithFallback(
                    file, defaults, bundled, loader,
                    failure -> plugin.getLog().error(
                            "Invalid language file {}; falling back to bundled defaults", file, failure));
            Map<String, String> selected = renderLanguageMessages(result.getValue());
            if (result.isFallback()) {
                if (localeMessages.enabled()) {
                    plugin.getLog().warn("Keeping previous language files after error in {}", file);
                    return;
                }
                plugin.getLog().warn("Loaded bundled language fallback for {}", file);
            } else {
                plugin.getLog().info("Loaded language file: {}", messagesFile);
            }
            if (!detect) {
                localeMessages = PlayerLanguages.single(selected);
                return;
            }
            Map<String, Map<String, String>> languages = new HashMap<>();
            try (java.nio.file.DirectoryStream<Path> files = Files.newDirectoryStream(file.getParent(),
                    "messages_*.yml")) {
                for (Path path : files) {
                    String name = path.getFileName().toString();
                    if (name.equals(messagesFile) || !name.matches("messages_[a-zA-Z0-9_-]+\\.yml")
                            || !Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                        continue;
                    }
                    try {
                        Configuration extra = LanguageMessages.load(path, new Configuration(), loader);
                        String code = languageCode(name);
                        String canonical = PlayerLanguages.bundledCode(code);
                        if (code.equals(canonical) && refreshClientOverrides(path, extra, defaults, defaultFile)) {
                            extra = LanguageMessages.load(path, new Configuration(), loader);
                        }
                        Map<String, String> values = new HashMap<>(renderLanguageMessages(extra));
                        for (String key : extra.getKeys()) {
                            if ("".equals(extra.get(key))) {
                                values.put(key, null);
                            }
                        }
                        // Preserve pre-existing custom aliases such as messages_pt-br.yml.
                        if (code.equals(canonical)) {
                            languages.putIfAbsent(code, values);
                        } else {
                            languages.put(canonical == null ? code : canonical, values);
                        }
                    } catch (IOException | RuntimeException invalid) {
                        plugin.getLog().error("Invalid language file {}", path, invalid);
                        if (localeMessages.enabled()) {
                            return;
                        }
                    }
                }
            }
            String code = languageCode(messagesFile);
            String canonical = PlayerLanguages.bundledCode(code);
            languages.put(canonical == null ? code : canonical, selected);
            localeMessages = new PlayerLanguages(selected, languages);
        } catch (IOException | RuntimeException failure) {
            if (!localeMessages.enabled()) {
                localeMessages = PlayerLanguages.single(Collections.emptyMap());
            }
            plugin.getLog().error("Failed to load bundled language messages for {}", file, failure);
        }
    }

    private static String languageCode(String name) {
        return name.substring("messages_".length(), name.length() - ".yml".length());
    }

    private boolean refreshClientOverrides(Path path, Configuration extra, Configuration defaults, String defaultFile) {
        int version = LanguageFileUpdater.version(extra);
        if (version <= 0 || version >= LanguageFileUpdater.version(defaults)
                || !path.startsWith(LanguageDirectory.MESSAGES.directory(plugin.getPluginFolder()))) {
            return false;
        }
        String name = path.getFileName().toString();
        ConfigurationProvider provider = ConfigurationProvider.getProvider(YamlConfiguration.class);
        try {
            Configuration previous = loadMessageSnapshot(provider, version, name, defaultFile);
            if (previous != null) {
                // Missing client overrides must still fall back to the selected server language.
                Configuration current = loadBundledLanguage(name, defaults, provider);
                return LanguageFileUpdater.update(path, defaults, current,
                        LanguageFileUpdater.version(current), previous, false).refreshed > 0;
            }
        } catch (IOException | RuntimeException failure) {
            plugin.getLog().warn("Cannot upgrade {}; keeping the loaded client messages", name, failure);
        }
        return false;
    }

    private Map<String, String> renderLanguageMessages(Configuration messages) {
        Map<String, String> rendered = new HashMap<>();
        LanguageMessages.populate(messages.getKeys(), messages::get, rendered);
        return Collections.unmodifiableMap(rendered);
    }

    private Configuration loadBundledLanguage(String messagesFile, Configuration defaults,
                                              ConfigurationProvider provider) throws IOException {
        try (InputStream selected = getClass().getClassLoader().getResourceAsStream(messagesFile)) {
            if (selected == null) {
                return defaults;
            }
            try (Reader reader = new InputStreamReader(selected, StandardCharsets.UTF_8)) {
                return ConfigurationFiles.includeDefaultKeys(provider.load(reader, defaults), defaults,
                        configurationLoader(provider));
            }
        }
    }

    static ConfigurationFiles.Loader<Configuration> configurationLoader(ConfigurationProvider provider) {
        return new BungeeConfigurationLoader(provider);
    }

    private static class BungeeConfigurationLoader implements ConfigurationFiles.Loader<Configuration> {
        private final ConfigurationProvider provider;

        BungeeConfigurationLoader(ConfigurationProvider provider) {
            this.provider = provider;
        }

        @Override
        public Configuration load(Reader reader, Configuration defaults) throws IOException {
            return provider.load(reader, defaults);
        }

        @Override
        public Collection<String> getKeys(Configuration config) {
            return config.getKeys();
        }

        @Override
        public Object get(Configuration config, String key) {
            return config.get(key);
        }

        @Override
        public void set(Configuration config, String key, Object value) {
            config.set(key, value);
        }
    }

    public void close() {
        FastLoginProviderRegistry.detach(this);
        settling = false;

        if (storage != null) {
            storage.close();
        }
    }
}
