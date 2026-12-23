# Velocity with Fabric+EasyAuth

Install FLP on Velocity and the Fabric server. Java clients do not need the mod. The backend requires EasyAuth and Velocity modern forwarding through FabricProxy-Lite. Standalone Fabric and BungeeCord forwarding are unsupported.

## Before installing

- Use Java 25 and a compatible Fabric API on the Fabric backend. See [Java and dependency requirements](../overview/requirements.md).
- Choose the FLP and [EasyAuth](../integrations/auth-plugins.md) versions listed for your backend below. Install only one FLP JAR per backend.
- Use a firewall to restrict backend ports to trusted Velocity proxies.
- Back up the world, player data, auth database and any existing FLP data. Decide whether players should keep their existing UUIDs before first login.

| Minecraft | FLP file suffix | Minimum Fabric Loader | FabricProxy-Lite | EasyAuth |
| --- | --- | --- | --- | --- |
| 26.2 | `-fabric-26.2.jar` | 0.19.3 | Compatible build | 3.4.x (reference: 3.4.4) |
| 26.3 (FLP beta) | `-fabric-26.3.jar` | 0.20.1 | >=2.12.0 | 3.5.3 |
| 26.4 (FLP beta) | `-fabric-26.4.jar` | 0.20.1 | >=2.13.0 | 3.5.3 |

## Installation

Paths are relative to the proxy or backend root directory. On a new network, start Velocity and Fabric once to generate their configuration files, then stop them. Keep the network closed to players during setup.

{% stepper %}
{% step %}
### Install plugins and mods

Stop the proxy and backend, then install:

| Plugin | Location |
| --- | --- |
| FLP **Velocity** edition | Velocity proxy's `plugins/` |
| FLP **Fabric** edition | Fabric backend's `mods/` |
| Fabric API, FabricProxy-Lite and EasyAuth | Fabric backend's `mods/` |

{% hint style="warning" %}
Do not install FabricProxy and FabricProxy-Lite together.
{% endhint %}
{% endstep %}
{% step %}
### Configure Velocity

Open `velocity.toml` in the proxy root directory and set these top-level options:

```toml
online-mode = false
player-info-forwarding-mode = "modern"
```

Under `[servers]`, check the Fabric backend's address and port. Make sure the names in the `try` list match the server names defined in that section.

Start Velocity once so FLP can generate its configuration files, then stop the proxy. Open the file specified by `forwarding-secret-file` (default: `forwarding.secret`). You'll need its contents in the next step.
{% endstep %}
{% step %}
### Configure the Fabric backend

In the backend's `server.properties`, set:

```properties
online-mode=false
```

Start the backend once to let the mods generate their configuration files, then stop it. Open `config/FabricProxy-Lite.toml` and set `secret` to the contents of the proxy's forwarding secret file. Keep the double quotes.
{% endstep %}
{% step %}
### Configure EasyAuth

On a new server, use `database-type=sqlite` in the backend's `config/EasyAuth/storage.conf`. Other EasyAuth storage types are unverified. If you have existing accounts, back up and migrate the data before switching storage types.

In `config/EasyAuth/main.conf`, set:

| Option | Required value |
| --- | --- |
| `premium-auto-login` | `false` |
| `offline-by-default` | `false` |
| `floodgate-auto-login` | `false` |
| `session-timeout` | `-1` |
| `enable-global-password` | Prefer `false`; if enabled, `single-use-global-password` must be `true` |

In `config/EasyAuth/extended.conf`, set:

| Option | Required value |
| --- | --- |
| `skip-all-auth-checks` | `false` |
| `allow-all-packets` | `false` |
{% endstep %}
{% step %}
### Add the Velocity proxy ID to the backend's allowlist

1. Copy the UUID from the proxy's `plugins/fastloginplus/proxyId.txt`.
2. Set `allowed-proxy-ids` in the backend's `config/fastloginplus-fabric.yml` to that UUID. Separate multiple UUIDs with commas.

{% hint style="warning" %}
Keep the proxy ID and forwarding secret private. They are not interchangeable.
{% endhint %}
{% endstep %}
{% step %}
### Configure FLP on the proxy and start the network

1. Open `plugins/fastloginplus/config.yml` on the proxy and keep `verify-backend-messages: true`.
2. Review `premiumUuid`. The default is `true`; an existing offline server may need `false` to preserve its connection UUIDs. Read [UUIDs and player data](../accounts/uuid.md) before changing it.
3. Adjust `autoRegister`, `autoLogin`, `offline-whitelist` and `language` as needed. See [Velocity configuration](../configuration/velocity.md) for all options.
4. Start the Fabric backend. Once EasyAuth and FLP have loaded, start Velocity.
{% endstep %}
{% endstepper %}

{% hint style="info" %}
Restart the backend after changing the [Fabric backend configuration](../configuration/fabric.md). `/flp reload` is unsupported.
{% endhint %}

## Verify

1. Check the proxy and backend startup logs. If the backend reports `EasyAuth is unavailable`, use the log details to check the EasyAuth settings and database. Restart the backend after correcting the problem.
2. Connect through Velocity and test both premium login and password login with an existing account. Password accounts still require a password until the owner [binds a premium identity](../accounts/binding.md). Confirm that players cannot connect directly to the backend port from the public internet.

See [Velocity forwarding](https://docs.papermc.io/velocity/player-information-forwarding/), [FabricProxy-Lite](https://github.com/OKTW-Network/FabricProxy-Lite), [Bedrock integration](../integrations/bedrock.md) and [FLP troubleshooting](../operations/troubleshooting.md).
