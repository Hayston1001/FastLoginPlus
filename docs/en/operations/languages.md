# Languages, logs and update checks

## Select a language

Each proxy and backend can have its own default language. Use a value from the second column, for example `language: zh_TW`. The third column shows examples of client language codes that match when `use-client-language` is enabled.

| Language | `language` value | Example client language codes |
| --- | --- | --- |
| English | `en` | `en_us`, `en_gb` |
| Simplified Chinese | `zh` | `zh_cn` |
| Traditional Chinese | `zh_TW` | `zh_tw`, `zh_hk` |
| Japanese | `ja` | `ja_jp` |
| Korean | `ko` | `ko_kr` |
| Spanish | `es` | `es_es`, `es_mx` |
| Brazilian Portuguese | `pt_BR` | `pt_br` |
| Russian | `ru` | `ru_ru` |
| German | `de` | `de_de` |
| French | `fr` | `fr_fr`, `fr_ca` |

For the full list of client language codes, see [Languages on the Minecraft Wiki](https://minecraft.wiki/w/Language#Languages). Use the Java Edition (JE) column under **Locale code** when adding a translation. For example, Italian clients report `it_it`. Classic platforms look for `messages_it_it.yml` first, then `messages_it.yml`.

Classic platforms read `language` from `config.yml` and `messages_<language>.yml` from the plugin folder. You can add a custom UTF-8 file such as `messages_it.yml` and set `language: it`. Invalid codes fall back to English.

Fabric reads `language` from `config/fastloginplus-fabric.yml`. To customize a built-in language, edit `config/fastloginplus-fabric/messages_<language>.yml` and restart. Unsupported nonempty values trigger a warning and select English.

## Use each player's Minecraft language

Set `use-client-language: true` on each proxy and backend that should follow the client, then restart those instances. The default is `false`: everyone receives messages in the configured `language`. Leave that setting in place as the server default.

Once the platform reports the language for this connection, subsequent FLP messages follow the recipient's settings. An in-game administrator can receive an English reply while the affected player sees a Chinese reconnect prompt. Changing the client language affects future messages.

Login proceeds without waiting for the client to report its language. Early rejection messages use the default set by `language`. Players also receive messages in that language while their client language is unavailable or if no translation file matches.

The exact region takes priority, followed by the base language. For example, `es_MX` uses `es`. Clients in `zh_TW`, `zh_HK` and `zh_MO` use Traditional Chinese unless a more specific file exists. Without a matching Traditional Chinese file, they use Simplified Chinese. Matching ignores case and treats `-` and `_` alike.

If a message is missing, FLP checks the server language, then bundled English. Keep color codes and placeholders when editing translations.

`web.lang` sets the default language of the web panel interface. AuthMe and EasyAuth use their own language settings.

## Which language does the console use?

FLP writes routine logs such as startup messages, diagnostics and exception reports in English. `use-client-language` affects only player messages and has no effect on console output.

The following console messages use the `language` setting of the current proxy or backend:

- **Command replies**: This applies to replies loaded from language files. On Bukkit and Folia, `/flp` usage instructions and unknown subcommand errors always appear in English for both players and the console.
- **Update notifications**: All platforms use `language` to announce new versions in the console, even when the notification appears as a warning.
- **Web panel audit entries**: Actions such as banning or unbanning an IP are logged in the `language` of the proxy or backend hosting the panel. Changing the panel interface language does not affect audit entries.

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
