# Fabric configuration

See [identity claim secrets](identity-claim-secret.md) for `identity-claim-secret` (default `false`) and `identity-claim-secret-directory` (default `"secrets"`).

File: `config/fastloginplus-fabric.yml` on the Fabric backend. Stop the server to edit it, then restart. This file controls local settings only; configure Java and Bedrock login policies in [Velocity configuration](velocity.md).

| Option | Default | Purpose |
| --- | --- | --- |
| `language` | `en` | Default backend message language. Choose a [built-in or custom language](../operations/languages.md). For example, `it` uses `config/fastloginplus-fabric/lang/messages/messages_it.yml` |
| `use-client-language` | `false` | Use the [client language](../operations/languages.md) only for player messages when available. Early login messages and console update notifications use `language`. Startup and diagnostic logs stay in English. |
| `debug` | `false` | Enable diagnostic logs |
| `check-update` | `true` | Check for new releases in the background; does not download or install them |
| `update-check-interval` | `24` | Update check interval in hours; values below 1 use 24 |
| `allowed-proxy-ids` | Empty | Trusted Velocity proxy UUIDs, comma-separated; obtain them from the proxy's `plugins/fastloginplus/proxyId.txt` |

`allowed-proxy-ids` is not the forwarding secret. Leaving it empty affects Bedrock login and premium binding that require a trusted proxy identity. The proxy's `forwarding.secret` belongs in FabricProxy-Lite's configuration. See the [Fabric installation guide](../installation/fabric.md) for setup and EasyAuth settings.
