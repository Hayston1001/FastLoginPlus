# Velocity and Fabric/EasyAuth

Install FLP on Velocity and the Fabric server. Java clients do not need the mod. The backend requires EasyAuth and Velocity modern forwarding through FabricProxy-Lite. Standalone Fabric and BungeeCord forwarding are unsupported.

## Prerequisites

Use Java 25 and a compatible Fabric API. Choose **one FLP JAR** by the backend's Minecraft version. When upgrading, remove the old FLP JAR and check the dependencies in the same row.

| Minecraft | FLP file suffix | Minimum Fabric Loader | FabricProxy-Lite | EasyAuth |
| --- | --- | --- | --- | --- |
| 26.2 | `-fabric-26.2.jar` | 0.19.3 | Compatible build | 3.4.x (reference: 3.4.4) |
| 26.3 (FLP beta) | `-fabric-26.3.jar` | 0.20.1 | >=2.12.0 | 3.5.3 |
| 26.4 (FLP beta) | `-fabric-26.4.jar` | 0.20.1 | >=2.13.0 | 3.5.3 |

- Local SQLite for the supported proxy/EasyAuth storage combination. Other EasyAuth stores emit a warning and are unverified, especially their distinction between a missing account and a failed read.
- Backups of EasyAuth, FLP records and world/player data. Read [UUID implications](../accounts/uuid.md) before enabling bindings.

## Installation

{% stepper %}
{% step %}
### Install plugins and mods

Stop the proxy and backend, then install:

| Location | Files |
| --- | --- |
| Velocity `plugins/` | FLP **Velocity** edition |
| Fabric `mods/` | Matching FLP Fabric JAR, Fabric API, FabricProxy-Lite and EasyAuth |

Do not install FLP's Bukkit/Folia edition on Fabric or install the conflicting FabricProxy mod alongside FabricProxy-Lite.

{% endstep %}
{% step %}
### Configure forwarding

In the proxy's `velocity.toml`, set:

```toml
online-mode = false
player-info-forwarding-mode = "modern"
```

Set `online-mode=false` in the Fabric backend's `server.properties`. Start the proxy and backend once to generate configuration files, then stop both. In the backend's `config/FabricProxy-Lite.toml`, set `secret` to the contents of the proxy's `forwarding.secret` file. Keep this secret private.

{% endstep %}
{% step %}
### Configure EasyAuth

In the backend's `config/EasyAuth/main.conf`, set:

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

Edit EasyAuth's generated files; do not add these options to FLP's YAML file.

{% endstep %}
{% step %}
### Configure FLP

1. Copy the UUID from the Velocity proxy's `plugins/fastloginplus/proxyId.txt`.
2. Set `allowed-proxy-ids` in the backend's `config/fastloginplus-fabric.yml` to that UUID. You can also set `language: en` or `language: zh`.
3. Configure Java/Bedrock login policies in the proxy's `plugins/fastloginplus/config.yml`. Do not add proxy policies to the Fabric configuration.

{% hint style="warning" %}
The proxy ID and forwarding secret are different values and cannot be exchanged. Restart after changing configuration.
{% endhint %}

{% endstep %}
{% step %}
### Start and check

Use a firewall to prevent public access to the backend. Start the proxy and backend, check the startup logs, and try premium and password login with test accounts.

{% endstep %}
{% endstepper %}

## Expected behavior

A verified premium player can log in without a password when proxy policy and the EasyAuth account allow it. An unbound password account still requires its password. Its owner can log in, use `/flp premium`, follow the confirmation prompts and reconnect manually. The original password is retained after conversion.

`premiumUuid: false` can keep an offline connection UUID while the verified Mojang UUID still identifies the EasyAuth premium owner. This does not migrate player data. A successful name-follow operation must match the verified account identity and cannot overwrite another name's account.

Bedrock support is deliberately narrower: an unlinked signed Floodgate connection may auto-login to an **existing completed** EasyAuth account with the same identity and a stored credential. New Bedrock account creation, linked login and premium conversion are not supported by this path. See [Bedrock integration](../integrations/bedrock.md).

Changing backend FLP settings requires a restart. `/flp reload` and hot reload are unsupported. Console commands that must be forwarded to the proxy require an online player on the backend; they fail if the server is empty.

Platform setup references: [Velocity forwarding](https://docs.papermc.io/velocity/player-information-forwarding/), [FabricProxy-Lite](https://github.com/OKTW-Network/FabricProxy-Lite) and [EasyAuth 3.4.4 configuration source](https://github.com/NikitaCartes/EasyAuth/tree/3.4.4/src/main/java/xyz/nikitacartes/easyauth/config). Do not substitute EasyAuth 4.x instructions for this version's policy/API checks.
