# 运行要求与部署选择

## 部署路径

| 部署方式 | 安装 FLP 的位置 | 认证账号的位置 |
| --- | --- | --- |
| Spigot/Paper 独立服 | Bukkit 后端 | 后端认证插件 |
| Folia 独立服 | Folia 后端 | 兼容 Folia 的认证插件 |
| Velocity + Spigot/Paper/Folia | Velocity 和每个参与认证的 Bukkit/Folia 后端 | 后端认证插件 |
| BungeeCord + Spigot/Paper/Folia | BungeeCord 和每个参与认证的 Bukkit/Folia 后端 | 后端认证插件, 或独立支持的 BungeeAuth 钩子 |
| Velocity + Fabric | Velocity 和 Fabric 后端 | Fabric 上的 EasyAuth |

新建 Paper/Folia 代理网络时优先采用 Velocity modern forwarding. 原生 Spigot 不支持 modern forwarding, 应使用 [Velocity 指南的 legacy 分支](../installation/velocity.md), 或使用 BungeeCord 并隔离后端. Fabric 必须通过 FabricProxy-Lite 使用 modern forwarding.

## 依赖要求

除 FLP 本身外, 各部署方式还需要以下依赖:

| 部署方式 | 必需依赖 |
| --- | --- |
| Spigot/Paper 独立服 | 兼容的 ProtocolLib 构建和[认证插件](../integrations/auth-plugins.md) |
| Folia 独立服 | 支持 Folia 的 ProtocolLib 和认证插件 |
| Velocity / BungeeCord + Spigot/Paper/Folia | 每个参与认证的后端需要认证插件; BungeeCord 也可以改用代理端的 BungeeAuth 钩子. 在线握手由代理负责, FLP 在代理和后端都不需要 ProtocolLib |
| Velocity + Fabric | Fabric API, FabricProxy-Lite 和 EasyAuth; Fabric Loader 及其他版本要求见 [Fabric 安装指南](../installation/fabric.md) |

- Spigot/Paper 1.18.2 已使用 ProtocolSupport 时可不安装 ProtocolLib, 详见 [ProtocolLib 与 ProtocolSupport](../integrations/protocol-libraries.md). 其他插件可能仍单独需要 ProtocolLib.
- [Geyser/Floodgate](../integrations/bedrock.md), [SkinsRestorer](../integrations/skins.md) 和 [PlaceholderAPI](../integrations/placeholderapi.md) 按需安装, 不是 FLP 的必需依赖.
- 默认 SQLite 存储无需额外组件. 使用 MySQL/MariaDB 时需准备兼容的 JDBC 驱动, 详见 [数据库配置](../configuration/database.md).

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

- AuthMe 5.x 和 6.x 的支持范围不同, 详见 [AuthMe 版本说明](../integrations/auth-plugins.md#authmereloaded).
- Fabric 26.2 允许加载 EasyAuth 3.4.x (参考版本: 3.4.4). 26.3 和 26.4 的 FLP 测试版要求 EasyAuth 3.5.3. 请使用本地 SQLite, 其他 EasyAuth 存储尚未验证.
- Geyser/Floodgate 和各认证插件还有独立的服务端与 Java 要求, 应查阅各自文档.

产物列表不代表所有 Minecraft 版本都经过测试. 对外开放之前, 请在实际服务器组合上检查登录. Fabric 支持不自动扩展到其他 Minecraft 版本, linked Bedrock 账号或多后端账号迁移.
