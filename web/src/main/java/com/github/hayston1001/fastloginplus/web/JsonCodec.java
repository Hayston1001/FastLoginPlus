/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import java.io.IOException;
import java.util.Map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jdk8.Jdk8Module;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

/**
 * JSON reading and writing for the panel.
 *
 * <p>The only place the panel touches a JSON library: handlers receive and
 * return plain Java values, so swapping the implementation (for example to
 * Gson) does not change them. Instants are written as ISO-8601 strings, never
 * as timestamps.</p>
 */
final class JsonCodec {

    private static final ObjectMapper MAPPER = createMapper();

    private JsonCodec() {
        // utility class
    }

    private static ObjectMapper createMapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        mapper.registerModule(new Jdk8Module());
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        mapper.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        return mapper;
    }

    /**
     * Serialize a value to JSON.
     *
     * @param value the value to write
     * @return the JSON text
     */
    static String write(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialize a panel response", e);
        }
    }

    /**
     * Read a JSON object body into a map.
     *
     * @param json the raw request body
     * @return the decoded object
     * @throws IOException when the body is not a JSON object
     */
    @SuppressWarnings("unchecked")
    static Map<String, Object> readObject(String json) throws IOException {
        return MAPPER.readValue(json, Map.class);
    }
}
