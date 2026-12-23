# 选择平台配置

选择运行 FLP 的平台, 查看该平台的配置文件和选项:

| 平台 | 配置参考 |
| --- | --- |
| Spigot/Paper/Folia | [Bukkit 和 Folia 配置](bukkit.md) |
| Velocity | [Velocity 配置](velocity.md) |
| BungeeCord | [BungeeCord 配置](bungeecord.md) |
| Fabric | [Fabric 配置](fabric.md) |

代理部署中, 登录策略和 FLP 名单在代理配置, 认证插件账号在后端管理. 修改文件前停止对应服务器, 修改后重启.

## 配置注释中的生效范围标记

Spigot/Paper/Folia 共用一份 `config.yml` 模板. 当配置项或整组配置的生效范围因部署方式而异时, 注释中会标出以下例外:

| 标记 | 独立服 | 位于 Velocity 或 BungeeCord 后面时 |
| --- | --- | --- |
| `[ignored behind proxy]` | 在本服配置 | 后端设置无效, 请在代理上配置 |
| `[only paper if behind proxy]` | Spigot, Paper 和 Folia 均生效 | 仅在 Paper 和 Folia 后端生效 |

**标记强调的是例外, 无标记意味着各种场景下都生效.**

{% hint style="info" %}
例如, 使用 Velocity+Paper 时, 对于 `autoLogin` 应当在代理上修改, 因为其上方的注释标注了 `# [ignored behind proxy]`. 如果在后端的配置文件中更改 `autoLogin` 是没有任何作用的.
{% endhint %}