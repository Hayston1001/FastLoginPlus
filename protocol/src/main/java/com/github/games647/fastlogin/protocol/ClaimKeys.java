/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.protocol;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Startup snapshot. An empty dedicated key set denies all claims. */
public final class ClaimKeys {
    private final Map<UUID, byte[]> keys;

    private ClaimKeys(Map<UUID, byte[]> keys) {
        this.keys = keys;
    }

    private static Path file(Path base, Object directory, UUID id) throws IOException {
        if (!(directory instanceof String) || ((String) directory).trim().isEmpty()) {
            throw new IOException("Invalid identity-claim-secret-directory");
        }
        return base.resolve((String) directory).resolve(id + ".secret");
    }

    public static ClaimKeys proxy(Path base, Object directory, UUID id, Consumer<String> warning)
            throws IOException {
        Path path = file(base, directory, id);
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectories(path.getParent());
            byte[] random = new byte[32];
            new SecureRandom().nextBytes(random);
            // Never truncate a concurrent creator's file or follow a dangling link.
            FileAttribute<?>[] permissions = path.getFileSystem().supportedFileAttributeViews().contains("posix")
                    ? new FileAttribute<?>[]{PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString("rw-------"))} : new FileAttribute<?>[0];
            try (OutputStream out = Channels.newOutputStream(Files.newByteChannel(path,
                    EnumSet.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE), permissions))) {
                out.write(Base64.getEncoder().encode(random));
            }
            warning.accept("Generated a new identity claim secret. Securely copy the .secret file "
                    + "to all trusted backends and restart them before accepting connections.");
        }
        return new ClaimKeys(Collections.singletonMap(id, read(path)));
    }

    public static ClaimKeys backend(Path base, Object directory, Iterable<UUID> allowed, Consumer<String> error) {
        Map<UUID, byte[]> loaded = new HashMap<>();
        int index = 0;
        for (UUID id : allowed) {
            index++;
            try {
                if (loaded.containsKey(id)) {
                    throw new IOException("Duplicate proxy");
                }
                loaded.put(id, read(file(base, directory, id)));
            } catch (IOException | RuntimeException invalid) {
                loaded.put(id, null);
                error.accept("Missing, unreadable, invalid or duplicate identity claim secret for allowed proxy #"
                        + index + ". Check identity-claim-secret-directory and the UUID filename. "
                        + "Claims from this proxy will be refused.");
            }
        }
        if (loaded.isEmpty()) {
            error.accept("Identity claim verification requires at least one allowed proxy.");
        }
        return new ClaimKeys(loaded);
    }

    private static byte[] read(Path path) throws IOException {
        if (!Files.isRegularFile(path) || Files.size(path) > 46) {
            throw new IOException("Missing or invalid identity claim secret");
        }
        String text = new String(Files.readAllBytes(path), StandardCharsets.US_ASCII).replaceFirst("\\r?\\n\\z", "");
        if (text.matches("[A-Za-z0-9+/]{43}=")) {
            byte[] key = Base64.getDecoder().decode(text);
            if (Base64.getEncoder().encodeToString(key).equals(text)) {
                return key;
            }
        }
        throw new IOException("Invalid identity claim secret encoding");
    }

    public String signJava(String value, UUID id) {
        return sign("java", value, id);
    }

    public boolean verifyJava(String value, String signature, Iterable<UUID> allowed) {
        return verify("java", value, signature, allowed);
    }

    String sign(String purpose, String value, UUID id) {
        byte[] key = keys.get(id);
        if (key == null) {
            throw new IllegalStateException("No signing key for this proxy");
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            mac.update(("FLP-CLAIM\0v2\0" + purpose + "\0" + id + "\0").getBytes(StandardCharsets.US_ASCII));
            return "v2." + Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException("Identity signature unavailable", unavailable);
        }
    }

    boolean verify(String purpose, String value, String signature, Iterable<UUID> allowed) {
        if (value == null || signature == null || !signature.matches("v2\\.[A-Za-z0-9_-]{43}")) {
            return false;
        }
        byte[] received = signature.getBytes(StandardCharsets.US_ASCII);
        boolean valid = false;
        for (UUID id : allowed) {
            if (keys.get(id) != null) {
                valid |= MessageDigest.isEqual(sign(purpose, value, id).getBytes(StandardCharsets.US_ASCII), received);
            }
        }
        return valid;
    }
}
