# Set up the panel

The web management panel is an optional browser UI for player management and anti-bot moderation. It runs inside the plugin process and ships inside the platform plugin jar; there is no separate download.

## Requirements

| Requirement | Detail |
| --- | --- |
| Host runtime | Java 17 or newer. On an older JVM the panel is skipped with a warning; every other FLP feature keeps working. The Bukkit plugin itself still loads on Java 8. |
| Platform | Bukkit/Spigot/Paper (standalone), BungeeCord, Velocity. Folia is not supported yet: the panel's toggle and kick actions depend on region-thread scheduling, which is not adapted yet. On Folia `web.enabled=true` only logs a warning and the panel does not start. |
| Player storage | The panel reads the FLP player database. Without storage it is skipped (this is why backends behind a proxy do not run it). |
| Packaging | The panel is embedded in the plugin jar (Bukkit, BungeeCord and Velocity builds). Keep the plugin updated as usual; the panel version always matches the plugin. |

## Where the panel runs

The panel operates on the side it runs on: its player list, login-mode changes and anti-bot bans all belong to that side.

| Deployment | Panel location | What it manages |
| --- | --- | --- |
| Standalone server | The server itself | This server's players and its own anti-bot checks |
| Proxy network (Velocity/BungeeCord) | The proxy only | Players across all backends (proxy database) and the proxy's anti-bot checks |
| Backend behind a proxy | Not started | Enable `web.enabled` on the proxy instead; a backend skips the panel even when the option is set |

Folia is not supported yet (see [Requirements](#requirements)): the panel does not start there.

## Enable the panel

1. Open the plugin `config.yml` on the side that should host the panel.
2. Set `web.enabled` to `true`. Adjust `web.host`/`web.port` if needed (defaults: `127.0.0.1:8080`).
3. Leave `web.token` empty on the first start: FLP generates a token and writes it to `config.yml`. To set your own, use at least 16 characters; a shorter value disables the panel.
4. Restart the server and open `http://<host>:<port>` in a browser. Log in with the token from `config.yml`.

By default the panel listens on `127.0.0.1` (local access only). For remote access, read [Security and moderation](security.md) before changing `web.host` or exposing the panel.

Choose a language on the login page or in the dashboard header. The browser remembers your choice. See [Panel language](configuration.md#panel-language) to set the default or add a translation.
