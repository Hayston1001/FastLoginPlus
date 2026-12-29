# BungeeCord 配置

使用[身份声明专用密钥](identity-claim-secret.md)签发声明时, `identity-claim-secret` 默认 `false`, `identity-claim-secret-directory` 默认 `"secrets"`.

文件: BungeeCord 代理的 `plugins/fastloginplus/config.yml`. 停服修改并重启代理. BungeeCord 和 Velocity 使用相同的 FLP 配置模板.

FLP 登录策略和名单位于代理; 后端认证插件的账号和密码仍在后端管理.

BungeeCord 版 FLP 内置 SQLite、MySQL 和 MariaDB JDBC 驱动. 默认使用 SQLite, MySQL 和 MariaDB 的设置见[数据库配置](database.md).

## 通用和登录

| 选项 | 默认值 | 作用 |
| --- | --- | --- |
| `language` | `en` | 代理默认消息语言, 可选[内置语言](../operations/languages.md)或自定义语言文件 |
| `use-client-language` | `false` | 仅玩家消息跟随[客户端语言](../operations/languages.md). 登录早期提示和控制台更新通知使用 `language`. 启动和诊断日志使用英文. |
| `debug` | `false` | 输出排障日志 |
| `log-player-ip` | `false` | 在本代理的 FLP 日志中显示玩家 IP 和端口, 包括排障日志. Bukkit 或 Folia 后端需单独设置. |
| `check-update` | `true` | 检查新版本, 不自动安装 |
| `update-check-interval` | `24` | 检查间隔, 小时 |
| `autoRegister` | `true` | 选择新名字的正版验证路径, 不是注册总开关 |
| `autoLogin` | `true` | 允许符合条件的玩家免密登录 |
| `auto-register-unknown` | `true` | 允许为已验证且没有账号的 Java 玩家创建账号 |
| `premiumUuid` | `true` | 使用正版 UUID; `false` 使用离线 UUID |
| `nameChangeCheck` | `true` | 检查正版改名, 不迁移玩家数据 |
| `secondAttemptCracked` | `false` | 符合条件的验证失败后允许后续使用密码路径 |
| `offline-whitelist` | `false` | 拒绝名单中未知的离线 Java 名字 |
| `forwardSkin` | `true` | 向后端转发已验证玩家的皮肤和披风 |
| `premium-warning` | `true` | 自助绑定时要求再次确认 |
| `kick-toggle` | `true` | 适用切换后踢出, 玩家手动重连 |
| `verify-backend-messages` | `true` | 检查后端账号管理消息; 仅在受控旧版本升级时临时关闭 |

## 连接限制

超限时拒绝连接, 不能代替防火墙. 调整前先检查真实 IP 转发.

| 选项 | 默认值 | 作用 |
| --- | --- | --- |
| `anti-bot.enabled` | `true` | 启用连接限制 |
| `anti-bot.connections` | `600` | 全局窗口连接数 |
| `anti-bot.expire` | `10` | 全局窗口, 分钟 |
| `anti-bot.per-ip-connections` | `20` | 每 IP 长窗口连接数 |
| `anti-bot.per-ip-expire` | `5` | 每 IP 长窗口, 分钟 |
| `anti-bot.burst-limit` | `10` | 每 IP 短窗口连接数 |
| `anti-bot.burst-window` | `10` | 短窗口, 秒 |
| `anti-bot.ban-duration` | `5` | 临时 IP 封禁, 分钟 |
| `anti-bot.trusted-ips` | 空 | 跳过全部反机器人检查的 IP 列表, 包括临时 IP 封禁; 封禁仅存于内存, 重启后清空 |

## Mojang 与 Floodgate

| 选项 | 默认值 | 作用 |
| --- | --- | --- |
| `mojang-retry-count` | `3` | 名字查询总尝试次数, 不控制代理原生会话验证 |
| `mojang-retry-delay` | `500` | 基础重试等待时间, 毫秒 |
| `ip-addresses` | 空 | 本地请求出口地址 |
| `mojang-request-limit` | `600` | 每 10 分钟直连名字查询数; 0 要求配置 HTTP 代理 |
| `proxies` | 空 | Mojang HTTP 请求代理, 例如 `host:port` |
| `autoLoginFloodgate` | `false` | 允许受支持的 Floodgate 自动登录 |
| `autoRegisterFloodgate` | `false` | 允许自动注册, 同时要求允许自动登录 |
| `allowFloodgateNameConflict` | `false` | 允许符合规则的未关联 Bedrock 名字冲突 |

两个 Floodgate 自动选项接受 `false`, `true`, `linked`, `no-conflict`; 支持范围见 [Geyser 与 Floodgate](../integrations/bedrock.md).

## FLP 数据库

此数据库保存代理 FLP 名单, 不替代后端认证账号数据库. 切换前备份并安排迁移; 配置更改不会自动迁移 SQLite.

| 选项 | 默认值 | 作用 |
| --- | --- | --- |
| `driver` | `sqlite` | `sqlite`, `mysql` 或 `mariadb`; 三个驱动均已内置 |
| `database` | `{pluginDir}/FastLogin.db` | SQLite 文件路径或 MySQL 数据库名 |
| `table-prefix` | `''` | 选择独立的 [FLP 名单表](database.md), 不会迁移原有记录 |
| `host` | `127.0.0.1` | MySQL 主机 |
| `port` | `3306` | MySQL 端口 |
| `credentials-source` | `config` | [数据库凭据来源](database.md): `config.yml` (`config`)、`credentials.yml` (`file`) 或环境变量 (`env`) |
| `username` | `myUser` | `config` 模式下使用的数据库用户名 |
| `password` | `myPassword` | `config` 模式下使用的数据库密码, 请保密 |
| `timeout` | `30` | 获取连接超时, 秒 |
| `lifetime` | `1800` | 连接最长存活时间, 秒; 0 不限制, 小于 300 的正值提升到 300 |
| `useSSL` | `true` | MySQL/MariaDB 按 `sslMode` 连接. 设为 `false` 会关闭 TLS 并忽略 `sslMode` |
| `sslMode` | `REQUIRED` | 默认要求加密连接, 不验证数据库服务器身份 |
| `allowPublicKeyRetrieval` | `false` | 允许驱动在密码认证时向数据库服务器请求 RSA 公钥 |
| `ServerRSAPublicKeyFile` | 未设置 | FLP 所在机器上的可信服务器公钥路径. 指定后优先使用文件并关闭在线获取 |
