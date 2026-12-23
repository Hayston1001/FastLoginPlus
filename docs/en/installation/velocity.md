# Velocity with Spigot/Paper/Folia

This guide covers Velocity with Spigot, Paper or Folia servers. For a Fabric backend, use the [Fabric guide](fabric.md).

## Before installing

- Check [Java and dependency requirements](../overview/requirements.md).
- Choose one [supported authentication plugin](../integrations/auth-plugins.md).
- Each Velocity proxy uses one forwarding mode for all backends. Prefer `modern` for Paper/Folia. If any backend runs plain Spigot, use `legacy`.
- Use a firewall to restrict backend ports to trusted Velocity proxies.
- Back up the world, player data, auth database and any existing FLP data. Decide whether players should keep their existing UUIDs before first login.

## Installation

Paths are relative to the proxy or backend root directory. On a new network, start Velocity and each backend once to generate their configuration files, then stop them. Keep the network closed to players during setup.

{% stepper %}
{% step %}
### Install the plugins

Stop the proxy and backends and put these plugins in their respective `plugins/` folders:

| Plugin | Location |
| --- | --- |
| FLP **Velocity** edition | Velocity proxy |
| FLP **Bukkit** edition | Spigot/Paper authentication backends |
| FLP **Folia** edition | Folia authentication backends |
| Authentication plugin | Follow the plugin's installation instructions |

FLP does not need ProtocolLib in this setup.
{% endstep %}
{% step %}
### Configure Velocity

Open `velocity.toml` in the proxy root directory and edit the top-level options. This example uses `modern`:

```toml
online-mode = false
player-info-forwarding-mode = "modern"
```

For `legacy` forwarding, change `player-info-forwarding-mode` to `"legacy"` and keep `online-mode = false`.

Under `[servers]`, check each backend's address and port. Make sure the names in the `try` list match the server names defined in that section.

Start Velocity once so FLP can generate its configuration files, then stop the proxy. For `modern` forwarding, open the file specified by `forwarding-secret-file` (default: `forwarding.secret`). You'll need its contents in the next step.
{% endstep %}
{% step %}
### Configure each backend

In `server.properties`, set:

```properties
online-mode=false
```

In `spigot.yml`, set `settings.bungeecord` to `false` for `modern` forwarding or `true` for `legacy` forwarding.
{% endstep %}
{% step %}
### Paper/Folia only: Configure forwarding

Skip this step on Spigot. Follow the instructions for the proxy's forwarding mode.

**For `modern` forwarding**, find `proxies.velocity` in `config/paper-global.yml`. Set `secret` to the contents of the proxy's forwarding secret file:

```yaml
proxies:
  velocity:
    enabled: true
    online-mode: false
    secret: "paste the forwarding secret here"
```

On older Paper versions that use `paper.yml` (such as 1.18.2), edit the same three options under `settings.velocity-support`.

**For `legacy` forwarding**, set both options in the row for your server's file to `false`:

| File | Disable Velocity forwarding | Set the proxy's online mode |
| --- | --- | --- |
| `config/paper-global.yml` | `proxies.velocity.enabled` | `proxies.bungee-cord.online-mode` |
| Older `paper.yml` | `settings.velocity-support.enabled` | `settings.bungee-online-mode` |
{% endstep %}
{% step %}
### Add the Velocity proxy ID to each authentication backend's allowlist

1. Start each backend once so FLP can generate its configuration files, then stop it. On first startup, the backend may report that `allowed-proxies.txt` contains no valid proxy IDs.
2. Copy the UUID from the proxy's `plugins/fastloginplus/proxyId.txt`.
3. Add the UUID to `plugins/FastLoginPlus/allowed-proxies.txt` on each authentication backend, one UUID per line. Restart the backend after changing the allowlist.

{% hint style="warning" %}
Keep the proxy ID and forwarding secret private. They are not interchangeable.
{% endhint %}
{% endstep %}
{% step %}
### Configure FLP on the proxy and start the network

1. Open `plugins/fastloginplus/config.yml` on the proxy and keep `verify-backend-messages: true`.
2. Review `premiumUuid`. The default is `true`; an existing offline server may need `false` to preserve its connection UUIDs. Read [UUIDs and player data](../accounts/uuid.md) before changing it.
3. Adjust `autoRegister`, `autoLogin`, `offline-whitelist` and `language` as needed. See [Velocity configuration](../configuration/velocity.md) for all options.
4. Start the backends. Once the authentication plugin and FLP have loaded, start Velocity.
{% endstep %}
{% endstepper %}

{% hint style="info" %}
Run [account commands](../accounts/commands.md) in game on a backend or from its console. The Velocity console does not support them.
{% endhint %}

## Verify

1. Check the proxy and backend startup logs for plugin loading errors. On each authentication backend, look for `proxy IDs from allowed-proxies.txt`. Check that the number of loaded IDs matches the expected count and is greater than zero.
2. Connect through Velocity and test both premium login and password login with an existing account. Confirm that players cannot connect directly to the backend ports from the public internet.

See [Velocity forwarding](https://docs.papermc.io/velocity/player-information-forwarding/), [network security](https://docs.papermc.io/velocity/security/) and [FLP troubleshooting](../operations/troubleshooting.md).
