/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit.listener.protocollib;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RetryValueTest {

    @Test
    void readsQuotedIntegersAndFallsBackForInvalidYaml() {
        assertEquals(2, VerifyResponseTask.retryValue(" 2 ", 3));
        assertEquals(0, VerifyResponseTask.retryValue(0L, 500));
        assertEquals(3, VerifyResponseTask.retryValue(null, 3));
        assertEquals(500, VerifyResponseTask.retryValue(false, 500));
        assertEquals(500, VerifyResponseTask.retryValue("9999999999999999999999", 500));
        assertEquals(3, VerifyResponseTask.retryValue("invalid", 3));
    }
}
