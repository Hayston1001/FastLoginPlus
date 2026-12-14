// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Hayston1001

package com.github.games647.fastlogin.bukkit.listener.protocollib;

import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SecureRandom;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;

/** Uses the runtime's protocol and cryptography without linking modern classes on Java 8. */
final class LoginKeyExchange {
    private static final String CRYPTO = "net.minecraft.util.crypto.";
    private static final String SERVER = "server";

    private final Object exchange;
    private final long salt;
    private final Class<?> side;
    private final Object serverSide;
    private Object keys;
    private Object ivs;

    LoginKeyExchange(SecureRandom random, long salt) throws ReflectiveOperationException {
        this.salt = salt;
        Class<?> type = Class.forName(CRYPTO + "SessionKeyExchange");
        side = Class.forName(CRYPTO + "SessionKeyExchange$Side");
        serverSide = type.getField("DEFAULT_SERVER_SIDE").get(null);
        Class<?> common = Class.forName(CRYPTO + "SessionCommonInfo");
        Object protocol = Class.forName("net.minecraft.SharedConstants").getMethod("getProtocolVersion").invoke(null);
        Object info = common.getConstructor(int.class, long.class, boolean.class).newInstance(protocol, salt, true);
        Object pair = type.getMethod("createKeyPair", SecureRandom.class).invoke(null, random);
        exchange = type.getConstructor(common, side, String.class, java.security.KeyPair.class)
                .newInstance(info, serverSide, SERVER, pair);
    }

    Object request(Class<?> packet) throws ReflectiveOperationException {
        return packet.getConstructor(long.class, String.class, PublicKey.class, boolean.class)
                .newInstance(salt, SERVER, read(exchange, "publicKey"), true);
    }

    String authenticate(Object response, String username) throws ReflectiveOperationException {
        Class<?> peer = Class.forName(CRYPTO + "PublicPeerInfo");
        Object client = peer.getConstructor(PublicKey.class, String.class)
                .newInstance(read(response, "clientKey"), username);
        Object derived = exchange.getClass().getMethod("createSessionKeys", peer).invoke(exchange, client);
        byte[] digest = (byte[]) read(derived, "computeIntegrityDigest");
        if (!MessageDigest.isEqual(digest, (byte[]) read(response, "signature"))) {
            throw new SecurityException("Invalid key exchange signature");
        }
        Object generator = Class.forName(CRYPTO + "StreamCryptoUtils$IVGenerator")
                .getConstructor(byte[].class).newInstance(digest);
        ivs = read(generator, "generatePair");
        keys = derived;
        return (String) read(keys, "computeKeysAuthenticationDigest");
    }

    void install(Object connection) throws ReflectiveOperationException, java.security.GeneralSecurityException {
        SecretKey inbound = stream("inboundStreamKey");
        SecretKey outbound = stream("outboundStreamKey");
        IvParameterSpec inIv = (IvParameterSpec) read(ivs, "clientToServer");
        IvParameterSpec outIv = (IvParameterSpec) read(ivs, "serverToClient");
        try {
            connection.getClass().getMethod("setEncryptionKey", SecretKey.class, IvParameterSpec.class,
                    SecretKey.class, IvParameterSpec.class).invoke(connection, inbound, inIv, outbound, outIv);
        } catch (NoSuchMethodException vanilla) {
            Cipher decrypt = Cipher.getInstance("AES/CFB8/NoPadding");
            Cipher encrypt = Cipher.getInstance("AES/CFB8/NoPadding");
            decrypt.init(Cipher.DECRYPT_MODE, inbound, inIv);
            encrypt.init(Cipher.ENCRYPT_MODE, outbound, outIv);
            connection.getClass().getMethod("setEncryptionKey", Cipher.class, Cipher.class)
                    .invoke(connection, decrypt, encrypt);
        }
    }

    private SecretKey stream(String method) throws ReflectiveOperationException {
        return (SecretKey) keys.getClass().getMethod(method, side).invoke(keys, serverSide);
    }

    private static Object read(Object target, String method) throws ReflectiveOperationException {
        return target.getClass().getMethod(method).invoke(target);
    }
}
