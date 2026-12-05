/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.shared;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Boundary tests for the Java version gate.
 *
 * <p>The detection must work off {@code java.class.version} (class-file major
 * = feature + 44) so the gate itself runs on Java 8 JVMs. The property is
 * overridden per test to simulate old/classic class-file versions.</p>
 */
class JavaVersionsTest {

    private static final String PROPERTY = "java.class.version";

    @AfterEach
    void restoreProperty() {
        System.clearProperty(PROPERTY);
    }

    @Test
    void java8ClassVersionIsBelowWebGate() {
        System.setProperty(PROPERTY, "52.0");

        assertTrue(JavaVersions.isAtLeast(8), "52.0 = Java 8");
        assertFalse(JavaVersions.isAtLeast(11), "52.0 must not count as Java 11");
        assertFalse(JavaVersions.isAtLeast(JavaVersions.MINIMUM_WEB_JAVA),
                "the web gate (17) must be closed on Java 8");
    }

    @Test
    void java11ClassVersionIsBelowWebGate() {
        System.setProperty(PROPERTY, "55.0");

        assertTrue(JavaVersions.isAtLeast(11), "55.0 = Java 11");
        assertFalse(JavaVersions.isAtLeast(JavaVersions.MINIMUM_WEB_JAVA),
                "the web gate (17) must be closed on Java 11");
    }

    @Test
    void java17ClassVersionOpensWebGate() {
        System.setProperty(PROPERTY, "61.0");

        assertTrue(JavaVersions.isAtLeast(17), "61.0 = Java 17");
        assertFalse(JavaVersions.isAtLeast(21), "61.0 must not count as Java 21");
    }

    @Test
    void java21And25ClassVersionsOpenWebGate() {
        System.setProperty(PROPERTY, "65.0");
        assertTrue(JavaVersions.isAtLeast(JavaVersions.MINIMUM_WEB_JAVA), "65.0 = Java 21");

        System.setProperty(PROPERTY, "69.0");
        assertTrue(JavaVersions.isAtLeast(JavaVersions.MINIMUM_WEB_JAVA), "69.0 = Java 25");
    }

    @Test
    void unparsableClassVersionClosesTheGate() {
        System.setProperty(PROPERTY, "not-a-number");

        assertFalse(JavaVersions.isAtLeast(JavaVersions.MINIMUM_WEB_JAVA),
                "unparsable class version must fail closed");
    }
}
