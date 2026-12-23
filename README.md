# FastLoginPlus

English | [简体中文](https://github.com/Hayston1001/FastLoginPlus/blob/main/README_zh.md)

[![Modrinth downloads](https://img.shields.io/modrinth/dt/dmpkLjdL?style=flat-square&logo=modrinth&label=Modrinth&color=00AF5C)](https://modrinth.com/plugin/fastloginplus)
[![codeql](https://img.shields.io/github/actions/workflow/status/Hayston1001/FastLoginPlus/codeql-analysis.yml?style=flat-square&label=CodeQL)](https://github.com/Hayston1001/FastLoginPlus/actions/workflows/codeql-analysis.yml)
[![MIT](https://img.shields.io/badge/License-MIT-2563EB?style=flat-square)](LICENSE)

[![modrinth](https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/cozy/available/modrinth_vector.svg)](https://modrinth.com/plugin/fastloginplus)
[![documentation](https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/cozy/documentation/gitbook_vector.svg)](https://hayston.gitbook.io/flp-wiki/)
[![Discord](https://cdn.jsdelivr.net/npm/@intergrav/devins-badges@3/assets/cozy/social/discord-plural_vector.svg)](https://discord.gg/mpeXcn6gN7)

**Connecting verified Minecraft identities with your server's authentication plugin.** An actively maintained fork of [FastLogin](https://github.com/TuxCoding/FastLogin).

FastLoginPlus can provide passwordless login for verified Java owners and supported Floodgate players while keeping password authentication for other accounts. Identity verification, server policy and local account ownership determine the login method; a premium username alone never proves ownership.

**Already using FastLogin?** [Read the migration guide](https://hayston.gitbook.io/flp-wiki/migration)

* **Database**: Keep your player lists by copying the SQLite file or connecting to your existing MySQL/MariaDB database.
* **Configuration**: FLP can reuse compatible settings and fill in new ones. Nevertheless, it is still recommended to review the contents of the new `config.yml`.

## Plugin and mod dependencies

* **Standalone Spigot / Paper / Folia**: Requires ProtocolLib. Spigot/Paper 1.18.2 servers already running ProtocolSupport can skip ProtocolLib.
* **Velocity / BungeeCord + Spigot / Paper / Folia**: FLP does not require ProtocolLib on the proxy or the backends.
* **Fabric backend**: Also requires Fabric API, FabricProxy-Lite and EasyAuth.

## Supported authentication plugins

AuthMeReloaded, CrazyLogin, LogIt, LoginSecurity, UltraAuth, xAuth, Passky, UserLogin, MyLogin

Other platforms:

* **Fabric**: EasyAuth
* **BungeeCord**: BungeeAuth (optional proxy integration)

## Features

### Core features

* Automatically detect premium accounts through the Mojang API
* Automatically register premium players
* Premium UUID and skin forwarding

### New features

* **[AuthMeReloaded](https://modrinth.com/plugin/authmereloaded) 6.0 compatibility**: Works with AuthMe 6.x builds and forks that provide the required components, with no user configuration required
* **[SkinsRestorer](https://github.com/SkinsRestorer/SkinsRestorer) compatibility**: No longer overrides SkinsRestorer's custom skins
* **Folia support**: A dedicated module using Folia-compatible schedulers
* **Fabric via Velocity**: [EasyAuth](https://github.com/NikitaCartes/EasyAuth) 3.4.x for Minecraft 26.2, or 3.5.3 for 26.3 and 26.4 (beta)
* **Proxy-side SQLite support**: BungeeCord and Velocity bundle the SQLite JDBC driver, suitable for small single-proxy servers
* **Enhanced anti-bot protection**: Per-IP rate limits, burst detection, temporary bans and a trusted IP allowlist
* **[Web management panel](https://hayston.gitbook.io/flp-wiki/web-management-panel/setup)**: Query and manage player data

## Contribute and get help

[![Report a problem](https://img.shields.io/badge/Report%20a%20problem-D97706?style=flat-square&logo=github&logoColor=white)](https://hayston.gitbook.io/flp-wiki/operations-and-troubleshooting/reporting)
[![Contributing](https://img.shields.io/badge/Contributing-2EA44F?style=flat-square&logo=github&logoColor=white)](https://github.com/Hayston1001/FastLoginPlus/blob/main/CONTRIBUTING.md)
[![Build from source](https://img.shields.io/badge/Build%20from%20source-0969DA?style=flat-square&logo=gradle&logoColor=white)](https://hayston.gitbook.io/flp-wiki/developer-documentation/build)
[![Custom auth plugin](https://img.shields.io/badge/Custom%20auth%20plugin-7C3AED?style=flat-square&logo=openjdk&logoColor=white)](https://hayston.gitbook.io/flp-wiki/compatibility-and-integrations/custom-auth-plugin)

## Star history

<a href="https://www.star-history.com/?repos=hayston1001%2Ffastloginplus&type=date&releases=&legend=bottom-right">
 <picture>
   <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/chart?repos=hayston1001/fastloginplus&type=date&theme=dark&legend=bottom-right" />
   <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/chart?repos=hayston1001/fastloginplus&type=date&legend=bottom-right" />
   <img alt="Star History Chart" src="https://api.star-history.com/chart?repos=hayston1001/fastloginplus&type=date&legend=bottom-right" />
 </picture>
</a>

## License

[MIT](https://github.com/Hayston1001/FastLoginPlus/blob/main/LICENSE). Originally by [games647](https://github.com/TuxCoding), maintained by [Hayston1001](https://github.com/Hayston1001)
