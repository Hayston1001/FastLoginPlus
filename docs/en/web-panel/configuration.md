# Configuration and token

The `web` section exists in both shipped templates (backend `config.yml` and proxy `config-proxy.yml`) with the same keys and defaults.

| Key | Default | Purpose |
| --- | --- | --- |
| `web.enabled` | `false` | Start the panel on this side. Ignored on a backend behind a proxy. Not supported yet on Folia. |
| `web.host` | `127.0.0.1` | Bind address. `127.0.0.1` = local access only, `0.0.0.0` = all IPv4 interfaces, `::` = all interfaces (IPv4+IPv6). A blank value falls back to `127.0.0.1` with a warning. |
| `web.port` | `8080` | HTTP port of the panel. |
| `web.token` | `''` | Access token, minimum 16 characters. Empty on first start: FLP generates one and saves it back to `config.yml`. |
| `web.lang` | `'en'` | Default [panel language](#panel-language). A language selected in the browser takes precedence. |
| `web.corsAllowedOrigins` | `[]` | Extra browser origins allowed to call the panel API cross-origin. Keep empty; the panel is a same-origin single-admin UI. |

Folia is not supported yet: the panel's toggle and kick actions depend on region-thread scheduling, which is not adapted yet. `web.enabled=true` on Folia only logs a warning and the panel does not start.

The panel serves plain HTTP. For remote access, keep the panel port protected and use a VPN, an authenticated tunnel or a properly configured TLS reverse proxy; see [Security and moderation](security.md).

## Panel language

The panel includes English (`en`), Simplified Chinese (`zh`), Traditional Chinese (`zh_TW`), Japanese (`ja`), Korean (`ko`), Spanish (`es`), Brazilian Portuguese (`pt_BR`), Russian (`ru`), German (`de`) and French (`fr`). `web.lang` controls the interface independently of `language` and `use-client-language`.

To add another language, copy `webui_en.json` in the FastLoginPlus folder on the server or proxy hosting the panel. Name the copy `webui_it_IT.json` for Italian, for example. Use letters, digits, `_` or `-` in the code. Translate the values and keep the keys and placeholders such as `{name}` intact. Anyone who can reach the login page can read these files, so keep secrets out of them.

Reload the login page or dashboard to see the new option. To make Italian the default, set `web.lang` to `it_IT` and restart the server or proxy. Missing entries use English. If a saved language is removed, the browser returns to the panel default on reload.

## The token

The token is the only credential: whoever holds it has full panel access (player lists, login-mode changes, record deletion, anti-bot bans, token rotation). It is sent as a bearer token on every API call.

- On the first start with `web.token` empty, FLP generates a 32-character token and writes it to `config.yml`. Read it there; it is not shown again.
- A manually set token must be at least 16 characters. A shorter value disables the panel with a warning.
- The token never appears in the panel after login, in API responses other than rotation, or in logs.

## Rotate the token

Rotating replaces the token in the panel header: **Rotate token** -> confirm -> the new token is shown once.

- The old token stops working immediately; other signed-in browser tabs are signed out on their next request. The tab that rotated keeps working.
- The new value is saved to `config.yml` before it takes effect. If the save fails, the request reports the failure and the old token stays valid.
- Save the new token before closing the dialog; the panel does not display it again. It remains readable in `config.yml`.
- Clearing `web.token` and restarting generates a fresh token as well.
