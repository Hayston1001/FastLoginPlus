# Anti-bot and Mojang networking

## Connection limits

Configure connection limits on the standalone server or, in a proxy network, on the proxy. FLP does not apply them again on the proxied backend. They do not replace network-level flood protection.

| Option | Default | Unit / purpose |
| --- | --- | --- |
| `anti-bot.enabled` | `true` | Enable FLP connection checks |
| `anti-bot.connections` | `600` | Global connections in the window |
| `anti-bot.expire` | `10` | Global window, minutes |
| `anti-bot.per-ip-connections` | `20` | Per-IP long-window connections |
| `anti-bot.per-ip-expire` | `5` | Per-IP long window, minutes |
| `anti-bot.burst-limit` | `10` | Per-IP short-window connections |
| `anti-bot.burst-window` | `10` | Burst window, seconds |
| `anti-bot.ban-duration` | `5` | Temporary IP ban, minutes |
| `anti-bot.trusted-ips` | Empty | Explicit addresses bypassing all anti-bot checks, including temporary IP bans; bans are in-memory and cleared on restart |

When a limit is reached, FLP rejects the connection with the `kick-antibot` message. The old `anti-bot.action` option was removed; do not add it back to the configuration.

Invalid limits/durations are diagnosed and normalized; use positive sensible values rather than relying on fallback. Incorrect forwarded IPs can make every player share the proxy address and trigger limits. Check forwarding before raising limits or trusting the proxy's IP indiscriminately.

## Mojang requests

| Option | Default | Purpose |
| --- | --- | --- |
| `mojang-retry-count` | `3` | Total attempts, not three extra retries |
| `mojang-retry-delay` | `500` | Base delay in milliseconds; exponential backoff capped at 10 seconds |
| `mojang-request-limit` | `600` | Direct name requests per 10 minutes, clamped to `0..600` |
| `ip-addresses` | Empty | Configured local outbound addresses for requests; not arbitrary public IP impersonation |
| `proxies` | Empty | HTTP proxies for all outgoing HTTP/HTTPS requests made by this FLP instance |

On FLP's standalone path, retry settings cover name lookup and its session verification. On proxies they cover FLP name lookup, **not** the proxy software's native session handshake. Rate-limit errors are not blindly retried like transient I/O errors.

Backend retry settings do not control proxy requests. Some Paper compatibility paths can still use backend `ip-addresses` and `mojang-request-limit` settings.

## HTTP proxies

Set `proxies` separately on each server that runs FLP. Use HTTP proxies that support HTTPS tunnels (`CONNECT`). Replace the example addresses with your own:

```yaml
proxies:
  - '127.0.0.1:8080'
  - '127.0.0.1:8081'
```

FLP rotates through valid entries from the first request, including Mojang lookups, session checks performed by FLP and GitHub update checks. If a proxy fails or all entries are invalid, FLP never falls back to a direct connection. This can interrupt premium login. The list has no effect on database connections, other plugins or requests made by the server software itself.

With a nonempty list, FLP ignores `mojang-request-limit`. Leave `proxies` empty to keep the default network behavior. In that case, a direct lookup limit of `0` resets to `600`.

An unreachable or rate-limited lookup is not a cracked verdict. Check DNS, TLS, outbound rules and service availability. Disabling account protection or repeatedly reconnecting can make a rate-limit incident worse.
