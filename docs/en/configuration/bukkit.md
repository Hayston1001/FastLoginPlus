# Bukkit and Folia configuration

On proxy backends, [identity claim secrets](identity-claim-secret.md) cover `identity-claim-secret` (default `false`) and `identity-claim-secret-directory` (default `"secrets"`).

File: `plugins/fastloginplus/config.yml` on Spigot, Paper and Folia. They share the same template and defaults. Stop the server to edit it, then restart. Behind a proxy, shared policies marked **standalone** are controlled on the proxy instead.

Folia account commands use the `fastloginplus.folia.command.*` permission prefix rather than the Bukkit prefix. See [commands and permissions](../accounts/commands.md).

## General and login

| Option | Default | Purpose |
| --- | --- | --- |
| `language` | `en` | Default message language. Use a [built-in language](../operations/languages.md) or a custom file |
| `use-client-language` | `false` | Use the [client language](../operations/languages.md) only for player messages when available. Early login messages and console update notifications use `language`. Startup and diagnostic logs stay in English. |
| `debug` | `false` | Enable diagnostic logs |
| `log-player-ip` | `false` | Include player IPs and ports in this server's FLP logs, including diagnostics. Set separately on the proxy. |
| `check-update` | `true` | Check for releases, without installing them |
| `update-check-interval` | `24` | Update interval in hours |
| `autoRegister` | `true` | Standalone: select eligible new names for premium verification, not a master registration switch |
| `autoLogin` | `true` | Standalone: allow eligible verified players to log in without a password |
| `auto-register-unknown` | `true` | Standalone: allow creating a local account for a verified Java player who lacks one |
| `premiumUuid` | `true` | Standalone: use the premium UUID; `false` uses the offline UUID. Back up player data before changing |
| `nameChangeCheck` | `true` | Standalone: check premium name changes and update FLP records, without moving player data |
| `secondAttemptCracked` | `false` | Standalone: allow a later password route after an eligible verification failure |
| `offline-whitelist` | `false` | Standalone: reject offline Java names unknown to FLP |
| `forwardSkin` | `true` | Standalone: provide verified players' skins and capes |
| `premium-warning` | `true` | Standalone: ask players to repeat self-binding commands for confirmation |
| `kick-toggle` | `true` | Disconnect after standalone switching for manual reconnect; also relevant to queued proxy-backend toggles |
| `respectIpLimit` | `false` | Honor AuthMe's registration limit per IP, including behind a proxy |
| `useProxyAgnosticResolver` | `true` | Standalone: omit the IP during session verification, useful for DNAT |
| `verifyClientKeys` | `false` | Standalone with ProtocolLib: check Java profile keys at login. FLP skips this check on servers running Minecraft 1.19.3 or later and for Bedrock players identified by local Floodgate. It does not replace premium verification |

## Connection limits

`anti-bot` applies only on standalone servers; configure it on the proxy when using one. Limits reject connections and do not replace a firewall.

| Option | Default | Purpose |
| --- | --- | --- |
| `anti-bot.enabled` | `true` | Enable connection limits |
| `anti-bot.connections` | `600` | Global connections per window |
| `anti-bot.expire` | `10` | Global window in minutes |
| `anti-bot.per-ip-connections` | `20` | Connections per IP in the long window |
| `anti-bot.per-ip-expire` | `5` | Per-IP long window in minutes |
| `anti-bot.burst-limit` | `10` | Connections per IP in the short window |
| `anti-bot.burst-window` | `10` | Short window in seconds |
| `anti-bot.ban-duration` | `5` | Temporary IP ban in minutes |
| `anti-bot.trusted-ips` | Empty | IP addresses bypassing all anti-bot checks, including temporary IP bans; bans are in-memory and cleared on restart |

## Mojang and Floodgate

| Option | Default | Purpose |
| --- | --- | --- |
| `mojang-retry-count` | `3` | Standalone: total attempts per request |
| `mojang-retry-delay` | `500` | Standalone: base retry delay in milliseconds |
| `ip-addresses` | Empty | Local outbound request addresses; on proxy backends only used for some Paper lookups |
| `mojang-request-limit` | `600` | Direct name lookups per 10 minutes, 0 to 600; 0 requires an HTTP proxy |
| `proxies` | Empty | HTTP proxies for Mojang requests, such as `host:port` |
| `autoLoginFloodgate` | `false` | Standalone: allow supported Floodgate automatic login |
| `autoRegisterFloodgate` | `false` | Standalone: allow Floodgate registration; automatic login must also be allowed |
| `allowFloodgateNameConflict` | `false` | Standalone: permit eligible unlinked Bedrock names to conflict with premium Java names |

`autoLoginFloodgate` and `autoRegisterFloodgate` accept `false`, `true`, `linked` or `no-conflict`; see [Geyser and Floodgate](../integrations/bedrock.md). Proxy backends receive Floodgate policy from the proxy. On a proxy backend, `ip-addresses`, `mojang-request-limit` and `proxies` only apply to relevant Paper lookup paths.

## FLP database

These settings control the standalone FLP list; proxy deployments use the proxy database. The authentication plugin has a separate account database.

| Option | Default | Purpose |
| --- | --- | --- |
| `driver` | `sqlite` | `sqlite` or `mysql`; uses the server-provided JDBC driver (Connector/J also connects to MariaDB) |
| `database` | `{pluginDir}/FastLogin.db` | SQLite file path, or MySQL database name |
| `table-prefix` | `''` | Selects a separate [FLP list table](database.md) without moving existing records |
| `host` | `127.0.0.1` | MySQL host |
| `port` | `3306` | MySQL port |
| `credentials-source` | `config` | [Database credentials](database.md): `config.yml` (`config`), `credentials.yml` (`file`) or environment variables (`env`) |
| `username` | `myUser` | Database username in `config` mode |
| `password` | `myPassword` | Database password in `config` mode. Keep it private. |
| `timeout` | `30` | Connection acquisition timeout in seconds |
| `lifetime` | `1800` | Maximum connection lifetime in seconds; 0 is unlimited, positive values below 300 are raised to 300 |
| `useSSL` | `true` | Use `sslMode` for MySQL/MariaDB. `false` disables TLS and ignores `sslMode`. |
| `sslMode` | `REQUIRED` | Require encryption without checking the server's identity. |
| `allowPublicKeyRetrieval` | `false` | Allow the driver to request the server's RSA public key during password authentication. |
| `ServerRSAPublicKeyFile` | Unset | Path to a trusted server public key on the FLP host. Takes precedence over retrieval. |

Back up and plan migration before changing databases; configuration changes do not migrate SQLite data. See [database configuration](database.md) for driver and connection details.
