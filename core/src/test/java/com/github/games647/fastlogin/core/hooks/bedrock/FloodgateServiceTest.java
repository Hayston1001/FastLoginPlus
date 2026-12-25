/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 games647 and contributors
 * Copyright (c) 2026 Hayston1001
 */
package com.github.games647.fastlogin.core.hooks.bedrock;

import com.github.games647.craftapi.model.Profile;
import com.github.games647.craftapi.resolver.MojangResolver;
import com.github.games647.craftapi.resolver.RateLimitException;
import com.github.games647.fastlogin.core.shared.FastLoginCore;
import com.github.games647.fastlogin.core.shared.FloodgateState;
import com.github.games647.fastlogin.core.shared.LoginSource;
import com.github.games647.fastlogin.core.shared.PlatformPlugin;
import com.github.games647.fastlogin.core.storage.StoredProfile;
import com.google.common.base.Ticker;
import net.md_5.bungee.config.Configuration;
import org.geysermc.floodgate.api.FloodgateApi;
import org.geysermc.floodgate.api.player.FloodgatePlayer;
import org.geysermc.floodgate.util.LinkedPlayer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FloodgateServiceTest {

    private FloodgateApi floodgateApi;
    private FastLoginCore<Object, Object, PlatformPlugin<Object>> core;
    private FloodgateService service;
    private MojangResolver resolver;
    private Configuration config;
    private PlatformPlugin<Object> plugin;
    private LoginSource source;
    private Logger logger;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        floodgateApi = mock(FloodgateApi.class);
        core = mock(FastLoginCore.class);
        resolver = mock(MojangResolver.class);
        config = mock(Configuration.class);
        plugin = mock(PlatformPlugin.class);
        source = mock(LoginSource.class);
        logger = mock(Logger.class);

        when(core.getConfig()).thenReturn(config);
        doReturn(plugin).when(core).getPlugin();
        when(core.getResolver()).thenReturn(resolver);
        when(plugin.getLog()).thenReturn(logger);

        // default: allowFloodgateNameConflict = "false"
        when(config.get("allowFloodgateNameConflict")).thenReturn("false");

        service = new FloodgateService(floodgateApi, core);
    }

    // --- isValidFloodgateConfigString ---

    @Test
    void validConfigTrueShouldReturnTrue() {
        when(config.get("autoLoginFloodgate")).thenReturn("true");
        assertTrue(service.isValidFloodgateConfigString("autoLoginFloodgate"));
    }

    @Test
    void validConfigFalseShouldReturnTrue() {
        when(config.get("autoLoginFloodgate")).thenReturn("false");
        assertTrue(service.isValidFloodgateConfigString("autoLoginFloodgate"));
    }

    @Test
    void validConfigLinkedShouldReturnTrue() {
        when(config.get("autoLoginFloodgate")).thenReturn("linked");
        assertTrue(service.isValidFloodgateConfigString("autoLoginFloodgate"));
    }

    @Test
    void validConfigNoConflictShouldReturnTrue() {
        when(config.get("autoLoginFloodgate")).thenReturn("no-conflict");
        assertTrue(service.isValidFloodgateConfigString("autoLoginFloodgate"));
    }

    @Test
    void invalidConfigValueShouldReturnFalse() {
        when(config.get("autoLoginFloodgate")).thenReturn("maybe");
        assertFalse(service.isValidFloodgateConfigString("autoLoginFloodgate"));
    }

    @Test
    void invalidConfigValueLogsKeySpecificError() {
        when(config.get("autoLoginFloodgate")).thenReturn("Maybe");
        assertFalse(service.isValidFloodgateConfigString("autoLoginFloodgate"));
        verify(logger).error("Invalid config.yml value '{}' for {}: expected {}",
                "Maybe", "autoLoginFloodgate", "true, false, linked or no-conflict");

        when(config.get("allowFloodgateNameConflict")).thenReturn("sometimes");
        assertFalse(service.isValidFloodgateConfigString("allowFloodgateNameConflict"));
        verify(logger).error("Invalid config.yml value '{}' for {}: expected {}",
                "sometimes", "allowFloodgateNameConflict", "true or false");
    }

    // --- isUsernameForbidden ---

    @Test
    void usernameWithPrefixShouldBeForbidden() {
        when(floodgateApi.getPlayerPrefix()).thenReturn(".");
        assertTrue(service.isUsernameForbidden(makeProfile(".Steve")));
    }

    @Test
    void usernameWithoutPrefixShouldNotBeForbidden() {
        when(floodgateApi.getPlayerPrefix()).thenReturn(".");
        assertFalse(service.isUsernameForbidden(makeProfile("Steve")));
    }

    @Test
    void emptyPrefixShouldNotForbidAnyName() {
        when(floodgateApi.getPlayerPrefix()).thenReturn("");
        assertFalse(service.isUsernameForbidden(makeProfile(".Steve")));
    }

    // --- performChecks ---

    @Test
    void performChecksShouldReturnTrueForBedrockPlayer() {
        FloodgatePlayer fgPlayer = mockFloodgatePlayer("BedrockUser");
        when(floodgateApi.getPlayers()).thenReturn(Collections.singletonList(fgPlayer));

        assertTrue(service.performChecks("BedrockUser", source));
    }

    @Test
    void performChecksShouldKickOnNameConflictWhenNotAllowed() throws Exception {
        FloodgatePlayer fgPlayer = mockFloodgatePlayer("ConflictUser");
        when(floodgateApi.getPlayers()).thenReturn(Collections.singletonList(fgPlayer));

        Profile premiumProfile = new Profile(UUID.randomUUID(), "ConflictUser");
        when(resolver.findProfile("ConflictUser")).thenReturn(Optional.of(premiumProfile));

        boolean result = service.performChecks("ConflictUser", source);

        assertTrue(result);
        verify(source).kick(anyString());
    }

    @Test
    void performChecksShouldSkipConflictCheckWhenAllowed() throws Exception {
        when(config.get("allowFloodgateNameConflict")).thenReturn("true");
        service = new FloodgateService(floodgateApi, core);

        FloodgatePlayer fgPlayer = mockFloodgatePlayer("NoCheck");
        when(floodgateApi.getPlayers()).thenReturn(Collections.singletonList(fgPlayer));

        assertTrue(service.performChecks("NoCheck", source));
        // should NOT attempt to resolve profile since check was skipped
        verify(resolver, never()).findProfile("NoCheck");
    }

    @Test
    void performChecksShouldKickOnIoException() throws Exception {
        FloodgatePlayer fgPlayer = mockFloodgatePlayer("IoError");
        when(floodgateApi.getPlayers()).thenReturn(Collections.singletonList(fgPlayer));
        when(resolver.findProfile("IoError")).thenThrow(new IOException("network error"));

        service.performChecks("IoError", source);

        verify(source).kick(anyString());
    }

    @Test
    void performChecksShouldKickOnRateLimit() throws Exception {
        FloodgatePlayer fgPlayer = mockFloodgatePlayer("RateLimited");
        when(floodgateApi.getPlayers()).thenReturn(Collections.singletonList(fgPlayer));
        when(resolver.findProfile("RateLimited")).thenThrow(new RateLimitException());

        service.performChecks("RateLimited", source);

        verify(source).kick(anyString());
    }

    @Test
    void performChecksShouldNotKickWhenNameDoesNotConflict() throws Exception {
        FloodgatePlayer fgPlayer = mockFloodgatePlayer("UniqueName");
        when(floodgateApi.getPlayers()).thenReturn(Collections.singletonList(fgPlayer));
        when(resolver.findProfile("UniqueName")).thenReturn(Optional.empty());

        assertTrue(service.performChecks("UniqueName", source));
        verify(source, never()).kick(anyString());
    }

    @Test
    void prefixedBedrockNameSkipsMojangLookup() throws Exception {
        FloodgatePlayer fgPlayer = mockFloodgatePlayer(".Steve");
        when(floodgateApi.getPlayers()).thenReturn(Collections.singletonList(fgPlayer));

        assertTrue(service.performChecks(".Steve", source));

        // A prefixed name cannot be a Mojang account, so no request is sent.
        verify(resolver, never()).findProfile(anyString());
        verify(source, never()).kick(anyString());
    }

    @Test
    void linkedPlayerSkipsConflictCheckEvenWhenConflictsAreDisallowed() throws Exception {
        FloodgatePlayer fgPlayer = mock(FloodgatePlayer.class);
        when(fgPlayer.getCorrectUsername()).thenReturn("hayston0610");
        when(fgPlayer.getLinkedPlayer()).thenReturn(mock(LinkedPlayer.class));

        service.enforceNameConflict(fgPlayer, source);

        // The linked player legitimately uses this Java name; only unlinked names are checked.
        verify(resolver, never()).findProfile(anyString());
        verify(source, never()).kick(anyString());
    }

    // --- getBedrockPlayer ---

    @Test
    void getBedrockPlayerByNameShouldFindMatchingPlayer() {
        FloodgatePlayer alice = mockFloodgatePlayer("Alice");
        FloodgatePlayer bob = mockFloodgatePlayer("Bob");
        when(floodgateApi.getPlayers()).thenReturn(Arrays.asList(alice, bob));

        assertTrue(service.isBedrockConnection("Alice"));
        assertTrue(service.isBedrockConnection("Bob"));
        assertFalse(service.isBedrockConnection("Charlie"));
    }

    @Test
    void getBedrockPlayerByUuidShouldDelegate() {
        UUID uuid = UUID.randomUUID();
        FloodgatePlayer fgPlayer = mock(FloodgatePlayer.class);
        when(floodgateApi.getPlayer(uuid)).thenReturn(fgPlayer);

        assertTrue(service.isBedrockPlayer(uuid));
    }

    @Test
    void getBedrockPlayerByUuidShouldReturnFalseWhenNull() {
        UUID uuid = UUID.randomUUID();
        when(floodgateApi.getPlayer(uuid)).thenReturn(null);

        assertFalse(service.isBedrockPlayer(uuid));
    }

    // --- helpers ---

    @Test
    void pendingLoginMarkerCannotFollowAReplacementConnectionOrAnotherName() {
        FloodgatePlayer oldConnection = mockFloodgatePlayer("Bedrock");
        FloodgatePlayer replacement = mockFloodgatePlayer("Bedrock");
        service.rememberPreLoginRequest(oldConnection, "Bedrock");

        assertTrue(service.hasPreLoginRequest(oldConnection, "Bedrock"));
        assertFalse(service.hasPreLoginRequest(replacement, "Bedrock"));
        assertFalse(service.hasPreLoginRequest(oldConnection, "AnotherName"));
    }

    @Test
    void pendingLoginMarkerExpiresWithAuthMesQueueLifetime() {
        AtomicLong nanos = new AtomicLong();
        service = new FloodgateService(floodgateApi, core, new Ticker() {
            @Override
            public long read() {
                return nanos.get();
            }
        });
        FloodgatePlayer connection = mockFloodgatePlayer("Bedrock");
        service.rememberPreLoginRequest(connection, "Bedrock");
        nanos.set(TimeUnit.SECONDS.toNanos(14));
        assertTrue(service.hasPreLoginRequest(connection, "Bedrock"));
        nanos.set(TimeUnit.SECONDS.toNanos(15));
        assertFalse(service.hasPreLoginRequest(connection, "Bedrock"));
    }

    private FloodgatePlayer mockFloodgatePlayer(String name) {
        FloodgatePlayer player = mock(FloodgatePlayer.class);
        when(player.getCorrectUsername()).thenReturn(name);
        // getLinkedPlayer() returns null by default (Mockito), which means unlinked
        return player;
    }

    private StoredProfile makeProfile(String name) {
        return new StoredProfile(UUID.randomUUID(), name, false, FloodgateState.FALSE, "127.0.0.1");
    }
}
