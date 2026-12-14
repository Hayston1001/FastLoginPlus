/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bukkit.listener.protocollib;

import com.github.games647.fastlogin.bukkit.listener.protocollib.packet.ClientPublicKey;

import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.security.SignatureException;
import java.time.Instant;
import java.util.UUID;

/**
 * Admission decision for the client public key a 1.19.0 - 1.19.2 login start
 * packet may carry.
 *
 * <p>{@link EncryptionUtil#verifyClientKey(ClientPublicKey, Instant, UUID)}
 * returns {@code true} only for a key that is still valid and carries a Mojang
 * signature for the given owner, so a failed verification covers expired,
 * forged and owner-mismatched keys alike. A missing key cannot be verified at
 * all, which is why it is refused for the same reason once the operator enabled
 * verification.</p>
 *
 * <p>Bedrock clients never carry a Java profile key, so a connection that local
 * Floodgate identified as a Bedrock player is exempt from the check instead of
 * being refused for the missing key.</p>
 */
final class ClientKeyPolicy {

    private ClientKeyPolicy() {
    }

    /**
     * Decides whether the login must be refused because of its client public
     * key.
     *
     * @param verifyClientKeys whether the operator enabled client key verification
     * @param bedrockPlayer    whether local Floodgate identified the connection as Bedrock
     * @param clientKey        key sent with the login start packet, {@code null} if absent
     * @param sessionUuid      owner the key was signed for, {@code null} if the client sent none
     * @param now              timestamp used to check the key expiry
     * @return {@code true} if the login must be refused
     */
    static boolean shouldRefuse(boolean verifyClientKeys, boolean bedrockPlayer,
                                ClientPublicKey clientKey, UUID sessionUuid, Instant now) {
        if (!verifyClientKeys || bedrockPlayer) {
            return false;
        }

        if (clientKey == null) {
            return true;
        }

        try {
            return !EncryptionUtil.verifyClientKey(clientKey, now, sessionUuid);
        } catch (NoSuchAlgorithmException | InvalidKeyException | SignatureException ex) {
            return true;
        }
    }
}
