// SPDX-License-Identifier: MIT
// Copyright (c) 2026 Hayston1001

package com.github.games647.fastlogin.bukkit.listener.protocollib;

import com.comphenix.protocol.events.PacketAdapter;
import com.comphenix.protocol.events.PacketEvent;
import com.github.games647.fastlogin.bukkit.FastLoginBukkit;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelPipeline;

import java.util.Map;

/** Server-side ViaBackwards emulates a 26.4 client for a legacy connection. */
final class ViaBackwardsLogin extends PacketAdapter {
    private static final String TRANSLATOR =
            "com.viaversion.viabackwards.protocol.v26_4to26_3.Protocol26_4To26_3";
    private final FastLoginBukkit owner;

    ViaBackwardsLogin(FastLoginBukkit plugin) {
        super(params().plugin(plugin).types(OptionsLogin.ACK).optionAsync());
        owner = plugin;
    }

    static ChannelHandler translatorDecoder(Channel channel) throws ReflectiveOperationException {
        ChannelHandler decoder = channel.pipeline().get("via-decoder");
        if (decoder == null) {
            return null;
        }
        Object user = decoder.getClass().getMethod("connection").invoke(decoder);
        Object info = user.getClass().getMethod("getProtocolInfo").invoke(user);
        Object pipeline = info.getClass().getMethod("getPipeline").invoke(info);
        // ViaBackwards can have a different plugin class loader from ViaVersion.
        for (Object protocol : (Iterable<?>) pipeline.getClass().getMethod("pipes").invoke(pipeline)) {
            if (TRANSLATOR.equals(protocol.getClass().getName())) {
                return decoder;
            }
        }
        return null;
    }

    static String clientDigest(Map<?, ?> redirects, String serverDigest) {
        Object value = redirects.remove(serverDigest);
        // LegacyEncryption.serverHash uses signed, unpadded hexadecimal.
        if (!(value instanceof String) || !((String) value).matches("0|-?[1-9a-f][0-9a-f]{0,39}")) {
            throw new IllegalStateException("Missing or invalid ViaBackwards session redirect");
        }
        return (String) value;
    }

    @Override
    public void onPacketReceiving(PacketEvent event) {
        if (event.isCancelled()) {
            return;
        }
        Channel channel = ProtocolLibCompat.getChannel(owner.getLog(), owner.getCore().isDebug(), event.getPlayer());
        OptionsLogin login = OptionsLogin.translated(owner, channel);
        if (login != null) {
            event.setCancelled(true);
            login.acknowledgeTranslated();
        }
    }

    static void checkCiphers(ChannelPipeline pipeline, ChannelHandler decoder, boolean installed) {
        if (pipeline.get("via-decoder") != decoder || pipeline.get("via-decrypt") == null
                || pipeline.get("via-encrypt") == null || (pipeline.get("decrypt") != null) != installed
                || (pipeline.get("encrypt") != null) != installed) {
            throw new IllegalStateException("Unexpected ViaBackwards encryption state");
        }
    }
}
