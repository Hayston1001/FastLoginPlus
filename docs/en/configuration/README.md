# Choose a platform configuration

Choose the platform running FLP to find its file and options:

| Platform | Configuration reference |
| --- | --- |
| Spigot/Paper/Folia | [Bukkit and Folia configuration](bukkit.md) |
| Velocity | [Velocity configuration](velocity.md) |
| BungeeCord | [BungeeCord configuration](bungeecord.md) |
| Fabric | [Fabric configuration](fabric.md) |

In a proxy deployment, configure login policies and FLP lists on the proxy; authentication-plugin accounts are managed on the backend. Stop the relevant server before editing, then restart it.

## Scope tags in configuration comments

Spigot, Paper and Folia share the same `config.yml` template. When a setting or section applies only to certain deployments, the comments use these tags:

| Tag | Standalone server | Behind Velocity or BungeeCord |
| --- | --- | --- |
| `[ignored behind proxy]` | Configure it on the server | Configure it on the proxy. The backend setting has no effect. |
| `[only paper if behind proxy]` | Applies to Spigot, Paper and Folia | Applies only to Paper and Folia backends |

**The tags mark exceptions. Untagged settings apply to both standalone servers and proxy backends.**

{% hint style="info" %}
For example, if you use Velocity with Paper, the comment above `autoLogin` in Paper's FLP configuration reads `# [ignored behind proxy]`. Change `autoLogin` on Velocity. Changing it on the Paper backend has no effect.
{% endhint %}
