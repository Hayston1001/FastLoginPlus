/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.shared.message;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.function.Consumer;
import java.util.regex.Pattern;

public enum LanguageDirectory {
    MESSAGES("messages", "yml"),
    WEBUI("webui", "json");

    private final String folder;
    private final Pattern fileName;

    LanguageDirectory(String folder, String extension) {
        this.folder = folder;
        this.fileName = Pattern.compile(folder + "_[a-zA-Z0-9_-]+\\." + extension);
    }

    public Path directory(Path root) {
        return root.resolve("lang").resolve(folder);
    }

    // Keep existing translations readable if a move failed.
    public Path resolve(Path root, String name) {
        Path target = directory(root).resolve(name);
        Path legacy = root.resolve(name);
        return !Files.exists(target, LinkOption.NOFOLLOW_LINKS) && Files.isRegularFile(legacy) ? legacy : target;
    }

    public void migrate(Path root, Consumer<String> warn) {
        Path destination = directory(root);
        try {
            Files.createDirectories(destination);
            try (DirectoryStream<Path> files = Files.newDirectoryStream(root)) {
                for (Path source : files) {
                    Path name = source.getFileName();
                    if (!fileName.matcher(name.toString()).matches()
                            || !Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
                        continue;
                    }
                    Path target = destination.resolve(name);
                    try {
                        Files.move(source, target);
                    } catch (FileAlreadyExistsException conflict) {
                        warn.accept("Using " + target + "; kept conflicting language file " + source);
                    } catch (IOException failure) {
                        warn.accept("Cannot move " + source + " to " + target + ": " + failure);
                    }
                }
            }
        } catch (IOException | DirectoryIteratorException failure) {
            warn.accept("Cannot migrate language files to " + destination + ": " + failure);
        }
    }
}
