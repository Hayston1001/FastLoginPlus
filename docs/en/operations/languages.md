# Languages, logs and update checks

## Select a language

Classic platforms use `language` in their own `config.yml`, loading `messages_<language>.yml` from that process's plugin folder. Built-in languages are `en` and `zh`. Custom codes such as `ja` are allowed with a matching UTF-8 file; invalid codes fall back to English. A proxy and backend can use different languages because each owns its own messages.

Fabric uses `language` in `config/fastloginplus-fabric.yml` and optional overrides in `config/fastloginplus-fabric/messages_en.yml` or `messages_zh.yml`. It supports `en`/`zh`; other nonempty selections warn and use English. Restart to apply changes.

## Use each player's Minecraft language

Set `use-client-language: true` on each proxy and backend that should follow the client, then restart those instances. The default is `false`: everyone receives messages in the configured `language`. Leave that setting in place as the server default.

Once the platform reports the language for this connection, subsequent FLP messages follow the recipient's settings. An administrator can receive an English reply while the affected player sees a Chinese reconnect prompt. Changing the client language affects future messages. FLP does not wait for settings during login. Early rejections, unavailable or unsupported languages and console output use the server default.

Classic platforms match a regional file first, then the base language. For example, `zh-TW` selects `messages_zh_TW.yml` if present, otherwise `messages_zh.yml` (Simplified Chinese). Case and `-` versus `_` do not affect matching. Fabric uses `zh` for Chinese regions and `en` for English regions. A missing message falls back to the server language, then bundled English. Keep existing color codes and placeholders.

This setting only affects FLP game messages. AuthMe, EasyAuth and the web panel have their own language settings.

## Missing and outdated messages

Language files carry `_messages-version`. Startup appends missing keys using the bundled selected language where available and English as fallback. Versioned migration can refresh recognizable old defaults or leaked English defaults without replacing genuinely customized values. Extra keys are retained and diagnosed, not silently deleted. Do not edit the version marker to suppress a migration.

Broken YAML is reported and bundled messages are used instead of disabling the whole plugin. This does not mean your broken custom file was repaired. Fix the syntax and restart. Configuration template refresh and language-file upgrades are different mechanisms; comments/order in language overrides are preserved rather than wholly regenerated.

Keep message keys and replacement tokens exactly as bundled. Classic rendering uses its color/multiline conventions; Fabric has its own string-to-component handling and flat YAML restrictions. Do not assume every platform treats an empty value, multiline escape or token identically. Copy examples from that platform's generated/bundled file.

## Diagnostic logging

Set `debug: true` on the process being investigated and restart. Diagnostic messages appear at the plugin's normal log level; changing the logging framework's DEBUG threshold is not required. For proxy failures, collect both sides' logs over the same connection attempt.

On Bukkit, Folia, Velocity and BungeeCord, FLP hides player IPs and ports by default, even with `debug: true`. To check IP forwarding, set `log-player-ip: true` on the relevant process and restart it. This only affects FLP logs. The database, IP bans and the web panel still use the actual address. The server, proxy and other plugins may log addresses independently.

Turn diagnostics and address logging off after reproduction. Remove database passwords, forwarding secrets, proxy IDs and personal data before publishing logs/configs. Never publish generated auth credentials or an entire authentication database.

## Update checks

`check-update: true` enables background GitHub release checks. `update-check-interval: 24` is in **hours**. This does not download/install JARs or restart servers. Classic backends can notify operators; Fabric reports updates to its log. Network failure in the checker is not evidence that player authentication failed.

A development build may carry a different version label from the release build. Record the actual version, commit and build source when reporting a problem. See [reporting](reporting.md).
