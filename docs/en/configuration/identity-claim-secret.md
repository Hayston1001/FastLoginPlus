# Identity claim secrets

You can rotate the key used to sign Java and Bedrock identities without changing the proxy UUID or Velocity forwarding secret. Standalone servers need no changes.

| Setting | Default | Effect after restart |
| --- | --- | --- |
| `identity-claim-secret` | `false` | BungeeCord and Velocity sign with a dedicated key when enabled. Bukkit, Folia and Fabric backends require a dedicated signature when enabled. |
| `identity-claim-secret-directory` | `"secrets"` | Directory containing one `<proxy-uuid>.secret` per proxy. Relative paths start in the local FLP data folder, or `config/` on Fabric. Each server can use a different absolute or relative path. |

Use the local FLP `config.yml` or Fabric's `config/fastloginplus-fabric.yml`. An omitted switch keeps the existing behavior. When disabled, FLP leaves the directory untouched. The two ends never negotiate settings. A backend requiring dedicated signatures rejects missing or invalid signatures even with modern forwarding. With verification off, modern Paper/Folia may still accept Java identities through forwarding alone. A successful connection there does not confirm that the keys match.

## Enable signing and verification

{% hint style="warning" %}
Keep backend ports private, retain forwarding checks (including FabricProxy-Lite on Fabric) and keep the proxy allowlist. Anyone holding the same key can sign for that proxy. Restrict file and backup access. An absolute path outside the server folder lets you manage backups separately. The filename contains the proxy UUID, so keep it private too.
{% endhint %}

1. Stop new connections. Back up the current versions and configurations. Upgrade both ends together before enabling this option. Older versions and mismatched settings may reject logins.
2. Set `identity-claim-secret: true` on each proxy and restart it. If the file is missing, FLP generates a new 32-byte random key as Base64 text and prints a reminder. This also happens after accidental deletion or a change to an empty directory.
3. Securely copy each file unchanged to the configured directory on every trusted backend. Check the proxy UUID against `allowed-proxies.txt` or Fabric's `allowed-proxy-ids`. No extra mapping is needed.
4. Enable the same switch on each backend, restart and test through every proxy before reopening connections.

## Move, rotate or restore a key

To keep a key when changing directories, move its file before restarting. FLP does not move files or try another directory. A damaged or unreadable file stops proxy signing setup without being overwritten. Backends never generate keys. A missing or invalid file prevents that proxy's claims from being accepted. Check the directory, permissions, filename and allowlist, then restore the matching file and restart.

To rotate during maintenance, stop new connections and stop the proxy. Move its old file out of the active directory. Restart the proxy, distribute the newly generated file, restart all affected backends and test before reopening. There is no overlap period. For rollback, restore matching software, settings and keys on both ends while connections are closed. Never reuse a compromised key.
