# Supported authentication plugins

| Platform | Authentication plugins |
| --- | --- |
| Bukkit / Spigot / Paper / Folia | AuthMeReloaded (AuthMe), CrazyLogin, LogIt, LoginSecurity, UltraAuth, xAuth, Passky, UserLogin, MyLogin |
| Fabric with Velocity | EasyAuth |
| BungeeCord | BungeeAuth |
| Velocity | Install the appropriate authentication plugin on each backend that requires authentication |

On Folia, the authentication plugin itself must support Folia. Automatic registration, login and account switching vary by plugin. If your plugin is missing, you can [attach your own auth plugin](custom-auth-plugin.md).

## AuthMeReloaded

- **5.x and 6.x** support password registration and login. FLP can log eligible players in automatically. On a proxy network, install AuthMe and FLP on each backend that requires authentication.
- **6.x** supports pre-join dialogs on compatible Paper/Folia versions. FLP manages AuthMe's premium accounts. Disable competing premium verification and automatic login systems. Version 6.0.1 provides the APIs for [automatic Bedrock registration and login](bedrock.md). Early login is not guaranteed on 5.x.
- To honor AuthMe's per-IP registration limit, enable `respectIpLimit` in the backend FLP configuration.

Back up the authentication database before switching. `/flp cracked` deletes AuthMe records marked as premium or without a password. Affected players must register again. See [Binding and switching](../accounts/binding.md).

## EasyAuth

Use EasyAuth 3.4.x (reference version 3.4.4) for Minecraft 26.2 and 3.5.3 for 26.3 and 26.4. Download the build for your Minecraft version and use local SQLite storage. Other storage types are unverified.

Follow the [Fabric installation guide](../installation/fabric.md) to configure login policies on Velocity and install EasyAuth on the Fabric backend. Binding an existing password account preserves its password for use after unbinding.

## Requirements for other plugins

On Bukkit/Folia, FLP selects the first enabled authentication plugin in the order listed in the table at startup. If initialization fails, FLP refuses logins until you fix the problem and restart the server.

- **UserLogin 2.13.1**: Use the default YAML storage and offline UUIDs. Disable UserLogin's automatic login.
- **MyLogin 1.3.0**: Set `ip-remember: false`.
- **CrazyLogin**: The CrazyLogin integration itself does not require ProtocolLib. Standalone servers still need a [compatible packet library](protocol-libraries.md).
- **LogIt and xAuth**: Check that the plugin starts on your server version.
- **BungeeAuth**: Runs on BungeeCord and does not provide a proxy-side `/flp` management command.
