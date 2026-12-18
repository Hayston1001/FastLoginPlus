# 从 FastLogin 迁移

FastLoginPlus (FLP) 可以沿用 FastLogin 的玩家名单. 部分配置项和默认值有变化, 迁移时请对照新版 `config.yml` 检查原来的设置.

{% hint style="warning" %}
先停服, 包括代理和后端. [备份](../operations/upgrading.md) FastLogin 的插件目录和数据库, 认证插件的配置和账号库, 以及世界和玩家数据.
{% endhint %}

保留旧插件目录, 将 FastLogin 的 JAR 换成[对应平台的 FLP](requirements.md). 代理服需要同时更换代理和各认证后端的 JAR. 暂不开放玩家连接, 启动一次生成 FLP 目录后停服.

## 1. 数据库: 沿用玩家名单

独立服在本机操作. 使用代理时, **只在代理端迁移名单**. 按原来的数据库类型选择一种方式:

- **SQLite (默认)**: 将 FastLogin 目录里的 `FastLogin.db` 复制到 FLP 目录, 覆盖新生成的空库. 如果用过自定义路径, 确认 `config.yml` 中的 `database` 指向已有的数据库文件.
- **MySQL/MariaDB**: 无需导出再导入. 在 FLP 的 `config.yml` 中设置 `driver: 'mysql'`, 沿用原来的连接地址, 端口, 数据库名和账号密码.

AuthMe 等认证插件单独保存账号和密码. 保留原认证插件和账号库, 玩家无需重新注册.

## 2. 配置文件: 沿用旧设置并核对变化

**推荐保留 FLP 新生成的 `config.yml`**, 对照旧文件填入需要沿用的值. 代理和后端的配置不同, 请分别核对.

如果旧配置改动较多, 也可以将各端原来的 `config.yml` 复制到对应的 FLP 目录. 启动后, FLP 会按新模板保留兼容的同名设置并补齐新增项. 已改名或移除的选项不会自动转换, 请对照备份检查刷新后的文件.

开放服务器前, 重点检查:

- **登录与注册**: 核对 [`autoLogin`, `autoRegister` 和 `auto-register-unknown`](../configuration/java.md), 确认哪些玩家可以免密登录或自动注册.
- **玩家数据**: 保持 `premiumUuid` 的原值. FLP 默认开启此项, 改变 UUID 可能导致玩家看不到原来的[背包和权限](../accounts/uuid.md).
- **准入与限流**: 如果原来用 `switchMode` 限制新离线玩家加入, 请手动设置 `offline-whitelist: true`. 旧的 `anti-bot.action: ignore` 已移除, 触发[连接限额](../configuration/network.md)时 FLP 会拒绝连接.
- **仅代理服**: [Velocity](../installation/velocity.md) 可将原来的 `proxyId.txt` 一并复制到 FLP 目录. [BungeeCord](../installation/bungeecord.md) 保留原来的 `stats` 值. 确认各后端的 `allowed-proxies.txt` 包含该代理的 UUID.

重启后, 分别用已有的正版账号和密码账号登录. 确认登录方式, 背包和权限与迁移前一致, 再开放服务器.
