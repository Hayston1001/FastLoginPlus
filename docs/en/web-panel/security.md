# Security and moderation

## Access control

- The panel has a single credential: the bearer token from `web.token`. There are no panel user accounts and no permission levels.
- The default bind address `127.0.0.1` keeps the panel on the local machine. Every holder of the token is an administrator of that side.
- The API allows 10 requests per second per IP address. Exceeding it answers `429` until the window clears.
- Responses set `X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff` and a same-origin content security policy. Cross-origin API access stays off unless `web.corsAllowedOrigins` lists origins deliberately.

## Remote access

Do not expose the panel's HTTP port directly to an untrusted network. Slow or incomplete requests can occupy its limited request workers, including before authentication, and make the panel unavailable. The API rate limit does not prevent this.

Keep `web.host` bound to `127.0.0.1` where possible. For remote access, use a VPN or an authenticated tunnel to reach the panel. Alternatively, use a TLS reverse proxy configured to buffer request bodies, limit connections and apply request-header and request-body read timeouts. Restrict direct access to the panel port so clients cannot bypass the proxy. A TLS proxy alone does not provide these protections. Never send the token over plain HTTP on an untrusted network.

## Trust boundaries

Panel actions run on the side that hosts the panel and use the same code paths as the equivalent in-game commands:

- Login-mode changes (premium/cracked) follow the standard toggle flow: on a proxy deployment the change goes through the proxy database and the proxy relay, exactly like `/flp premium` and `/flp cracked`. The panel never writes identity claims around the login verification.
- Record deletion only removes cracked records, like the delete command.
- Anti-bot bans act on the connection checks of that side (the proxy's pre-login checks on a proxy panel, the server's login checks on a standalone panel). The proxied backend does not re-check connections, so a proxy-side ban covers the whole network entry.

## Ban operations

The anti-bot page lists and manages the temporary IP bans behind FLP's connection limits.

- The list shows each ban's IP address, remaining time, reason and source (`Auto` for bans created by the rate limits, `Panel` for manual bans).
- A manual ban takes an IP address (literal, no host names), a duration in seconds (up to 30 days) and an optional note. Ban and unban both require a confirmation.
- Unban removes the entry regardless of its source, so a rate-limit ban can be lifted early from the panel.
- Requests that cannot take effect are refused instead of reported as success: a trusted address (`anti-bot.trusted-ips`) bypasses all checks, bans do nothing while `anti-bot.enabled` is `false`, and a full ban table rejects new entries.
- Bans are temporary and kept in memory: they expire with their duration and are cleared on restart. The panel is not a DDoS shield and replaces no network-level protection.
- Ban notes appear in the ban list and the server log. Keep them short and leave out secrets.

## Audit log

Look for `[WebUI]` in the log of the server or proxy running the panel. FLP records bans, unbans, player record deletions, token rotations and premium/cracked changes. Each successful change gets its own entry.

For a login mode change, `SUCCESS` confirms the change and `NOOP` means the player already had that mode. `FAILED` includes the reason. `PENDING` means the panel has no confirmation yet. If the panel times out and later receives a result, it logs that result separately.

- For the same source, action, target and failure reason, FLP logs the first failure immediately and summarizes repeats after 30 seconds. It groups HTTP errors by processing stage and exception type. If too many distinct groups accumulate, FLP counts additional failures together.
- Missing or invalid tokens (`401`) are counted in a separate 30-second summary showing up to 8 source addresses. Rate-limited requests (`429`) do not count as authentication failures. Stopping the panel flushes outstanding summaries.
- `source` is the IP address directly connected to the panel. Behind a reverse proxy, this is usually the proxy address. FLP ignores forwarded address headers. The panel logs source and ban addresses even when `log-player-ip` is off. Redact them before sharing logs.

