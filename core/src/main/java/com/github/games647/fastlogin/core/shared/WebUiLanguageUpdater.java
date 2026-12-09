/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.shared;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

/**
 * Versioned, additive updater for the web panel JSON language packs.
 *
 * <p>The disk copy wins: existing user translations are never overwritten.
 * Only missing keys are added, filled from the bundled localized pack first
 * and from bundled English as a fallback. A corrupt file is moved aside as
 * {@code <name>.corrupt} and recreated. The file is rewritten atomically and
 * only when something actually changed.</p>
 */
public final class WebUiLanguageUpdater {

    /** Top-level version marker key. */
    public static final String VERSION_KEY = "_webui-version";

    /** Key-set version of the packs bundled with this build. */
    public static final int BUNDLED_VERSION = 5;

    private static final String CORRUPT_SUFFIX = ".corrupt";

    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .create();

    private WebUiLanguageUpdater() {
        // utility class
    }

    /**
     * Update one language pack without logging.
     *
     * @param pluginFolder     the plugin data folder
     * @param fileName         the pack file name, e.g. {@code webui_en.json}
     * @param fallbackResource the bundled English resource for non-English
     *                         packs, or {@code null} for English itself
     * @return what the update changed
     * @throws IOException when the bundled resource is missing or the file
     *                     cannot be read/written
     */
    public static Result update(Path pluginFolder, String fileName, String fallbackResource)
            throws IOException {
        return update(pluginFolder, fileName, fallbackResource, null);
    }

    /**
     * Update one language pack.
     *
     * @param pluginFolder     the plugin data folder
     * @param fileName         the pack file name, e.g. {@code webui_en.json}
     * @param fallbackResource the bundled English resource for non-English
     *                         packs, or {@code null} for English itself
     * @param log              optional logger for corrupt-file and merge messages
     * @return what the update changed
     * @throws IOException when the bundled resource is missing or the file
     *                     cannot be read/written
     */
    public static Result update(Path pluginFolder, String fileName, String fallbackResource,
                                Logger log) throws IOException {
        JsonObject bundledLocal = readBundled(fileName);
        JsonObject bundledFallback = fallbackResource == null
                ? bundledLocal : readBundled(fallbackResource);
        return update(pluginFolder, fileName, bundledLocal, bundledFallback, log);
    }

    // Package-private seam: lets tests exercise the merge without replacing the
    // bundled resources on the classpath.
    static Result update(Path pluginFolder, String fileName, JsonObject bundledLocal,
                         JsonObject bundledFallback, Logger log) throws IOException {
        Path target = pluginFolder.resolve(fileName);

        if (Files.notExists(target)) {
            copyBundled(fileName, target);
            return new Result(countTranslationKeys(bundledLocal), true, true, false);
        }

        JsonObject user;
        try {
            user = parseObject(new String(Files.readAllBytes(target), StandardCharsets.UTF_8));
        } catch (JsonParseException | IllegalStateException | IOException ex) {
            if (log != null) {
                log.warn("Web panel language file {} is corrupt; moving it to {} and recreating it",
                        fileName, fileName + CORRUPT_SUFFIX, ex);
            }
            moveCorruptAside(target);
            copyBundled(fileName, target);
            return new Result(countTranslationKeys(bundledLocal), true, true, true);
        }

        int userVersion = versionOf(user);
        int bundledVersion = Math.max(BUNDLED_VERSION,
                Math.max(versionOf(bundledLocal), versionOf(bundledFallback)));
        int finalVersion = Math.max(userVersion, bundledVersion);

        JsonObject merged = new JsonObject();
        for (Map.Entry<String, JsonElement> entry : user.entrySet()) {
            merged.add(entry.getKey(), entry.getValue());
        }

        int added = 0;
        for (String key : unionKeys(bundledFallback, bundledLocal)) {
            if (!merged.has(key)) {
                JsonElement value = bundledLocal.has(key)
                        ? bundledLocal.get(key) : bundledFallback.get(key);
                merged.add(key, value);
                added++;
            }
        }

        boolean versionChanged = userVersion != finalVersion || !merged.has(VERSION_KEY);
        if (versionChanged) {
            merged.addProperty(VERSION_KEY, finalVersion);
        }

        if (added > 0 || versionChanged) {
            writeAtomically(target, GSON.toJson(merged));
        }
        if (log != null && added > 0) {
            log.info("Appended {} missing key(s) to the web panel language file {}",
                    added, fileName);
        }
        return new Result(added, versionChanged, false, false);
    }

