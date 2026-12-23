# Summary

* [Welcome](README.md)
* [Migrate from FastLogin](migration.md)

## Understand FLP

* [Features and boundaries](overview/introduction.md)
* [Requirements and deployment choices](overview/requirements.md)

## Compatibility and integrations

* [Supported authentication plugins](integrations/auth-plugins.md)
* [ProtocolLib and ProtocolSupport](integrations/protocol-libraries.md)
* [Attaching your own auth plugin](integrations/custom-auth-plugin.md)
* [Geyser and Floodgate](integrations/bedrock.md)
* [Skins and SkinsRestorer](integrations/skins.md)
* [PlaceholderAPI](integrations/placeholderapi.md)

## Install and deploy

* [Standalone Spigot/Paper](installation/standalone.md)
* [Standalone Folia](installation/folia.md)
* [Velocity with Spigot/Paper/Folia](installation/velocity.md)
* [BungeeCord with Spigot/Paper/Folia](installation/bungeecord.md)
* [Velocity with Fabric+EasyAuth](installation/fabric.md)

## Login and account management

* [Login methods](accounts/login.md)
* [Premium/cracked lists and admission](accounts/lists.md)
* [Binding and switching](accounts/binding.md)
* [UUIDs, name changes and player data](accounts/uuid.md)
* [Commands and permissions](accounts/commands.md)

## Web management panel

* [Set up the panel](web-panel/setup.md)
* [Configuration and token](web-panel/configuration.md)
* [Security and moderation](web-panel/security.md)
* [Troubleshooting](web-panel/troubleshooting.md)

## Configuration reference

* [Choose a platform configuration](configuration/README.md)
* [Bukkit and Folia configuration](configuration/bukkit.md)
* [Velocity configuration](configuration/velocity.md)
* [BungeeCord configuration](configuration/bungeecord.md)
* [Fabric configuration](configuration/fabric.md)
* [Database configuration](configuration/database.md)
* [Java verification and login policies](configuration/java.md)
* [Bedrock policies](configuration/bedrock.md)
* [Anti-bot and Mojang networking](configuration/network.md)

## Operations and troubleshooting

* [Backup, upgrade and rollback](operations/upgrading.md)
* [Languages, logs and update checks](operations/languages.md)
* [Troubleshooting and FAQ](operations/troubleshooting.md)
* [Report a problem](operations/reporting.md)

## Developer documentation

* [Build, test and contribute](development/build.md)
* [Architecture and module boundaries](development/architecture.md)
* [`craftapi/` — vendored CraftAPI (the Mojang API client)](CRAFTAPI-BASELINE.md)
* [Login flow and identity trust](LOGIN-FLOW.md)
* [ProtocolLib async listener design](PROTOCOLLIB-ASYNC-DESIGN.md)
* [Events and extension boundaries](development/extensions.md)
