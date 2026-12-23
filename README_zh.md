# FastLoginPlus

[English](https://github.com/Hayston1001/FastLoginPlus/blob/main/README.md) | 简体中文

[![Modrinth downloads](https://img.shields.io/modrinth/dt/dmpkLjdL?style=flat-square&logo=modrinth&label=Modrinth&color=00AF5C)](https://modrinth.com/plugin/fastloginplus)
[![codeql](https://img.shields.io/github/actions/workflow/status/Hayston1001/FastLoginPlus/codeql-analysis.yml?style=flat-square&label=CodeQL)](https://github.com/Hayston1001/FastLoginPlus/actions/workflows/codeql-analysis.yml)
[![MIT](https://img.shields.io/badge/License-MIT-2563EB?style=flat-square)](LICENSE)

[![modrinth](https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/cozy/available/modrinth_vector.svg)](https://modrinth.com/plugin/fastloginplus)
[![documentation](https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/cozy/documentation/gitbook_vector.svg)](https://hayston.gitbook.io/flp-wiki/zh/)
[![Discord](https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/cozy/social/discord-plural_vector.svg)](https://discord.gg/mpeXcn6gN7)

**连接经过验证的 Minecraft 身份与服务器认证插件.** 基于 [FastLogin](https://github.com/TuxCoding/FastLogin) 的活跃维护分支.

FastLoginPlus 可以让通过验证的 Java 正版持有人和受支持的 Floodgate 玩家免密登录, 同时为其他账号保留密码认证. 登录方式由身份验证, 服务器策略和本地账号归属共同决定, 正版用户名本身不是所有权证明.

**正在用 FastLogin?** [查看迁移指南](https://hayston.gitbook.io/flp-wiki/zh/migration)

* **数据库**: 复制 SQLite 文件或继续连接原来的 MySQL/MariaDB, 就能沿用玩家名单.
* **配置文件**: FLP 可以沿用兼容的旧设置并补齐新增项. 但仍建议核对新版 `config.yml` 内容.

## 插件与模组依赖

* **Spigot / Paper / Folia 独立服**: 需要 ProtocolLib. Spigot/Paper 1.18.2 已使用 ProtocolSupport 时可省略 ProtocolLib.
* **Velocity / BungeeCord + Spigot / Paper / Folia**: 代理和后端均无需为 FLP 安装 ProtocolLib.
* **Fabric 后端**: 需要额外安装 Fabric API, FabricProxy-Lite 和 EasyAuth.

## 支持的认证插件

AuthMeReloaded, CrazyLogin, LogIt, LoginSecurity, UltraAuth, xAuth, Passky, UserLogin, MyLogin

其他:

* **Fabric**: EasyAuth
* **BungeeCord**: BungeeAuth (可选的代理端集成)

## 功能

### 核心功能

* 通过 Mojang API 自动检测正版账号
* 自动注册正版玩家
* 正版 UUID 和皮肤转发

### 新特色

* **[AuthMeReloaded](https://modrinth.com/plugin/authmereloaded) 6.0 兼容**: 支持提供所需组件的 AuthMe 6.x 构建与分支, 无需用户配置
* **[SkinsRestorer](https://github.com/SkinsRestorer/SkinsRestorer) 兼容**: 不再覆盖 SkinsRestorer 的自定义皮肤
* **Folia 支持**: 独立模块, 使用 Folia 兼容的调度器
* **Velocity + Fabric**: Minecraft 26.2 使用 [EasyAuth](https://github.com/NikitaCartes/EasyAuth) 3.4.x, 26.3 和 26.4 的 FLP 测试版使用 EasyAuth 3.5.3
* **代理端 SQLite 支持**: BungeeCord 和 Velocity 内置 SQLite JDBC 驱动, 适用于单代理小型服
* **反机器人增强**: 每 IP 速率限制, 突发检测, 临时封禁, 可信 IP 白名单
* **[Web 管理面板](https://hayston.gitbook.io/flp-wiki/zh/web-guan-li-mian-ban/setup)**: 用于玩家数据查询和操作

## 贡献与帮助

[![Report a problem](https://img.shields.io/badge/%E9%97%AE%E9%A2%98%E5%8F%8D%E9%A6%88-D97706?style=flat-square&logo=github&logoColor=white)](https://hayston.gitbook.io/flp-wiki/zh/wei-hu-yu-pai-zhang/reporting)
[![Contributing](https://img.shields.io/badge/%E5%8F%82%E4%B8%8E%E8%B4%A1%E7%8C%AE-2EA44F?style=flat-square&logo=github&logoColor=white)](https://github.com/Hayston1001/FastLoginPlus/blob/main/CONTRIBUTING_zh.md)
[![Build from source](https://img.shields.io/badge/%E4%BB%8E%E6%BA%90%E7%A0%81%E6%9E%84%E5%BB%BA-0969DA?style=flat-square&logo=gradle&logoColor=white)](https://hayston.gitbook.io/flp-wiki/zh/kai-fa-zhe-wen-dang/build)
[![Custom auth plugin](https://img.shields.io/badge/%E8%87%AA%E5%AE%9A%E4%B9%89%E8%AE%A4%E8%AF%81%E6%8F%92%E4%BB%B6%E6%8E%A5%E5%85%A5-7C3AED?style=flat-square&logo=openjdk&logoColor=white)](https://hayston.gitbook.io/flp-wiki/zh/jian-rong-yu-ji-cheng/custom-auth-plugin)

## 星标历史

<a href="https://www.star-history.com/?repos=hayston1001%2Ffastloginplus&type=date&releases=&legend=bottom-right">
 <picture>
   <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/chart?repos=hayston1001/fastloginplus&type=date&theme=dark&legend=bottom-right" />
   <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/chart?repos=hayston1001/fastloginplus&type=date&legend=bottom-right" />
   <img alt="Star History Chart" src="https://api.star-history.com/chart?repos=hayston1001/fastloginplus&type=date&legend=bottom-right" />
 </picture>
</a>

## 许可证

[MIT](https://github.com/Hayston1001/FastLoginPlus/blob/main/LICENSE). 原作者为 [games647](https://github.com/TuxCoding), 由 [Hayston1001](https://github.com/Hayston1001) 维护