    private static JsonObject readBundled(String resourceName) throws IOException {
        try (InputStream stream = WebUiLanguageUpdater.class.getClassLoader()
                .getResourceAsStream(resourceName)) {
            if (stream == null) {
                throw new IOException("Missing bundled web panel language resource: " + resourceName);
            }
            return parseObject(readAll(stream));
        }
    }

    private static String readAll(InputStream stream) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = stream.read(buffer)) != -1) {
            output.write(buffer, 0, read);
        }
        return new String(output.toByteArray(), StandardCharsets.UTF_8);
    }

    private static JsonObject parseObject(String text) {
        JsonElement root = JsonParser.parseString(text);
        if (root == null || !root.isJsonObject()) {
            throw new JsonParseException("Language pack root is not a JSON object");
        }
        return root.getAsJsonObject();
    }

    private static int versionOf(JsonObject object) {
        JsonElement version = object.get(VERSION_KEY);
        if (version == null || !version.isJsonPrimitive()) {
            return 0;
        }
        try {
            return version.getAsInt();
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private static Set<String> unionKeys(JsonObject english, JsonObject localized) {
        Set<String> keys = new LinkedHashSet<>(english.keySet());
        keys.addAll(localized.keySet());
        keys.remove(VERSION_KEY);
        return keys;
    }

    private static int countTranslationKeys(JsonObject object) {
        int count = 0;
        for (String key : object.keySet()) {
            if (!VERSION_KEY.equals(key)) {
                count++;
            }
        }
        return count;
    }

    private static void moveCorruptAside(Path target) throws IOException {
        Path corrupt = target.resolveSibling(target.getFileName() + CORRUPT_SUFFIX);
        Files.move(target, corrupt, StandardCopyOption.REPLACE_EXISTING);
    }

    private static void copyBundled(String resourceName, Path target) throws IOException {
        Path directory = target.toAbsolutePath().getParent();
        Files.createDirectories(directory);
        Path temp = Files.createTempFile(directory, target.getFileName().toString(), ".tmp");
        try {
            try (InputStream stream = WebUiLanguageUpdater.class.getClassLoader()
                    .getResourceAsStream(resourceName)) {
                if (stream == null) {
                    throw new IOException("Missing bundled web panel language resource: " + resourceName);
                }
                Files.copy(stream, temp, StandardCopyOption.REPLACE_EXISTING);
            }
            moveAtomically(temp, target);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void writeAtomically(Path target, String content) throws IOException {
        Path directory = target.toAbsolutePath().getParent();
        Files.createDirectories(directory);
        Path temp = Files.createTempFile(directory, target.getFileName().toString(), ".tmp");
        try {
            Files.write(temp, content.getBytes(StandardCharsets.UTF_8));
            moveAtomically(temp, target);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /**
     * Summary of one language-pack update.
     */
    public static final class Result {

        private final int added;
        private final boolean versionChanged;
        private final boolean recreated;
        private final boolean corrupt;

        private Result(int added, boolean versionChanged, boolean recreated, boolean corrupt) {
            this.added = added;
            this.versionChanged = versionChanged;
            this.recreated = recreated;
            this.corrupt = corrupt;
        }

        /**
         * @return the number of translation keys that were added
         */
        public int getAdded() {
            return added;
        }

        /**
         * @return whether the version marker changed
         */
        public boolean isVersionChanged() {
            return versionChanged;
        }

        /**
         * @return whether the file was created (missing or corrupt)
         */
        public boolean isRecreated() {
            return recreated;
        }

        /**
         * @return whether an existing corrupt file was moved aside
         */
        public boolean isCorrupt() {
            return corrupt;
        }
    }
}
