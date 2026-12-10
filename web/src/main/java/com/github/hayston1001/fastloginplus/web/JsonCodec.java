/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonSyntaxException;
import com.google.gson.TypeAdapter;
import com.google.gson.reflect.TypeToken;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;

/**
 * JSON reading and writing for the panel.
 *
 * <p>The only place the panel touches a JSON library: handlers receive and
 * return plain Java values. It reuses the Gson every supported host already
 * provides (the proxies bundle it and Bukkit shades it), so the panel adds no
 * JSON library of its own. Instants are written as ISO-8601 strings and null
 * fields stay explicit, matching the earlier Jackson output.</p>
 */
final class JsonCodec {

    private static final Gson GSON = new GsonBuilder()
            .registerTypeAdapter(Instant.class, new InstantAdapter())
            .serializeNulls()
            .create();

    private JsonCodec() {
        // utility class
    }

    /**
     * Serialize a value to JSON.
     *
     * @param value the value to write
     * @return the JSON text
     */
    static String write(Object value) {
        return GSON.toJson(value);
    }

    /**
     * Read a JSON object body into a map.
     *
     * @param json the raw request body
     * @return the decoded object
     * @throws IOException when the body is empty or not a JSON object
     */
    static Map<String, Object> readObject(String json) throws IOException {
        try {
            Map<String, Object> value = GSON.fromJson(json,
                    new TypeToken<Map<String, Object>>() { }.getType());
            if (value == null) {
                throw new IOException("Empty JSON body");
            }
            return value;
        } catch (JsonSyntaxException e) {
            throw new IOException("Malformed JSON body", e);
        }
    }

    /**
     * ISO-8601 Instant adapter: Gson has no java.time support of its own, and
     * the reflective fallback would fail on the JDK's closed modules.
     */
    private static final class InstantAdapter extends TypeAdapter<Instant> {

        @Override
        public void write(JsonWriter out, Instant value) throws IOException {
            if (value == null) {
                out.nullValue();
            } else {
                out.value(value.toString());
            }
        }

        @Override
        public Instant read(JsonReader in) throws IOException {
            if (in.peek() == JsonToken.NULL) {
                in.nextNull();
                return null;
            }
            return Instant.parse(in.nextString());
        }
    }
}
