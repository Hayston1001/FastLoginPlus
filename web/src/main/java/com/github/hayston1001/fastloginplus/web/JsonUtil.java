/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Utility for building JSON response maps in Java 8 compatible way.
 *
 * <p>Replaces {@code Map.of()} which requires Java 9+.</p>
 */
public final class JsonUtil {

    private JsonUtil() {
        // utility class
    }

    /**
     * Create a single-entry immutable map.
     *
     * @param key   the key
     * @param value the value
     * @return an immutable map with one entry
     */
    public static Map<String, Object> of(String key, Object value) {
        return Collections.<String, Object>singletonMap(key, value);
    }

    /**
     * Create a two-entry immutable map.
     *
     * @param k1 the first key
     * @param v1 the first value
     * @param k2 the second key
     * @param v2 the second value
     * @return an immutable map with two entries
     */
    public static Map<String, Object> of(String k1, Object v1, String k2, Object v2) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put(k1, v1);
        map.put(k2, v2);
        return Collections.unmodifiableMap(map);
    }

    /**
     * Create a three-entry immutable map.
     *
     * @param k1 the first key
     * @param v1 the first value
     * @param k2 the second key
     * @param v2 the second value
     * @param k3 the third key
     * @param v3 the third value
     * @return an immutable map with three entries
     */
    public static Map<String, Object> of(String k1, Object v1, String k2, Object v2,
                                         String k3, Object v3) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put(k1, v1);
        map.put(k2, v2);
        map.put(k3, v3);
        return Collections.unmodifiableMap(map);
    }
}
