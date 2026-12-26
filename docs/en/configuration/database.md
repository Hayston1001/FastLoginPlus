# Database configuration

## Which database?

Standalone FLP stores its premium/cracked records on that server. Proxy deployments use the **proxy's** FLP database; classic backends do not open a second FLP list database in proxy mode. The auth plugin's database remains a separate local account store, including EasyAuth on Fabric.

SQLite is the default. Proxy deployments support the same local SQLite store as standalone servers; it is part of FLP's own storage support, not something the proxy software provides. Do not put one SQLite file on a network share for several processes or copy a live database without a consistent backup. Multi-proxy or multi-backend account synchronization needs its own design and testing; choosing MySQL does not solve every cross-server race or local-account mismatch.

## Supported database versions

BungeeCord and Velocity builds support:

| Database | Version |
| --- | --- |
| SQLite | 3.36.0 or newer |
| MySQL | 8.4 or newer |
| MariaDB | 11.4 or newer |

Bukkit and Folia use server-provided JDBC drivers; Fabric has no FLP list database on the backend and needs no database driver.

## Configure MySQL or MariaDB

If you do not need an external database, keep the default SQLite configuration. To use MySQL or MariaDB:

1. Create a database and dedicated account on the database server, granting it the permissions required for that database.
2. Stop the server running FLP. On a standalone server, edit its `plugins/fastloginplus/config.yml`; in a proxy deployment, edit that path on the proxy.
3. Change the existing options below, replacing the examples with your actual details:

   ```yaml
   driver: 'mysql'
   database: 'fastloginplus'
   host: '127.0.0.1'
   port: 3306
   username: 'flp_user'
   password: 'replace-with-database-password'
   useSSL: true
   sslMode: REQUIRED
   ```

4. On BungeeCord and Velocity, use `driver: 'mysql'` for MySQL Connector/J or `driver: 'mariadb'` for MariaDB Connector/J; both include all three JDBC drivers. Standalone Bukkit/Folia use `driver: 'mysql'` for MySQL or MariaDB with the server-provided Connector/J. Check that the database accepts TLS connections.
5. Start the server and check for database connection errors. Existing SQLite data is not migrated automatically when you change the configuration; back it up and plan the migration separately before switching an existing server.

These settings configure FLP's list database, not the authentication plugin's account database.

## Choose a credential source

FLP reads `username` and `password` from `config.yml` by default, even if a credentials file or environment variables exist. SQLite needs neither field.

### Separate file

1. Create `credentials.yml` beside `config.yml` on the standalone server or proxy. Restrict read access to the server account and exclude the file from version control.
2. Enter both values as quoted strings in `credentials.yml`:

   ```yaml
   username: 'flp_user'
   password: 'replace-with-database-password'
   ```

3. Set `credentials-source: 'file'` in `config.yml`. Keep the connection settings there. Restart and check that FLP can read the expected player list.

### Environment variables

1. In your hosting panel, container or service settings, set `FLP_DB_USERNAME` and `FLP_DB_PASSWORD` for the process running the standalone server or proxy. FLP does not load `.env` files itself.
2. Set `credentials-source: 'env'` in `config.yml`. Restart the process with the new environment and verify that FLP can read the expected player list.

### Switching sources

FLP leaves existing credentials in `config.yml` untouched. Remove real values before sharing the file. To switch back, enter valid credentials in `config.yml`, set `credentials-source: 'config'` and restart.

If the source is unknown, unreadable or missing a required value, FLP stops database initialization. It never tries another source or switches to SQLite. For an intentionally empty password, use `password: ''` in YAML or set `FLP_DB_PASSWORD` to an empty string in the process environment.

## Options

