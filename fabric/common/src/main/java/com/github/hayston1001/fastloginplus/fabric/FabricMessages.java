/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.fabric;

import com.github.hayston1001.fastloginplus.fabric.shared.MessageColors;
import com.github.hayston1001.fastloginplus.fabric.shared.config.ConfigurationFiles;
import com.github.hayston1001.fastloginplus.fabric.shared.message.LanguageDirectory;
import com.github.hayston1001.fastloginplus.fabric.shared.message.LanguageMessages;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Backend-local UTF-8 messages with per-key English fallback. */
final class FabricMessages {
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("fastloginplus_fabric");
    private static final Map<String, String> ENGLISH = bundled("en");
    private static volatile Map<String, String> messages = ENGLISH;

    private FabricMessages() {
    }

    static void load(String language) {
        Path directory = FabricLoader.getInstance().getConfigDir().resolve("fastloginplus-fabric");
        messages = loadAndReportLanguage(language, directory, LOGGER);
    }

    static Map<String, String> loadAndReportLanguage(String language, Path directory, org.slf4j.Logger logger) {
        String locale = effectiveLanguage(language);
        LanguageDirectory.MESSAGES.migrate(directory, logger::warn);
        Path file = LanguageDirectory.MESSAGES.resolve(directory, "messages_" + locale + ".yml");
        if (file.startsWith(LanguageDirectory.MESSAGES.directory(directory))) {
            FabricLanguageUpdater.update(file, bundled("en"), bundled(locale),
                    version -> archived(locale, version), logger);
        }
        LanguageMessages.Result<Map<String, String>> result = LanguageMessages.loadWithFallback(
                file, defaults(language, file), bundledFallback(language), YAML_LOADER,
                failure -> logger.error("Invalid Fabric message file {}; falling back to bundled messages",
                        file, failure));
        if (result.isFallback()) {
            logger.warn("Loaded bundled Fabric language fallback for {}", file);
        }
        if (language != null && !language.isEmpty()
                && !"en".equalsIgnoreCase(language) && !"zh".equalsIgnoreCase(language)) {
            logger.warn("Unknown Fabric message language='{}'; effective language={}",
                    language, effectiveLanguage(language));
        }
        logger.info("Fabric message language={} (set language in fastloginplus-fabric.yml; "
                + "restart the backend to apply changes)", effectiveLanguage(language));
        return result.getValue();
    }

    private static Map<String, String> bundledFallback(String language) {
        Map<String, String> fallback = new LinkedHashMap<>(bundled("en"));
        if ("zh".equalsIgnoreCase(language)) {
            fallback.putAll(bundled("zh"));
        }
        return fallback;
    }

    private static String effectiveLanguage(String language) {
        return "zh".equalsIgnoreCase(language) ? "zh" : "en";
    }

    static Map<String, String> load(String language, Path directory) {
        String locale = effectiveLanguage(language);
        Path file = LanguageDirectory.MESSAGES.resolve(directory, "messages_" + locale + ".yml");
        try {
            return LanguageMessages.load(file, defaults(language, file), YAML_LOADER);
        } catch (IOException error) {
            throw new IllegalStateException("Cannot load Fabric language messages", error);
        }
    }

    private static Map<String, String> defaults(String language, Path file) {
        Map<String, String> defaults = new LinkedHashMap<>(bundled("en"));
        // An absent override uses the bundled locale. A selected override file
        // with a missing key falls back to English, just like the classic loader.
        if (!Files.exists(file) && "zh".equals(effectiveLanguage(language))) {
            defaults.putAll(bundled("zh"));
        }
        return defaults;
    }

    private static Map<String, String> loadYaml(Reader reader, Map<String, String> defaults) throws IOException {
        List<String> lines;
        try (BufferedReader buffered = new BufferedReader(reader)) {
            lines = buffered.lines().toList();
        }
        FlatYamlReader.Result parsed = FlatYamlReader.readMessages(lines);
        if (parsed.unsupportedLine() != 0) {
            throw new IOException("Unsupported YAML in Fabric messages at line " + parsed.unsupportedLine());
        }
        Map<String, String> values = new LinkedHashMap<>(defaults);
        for (Map.Entry<String, Object> entry : parsed.values().entrySet()) {
            if (!(entry.getValue() instanceof String text)) {
                throw new IOException("Fabric message '" + entry.getKey() + "' must be a string");
            }
            values.put(entry.getKey(), text);
        }
        defaults.forEach((key, fallback) -> {
            String current = values.get(key);
            if (current == null || current.isBlank()) {
                values.put(key, fallback);
            }
        });
        return values;
    }

