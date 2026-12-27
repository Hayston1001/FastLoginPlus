/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.bungee.listener;

import com.github.games647.fastlogin.bungee.BungeeLoginSession;
import com.github.games647.fastlogin.bungee.FastLoginBungee;
import com.github.games647.fastlogin.core.hooks.bedrock.FloodgateService;
import com.github.games647.fastlogin.core.shared.FastLoginCore;
import com.github.games647.fastlogin.core.storage.StoredProfile;
import com.github.games647.fastlogin.protocol.BedrockClaim;
import com.github.games647.fastlogin.protocol.IdentityClaim;
import net.md_5.bungee.api.ProxyServer;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.event.LoginEvent;
import net.md_5.bungee.api.event.ServerConnectEvent;
import net.md_5.bungee.config.Configuration;
import net.md_5.bungee.connection.InitialHandler;
import net.md_5.bungee.connection.LoginResult;
import net.md_5.bungee.protocol.Property;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.slf4j.Logger;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class IdentityRefreshTest {
    private static final String NAME = "TestUser";
    private final UUID proxyId = UUID.randomUUID();
    private final UUID premium = UUID.randomUUID();
    private final UUID offline = UUID.nameUUIDFromBytes(("OfflinePlayer:" + NAME).getBytes(StandardCharsets.UTF_8));
    private final FastLoginBungee plugin = mock(FastLoginBungee.class);
    private final InitialHandler connection = mock(InitialHandler.class);
    private final ServerConnectEvent event = mock(ServerConnectEvent.class);
    private final Configuration policy = new Configuration();
    private final Property skin = new Property("textures", "custom");
    private MockedStatic<ProxyServer> globals;
    private ConnectListener listener;
    private LoginResult profile;

    @BeforeEach
    @SuppressWarnings({"rawtypes", "unchecked"})
    void setup() {
        globals = mockStatic(ProxyServer.class);
        ProxyServer proxy = mock(ProxyServer.class, RETURNS_DEEP_STUBS);
        globals.when(ProxyServer::getInstance).thenReturn(proxy);
        when(proxy.getConfig().getUuid()).thenReturn(proxyId.toString());
        FastLoginCore core = mock(FastLoginCore.class);
        when(plugin.getCore()).thenReturn(core);
        when(plugin.getLog()).thenReturn(mock(Logger.class));
        when(plugin.getSession()).thenReturn(new ConcurrentHashMap<>());
        when(core.getConfig()).thenReturn(policy);
        ProxiedPlayer player = mock(ProxiedPlayer.class);
        when(event.getPlayer()).thenReturn(player);
        when(player.getPendingConnection()).thenReturn(connection);
        listener = new ConnectListener(plugin, null);
    }

    @AfterEach
    void close() {
        globals.close();
    }

    private void login(boolean online, boolean premiumUuid) throws Throwable {
        policy.set("premiumUuid", premiumUuid);
        policy.set("forwardSkin", true);
        policy.set("autoLogin", true);
        UUID id = online ? premium : offline;
        ConnectListener.UNIQUE_ID_SETTER.invoke(connection, id);
        when(connection.getUniqueId()).thenCallRealMethod();
        when(connection.getName()).thenReturn(NAME);
        when(connection.isOnlineMode()).thenReturn(online);
        profile = new LoginResult(id.toString().replace("-", ""), NAME, new Property[0]);
        var field = InitialHandler.class.getDeclaredField("loginProfile");
        field.setAccessible(true);
        field.set(connection, profile);
        when(connection.getLoginProfile()).thenReturn(profile);
        StoredProfile stored = mock(StoredProfile.class);
        BungeeLoginSession session = new BungeeLoginSession(NAME, true, stored);
        session.markProfileSavedBeforeAdmission(stored);
        session.setIdentityDecision(online ? IdentityClaim.Decision.PREMIUM_VERIFIED : IdentityClaim.Decision.OFFLINE);
        plugin.getSession().put(connection, session);
        listener.onLogin(new LoginEvent(connection, (result, error) -> {}));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void dedicatedSignaturesOnLoginAndSwitch(boolean online,
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path base) throws Throwable {
        var keys = com.github.games647.fastlogin.protocol.ClaimKeys.proxy(base, "keys", proxyId, ignored -> { });
        when(plugin.getCore().getClaimKeys()).thenReturn(keys);
        login(online, true);
        for (int i = 0; i < 2; i++) {
            String value = values(IdentityClaim.PROPERTY_NAME).get(0);
            String signature = values(IdentityClaim.SIGNATURE_PROPERTY_NAME).get(0);
            assertTrue(keys.verifyJava(value, signature, List.of(proxyId)));
            assertFalse(IdentityClaim.verifySignature(value, signature, proxyId));
            listener.refreshIdentityClaim(event);
            assertNotEquals(value, values(IdentityClaim.PROPERTY_NAME).get(0));
        }
    }

    @ParameterizedTest
    @CsvSource({"true,true", "false,true", "true,false", "false,false"})
    void restoresAfterSkinReplacementAndReissuesOnEverySwitch(boolean online, boolean premiumUuid) throws Throwable {
        login(online, premiumUuid);
        UUID forwarded = online && premiumUuid ? premium : offline;
        IdentityClaim previous = readClaim(forwarded);
        policy.set("autoLogin", false);
        profile.setProperties(new Property[]{skin});
        for (int i = 0; i < 3; i++) {
            if (i == 2) {
                profile.setProperties(new Property[]{skin, new Property(IdentityClaim.PROPERTY_NAME, "bad"),
                        new Property(IdentityClaim.PROPERTY_NAME, "duplicate"),
                        new Property(IdentityClaim.SIGNATURE_PROPERTY_NAME, "bad"),
                        new Property(IdentityClaim.SIGNATURE_PROPERTY_NAME, "duplicate"),
                        new Property("flp_premium_uuid", UUID.randomUUID().toString())});
            }
            long beforeConnect = System.currentTimeMillis();
            listener.refreshBedrockClaim(event);
            listener.refreshIdentityClaim(event);
            IdentityClaim claim = readClaim(forwarded);
            assertEquals(previous.getDecision(), claim.getDecision());
            assertEquals(online ? premium : null, claim.getVerifiedMojangUuid());
            assertTrue(claim.isAutoLogin());
            assertNotEquals(previous.getNonce(), claim.getNonce());
            assertTrue(claim.getIssuedAt() >= beforeConnect && claim.getIssuedAt() <= System.currentTimeMillis());
            assertFalse(IdentityClaim.verifySignature(previous.encode(),
                    values(IdentityClaim.SIGNATURE_PROPERTY_NAME).get(0), proxyId));
            List<String> proof = online && !premiumUuid ? List.of(premium.toString()) : List.of();
            assertEquals(proof, values("flp_premium_uuid"));
            assertSame(skin, profile.getProperties()[0]);
            previous = claim;
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"cancel", "disconnect", "name", "uuid", "mode", "bedrock", "floodgate"})
    void skipsCancelledOrUnrelatedConnections(String reason) throws Throwable {
        login(false, false);
        switch (reason) {
            case "cancel" -> when(event.isCancelled()).thenReturn(true);
            case "disconnect" -> plugin.getSession().clear();
            case "name" -> when(connection.getName()).thenReturn("Other");
            case "uuid" -> when(connection.getUniqueId()).thenReturn(premium);
            case "mode" -> when(connection.isOnlineMode()).thenReturn(true);
            case "bedrock" -> plugin.getSession().get(connection).setBedrockVerified(true);
            case "floodgate" -> {
                FloodgateService floodgate = mock(FloodgateService.class);
                when(plugin.getFloodgateService()).thenReturn(floodgate);
                when(floodgate.isBedrockPlayer(offline)).thenReturn(true);
            }
            default -> fail(reason);
        }
        Property[] untouched = {skin, new Property(BedrockClaim.PROPERTY_NAME, "bedrock")};
        profile.setProperties(untouched);
        listener.refreshIdentityClaim(event);
        assertSame(untouched, profile.getProperties());
    }

    @Test
    void retriesAfterEarlySigningFailure() throws Throwable {
        when(ProxyServer.getInstance().getConfig().getUuid()).thenReturn("invalid", proxyId.toString());
        login(false, true);
        assertTrue(values(IdentityClaim.PROPERTY_NAME).isEmpty());
        listener.refreshIdentityClaim(event);
        assertEquals(IdentityClaim.Decision.OFFLINE, readClaim(offline).getDecision());
    }

    private IdentityClaim readClaim(UUID forwarded) {
        List<String> claims = values(IdentityClaim.PROPERTY_NAME);
        List<String> signatures = values(IdentityClaim.SIGNATURE_PROPERTY_NAME);
        assertEquals(1, claims.size());
        assertEquals(1, signatures.size());
        assertTrue(IdentityClaim.verifySignature(claims.get(0), signatures.get(0), proxyId));
        return IdentityClaim.parseExactlyOne(claims, NAME, forwarded);
    }

    private List<String> values(String name) {
        return Arrays.stream(profile.getProperties()).filter(p -> name.equals(p.getName()))
                .map(Property::getValue).toList();
    }
}
