# 支持的认证插件

| 平台 | 认证插件 |
| --- | --- |
| Bukkit / Spigot / Paper / Folia | AuthMeReloaded (AuthMe), CrazyLogin, LogIt, LoginSecurity, UltraAuth, xAuth, Passky, UserLogin, MyLogin |
| Fabric (搭配 Velocity) | EasyAuth |
| BungeeCord | BungeeAuth |
| Velocity | 在需要认证的后端安装对应的认证插件 |

Folia 需要认证插件本身支持 Folia. 各插件支持的自动注册, 登录和账号切换功能不同. 如果列表中没有你的插件, 可以[接入自己的认证插件](custom-auth-plugin.md).

## AuthMeReloaded

- **5.x 和 6.x** 都支持密码注册和登录, FLP 可为符合条件的玩家自动登录. 组网时, 在每个需要认证的后端安装 AuthMe 和 FLP.
- **6.x** 支持在兼容的 Paper/Folia 版本上显示进服前对话框. FLP 管理 AuthMe 的正版账号功能, 请勿同时启用其他正版验证或自动登录方案. 6.0.1 提供 [Bedrock 自动注册和登录](bedrock.md)所需的接口, 5.x 不保证支持提前登录.
- 要遵守 AuthMe 的单 IP 注册上限, 请在后端 FLP 配置中启用 `respectIpLimit`.

切换前请备份认证数据库. `/flp cracked` 会删除标记为正版或没有密码的 AuthMe 账号记录, 玩家需要重新注册. 详见[绑定与切换](../accounts/binding.md).

## EasyAuth

Minecraft 26.2 使用 EasyAuth 3.4.x (参考版本 3.4.4), 26.3 和 26.4 使用 3.5.3. 请下载与 Minecraft 版本匹配的构建, 使用本地 SQLite 存储. 其他存储方式尚未验证.

按 [Fabric 安装指南](../installation/fabric.md)在 Velocity 配置登录策略, 在 Fabric 后端安装 EasyAuth. 已有密码账号绑定正版后保留原密码, 解绑后可恢复使用.

## 其他插件的使用条件

Bukkit/Folia 启动时, FLP 按表中顺序选择第一个已启用的认证插件. 如果初始化失败, FLP 会拒绝登录, 直到修复问题并重启服务器.

- **UserLogin 2.13.1**: 使用默认 YAML 存储和离线 UUID, 关闭自带的自动登录.
- **MyLogin 1.3.0**: 设置 `ip-remember: false`.
- **CrazyLogin**: FLP 接入 CrazyLogin 本身不依赖 ProtocolLib. 独立服仍需[兼容的数据包库](protocol-libraries.md).
- **LogIt 和 xAuth**: 请先确认插件能在当前服务端正常启动.
- **BungeeAuth**: 在 BungeeCord 上运行, 不提供代理端 `/flp` 管理命令.