    private static final ConfigurationFiles.Loader<Map<String, String>> YAML_LOADER =
            new ConfigurationFiles.Loader<>() {
                @Override
                public Map<String, String> load(Reader reader, Map<String, String> defaults) throws IOException {
                    return loadYaml(reader, defaults);
                }

                @Override
                public Collection<String> getKeys(Map<String, String> config) {
                    return config.keySet();
                }

                @Override
                public Object get(Map<String, String> config, String key) {
                    return config.get(key);
                }

                @Override
                public void set(Map<String, String> config, String key, Object value) {
                    config.put(key, String.valueOf(value));
                }
            };

    private static Map<String, String> bundled(String language) {
        try (InputStream input = FabricMessages.class.getResourceAsStream("/messages_" + language + ".yml")) {
            if (input == null) {
                throw new IllegalStateException("Missing bundled Fabric language: " + language);
            }
            try (Reader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
                return loadYaml(reader, Map.of());
            }
        } catch (IOException error) {
            throw new IllegalStateException("Cannot read bundled Fabric language", error);
        }
    }

    /**
     * Loads the bundled defaults of a language for a previous message version.
     * The selected language is preferred; English is the fallback, mirroring the
     * classic archive lookup.
     *
     * @param language the effective language (en or zh)
     * @param version the version stored in the user's file
     * @return the archived defaults, or null when no snapshot is bundled
     */
    private static Map<String, String> archived(String language, int version) {
        Map<String, String> localized = archive(language, version);
        return localized != null ? localized : archive("en", version);
    }

    private static Map<String, String> archive(String language, int version) {
        String resource = "/messages/archive/" + version + "/messages_" + language + ".yml";
        try (InputStream input = FabricMessages.class.getResourceAsStream(resource)) {
            if (input == null) {
                return null;
            }
            try (Reader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
                return loadYaml(reader, Map.of());
            }
        } catch (IOException error) {
            throw new IllegalStateException("Cannot read archived Fabric language " + resource, error);
        }
    }

    static Component text(String key, String... replacements) {
        String template = messages.getOrDefault(key, ENGLISH.getOrDefault(key, key));
        return styled(template, replacements);
    }

    static String plain(String key, String... replacements) {
        String value = messages.getOrDefault(key, ENGLISH.getOrDefault(key, key));
        return format(value, replacements);
    }

    private static String format(String value, String... replacements) {
        for (int i = 0; i < replacements.length; i += 2) {
            value = value.replace(replacements[i], replacements[i + 1]);
        }
        return value;
    }

    private static Component styled(String template, String... replacements) {
        // Translate template codes before replacements so replacement text is not parsed as markup.
        String value = format(MessageColors.translateColorCodes(template), replacements);
        if (!value.contains("§")) {
            return Component.literal(value);
        }
        MutableComponent root = Component.empty();
        StringBuilder part = new StringBuilder();
        Style style = Style.EMPTY;
        int index = 0;
        while (index < value.length()) {
            char current = value.charAt(index);
            if (current != '§' || index + 1 >= value.length()) {
                part.append(current);
                index++;
                continue;
            }
            int hex = hexColor(value, index);
            if (hex >= 0) {
                appendPart(root, part, style);
                style = Style.EMPTY.withColor(TextColor.fromRgb(hex));
                index += 14;
                continue;
            }
            ChatFormatting formatting = ChatFormatting.getByCode(Character.toLowerCase(value.charAt(index + 1)));
            if (formatting == null) {
                part.append(current);
                index++;
                continue;
            }
            appendPart(root, part, style);
            style = style.applyLegacyFormat(formatting);
            index += 2;
        }
        appendPart(root, part, style);
        return root;
    }

    private static int hexColor(String value, int start) {
        if (start + 13 >= value.length() || Character.toLowerCase(value.charAt(start + 1)) != 'x') {
            return -1;
        }
        int rgb = 0;
        for (int offset = 2; offset <= 12; offset += 2) {
            if (value.charAt(start + offset) != '§') {
                return -1;
            }
            int digit = Character.digit(value.charAt(start + offset + 1), 16);
            if (digit < 0) {
                return -1;
            }
            rgb = (rgb << 4) | digit;
        }
        return rgb;
    }

    private static void appendPart(MutableComponent root, StringBuilder part, Style style) {
        if (part.length() > 0) {
            root.append(Component.literal(part.toString()).setStyle(style));
            part.setLength(0);
        }
    }

    static PlayerFailure failure(String key) {
        return new PlayerFailure(key);
    }

    static PlayerFailure failure(String key, Throwable cause) {
        PlayerFailure failure = new PlayerFailure(key);
        failure.initCause(cause);
        return failure;
    }

    static Component reason(Throwable error, String fallback) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof PlayerFailure failure) {
                return text(failure.key);
            }
        }
        return text(fallback);
    }

    static final class PlayerFailure extends IllegalStateException {
        private final String key;

        private PlayerFailure(String key) {
            super(key);
            this.key = key;
        }

        String key() {
            return key;
        }
    }
}
