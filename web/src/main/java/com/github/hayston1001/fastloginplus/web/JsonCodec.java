/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import java.io.IOException;
import java.io.StringReader;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.TypeAdapter;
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

    // Deeply nested request bodies must not exhaust a worker stack. The panel
    // API only uses flat objects; keep a generous margin for normal requests.
    static final int MAX_DEPTH = 32;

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
     * <p>Parsing uses a streaming JsonReader with an explicit depth limit, so
     * a crafted body cannot overflow the worker stack through the reflective
     * Gson map adapter.</p>
     *
     * @param json the raw request body
     * @return the decoded object
     * @throws IOException when the body is empty, too deeply nested or not a
     *         single JSON object
     */
    static Map<String, Object> readObject(String json) throws IOException {
        if (json == null) {
            throw new IOException("Empty JSON body");
        }
        try (JsonReader reader = new JsonReader(new StringReader(json))) {
            JsonToken first = reader.peek();
            if (first == JsonToken.END_DOCUMENT) {
                throw new IOException("Empty JSON body");
            }
            if (first == JsonToken.NULL) {
                reader.nextNull();
                if (reader.peek() != JsonToken.END_DOCUMENT) {
                    throw new IOException("Malformed JSON body");
                }
                throw new IOException("Empty JSON body");
            }
            if (first != JsonToken.BEGIN_OBJECT) {
                throw new IOException("Malformed JSON body");
            }

            @SuppressWarnings("unchecked")
            Map<String, Object> value = (Map<String, Object>) readValue(reader, 1);
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw new IOException("Malformed JSON body");
            }
            return value;
        }
    }

    private static Object readValue(JsonReader reader, int depth) throws IOException {
        JsonToken token = reader.peek();
        switch (token) {
            case BEGIN_OBJECT:
                checkDepth(depth);
                return readObjectValue(reader, depth);
            case BEGIN_ARRAY:
                checkDepth(depth);
                return readArrayValue(reader, depth);
            case STRING:
                return reader.nextString();
            case NUMBER:
                return reader.nextDouble();
            case BOOLEAN:
                return reader.nextBoolean();
            case NULL:
                reader.nextNull();
                return null;
            default:
                throw new IOException("Malformed JSON body");
        }
    }

    private static Map<String, Object> readObjectValue(JsonReader reader, int depth) throws IOException {
        reader.beginObject();
        Map<String, Object> map = new LinkedHashMap<>();
        while (reader.hasNext()) {
            String name = reader.nextName();
            map.put(name, readValue(reader, depth + 1));
        }
        reader.endObject();
        return map;
    }

    private static List<Object> readArrayValue(JsonReader reader, int depth) throws IOException {
        reader.beginArray();
        List<Object> list = new ArrayList<>();
        while (reader.hasNext()) {
            list.add(readValue(reader, depth + 1));
        }
        reader.endArray();
        return list;
    }

    private static void checkDepth(int depth) throws IOException {
        if (depth > MAX_DEPTH) {
            throw new IOException("JSON nesting too deep");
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
