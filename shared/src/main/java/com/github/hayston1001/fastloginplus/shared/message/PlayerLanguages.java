/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.shared.message;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** One immutable set of message files. Client settings are lookup keys only. */
public final class PlayerLanguages {
    public static final List<String> BUILT_IN = Collections.unmodifiableList(Arrays.asList(
            "en", "zh", "zh_TW", "ja", "ko", "es", "pt_BR", "ru", "de", "fr"));
    private static final Pattern CODE = Pattern.compile("[a-zA-Z]{2,8}(?:[-_][a-zA-Z0-9]{1,8})*");
    private final Map<String, String> defaults;
    private final Map<String, Map<String, String>> translations = new HashMap<>();

    public PlayerLanguages(Map<String, String> defaults, Map<String, Map<String, String>> files) {
        this.defaults = new HashMap<>(defaults);
        files.forEach((code, values) -> translations.put(normalize(code), new HashMap<>(values)));
    }

    public static PlayerLanguages single(Map<String, String> defaults) {
        return new PlayerLanguages(defaults, Collections.emptyMap());
    }

    private static String normalize(String code) {
        return code.toLowerCase(Locale.ROOT).replace('-', '_');
    }

    public static String bundledCode(String code) {
        if (code != null) {
            String normalized = normalize(code);
            for (String language : BUILT_IN) {
                if (normalize(language).equals(normalized)) {
                    return language;
                }
            }
        }
        return null;
    }

    public boolean enabled() {
        return !translations.isEmpty();
    }

    public String get(String key, String locale) {
        String fallback = defaults.get(key);
        if (!enabled() || locale == null || locale.length() > 32 || !CODE.matcher(locale).matches()) {
            return fallback;
        }
        String code = normalize(locale);
        Map<String, String> selected = translations.get(code);
        if (selected == null && ("zh_hk".equals(code) || "zh_mo".equals(code)
                || "zh_hant".equals(code) || code.startsWith("zh_hant_"))) {
            selected = translations.get("zh_tw");
        }
        int separator = code.indexOf('_');
        if (selected == null && separator > 0) {
            selected = translations.get(code.substring(0, separator));
        }
        // A present null suppresses a classic message, even if the server has a translation.
        return selected == null ? fallback : selected.getOrDefault(key, fallback);
    }
}
