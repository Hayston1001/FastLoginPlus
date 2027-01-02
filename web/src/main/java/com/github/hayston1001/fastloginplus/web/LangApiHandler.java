/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import com.github.hayston1001.fastloginplus.shared.message.LanguageDirectory;
import org.slf4j.Logger;

/**
 * Serves webui language files from the plugin config directory.
 * Falls back to classpath resources if the file doesn't exist on disk.
 */
public class LangApiHandler {

    private final Logger log;
    private final Path pluginFolder;
    private final PanelLogWindow logWindow;

    public LangApiHandler(Logger log, Path pluginFolder) {
        this(log, pluginFolder, null);
    }

    LangApiHandler(Logger log, Path pluginFolder, PanelLogWindow logWindow) {
        this.log = log;
        this.pluginFolder = pluginFolder;
        this.logWindow = logWindow;
    }

    private void readFailure(String stage, Object file, IOException error) {
        String line = "[WebUI] HTTP " + stage + " failed: " + error.getClass().getName();
        if (logWindow == null || logWindow.first(line, line, log::warn)) {
            log.warn("{} ({})", line, file, error);
        }
    }

    public void handle(PanelContext ctx) {
        String lang = ctx.pathParam("code");

        // Validate language code: only allow alphanumeric + hyphen
        if (!lang.matches("[a-zA-Z_-]+")) {
            ctx.status(400).json(java.util.Collections.singletonMap("error", "Invalid language code"));
            return;
        }

        String fileName = "webui_" + lang + ".json";

        // 1. Try plugin config directory first
        Path fileOnDisk = LanguageDirectory.WEBUI.resolve(pluginFolder, fileName);
        if (Files.exists(fileOnDisk)) {
            try {
                byte[] bytes = Files.readAllBytes(fileOnDisk);
                ctx.contentType("application/json").result(new String(bytes, StandardCharsets.UTF_8));
                return;
            } catch (IOException e) {
                readFailure("language file read", fileOnDisk, e);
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
            readFailure("bundled language read", resourcePath, e);
            ctx.status(500).json(java.util.Collections.singletonMap("error", "Internal error"));
        }
    }
}