| Option | Default | Meaning |
| --- | --- | --- |
| `driver` | `sqlite` | On both proxies: `sqlite`, `mysql` (MySQL Connector/J) or `mariadb` (MariaDB Connector/J), all included. Bukkit/Folia: `sqlite` or `mysql` |
| `database` | `{pluginDir}/FastLogin.db` | SQLite path; for MySQL, database name instead |
| `table-prefix` | `''` | Prefix for the FLP list table. Changing it selects another table without copying records. |
| `host` | `127.0.0.1` | MySQL host |
| `port` | `3306` | MySQL port |
| `credentials-source` | `config` | Read both fields from `config.yml` (`config`), `credentials.yml` (`file`) or environment variables (`env`) |
| `username` | `myUser` | Dedicated database user in `config` mode |
| `password` | `myPassword` | Database password in `config` mode. Keep it private. |
| `timeout` | `30` | Connection-pool acquisition timeout, seconds |
| `lifetime` | `1800` | Pool connection maximum lifetime, seconds; 0 means unlimited; positive values below 300 are clamped |
| `useSSL` | `true` | Use `sslMode` for MySQL/MariaDB. `false` disables TLS and ignores `sslMode`. |
| `sslMode` | `REQUIRED` | Require encryption without checking the server's identity. |
| `allowPublicKeyRetrieval` | `false` | Allow the driver to request the server's RSA public key during password authentication. |
| `ServerRSAPublicKeyFile` | Unset | Path to a trusted server public key on the FLP host. Takes precedence over retrieval. |

These FLP options do not configure EasyAuth's storage. Fabric's supported integration uses EasyAuth's local SQLite and separately reads its account state. Do not add `driver` to Fabric's backend-local YAML.

## Separate lists in one database

Prefer a separate database for each independent list. If your host provides only one database, set a different `table-prefix` on each standalone server or proxy. For example, `table-prefix: 'lobby_'` selects `lobby_premium` with index `idx_lobby_premium_uuid`. The default uses `premium` and `idx_premium_uuid`. This setting does not affect authentication plugin accounts or grant separate access permissions.

Quote the value. Use up to 32 ASCII letters, digits or underscores. SQLite reserves names beginning with `sqlite_`. Invalid values stop database setup. Avoid prefixes that differ only in case: some databases treat them as identical.

### Keep an existing list when changing the prefix

{% hint style="warning" %}
Stop all writers and back up the database and configuration first. Check that the destination table and index names are free. Changing only the configuration can open an empty list or another server's list.
{% endhint %}

1. To move from `''` to `'lobby_'`, run the commands for your database. Verify the old UUID index belongs to the source table. If it is absent, skip the `DROP INDEX` operation. FLP recreates the index on startup.

   **MySQL/MariaDB**

   ```sql
   RENAME TABLE premium TO lobby_premium;
   ALTER TABLE lobby_premium DROP INDEX idx_premium_uuid;
   ```

   **SQLite**

   ```sql
   BEGIN;
   ALTER TABLE premium RENAME TO lobby_premium;
   DROP INDEX idx_premium_uuid;
   COMMIT;
   ```

2. Set `table-prefix: 'lobby_'` in `config.yml` and restart. Check startup logs, the row count and a few known players before allowing logins.
3. To revert after a successful switch, stop all writers again. Swap the table names in the rename command, drop `idx_lobby_premium_uuid` from `premium`, restore `table-prefix: ''` and restart. If a step failed, inspect the actual names before continuing or restore the matching backups.

## MySQL/MariaDB setup precautions

New configurations require TLS. If the database cannot provide it, FLP cannot open the list database. Existing explicit settings such as `useSSL: false` survive configuration refresh. To enable encryption, check server support and set both options as in the example. For remote databases, prefer `VERIFY_IDENTITY` with a trusted certificate and a matching hostname.

If you must connect without TLS on a trusted network, full authentication with `caching_sha2_password` may require an RSA key. Obtain the server's public key through a trusted channel and set `ServerRSAPublicKeyFile` on the FLP host. Leave `allowPublicKeyRetrieval` off: an attacker on the network could substitute a key during retrieval. RSA protects only the password exchange. If you use TLS, normally leave both RSA options at their defaults.

Keep `lifetime` below the server's idle timeout. BungeeCord and Velocity include SQLite, MySQL Connector/J and MariaDB Connector/J. Bukkit/Folia normally use server-provided JDBC drivers; check that your driver supports your Java version and chosen TLS mode.

## Backup and errors

Back up FLP records, auth accounts, pending queues, proxy IDs and player data together. A FLP-only backup cannot restore passwords or undo world-data changes. On read/write failures, inspect the error and persistent state before retrying account commands. Database failures must not be "fixed" by treating every name as new.

See [backup and upgrades](../operations/upgrading.md) and [list semantics](../accounts/lists.md).
