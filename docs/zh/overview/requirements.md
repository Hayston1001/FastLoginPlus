# 运行要求与部署选择

## 选择部署路径

| 部署方式 | 安装 FLP 的位置 | 认证账号的位置 |
| --- | --- | --- |
| Spigot/Paper 独立服 | Bukkit 后端 | 后端认证插件 |
| Folia 独立服 | Folia 后端 | 兼容 Folia 的认证插件 |
| Velocity + Spigot/Paper/Folia | Velocity 和每个参与认证的 Bukkit/Folia 后端 | 后端认证插件 |
| BungeeCord + Spigot/Paper/Folia | BungeeCord 和每个参与认证的 Bukkit/Folia 后端 | 后端认证插件, 或独立支持的 BungeeAuth 钩子 |
| Velocity + Fabric | Velocity 和 Fabric 后端 | Fabric 上的 EasyAuth |

新建 Paper/Folia 代理网络时优先采用 Velocity modern forwarding. 原生 Spigot 不支持 modern forwarding, 应使用 [Velocity 指南的 legacy 分支](../installation/velocity.md), 或使用 BungeeCord 并隔离后端. Fabric 必须通过 FabricProxy-Lite 使用 modern forwarding, 不是 BungeeCord.

## Java 要求

| FLP 产物 | 插件字节码下限 | 其他要求 |
| --- | --- | --- |
| Bukkit | Java 8 | 服务端, 认证插件和数据包库可能要求更高版本 |
| Folia | Java 21 | 兼容的 Folia 服务端及支持 Folia 的依赖 |
| BungeeCord | Java 17 | 同时满足代理自身要求 |
| Velocity | Java 17 | 同时满足代理自身要求 |
| Fabric 26.2, 26.3, 26.4 | Java 25 | [按服务端版本选择 FLP JAR, Fabric Loader, Fabric API, FabricProxy-Lite 和 EasyAuth](../installation/fabric.md) |

整个安装环境以要求最高的 Java 版本为准. 字节码下限不代表新版 Paper 或 ProtocolLib 能运行在 Java 8. 编译 FLP 是另一件事: Gradle 需要运行在 JDK 25.

## 依赖与支持范围

- Bukkit/Folia 独立服需要兼容的数据包库和认证插件. 新版服务端和 Folia 请使用 ProtocolLib. 旧版 Spigot/Paper 1.18.2 的例外见 [ProtocolLib 与 ProtocolSupport](../integrations/protocol-libraries.md).
- 代理后端不使用 FLP 的 ProtocolLib 拦截, 在线握手由代理负责. 其他插件仍可能单独需要 ProtocolLib.
- AuthMe 5.x 和 6.x 的支持范围不同, 详见 [AuthMe 版本说明](../integrations/auth-plugins.md#authmereloaded).
- Fabric 26.2 允许加载 EasyAuth 3.4.x (参考版本: 3.4.4). 26.3 和 26.4 的 FLP 测试版要求 EasyAuth 3.5.3. 请使用本地 SQLite, 其他 EasyAuth 存储尚未验证.
- Geyser/Floodgate 和各认证插件还有独立的服务端与 Java 要求, 应查阅各自文档.

产物列表不代表所有 Minecraft 版本都经过测试. 对外开放之前, 请在实际服务器组合上检查登录. Fabric 支持不自动扩展到其他 Minecraft 版本, linked Bedrock 账号或多后端账号迁移.
