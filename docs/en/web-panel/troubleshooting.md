# Troubleshooting

The panel is optional: when it cannot start, FLP logs a warning and every other feature keeps working.

## The panel page does not open

| Check | What to do |
| --- | --- |
| `web.enabled` | Must be `true` on the side that should host the panel. |
| Java version | The panel needs Java 17+. On an older JVM it is skipped with a warning; update the host runtime to use it. |
| Platform | Folia is not supported yet: the panel's toggle and kick actions depend on region-thread scheduling, which is not adapted yet; `web.enabled=true` there only logs a warning. A backend behind a proxy is skipped on purpose; enable the panel on the proxy. |
| Player storage | Without a configured database the panel is skipped. Configure storage on that side first. |
| Token length | `web.token` must be empty (auto-generated) or at least 16 characters. A shorter value disables the panel. |
| Binding | `web.host` defaults to `127.0.0.1`: only the local machine can connect. Set it deliberately for remote access and open the firewall for `web.port`. |
| Port in use | Another process may hold `web.port`; change the port or free it. |

## Sign-in problems

| Symptom | Cause | Action |
| --- | --- | --- |
| "Invalid token" | Wrong token, or the token was rotated | Copy the current value from `web.token` in `config.yml`; a rotated token is dead immediately |
| Signed out unexpectedly | Another tab or an operator rotated the token | Sign in again with the current token from `config.yml` |
| "Too many attempts" | API rate limit (10 requests per second per IP) | Wait a moment and retry |

## Runtime errors in the panel

| Response | Meaning | Action |
| --- | --- | --- |
| `503` | Player storage is unavailable | Check the database; the panel retries on the next refresh |
| `500` on rotation | The new token could not be written to `config.yml` | The old token stays valid; fix file permissions and rotate again |
| `409` on rotation | A concurrent rotation already replaced the token | Sign in with the latest token |
| "Pending" toast on a toggle | The change is queued (proxy relay) and not yet confirmed | Refresh the page after a moment; the list shows the confirmed state |

## A banned address still connects

- Check `anti-bot.enabled`: bans do nothing while the anti-bot checks are off.
- Check `anti-bot.trusted-ips`: trusted addresses bypass every check, including bans.
- Bans live in memory and expire; a restart clears them.
- On a proxy deployment the panel must run on the proxy, where the connections are checked.
