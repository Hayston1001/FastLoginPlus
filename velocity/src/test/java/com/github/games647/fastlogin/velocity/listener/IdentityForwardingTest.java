/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.velocity.listener;

import com.github.games647.craftapi.UUIDAdapter;
import com.github.games647.fastlogin.core.shared.FastLoginCore;
import com.github.games647.fastlogin.core.shared.FloodgateState;
import com.github.games647.fastlogin.core.shared.ForwardingAttributes;
import com.github.games647.fastlogin.core.storage.StoredProfile;
import com.github.games647.fastlogin.protocol.IdentityClaim;
import com.github.games647.fastlogin.velocity.FastLoginVelocity;
import com.github.games647.fastlogin.velocity.VelocityLoginSession;
import com.velocitypowered.api.event.player.GameProfileRequestEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.InboundConnection;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.util.GameProfile;
import com.velocitypowered.api.util.GameProfile.Property;
import net.md_5.bungee.config.Configuration;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class IdentityForwardingTest {

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void verifiedUuidAndSignedClaimSurviveModernAndPaperLegacyForwarding(boolean legacy) {
        UUID verified = UUID.randomUUID();
        UUID key = UUID.randomUUID();
        var plugin = mock(FastLoginVelocity.class);
        var core = mock(FastLoginCore.class);
        doReturn(core).when(plugin).getCore();
        when(plugin.getLog()).thenReturn(mock(org.slf4j.Logger.class));
        when(plugin.getProxyId()).thenReturn(key);
        var config = new Configuration();
        config.set("premiumUuid", false);
        config.set("forwardSkin", false);
        config.set("autoLogin", true);
        when(core.getConfig()).thenReturn(config);
        var connection = mock(InboundConnection.class);
        var address = new InetSocketAddress("127.0.0.1", 12345);
        when(connection.getRemoteAddress()).thenReturn(address);
        var sessions = new ConcurrentHashMap<InetSocketAddress, VelocityLoginSession>();
        sessions.put(address, new VelocityLoginSession("TestUser", true,
                new StoredProfile(verified, "TestUser", true, FloodgateState.FALSE, "127.0.0.1")));
        when(plugin.getSession()).thenReturn(sessions);
        var event = new GameProfileRequestEvent(connection, new GameProfile(verified, "TestUser", List.of()), true);
        new ConnectListener(plugin, null).onGameProfileRequest(event);

        GameProfile profile = event.getGameProfile();
        assertEquals(UUIDAdapter.generateOfflineId("TestUser"), profile.getId());
        // One spelling for both transports: Paper's legacy handshake parser drops every
        // property name outside \w{0,16}, and the old hyphenated spelling is outside it.
        assertTrue(profile.getProperties().stream()
                .noneMatch(property -> ForwardingAttributes.PREMIUM_UUID.equals(property.getName())));
        assertTrue(profile.getProperties().stream()
                .filter(property -> ForwardingAttributes.PREMIUM_UUID_LEGACY.equals(property.getName()))
                .allMatch(property -> property.getName().matches("\\w{0,16}")));
        var properties = profile.getProperties().stream()
                .filter(property -> !legacy || property.getName().matches("\\w{0,16}")).toList();
        assertEquals(List.of(verified.toString()), values(properties, ForwardingAttributes.PREMIUM_UUID_LEGACY));
        var claim = IdentityClaim.parseExactlyOne(values(properties, IdentityClaim.PROPERTY_NAME),
                "TestUser", profile.getId());
        assertEquals(verified, claim.getVerifiedMojangUuid());
        assertTrue(IdentityClaim.verifySignature(claim.encode(),
                values(properties, IdentityClaim.SIGNATURE_PROPERTY_NAME).get(0), key));
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"false,false", "true,false", "false,true", "true,true"})
    void eachBackendGetsFreshSignedSessionFactsEvenWithOfflineForwardedUuid(boolean online, boolean dedicated,
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path base) throws Exception {
        UUID key = UUID.randomUUID();
        UUID forwarded = UUIDAdapter.generateOfflineId("TestUser");
        UUID verified = online ? UUID.randomUUID() : null;
        var decision = online ? IdentityClaim.Decision.PREMIUM_VERIFIED : IdentityClaim.Decision.OFFLINE;
        var original = new IdentityClaim(decision, "TestUser", forwarded, verified,
                new IdentityClaim.Facts(false, false, IdentityClaim.Consent.NO, false, true, true),
                null, System.currentTimeMillis() - IdentityClaim.MAX_AGE_MILLIS - 1, UUID.randomUUID());
        var session = new VelocityLoginSession("TestUser", true, null);
        session.setForwardingIdentity(original);
        var address = new InetSocketAddress("127.0.0.1", 12345);
        var sessions = new ConcurrentHashMap<InetSocketAddress, VelocityLoginSession>();
        sessions.put(address, session);
        var plugin = mock(FastLoginVelocity.class);
        doReturn(mock(FastLoginCore.class)).when(plugin).getCore();
        var keys = dedicated ? com.github.games647.fastlogin.protocol.ClaimKeys.proxy(
                base, "keys", key, ignored -> { }) : null;
        when(plugin.getCore().getClaimKeys()).thenReturn(keys);
        when(plugin.getLog()).thenReturn(mock(org.slf4j.Logger.class));
        when(plugin.getSession()).thenReturn(sessions);
        when(plugin.getProxyId()).thenReturn(key);
        var listener = new ConnectListener(plugin, null);
        var event = mock(ServerPreConnectEvent.class);
        var player = mock(Player.class);
        when(event.getPlayer()).thenReturn(player);
        when(player.getRemoteAddress()).thenReturn(address);
        when(player.getUsername()).thenReturn("TestUser");
        when(player.getUniqueId()).thenReturn(forwarded);
        when(player.isOnlineMode()).thenReturn(online);
        var properties = new ArrayList<>(List.of(new Property("textures", "skin", ""),
                new Property(IdentityClaim.PROPERTY_NAME, original.encode(), ""),
                new Property(IdentityClaim.PROPERTY_NAME, "untrusted", ""),
                new Property(IdentityClaim.SIGNATURE_PROPERTY_NAME, "untrusted", "")));
        when(player.getGameProfileProperties()).thenReturn(properties);
        doAnswer(call -> {
            properties.clear();
            properties.addAll(call.getArgument(0));
            return null;
        }).when(player).setGameProfileProperties(anyList());

        var previous = original;
        for (int attempt = 0; attempt < 2; attempt++) {
            listener.refreshIdentityClaim(event);
            assertEquals(3, properties.size());
            assertEquals("skin", properties.get(0).getValue());
            var fresh = IdentityClaim.parseExactlyOne(values(properties, IdentityClaim.PROPERTY_NAME),
                    "TestUser", forwarded);
            var signatures = values(properties, IdentityClaim.SIGNATURE_PROPERTY_NAME);
            assertTrue(fresh.isFresh(System.currentTimeMillis()));
            assertNotEquals(previous.getNonce(), fresh.getNonce());
            assertEquals(decision, fresh.getDecision());
            assertEquals(verified, fresh.getVerifiedMojangUuid());
            assertFalse(fresh.isAutoLogin());
            assertTrue(fresh.isAutoRegisterUnknown());
            assertTrue(fresh.isOfflineWhitelist());
            if (dedicated) {
                assertTrue(keys.verifyJava(fresh.encode(), signatures.get(0), List.of(key)));
                assertFalse(keys.verifyJava(previous.encode(), signatures.get(0), List.of(key)));
            } else {
                assertTrue(IdentityClaim.verifySignature(fresh.encode(), signatures.get(0), key));
            }
            assertFalse(IdentityClaim.verifySignature(previous.encode(), signatures.get(0), key));
            previous = fresh;
        }
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        listener.refreshIdentityClaim(event);
        when(player.getUniqueId()).thenReturn(forwarded);
        sessions.clear();
        listener.refreshIdentityClaim(event);
        verify(player, times(2)).setGameProfileProperties(anyList());
    }

    private static List<String> values(List<Property> properties, String name) {
        return properties.stream().filter(property -> name.equals(property.getName())).map(Property::getValue).toList();
    }
}
