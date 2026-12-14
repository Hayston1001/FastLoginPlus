/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit.listener.protocollib;

import com.github.games647.fastlogin.bukkit.listener.protocollib.packet.ClientPublicKey;
import com.google.common.io.Resources;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientKeyPolicyTest {

    private static final UUID PREMIUM_ID = UUID.fromString("0aaa2c13-922a-411b-b655-9b8c08404695");
    private static final UUID OTHER_ID = UUID.fromString("61699b2e-d327-4a01-9f1e-0ea8c3f06bc6");

    @Test
    void acceptsMissingKeyWhenVerificationIsDisabled() {
        assertFalse(ClientKeyPolicy.shouldRefuse(false, false, null, PREMIUM_ID, Instant.now()));
    }

    @Test
    void refusesMissingKeyForJavaClient() {
        assertTrue(ClientKeyPolicy.shouldRefuse(true, false, null, PREMIUM_ID, Instant.now()));
    }

    @Test
    void acceptsValidMojangSignedKey() throws Exception {
        ClientPublicKey clientKey = loadClientKey("client_keys/valid_public_key.json");

        assertFalse(ClientKeyPolicy.shouldRefuse(true, false, clientKey, null, beforeExpiry(clientKey)));
    }

    @Test
    void acceptsValidKeyBoundToItsOwner() throws Exception {
        ClientPublicKey clientKey = loadClientKey("client_keys/valid_public_key_19_1.json");

        assertFalse(ClientKeyPolicy.shouldRefuse(true, false, clientKey, PREMIUM_ID, beforeExpiry(clientKey)));
    }

    @Test
    void refusesKeySignedForAnotherOwner() throws Exception {
        ClientPublicKey clientKey = loadClientKey("client_keys/valid_public_key_19_1.json");

        assertTrue(ClientKeyPolicy.shouldRefuse(true, false, clientKey, OTHER_ID, beforeExpiry(clientKey)));
    }

    @Test
    void refusesExpiredKey() throws Exception {
        ClientPublicKey clientKey = loadClientKey("client_keys/valid_public_key.json");

        // the key stops being valid at its expiry timestamp
        assertTrue(ClientKeyPolicy.shouldRefuse(true, false, clientKey, null, clientKey.expiry()));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "client_keys/invalid_wrong_expiration.json",
            "client_keys/invalid_wrong_key.json",
            "client_keys/invalid_wrong_signature.json"
    })
    void refusesForgedKey(String clientKeySource) throws Exception {
        ClientPublicKey clientKey = loadClientKey(clientKeySource);

        assertTrue(ClientKeyPolicy.shouldRefuse(true, false, clientKey, null, beforeExpiry(clientKey)));
    }

    @Test
    void exemptsBedrockPlayerWithoutKey() {
        // Bedrock clients never send a Java profile key, so the missing key must
        // not refuse a connection local Floodgate identified as Bedrock.
        assertFalse(ClientKeyPolicy.shouldRefuse(true, true, null, PREMIUM_ID, Instant.now()));
    }

    @Test
    void exemptsBedrockPlayerFromJavaKeyVerification() throws Exception {
        // A key on a Floodgate-identified connection does not decide its login
        // either; the Java key check simply does not apply to Bedrock players.
        ClientPublicKey clientKey = loadClientKey("client_keys/invalid_wrong_signature.json");

        assertFalse(ClientKeyPolicy.shouldRefuse(true, true, clientKey, PREMIUM_ID, beforeExpiry(clientKey)));
    }

    private static Instant beforeExpiry(ClientPublicKey clientKey) {
        return clientKey.expiry().minus(5, ChronoUnit.HOURS);
    }

    private static ClientPublicKey loadClientKey(String resourceName) throws Exception {
        URL keyUrl = Resources.getResource(resourceName);
        JsonObject object = new Gson().fromJson(
                Resources.toString(keyUrl, StandardCharsets.US_ASCII), JsonObject.class);

        String encodedKey = object.getAsJsonPrimitive("key").getAsString()
                .replace("-----BEGIN RSA PUBLIC KEY-----", "")
                .replace("-----END RSA PUBLIC KEY-----", "")
                .replaceAll("\\s", "");
        PublicKey key = KeyFactory.getInstance("RSA").generatePublic(
                new X509EncodedKeySpec(Base64.getDecoder().decode(encodedKey)));

        byte[] signature = Base64.getDecoder().decode(object.getAsJsonPrimitive("signature").getAsString());
        Instant expiry = Instant.parse(object.getAsJsonPrimitive("expires_at").getAsString());
        return ClientPublicKey.of(expiry, key, signature);
    }
}
