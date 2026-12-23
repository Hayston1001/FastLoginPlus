# Standalone Spigot/Paper

Use this guide only when players connect directly to this server. Behind a proxy, use the [Velocity](velocity.md) or [BungeeCord](bungeecord.md) guide instead.

## Before installing

- Check [Java and dependency requirements](../overview/requirements.md).
- Choose one [supported authentication plugin](../integrations/auth-plugins.md).
- Get a compatible build of ProtocolLib. If you already use [ProtocolSupport](../integrations/protocol-libraries.md) on Spigot/Paper 1.18.2, FLP does not require a separate ProtocolLib installation.
- Back up the world, player data, auth database and any existing FLP data. Decide whether players should keep their existing UUIDs before first login.

## Installation

On a new server, start it once to generate the server configuration files, then stop it. Keep the server closed to players during setup.

{% stepper %}
{% step %}
### Install the plugins

With the server stopped, install these plugins:

| Plugin | Location |
| --- | --- |
| FLP **Bukkit** edition | Spigot/Paper `plugins/` |
| ProtocolLib | Spigot/Paper `plugins/` |
| Authentication plugin | Follow the plugin's installation instructions |
{% endstep %}
{% step %}
### Configure the server

In `server.properties`, set:

```properties
online-mode=false
```

Disable BungeeCord forwarding in `spigot.yml`:

```yaml
settings:
  bungeecord: false
```

On Paper, also set `proxies.velocity.enabled` to `false` in `config/paper-global.yml`. On older Paper versions that use `paper.yml` (such as 1.18.2), set `settings.velocity-support.enabled` to `false` in that file.
{% endstep %}
{% step %}
### Configure FLP and start the server

1. Start the server once to let the plugins generate their configuration files, then stop it. Open `plugins/FastLoginPlus/config.yml`.
2. Review `premiumUuid`. The default is `true`; an existing offline server may need `false` to preserve its connection UUIDs. Read [UUIDs and player data](../accounts/uuid.md) before changing it.
3. Adjust `autoRegister`, `autoLogin`, `offline-whitelist` and `language` as needed. See [Bukkit and Folia configuration](../configuration/bukkit.md) for all options.
4. Follow the authentication plugin's setup instructions, then start the server.
{% endstep %}
{% endstepper %}

## Verify

Check the startup log for plugin loading errors. Test both premium login and password login with an existing account. See [troubleshooting](../operations/troubleshooting.md).
