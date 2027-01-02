# Languages, logs and update checks

## Select a language

On classic platforms, set `language` in each server's `config.yml`. The proxy and backend can use different languages. FLP includes `en` and `zh`. For a custom language such as `ja`, save the UTF-8 file as `lang/messages/messages_ja.yml` in the plugin folder and set `language: ja`. Invalid codes fall back to English.

On Fabric, set `language` in `config/fastloginplus-fabric.yml`. To customize messages, edit `messages_en.yml` or `messages_zh.yml` in `config/fastloginplus-fabric/lang/messages/`. Fabric supports `en` and `zh`; other nonempty values trigger a warning and use English. Restart the backend to apply changes.

## Automatic migration

At startup, FLP moves `messages_*.yml` from the plugin folder into `lang/messages/` and `webui_*.json` into `lang/webui/` before creating defaults. This includes custom packs. Fabric moves only message files from `config/fastloginplus-fabric/`. Configuration files stay in place.

If both locations contain the same filename, FLP keeps both copies, logs a warning and uses the one under `lang/`. Compare the files and copy any translations you want to keep into the active file. If a move fails, FLP reads the old file when available and retries on the next startup.

## Missing and outdated messages

Language files carry `_messages-version`. Startup appends missing keys using the bundled selected language where available and English as fallback. Versioned migration can refresh recognizable old defaults or leaked English defaults without replacing genuinely customized values. Extra keys are retained and diagnosed, not silently deleted. Do not edit the version marker to suppress a migration.

Broken YAML is reported and bundled messages are used instead of disabling the whole plugin. This does not mean your broken custom file was repaired. Fix the syntax and restart. Configuration template refresh and language-file upgrades are different mechanisms; comments/order in language overrides are preserved rather than wholly regenerated.

Keep message keys and replacement tokens exactly as bundled. Classic rendering uses its color/multiline conventions; Fabric supports `&` color codes in player messages (logs stay plain). Do not assume every platform treats an empty value, multiline escape or token identically. Copy examples from that platform's generated/bundled file.

## Diagnostic logging

Set `debug: true` on the process being investigated and restart. Diagnostic messages appear at the plugin's normal log level; changing the logging framework's DEBUG threshold is not required. For proxy failures, collect both sides' logs over the same connection attempt.

On Bukkit, Folia, Velocity and BungeeCord, FLP hides player IPs and ports in connection logs by default, even with `debug: true`. To check IP forwarding, set `log-player-ip: true` on the relevant process and restart it. This setting does not hide source or ban addresses in the [panel audit log](../web-panel/security.md). The database, IP bans and the web panel still use the actual address. The server, proxy and other plugins may log addresses independently.

Turn diagnostics and address logging off after reproduction. Remove database passwords, forwarding secrets, proxy IDs and personal data before publishing logs/configs. Never publish generated auth credentials or an entire authentication database.

## Update checks

`check-update: true` enables background GitHub release checks. `update-check-interval: 24` is in **hours**. This does not download/install JARs or restart servers. Classic backends can notify operators; Fabric reports updates to its log. Network failure in the checker is not evidence that player authentication failed.

A development build may carry a different version label from the release build. Record the actual version, commit and build source when reporting a problem. See [reporting](reporting.md).
