/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * Regression tests for the depth-bounded JSON request parser.
 */
class JsonCodecTest {

    @Test
    void parsesNormalObjectsAndNestedValues() throws Exception {
        Map<String, Object> body = JsonCodec.readObject(
                "{\"ip\":\"203.0.113.9\",\"meta\":{\"values\":[1,true,null]}}");

        assertEquals("203.0.113.9", body.get("ip"));
        Map<?, ?> meta = (Map<?, ?>) body.get("meta");
        List<?> values = (List<?>) meta.get("values");
        assertEquals(1.0, ((Number) values.get(0)).doubleValue());
        assertEquals(Boolean.TRUE, values.get(1));
        assertNull(values.get(2));
    }

    @Test
    void rejectsNestingBeyondTheLimit() {
        int depth = JsonCodec.MAX_DEPTH + 1;
        String body = "{\"a\":".repeat(depth) + "1" + "}".repeat(depth);

        IOException error = assertThrows(IOException.class, () -> JsonCodec.readObject(body));
        assertTrue(error.getMessage().contains("nesting"), error.getMessage());
    }

    @Test
    void rejectsEmptyMalformedNonObjectAndTrailingContent() {
        assertThrows(IOException.class, () -> JsonCodec.readObject(""));
        assertThrows(IOException.class, () -> JsonCodec.readObject("   "));
        assertThrows(IOException.class, () -> JsonCodec.readObject("null"));
        assertThrows(IOException.class, () -> JsonCodec.readObject("[1,2]"));
        assertThrows(IOException.class, () -> JsonCodec.readObject("{\"a\":"));
        assertThrows(IOException.class, () -> JsonCodec.readObject("{\"a\":1} trailing"));
    }
}
