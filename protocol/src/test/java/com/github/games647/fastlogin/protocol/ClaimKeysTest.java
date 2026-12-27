/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.protocol;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClaimKeysTest {
    @TempDir
    Path base;

    private final UUID id = UUID.fromString("12345678-1234-1234-1234-123456789abc");
    private final UUID other = UUID.randomUUID();
    private final List<UUID> allowed = Collections.singletonList(id);
    private final List<String> logs = new ArrayList<>();

    @Test
    void fixedVectorAndPurpose() throws IOException {
        byte[] bytes = new byte[32];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) i;
        }
        Files.write(base.resolve(id + ".secret"), Base64.getEncoder().encode(bytes));
        ClaimKeys keys = ClaimKeys.proxy(base, ".", id, logs::add);
        String signature = keys.signJava("test", id);
        assertEquals("v2.4HUnqcTDanr9uF9UCUlh4g7VIoo6p_yQ54aliuXC9b4", signature);
        assertTrue(keys.verifyJava("test", signature, allowed));
        assertFalse(keys.verifyJava("test", signature.replace("v2.", "v3."), allowed));
        assertFalse(keys.verifyJava("test", signature, Collections.singletonList(other)));
        assertFalse(keys.verifyJava("test", IdentityClaim.sign("test", id), allowed));
        assertFalse(IdentityClaim.verifySignature("test", signature, id));
        BedrockClaim claim = new BedrockClaim("Test", other, false, "true", "false", "false", 100, id);
        String wire = claim.encode(id, keys);
        String payload = wire.substring(0, wire.lastIndexOf(':'));
        assertEquals(id, BedrockClaim.verify(wire, "Test", other, allowed, 100, keys).getNonce());
        assertThrows(IllegalArgumentException.class, () -> BedrockClaim.verify(wire, "Test", other, allowed, 100));
        assertThrows(IllegalArgumentException.class, () -> BedrockClaim.verify(
                payload + ":" + keys.signJava(payload, id), "Test", other, allowed, 100, keys));
        assertThrows(IllegalArgumentException.class, () -> BedrockClaim.verify(
                claim.encode(id), "Test", other, allowed, 100, keys));
        assertTrue(logs.isEmpty());
    }

    @Test
    void copyRotateAndRestore() throws IOException {
        Path dir = base.resolve("external");
        Path source = base.resolve("keys").resolve(id + ".secret");
        ClaimKeys signer = ClaimKeys.proxy(base, "keys", id, logs::add);
        assertEquals(1, logs.size());
        String first = signer.signJava("test", id);
        assertEquals(first, ClaimKeys.proxy(base, "keys", id, logs::add).signJava("test", id));
        assertEquals(1, logs.size());
        ClaimKeys missing = ClaimKeys.backend(base, dir.toString(), allowed, logs::add);
        assertFalse(Files.exists(dir));
        assertFalse(missing.verifyJava("test", first, allowed));
        Path target = Files.createDirectory(dir).resolve(source.getFileName());
        Files.copy(source, target);
        ClaimKeys verifier = ClaimKeys.backend(base.resolve("backend"), dir.toString(),
                Arrays.asList(other, id), logs::add);
        assertTrue(verifier.verifyJava("test", first, allowed));
        assertFalse(missing.verifyJava("test", first, allowed));
        Files.delete(source);
        String second = ClaimKeys.proxy(base, "keys", id, logs::add).signJava("test", id);
        assertFalse(verifier.verifyJava("test", second, allowed));
        Files.copy(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        ClaimKeys rotated = ClaimKeys.backend(base, dir.toString(), allowed, logs::add);
        assertFalse(rotated.verifyJava("test", first, allowed));
        assertTrue(rotated.verifyJava("test", second, allowed));
        assertFalse(ClaimKeys.backend(base, dir.toString(), Arrays.asList(id, id), logs::add)
                .verifyJava("test", second, allowed));
    }

    @Test
    void changingDirectoryGeneratesAnIndependentKeyForEachProxy() throws IOException {
        ClaimKeys original = ClaimKeys.proxy(base, "old", id, logs::add);
        ClaimKeys moved = ClaimKeys.proxy(base, "new", id, logs::add);
        ClaimKeys second = ClaimKeys.proxy(base, "new", other, logs::add);
        assertEquals(3, logs.size());
        List<UUID> both = Arrays.asList(id, other);
        ClaimKeys backend = ClaimKeys.backend(base, "new", both, logs::add);
        assertFalse(backend.verifyJava("test", original.signJava("test", id), both));
        assertTrue(backend.verifyJava("test", moved.signJava("test", id), both));
        assertTrue(backend.verifyJava("test", second.signJava("test", other), both));
        assertFalse(backend.verifyJava("test", second.signJava("test", other), allowed));
        assertThrows(IllegalStateException.class, () -> second.signJava("test", id));
    }

    @Test
    void existingInvalidFileIsNeverReplaced() throws IOException {
        Path file = Files.createFile(base.resolve(id + ".secret"));
        assertThrows(IOException.class, () -> ClaimKeys.proxy(base, ".", id, logs::add));
        Files.write(file, new byte[]{1, 2});
        assertThrows(IOException.class, () -> ClaimKeys.proxy(base, ".", id, logs::add));
        assertEquals(2, Files.size(file));
        assertThrows(IOException.class, () -> ClaimKeys.proxy(base, file.toString(), id, logs::add));
        assertThrows(IOException.class, () -> ClaimKeys.proxy(base, " ", id, logs::add));
    }
}
