/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.fabric;

import java.util.Optional;
import java.util.regex.Pattern;

/** Pure compatibility decisions, independent of Fabric Loader and the mod's origin. */
final class EasyAuthVersionPolicy {
    private static final Pattern SUPPORTED = Pattern.compile(
            "3\\.4\\.(?:0|[1-9][0-9]*)(?:-[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*)?"
                    + "(?:\\+[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*)?");

    private EasyAuthVersionPolicy() {
    }

    static boolean supports(String minecraft, String version) {
        return switch (minecraft) {
            case "26.2" -> version != null && SUPPORTED.matcher(version).matches();
            case "26.3", "26.4" -> "3.5.3".equals(version);
            default -> false;
        };
    }

    static String fingerprint(String minecraft) {
        return switch (minecraft) {
            case "26.2" -> "1945c37f98a60df5aa33c18261413b523aa949585a0e3d7b870d3cfa02e64f62";
            case "26.3" -> "fbf6130890fd7dfc24aaec5ff8ea55e36f8061fdcd66dca67ee3e62f1d7bafad";
            case "26.4" -> "868b7e4a7df62b4ba2957035f55496244221570e7e0764c5416da08720dcef0f";
            default -> throw new IllegalArgumentException("Unsupported Minecraft version: " + minecraft);
        };
    }

    static Optional<String> fingerprintWarning(String expected, String actual) {
        if (expected.equals(actual)) {
            return Optional.empty();
        }
        return Optional.of("EasyAuth JAR SHA-256 expected=" + expected + " actual="
                + (actual == null ? "unavailable" : actual)
                + "; continuing because the required API members were verified."
                + " Member checks do not guarantee equivalent account or login behavior.");
    }
}
