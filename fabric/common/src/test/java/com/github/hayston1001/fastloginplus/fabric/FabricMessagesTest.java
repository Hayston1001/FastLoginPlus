/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.fabric;

import com.github.hayston1001.fastloginplus.fabric.shared.message.PlayerLanguages;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FabricMessagesTest {

    @Test
    void clientLanguageUpdatesOldDefaultsWithoutFillingPartialOverrides() throws Exception {
        Files.writeString(directory.resolve("messages_en.yml"), "authenticated: Server\n");
        String old = resource("/messages/archive/2/messages_zh.yml").get("delete-premium-denied");
        Files.writeString(directory.resolve("messages_zh.yml"), "_messages-version: 2\n"
                + "premium-requested: Custom\ndelete-premium-denied: \"" + old + "\"\n");
        var loaded = FabricMessages.languages("en", true, directory);
        assertEquals(bundled("zh").get("delete-premium-denied"), loaded.get("delete-premium-denied", "zh_CN"));
        assertEquals("Custom", loaded.get("premium-requested", "zh_CN"));
        assertEquals("Server", loaded.get("authenticated", "zh_CN"));
        Path migrated = directory.resolve("lang/messages/messages_zh.yml");
        assertEquals(3, Files.readAllLines(migrated).size());
        assertEquals("_messages-version: 3", Files.readAllLines(migrated).getFirst());
        byte[] upgraded = Files.readAllBytes(migrated);
        FabricMessages.languages("en", true, directory);
        assertArrayEquals(upgraded, Files.readAllBytes(migrated));
    }

    @Test
    void playerOverridesFallBackToTheServerBeforeEnglish() throws Exception {
        Files.writeString(directory.resolve("messages_en.yml"), "authenticated: 'Server'\n");
        Files.writeString(directory.resolve("messages_zh_TW.yml"), "premium-requested: 'Player'\n");
        var enabled = FabricMessages.languages("en", true, directory);
        assertEquals("Player", enabled.get("premium-requested", "ZH-hk"));
        assertEquals("Server", enabled.get("authenticated", "zh_TW"));
        assertEquals("Server", enabled.get("authenticated", null));
        assertEquals("Server", enabled.get("authenticated", "unknown"));
        assertEquals(bundled("en").get("premium-requested"),
                FabricMessages.languages("en", false, directory).get("premium-requested", "zh_CN"));
    }
    @Test
    void everyBuiltInLanguageWorksAsDefaultAndClientOverride() throws Exception {
        var languages = FabricMessages.languages("en", true, directory);
        var source = bundled("en");
        var tokens = java.util.regex.Pattern.compile("%[a-zA-Z]+%|\\{player}");
        for (String code : PlayerLanguages.BUILT_IN) {
            var translated = bundled(code);
            assertEquals(source.keySet(), translated.keySet(), code);
            assertEquals("3", translated.get("_messages-version"), code);
            assertTrue(translated.get("delete-premium-denied").contains("/flp cracked {player}"), code);
            assertTrue(translated.get("proxy-delete-premium-denied").contains("/flp cracked <"), code);
            assertFalse(translated.get("cracked-release-failed").contains("/flp cracked"), code);
            assertFalse(translated.get("cracked-save-failed").contains("/flp cracked"), code);
            assertEquals(translated, FabricMessages.load(code, directory), code);
            for (var entry : source.entrySet()) {
                String key = entry.getKey();
                assertEquals(tokens.matcher(entry.getValue()).results().map(r -> r.group()).sorted().toList(),
                        tokens.matcher(translated.get(key)).results().map(r -> r.group()).sorted().toList(),
                        code + ": " + key);
            }
            assertEquals(translated.get("authenticated"), languages.get("authenticated", code), code);
        }
        for (String code : new String[]{"zh-HK", "zh_mo", "zh_tw", "zh-Hant"}) {
            assertEquals(bundled("zh_TW").get("authenticated"), languages.get("authenticated", code));
        }
        assertEquals(bundled("zh").get("authenticated"), languages.get("authenticated", "zh_CN"));
        assertEquals(bundled("pt_BR").get("authenticated"), languages.get("authenticated", "pt-br"));
        assertEquals(source.get("authenticated"), languages.get("authenticated", "pt_PT"));
        assertEquals(bundled("es").get("authenticated"), languages.get("authenticated", "es_MX"));
    }

    @TempDir
    Path directory;

    @Test
    void startupReportsEffectiveLanguageAndTheSettingToChange() throws Exception {
        for (String requested : new String[]{"en", "EN", "zh", "ZH", "", null}) {
            String effective = "zh".equalsIgnoreCase(requested) ? "zh" : "en";
            org.slf4j.Logger logger = org.mockito.Mockito.mock(org.slf4j.Logger.class);
            Map<String, String> loaded = FabricMessages.loadAndReportLanguage(requested, directory, logger);
            assertEquals(bundled(effective).get("premium-requested"),
                    loaded.get("premium-requested"));
            org.mockito.Mockito.verify(logger).info("Fabric message language={} "
                    + "(set language in fastloginplus-fabric.yml; restart the backend to apply changes)",
                    effective);
            org.mockito.Mockito.verifyNoMoreInteractions(logger);
        }
    }

    @Test
    void invalidLanguageWarnsOnceAndLoadsEnglishMessages() throws Exception {
        org.slf4j.Logger logger = org.mockito.Mockito.mock(org.slf4j.Logger.class);
        Map<String, String> loaded = FabricMessages.loadAndReportLanguage("../it", directory, logger);
        assertEquals(bundled("en"), loaded);
        org.mockito.Mockito.verify(logger).warn(
                "Unknown Fabric message language='{}'; effective language={}", "../it", "en");
        org.mockito.Mockito.verify(logger).info("Fabric message language={} "
                + "(set language in fastloginplus-fabric.yml; restart the backend to apply changes)", "en");
        org.mockito.Mockito.verifyNoMoreInteractions(logger);
    }

    @Test
    void bundledConfigurationParsesWithUnchangedLocalDefaults() throws Exception {
        FlatYamlReader.Result configuration = FlatYamlReader.read(FabricConfig.templateLines());
        assertEquals(0, configuration.unsupportedLine());
        assertEquals(java.util.Set.of("language", "use-client-language", "allowed-proxy-ids", "debug",
                "identity-claim-secret", "identity-claim-secret-directory",
                "check-update", "update-check-interval"), configuration.values().keySet());
        assertEquals("en", configuration.values().get("language"));
        assertEquals("false", configuration.values().get("use-client-language"));
        assertEquals("", configuration.values().get("allowed-proxy-ids"));
    }

    @Test
    void bundledLanguagesHaveIdenticalKeysAndChineseIsUtf8() throws Exception {
        Map<String, String> english = bundled("en");
        Map<String, String> chinese = bundled("zh");
        assertEquals(english.keySet(), chinese.keySet());
        assertEquals("3", english.get("_messages-version"));
        assertEquals("3", chinese.get("_messages-version"));
        assertNotEquals(english.get("premium-requested"), chinese.get("premium-requested"));
        assertEquals(chinese.get("premium-requested"),
                FabricMessages.load("zh", directory).get("premium-requested"));
        assertNotEquals(english.get("binding-consent-required"),
                chinese.get("binding-consent-required"));
        assertEquals(chinese.get("binding-consent-required"),
                FabricMessages.load("zh", directory).get("binding-consent-required"));
        assertTrue(english.get("premium-policy-disabled")
                .contains("retained password does not enable unverified access"));
        assertNotEquals(english.get("premium-policy-disabled"),
                chinese.get("premium-policy-disabled"));
        assertEquals("你的玩家名已列入离线名单. 如果你拥有同名正版账号, 请在登录后执行 /flp premium 重新申请验证.",
                chinese.get("same-name-cracked-recorded"));
        assertTrue(english.get("same-name-cracked-recorded").contains("/flp premium"));
    }

    @Test
    void bedrockRefusalIsPresentAndHasNoPlaceholdersInBothLanguages() throws Exception {
        String english = bundled("en").get("bedrock-unsupported");
        String chinese = bundled("zh").get("bedrock-unsupported");
        assertTrue(english.contains("existing completed EasyAuth account"));
        assertTrue(english.contains("same Floodgate UUID"));
        assertTrue(english.contains("Linked accounts are not supported"));
        assertTrue(chinese.contains("已完成注册的 EasyAuth 账号"));
        assertTrue(chinese.contains("暂不支持关联账号"));
        for (String message : new String[]{english, chinese}) {
            assertTrue(!message.contains("{") && !message.contains("}") && !message.contains("%"));
        }
    }

    @Test
    void premiumRequestExplainsConfirmationReconnectAndDormantPasswordInBothLanguages() throws Exception {
        String english = bundled("en").get("premium-requested");
        String chinese = bundled("zh").get("premium-requested");
        assertTrue(english.contains("binding request was sent to the proxy."));
        assertTrue(chinese.contains("正版绑定申请已发送给代理."));
        assertTrue(english.contains("If a confirmation prompt appears, run /flp premium once more."));
        assertTrue(chinese.contains("若出现确认提示, 请再执行一次 /flp premium."));
        assertTrue(english.contains("Once approved, reconnect with your premium account to complete verification."));
        assertTrue(chinese.contains("申请通过后, 请使用正版账号重新连接以完成验证."));
        assertTrue(english.contains("requires the server to allow automatic login"));
        assertTrue(chinese.contains("服务器允许自动登录时才可免密登录"));
        assertTrue(english.contains("Your password is retained but not used while premium login is enabled."));
        assertTrue(chinese.contains("原密码会保留, 但启用正版登录期间不会使用."));
        assertFalse(english.contains("consent recorded"));
        assertFalse(chinese.contains("同意已记录"));
        for (String language : new String[]{"en", "zh"}) {
            assertFalse(bundled(language).containsKey("binding-queued"));
            assertFalse(bundled(language).containsKey("binding-complete"));
            for (String key : new String[]{"binding-account-saving", "binding-account-changed", "binding-checking",
                    "binding-name-unavailable", "binding-requested", "binding-window-unavailable",
                    "admin-premium-queued", "admin-premium-name-unavailable", "admin-premium-changed"}) {
                assertFalse(bundled(language).containsKey(key), key);
            }
        }
    }

    @Test
    void adminMessagesExplainTheRequestAndRemainReadableInBothLanguages() throws Exception {
        for (String language : new String[]{"en", "zh"}) {
            Map<String, String> messages = bundled(language);
            String key = "admin-premium-already";
            String value = messages.get(key);
            assertTrue(value != null && !value.isBlank(), key);
            assertFalse(value.contains("\n") || value.contains("\r"), key);
            assertFalse(value.matches(".*[\\uFF0C\\u3002\\uFF1B\\uFF1A\\uFF01\\uFF1F\\uFF08\\uFF09].*"), key);
            assertEquals(value, FabricMessages.load(language, directory).get(key));
            assertTrue(value.contains("{player}"), key);
            assertFalse(value.contains("{uuid}"), key);
            for (String removed : new String[]{"admin-premium-open", "admin-premium-requested",
                    "admin-cracked-requested", "admin-cracked-release-requested", "delete-requested"}) {
                assertFalse(messages.containsKey(removed), removed);
            }
            for (String commandKey : new String[]{"admin-command-permission", "admin-command-no-carrier"}) {
                String commandValue = messages.get(commandKey);
                assertTrue(commandValue != null && !commandValue.isBlank(), commandKey);
                assertFalse(commandValue.contains("{player}"), commandKey);
                assertFalse(commandValue.contains("{uuid}"), commandKey);
                assertEquals(commandValue, FabricMessages.load(language, directory).get(commandKey));
            }
        }
    }

    @Test
    void crackedAndDeleteMessagesKeepTheirScopeAndEnglishPunctuation() throws Exception {
        for (String language : new String[]{"en", "zh"}) {
            Map<String, String> messages = bundled(language);
            for (String key : new String[]{"cracked-requested", "cracked-release-confirm",
                    "cracked-release-requested", "cracked-release-failed",
                    "delete-premium-denied", "admin-command-permission",
                    "admin-command-no-carrier", "cracked-login-required", "cracked-save-failed"}) {
                String value = messages.get(key);
                assertTrue(value != null && !value.isBlank(), key);
                assertFalse(value.matches(".*[\uFF0C\u3002\uFF1B\uFF1A\uFF01\uFF1F\uFF08\uFF09].*"), key);
                assertEquals(value, FabricMessages.load(language, directory).get(key));
                assertEquals(java.util.Set.of("cracked-release-confirm", "delete-premium-denied").contains(key),
                        value.contains("{player}"));
            }
            String cracked = messages.get("cracked-requested");
            assertTrue(cracked.contains("reconnect manually") || cracked.contains("手动重连"));
            assertTrue(cracked.contains("password is retained") || cracked.contains("密码保留"));
            String confirm = messages.get("cracked-release-confirm");
            assertTrue(confirm.contains("same command again within 30 seconds") || confirm.contains("30 秒内再次执行相同命令"));
            assertTrue(confirm.contains("allow registration again") || confirm.contains("允许重新注册"));
            assertFalse(confirm.contains("UUID"));
            assertFalse(messages.containsKey("cracked-no-password"));
            String released = messages.get("cracked-release-requested");
            assertTrue(released.contains("/register"));
            assertTrue(released.contains("reconnect") || released.contains("重新连接"));
            assertFalse(released.contains("retained") || released.contains("保留"));
            String denied = messages.get("delete-premium-denied");
            assertTrue(denied.contains("second confirmation") || denied.contains("再次确认"));
            for (String removed : new String[]{"admin-cracked-requested",
                    "admin-cracked-release-requested", "delete-requested"}) {
                assertFalse(messages.containsKey(removed), removed);
            }
        }
    }

    @Test
    void emptyMessagesAreSilentAndMissingKeysFallBack() throws Exception {
        Files.writeString(directory.resolve("messages_en.yml"),
                "premium-requested: \"Custom message\"\n"
                        + "binding-login-required: \"\"\n"
                        + "binding-consent-required: \"\"\n",
                StandardCharsets.UTF_8);
        Map<String, String> messages = FabricMessages.load("en", directory);
        assertEquals("Custom message", messages.get("premium-requested"));
        assertEquals("", messages.get("binding-login-required"));
        assertEquals("", messages.get("binding-consent-required"));
        var delivered = new java.util.ArrayList<String>();
        for (String key : List.of("binding-login-required", "premium-requested")) {
            FabricMessages.send(component -> delivered.add(component.getString()),
                    net.minecraft.network.chat.Component.literal(messages.get(key)));
        }
        assertEquals(List.of("Custom message"), delivered);
        assertEquals(bundled("en").get("same-name-cracked-recorded"),
                messages.get("same-name-cracked-recorded"));
        assertEquals(bundled("en").get("premium-policy-disabled"),
                messages.get("premium-policy-disabled"));
        assertEquals(bundled("en").get("admin-premium-already"),
                messages.get("admin-premium-already"));
    }

    @Test
    void ampersandColorsBecomeStylesWhilePlainLogsAndSilentMessagesStayIntact() throws Exception {
        Files.writeString(directory.resolve("messages_en.yml"),
                "admin-command-permission: '&cRed &aGreen &lBold &nUnder &rPlain &x&f&1&2&3&4&5Hex {player}'\n"
                        + "authenticated: '&c'\n",
                StandardCharsets.UTF_8);
        Files.writeString(directory.resolve("messages_zh.yml"),
                "admin-command-permission: '&4深红 {player}'\n",
                StandardCharsets.UTF_8);
        var loaded = FabricMessages.languages("en", true, directory);

        Field field = FabricMessages.class.getDeclaredField("messages");
        field.setAccessible(true);
        Object previous = field.get(null);
        try {
            field.set(null, loaded);
            Component message = FabricMessages.text("admin-command-permission",
                    "{player}", "Steve&aLiteral");
            String plainText = message.getString();
            assertFalse(plainText.contains("§"), plainText);
            assertEquals("Red Green Bold Under Plain Hex Steve&aLiteral", plainText);
            assertTrue(plainText.contains("&aLiteral"));

            var siblings = message.getSiblings();
            assertEquals("Red ", siblings.get(0).getString());
            assertEquals(TextColor.RED, siblings.get(0).getStyle().getColor());
            assertEquals("Green ", siblings.get(1).getString());
            assertEquals(TextColor.GREEN, siblings.get(1).getStyle().getColor());
            assertTrue(siblings.get(2).getStyle().isBold());
            assertEquals(TextColor.GREEN, siblings.get(2).getStyle().getColor());
            assertTrue(siblings.get(3).getStyle().isUnderlined());
            assertTrue(siblings.get(4).getStyle().isEmpty());
            var hexPart = siblings.stream().filter(c -> c.getString().startsWith("Hex")).findFirst().orElseThrow();
            assertEquals(0xf12345, hexPart.getStyle().getColor().getValue());

            assertTrue(FabricMessages.plain("admin-command-permission").contains("&cRed"));

            ServerPlayer player = org.mockito.Mockito.mock(ServerPlayer.class);
            ClientInformation info = org.mockito.Mockito.mock(ClientInformation.class);
            org.mockito.Mockito.when(player.clientInformation()).thenReturn(info);
            org.mockito.Mockito.when(info.language()).thenReturn("zh_cn");
            Component localized = FabricMessages.forPlayer(player, "admin-command-permission",
                    "{player}", "小明");
            assertEquals("深红 小明", localized.getString());
            assertEquals(TextColor.DARK_RED, localized.getSiblings().get(0).getStyle().getColor());

            var delivered = new java.util.ArrayList<String>();
            FabricMessages.send(c -> delivered.add(c.getString()), FabricMessages.text("authenticated"));
            assertTrue(delivered.isEmpty());

            Component builtin = FabricMessages.text("cracked-login-required");
            assertTrue(builtin.getSiblings().isEmpty(), String.valueOf(builtin.getSiblings()));
            assertEquals(Style.EMPTY, builtin.getStyle());
        } finally {
            field.set(null, previous);
        }
    }

    @Test
    void exportsAllTemplatesAndSeedsNewDefaultWithoutOverwritingEdits() throws Exception {
        Path folder = directory.resolve("lang/messages");
        FabricMessages.languages("it", false, directory);
        for (String code : PlayerLanguages.BUILT_IN) {
            assertTrue(Files.isRegularFile(folder.resolve("messages_" + code + ".yml")));
        }
        Path custom = folder.resolve("messages_it.yml");
        assertArrayEquals(Files.readAllBytes(folder.resolve("messages_en.yml")), Files.readAllBytes(custom));
        Files.writeString(custom, "authenticated: Benvenuto\n");
        var loaded = FabricMessages.languages("it", false, directory);
        assertEquals("Benvenuto", loaded.get("authenticated", "zh_CN"));
        assertEquals(bundled("en").get("premium-requested"), loaded.get("premium-requested", null));
        byte[] edited = Files.readAllBytes(custom);
        FabricMessages.languages("it", false, directory);
        assertArrayEquals(edited, Files.readAllBytes(custom));
    }

    @Test
    void selectedAliasWinsOverExportedTemplateAndSilentDefaultsSurviveRestart() throws Exception {
        Files.writeString(directory.resolve("messages_pt-br.yml"), "authenticated: ''\npremium-requested: Alias\n");
        for (int i = 0; i < 2; i++) {
            var languages = FabricMessages.languages("pt-br", true, directory);
            assertEquals("", languages.get("authenticated", null));
            assertEquals("", languages.get("authenticated", "pt_BR"));
            assertEquals("Alias", languages.get("premium-requested", "pt_BR"));
        }
    }

    @Test
    void customPacksMatchRegionsAndLeavePartialTranslationsIntact() throws Exception {
        Files.writeString(directory.resolve("messages_it.yml"), "authenticated: Ciao\n");
        Files.writeString(directory.resolve("messages_it_IT.yml"), "authenticated: Salve\n");
        Files.writeString(directory.resolve("messages_zh-HK.yml"), "authenticated: HK\npremium-requested: ''\n");
        Files.writeString(directory.resolve("messages_es.yml"), "broken:\n  nested: invalid\n");
        Files.writeString(directory.resolve("messages_es_MX.yml"), "authenticated: Hola\n");
        Files.writeString(directory.resolve("messages_pt-br.yml"), "authenticated: Alias\n");
        Files.writeString(directory.resolve("messages_fr.yml"), "authenticated: Bonjour\n");
        var languages = FabricMessages.languages("fr", true, directory);
        assertEquals("Salve", languages.get("authenticated", "IT-it"));
        assertEquals("Ciao", languages.get("authenticated", "it_CH"));
        assertEquals("HK", languages.get("authenticated", "zh_hk"));
        assertEquals("", languages.get("premium-requested", "zh_hk"));
        assertEquals("Hola", languages.get("authenticated", "es_mx"));
        assertEquals("Bonjour", languages.get("authenticated", "es_es"));
        assertEquals("Alias", languages.get("authenticated", "PT_BR"));
        assertEquals(languages.get("premium-requested", null), languages.get("premium-requested", "it_it"));
        assertEquals("authenticated: Ciao\n", Files.readString(directory.resolve("lang/messages/messages_it.yml")));
    }

    @Test
    void invalidYamlFallsBackToBundledMessages() throws Exception {
        for (String language : new String[]{"en", "zh"}) {
            Path file = directory.resolve("messages_" + language + ".yml");
            byte[] invalid = "premium-requested:\n  nested: value\n".getBytes(StandardCharsets.UTF_8);
            Files.write(file, invalid);
            org.slf4j.Logger logger = org.mockito.Mockito.mock(org.slf4j.Logger.class);

            Map<String, String> loaded = FabricMessages.loadAndReportLanguage(language, directory, logger);

            assertFalse(Files.exists(file));
            file = directory.resolve("lang/messages").resolve(file.getFileName());
            assertEquals(bundled(language), loaded);
            assertArrayEquals(invalid, Files.readAllBytes(file));
            org.mockito.Mockito.verify(logger).error(
                    org.mockito.ArgumentMatchers.contains("Invalid Fabric message file"),
                    org.mockito.ArgumentMatchers.eq(file),
                    org.mockito.ArgumentMatchers.any(Throwable.class));
            org.mockito.Mockito.verify(logger).warn("Loaded bundled Fabric language fallback for {}", file);
        }
    }

    @Test
    void repeatedLoadsDiscardPreviousOverridesAndRejectNonStringMessages() throws Exception {
        Path file = directory.resolve("messages_zh.yml");
        org.slf4j.Logger logger = org.mockito.Mockito.mock(org.slf4j.Logger.class);
        Files.writeString(file, "custom: Previous override\n", StandardCharsets.UTF_8);
        Map<String, String> previous = FabricMessages.loadAndReportLanguage("zh", directory, logger);
        assertEquals("Previous override", previous.get("custom"));
        file = directory.resolve("lang/messages/messages_zh.yml");
        byte[] invalid = "partial: Must not leak\npremium-requested: [not, scalar]\n".getBytes(StandardCharsets.UTF_8);
        Files.write(file, invalid);

        Map<String, String> loaded = FabricMessages.loadAndReportLanguage("zh", directory, logger);

        assertEquals(bundled("zh"), loaded);
        assertFalse(loaded.containsKey("custom"));
        assertFalse(loaded.containsKey("partial"));
        assertArrayEquals(invalid, Files.readAllBytes(file));
    }

    @Test
    void unsupportedLanguageFallsBackToEnglish() {
        assertEquals(FabricMessages.load("en", directory), FabricMessages.load("unsupported", directory));
    }

    @Test
    void missingChineseOverrideKeyFallsBackToEnglish() throws Exception {
        Files.writeString(directory.resolve("messages_zh.yml"),
                "admin-premium-already: \"Selected translation\"\n", StandardCharsets.UTF_8);
        Map<String, String> messages = FabricMessages.load("zh", directory);
        assertEquals("Selected translation", messages.get("admin-premium-already"));
        assertEquals(bundled("en").get("binding-consent-required"),
                messages.get("binding-consent-required"));
        assertEquals(bundled("en").get("same-name-cracked-recorded"),
                messages.get("same-name-cracked-recorded"));
        assertEquals(bundled("en").get("premium-requested"), messages.get("premium-requested"));
    }

    @Test
    void versionTwoDefaultsRefreshWithoutOverwritingCustomMessages() throws Exception {
        var logger = org.mockito.Mockito.mock(org.slf4j.Logger.class);
        for (String code : PlayerLanguages.BUILT_IN) {
            String file = "messages_" + code + ".yml";
            String archive = "/messages/archive/2/" + file;
            var previous = resource(archive);
            var current = bundled(code);
            assertEquals("2", previous.get("_messages-version"), code);
            assertEquals(previous.keySet(), current.keySet(), code);
            try (var input = getClass().getResourceAsStream(archive)) {
                String original = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                Files.writeString(directory.resolve(file),
                        original.replaceFirst("(?m)^authenticated: .*", "authenticated: Custom"));
            }
            var upgraded = FabricMessages.loadAndReportLanguage(code, directory, logger);
            assertEquals("Custom", upgraded.get("authenticated"), code);
            for (String key : current.keySet()) {
                if (!"authenticated".equals(key)) {
                    assertEquals(current.get(key), upgraded.get(key), code + ": " + key);
                }
            }
            Path migrated = directory.resolve("lang/messages").resolve(file);
            assertTrue(Files.readAllLines(migrated).contains("_messages-version: 3"), code);
        }
    }

    @Test
    void versionOnePredatesProxyFeedbackMessages() throws Exception {
        for (String language : new String[]{"en", "zh"}) {
            Map<String, String> archived = resource(
                    "/messages/archive/1/messages_" + language + ".yml");
            assertEquals("1", archived.get("_messages-version"), language);
            var current = new java.util.HashSet<>(bundled(language).keySet());
            current.removeAll(FabricFeedbackReceiverTest.PROXY_KEYS);
            assertEquals(current, archived.keySet(), language);
        }
    }

    private Map<String, String> bundled(String language) throws Exception {
        return resource("/messages_" + language + ".yml");
    }

    private Map<String, String> resource(String path) throws Exception {
        try (var input = getClass().getResourceAsStream(path)) {
            assertTrue(input != null, "missing bundled language " + path);
            String text = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            FlatYamlReader.Result parsed = FlatYamlReader.read(text.lines().toList());
            assertEquals(0, parsed.unsupportedLine());
            Map<String, String> values = new LinkedHashMap<>();
            parsed.values().forEach((key, value) -> values.put(key, (String) value));
            return values;
        }
    }
}
