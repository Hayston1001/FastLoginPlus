# ProtocolLib and ProtocolSupport

**Use a compatible ProtocolLib build on modern standalone Spigot/Paper servers and on standalone Folia.** FLP uses it to handle login packets for premium verification. You also need an [authentication plugin](auth-plugins.md) to manage password accounts.

When you run FLP on Velocity or BungeeCord, the proxy handles premium verification. FLP needs neither plugin on the backend. Other plugins may still require them.

{% hint style="warning" %}
Download the latest build from the [ProtocolLib build page](https://ci.dmulloy2.net/job/ProtocolLib/). Older builds lack the login packet definitions required by Minecraft 26.4.
{% endhint %}

## ProtocolSupport

The [ProtocolSupport README](https://github.com/ProtocolSupport/ProtocolSupport#readme) lists **Spigot/Paper 1.18.2** as the server platform. Versions 1.4.7 through 1.18 refer to connecting clients. The project does not list newer server versions or Folia.

If you already use ProtocolSupport for older clients on that server version, FLP can handle logins through it without ProtocolLib. When both plugins are enabled, FLP uses ProtocolSupport. Installing ProtocolLib alongside it will not switch FLP to ProtocolLib.

## How do I check the installation?

Restart the server and check the startup log to confirm that both FLP and your chosen plugin are enabled. Connect with a premium account and check that login follows your server policy. For ProtocolLib encryption response warnings, see [Troubleshooting](../operations/troubleshooting.md).
