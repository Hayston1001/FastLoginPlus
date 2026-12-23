# Standalone Folia

Use this guide only when players connect directly to this server. Behind a proxy, use the [Velocity](velocity.md) or [BungeeCord](bungeecord.md) guide instead.

## Before installing

- Check [Java and dependency requirements](../overview/requirements.md).
- Choose one [supported authentication plugin](../integrations/auth-plugins.md). Check that both the plugin and ProtocolLib support your Folia version.
- Back up the world, player data, auth database and any existing FLP data. Decide whether players should keep their existing UUIDs before first login.

## Installation

On a new server, start it once to generate the server configuration files, then stop it. Keep the server closed to players during setup.

{% stepper %}
{% step %}
### Install the plugins

With the server stopped, install these plugins:

| Plugin | Location |
| --- | --- |
| FLP **Folia** edition | Folia `plugins/` |
| ProtocolLib | Folia `plugins/` |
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

In `config/paper-global.yml`, set `proxies.velocity.enabled` to `false` to disable Velocity forwarding.
{% endstep %}
{% step %}
### Configure FLP and start the server

1. Start the server once to let the plugins generate their configuration files, then stop it. Open `plugins/FastLoginPlus/config.yml`.
2. Review `premiumUuid`. The default is `true`; an existing offline server may need `false` to preserve its connection UUIDs. Read [UUIDs and player data](../accounts/uuid.md) before changing it.
3. Adjust `autoRegister`, `autoLogin`, `offline-whitelist` and `language` as needed. See [Bukkit and Folia configuration](../configuration/bukkit.md) for all options.
4. Follow the authentication plugin's setup instructions, then start the server.
{% endstep %}
{% endstepper %}

{% hint style="warning" %}
Folia permissions use `fastloginplus.folia.command.*`, not `fastloginplus.bukkit.command.*`.
{% endhint %}

## Verify

Check the startup log for plugin loading errors. Test both premium login and password login with an existing account. See [troubleshooting](../operations/troubleshooting.md).
