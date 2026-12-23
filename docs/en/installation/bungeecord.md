# BungeeCord with Spigot/Paper/Folia

This guide covers a BungeeCord proxy with Spigot/Paper/Folia backends running an authentication plugin. For Fabric backends, see [Velocity with Fabric+EasyAuth](fabric.md).

## Before installing

- Check [Java and dependency requirements](../overview/requirements.md).
- Choose one [supported authentication plugin](../integrations/auth-plugins.md).
- Back up the world, player data, auth database and any existing FLP data. Decide whether players should keep their existing UUIDs before first login.

## Installation

Paths are relative to the proxy or backend root directory. On a new network, start BungeeCord and each backend once to generate their configuration files, then stop them. Edit existing YAML keys without duplicating sections.

{% stepper %}
{% step %}
### Install the plugins

Stop the proxy and backends and put these plugins in their respective `plugins/` folders:

| Plugin | Location |
| --- | --- |
| FLP **BungeeCord** edition | BungeeCord proxy |
| FLP **Bukkit** edition | Spigot/Paper authentication backends |
| FLP **Folia** edition | Folia authentication backends |
| Authentication plugin | Follow the plugin's installation instructions |

FLP does not need ProtocolLib in this setup.
{% endstep %}
{% step %}
### Configure BungeeCord

Open `config.yml` in the BungeeCord root directory and set these two top-level options:

```yaml
online_mode: false
ip_forward: true
```

`online_mode: false` lets FLP verify premium players as needed. `ip_forward: true` forwards player IP addresses and UUIDs to the backends.

In the same file, check each backend's `address` under `servers`. Use a `hostname:port` or `IP:port` the proxy can reach. The port should match `server-port` in that backend's `server.properties`. Under `listeners`, check that the first entry in `priorities` matches a name under `servers`.

To allow older clients without signed public keys to connect, check that `enforce_secure_profile` is `false` on the proxy.
{% endstep %}
{% step %}
### Enable BungeeCord forwarding on each backend

On each Spigot/Paper/Folia backend, set the following in `server.properties`:

```properties
online-mode=false
```

In the same backend's `spigot.yml`, set `bungeecord` to `true` under `settings`:

```yaml
settings:
  bungeecord: true
```

{% endstep %}
{% step %}
### Paper/Folia only: Set the proxy's online mode and disable Velocity forwarding

Skip this step on Spigot. On Paper and Folia, use the file your server generated.

**Paper and Folia with `config/paper-global.yml`:** Edit these options under `proxies`:

```yaml
proxies:
  bungee-cord:
    online-mode: false
  velocity:
    enabled: false
```

**Older Paper versions with `paper.yml` (such as 1.18.2):** Edit these options under `settings`:

```yaml
settings:
  bungee-online-mode: false
  velocity-support:
    enabled: false
```

The BungeeCord online mode here must match `online_mode` on the proxy. Keep `settings.bungeecord` set to `true` in `spigot.yml` even when the proxy runs in offline mode.
{% endstep %}
{% step %}
### Add the BungeeCord proxy ID to each authentication backend's allowlist

1. Keep the network closed to players. Start the proxy and backends once so FLP can generate its configuration files, then stop them. On first startup, the backends may report that `allowed-proxies.txt` contains no valid proxy IDs.
2. Open `config.yml` in the BungeeCord root directory. Find the top-level `stats` key and copy only the UUID after the colon. Keep the original value unchanged and private.
3. Open `plugins/FastLoginPlus/allowed-proxies.txt` on each authentication backend. Enter one trusted proxy UUID per line, without `stats:`, quotes or list markers.
4. If the file is missing, check that FLP loaded and that `settings.bungeecord` is `true` in `spigot.yml`. Restart the backend after changing the allowlist.
{% endstep %}
{% step %}
### Configure FLP on the proxy and start the network

1. Open `plugins/FastLoginPlus/config.yml` on the proxy and keep `verify-backend-messages: true`. If the proxy rejects backend messages, check that the allowlist UUID matches the proxy's `stats` value.
2. Review `premiumUuid`. The default is `true`; an existing offline server may need `false` to preserve its connection UUIDs. Read [UUIDs and player data](../accounts/uuid.md) before changing it.
3. Adjust `autoRegister`, `autoLogin`, `offline-whitelist` and `language` as needed. See [BungeeCord configuration](../configuration/bungeecord.md) for all options.
4. Start the backends. Once the authentication plugin and FLP have loaded, start BungeeCord.
{% endstep %}
{% endstepper %}

{% hint style="info" %}
Run [account commands](../accounts/commands.md) in game on a backend or from its console. The BungeeCord console does not support them.
{% endhint %}

## Verify

1. Check the proxy and backend startup logs for plugin loading errors. On each authentication backend, look for `Loaded` and `proxy IDs from allowed-proxies.txt`. Check that the number of loaded IDs matches the expected count and is greater than zero.
2. Connect through BungeeCord and test both premium login and password login with an existing account. Confirm that players cannot connect directly to the backend ports from the public internet.

See [BungeeCord IP forwarding](https://www.spigotmc.org/wiki/bungeecord-ip-forwarding/), [Paper global configuration](https://docs.papermc.io/paper/reference/global-configuration/) and [FLP troubleshooting](../operations/troubleshooting.md).
