/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;

import com.github.hayston1001.fastloginplus.shared.message.LanguageDirectory;
import com.github.hayston1001.fastloginplus.shared.message.PlayerLanguages;
import org.slf4j.Logger;

/**
 * Serves webui language files from the plugin config directory.
 * Falls back to classpath resources if the file doesn't exist on disk.
 */
public class LangApiHandler {

    private static final Pattern CODE = Pattern.compile("[a-zA-Z0-9_-]+");
    private final Logger log;
    private final Path pluginFolder;

    public LangApiHandler(Logger log, Path pluginFolder) {
        this.log = log;
        this.pluginFolder = pluginFolder;
    }

    Set<String> available() {
        Set<String> codes = new LinkedHashSet<>(PlayerLanguages.BUILT_IN);
        if (pluginFolder == null) {
            return codes;
        }
        collectCodes(codes, LanguageDirectory.WEBUI.directory(pluginFolder));
        collectCodes(codes, pluginFolder);
        return codes;
    }

    private void collectCodes(Set<String> codes, Path directory) {
        if (!Files.isDirectory(directory)) {
            return;
        }
        try (var files = Files.list(directory)) {
            files.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    .map(path -> path.getFileName().toString())
                    .filter(name -> name.startsWith("webui_") && name.endsWith(".json"))
                    .map(name -> name.substring("webui_".length(), name.length() - ".json".length()))
                    .filter(CODE.asMatchPredicate())
                    .sorted()
                    .forEach(codes::add);
        } catch (IOException | UncheckedIOException ex) {
            log.warn("Cannot list panel language files", ex);
        }
    }

    public void handle(PanelContext ctx) {
        String lang = ctx.pathParam("code");

        if (!CODE.matcher(lang).matches()) {
            ctx.status(400).json(java.util.Collections.singletonMap("error", "Invalid language code"));
            return;
        }

        String fileName = "webui_" + lang + ".json";

        // 1. Try plugin config directory first
        Path fileOnDisk = pluginFolder == null ? null : LanguageDirectory.WEBUI.resolve(pluginFolder, fileName);
        if (fileOnDisk != null && Files.isRegularFile(fileOnDisk, LinkOption.NOFOLLOW_LINKS)) {
            try {
                byte[] bytes = Files.readAllBytes(fileOnDisk);
                ctx.contentType("application/json").result(new String(bytes, StandardCharsets.UTF_8));
                return;
            } catch (IOException e) {
                log.warn("Failed to read language file: {}", fileOnDisk, e);
            }
        }

        // 2. Fall back to the classpath copy shipped inside the JAR
        String resourcePath = "/" + fileName;
        try (InputStream stream = getClass().getResourceAsStream(resourcePath)) {
            if (stream == null) {
                ctx.status(404).json(java.util.Collections.singletonMap("error", "Language not found: " + lang));
                return;
            }
            java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int bytesRead;
            while ((bytesRead = stream.read(chunk)) != -1) {
                buffer.write(chunk, 0, bytesRead);
            }
            ctx.contentType("application/json")
                .result(new String(buffer.toByteArray(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            log.warn("Failed to read bundled language file: {}", resourcePath, e);
            ctx.status(500).json(java.util.Collections.singletonMap("error", "Internal error"));
        }
    }
}
