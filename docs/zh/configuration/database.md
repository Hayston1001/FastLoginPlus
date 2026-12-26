# 数据库配置

## 哪个数据库

独立服 FLP 在本端保存 premium/cracked 记录. 代理部署以**代理** FLP 数据库为准, 经典后端在代理模式下不再打开第二个 FLP 名单数据库. 认证插件数据库是另一份本地账号存储, Fabric 上的 EasyAuth 也是如此.

SQLite 是默认方案. 代理部署同样支持本地 SQLite 存储, 这是 FLP 自带的存储支持, 不由代理软件提供. 不要让多个进程在网络共享盘使用同一个 SQLite 文件, 不要未经一致性备份直接复制运行中的数据库. 多代理或多后端账号同步需要单独设计与测试, 选择 MySQL 并不能解决所有跨服竞争和本地账号不一致.

## 支持的数据库版本

BungeeCord 和 Velocity 版 FLP 支持:

| 数据库 | 版本 |
| --- | --- |
| SQLite | 3.36.0 及以上 |
| MySQL | 8.4 及以上 |
| MariaDB | 11.4 及以上 |

Bukkit、Folia 使用服务端提供的 JDBC 驱动; Fabric 后端没有 FLP 名单数据库, 不需要数据库驱动.

## 配置 MySQL 或 MariaDB

不需要外部数据库时, 保持默认的 SQLite 配置即可. 如需使用 MySQL 或 MariaDB:

1. 在数据库服务器创建数据库和专用账号, 并授予该账号访问此数据库所需的权限.
2. 停止 FLP 所在服务器. 独立服编辑本机的 `plugins/fastloginplus/config.yml`; 代理部署编辑代理的同一路径.
3. 修改文件中已有的以下选项, 将示例值替换为实际信息:

   ```yaml
   driver: 'mysql'
   database: 'fastloginplus'
   host: '127.0.0.1'
   port: 3306
   username: 'flp_user'
   password: '替换为数据库密码'
   useSSL: true
   sslMode: REQUIRED
   ```

4. BungeeCord 和 Velocity 使用 MySQL Connector/J 时填 `driver: 'mysql'`, 使用 MariaDB Connector/J 时填 `driver: 'mariadb'`; 两个代理均内置三个 JDBC 驱动. 独立运行的 Bukkit/Folia 连接 MySQL 或 MariaDB 时填 `driver: 'mysql'`, 使用服务端提供的 Connector/J. 确认数据库支持 TLS 连接.
5. 启动服务器并检查数据库连接错误. 原有 SQLite 数据不会因为修改配置而自动迁移, 切换已有服务器前应备份并另行安排数据迁移.

这些是 FLP 名单数据库设置, 不会配置或迁移认证插件的账号数据库.

## 选择数据库凭据来源

即使已有凭据文件或环境变量, FLP 默认仍从 `config.yml` 读取 `username` 和 `password`. SQLite 无需填写这两项.

### 独立文件

1. 在独立服或代理的 `config.yml` 同目录创建 `credentials.yml`. 只允许运行服务端的账号读取该文件, 并将它排除在版本控制之外.
2. 在 `credentials.yml` 中填写以下两项, 值用引号括起来:

   ```yaml
   username: 'flp_user'
   password: '替换为数据库密码'
   ```

3. 在 `config.yml` 中设置 `credentials-source: 'file'`, 其他连接参数留在原处. 重启后检查 FLP 能否读取预期的玩家名单.

### 环境变量

1. 在托管面板、容器或系统服务中, 为运行独立服或代理的进程设置 `FLP_DB_USERNAME` 和 `FLP_DB_PASSWORD`. FLP 不会自行加载 `.env` 文件.
2. 在 `config.yml` 中设置 `credentials-source: 'env'`. 使用新的环境变量重启进程, 检查 FLP 能否读取预期的玩家名单.

### 切换来源

切换来源后, FLP 会保留 `config.yml` 中原有的用户名和密码. 分享文件前请清除真实凭据. 如需切回, 在 `config.yml` 中填入有效的用户名和密码, 设置 `credentials-source: 'config'` 并重启.

如果来源无效、无法读取或缺少必填项, FLP 会停止初始化数据库, 不会尝试其他来源或改用 SQLite. 如果密码确实为空, 请在 YAML 中写 `password: ''`, 或在进程环境中将 `FLP_DB_PASSWORD` 设为空字符串.

## 选项

| 选项 | 默认值 | 含义 |
| --- | --- | --- |
| `driver` | `sqlite` | 两个代理可选 `sqlite`, `mysql` (MySQL Connector/J) 或 `mariadb` (MariaDB Connector/J), 三个驱动均已内置. Bukkit/Folia 可选 `sqlite` 或 `mysql` |
| `database` | `{pluginDir}/FastLogin.db` | SQLite 路径, MySQL 时改为数据库名 |
| `table-prefix` | `''` | FLP 名单表前缀. 修改后使用另一张表, 不会复制原有记录 |
| `host` | `127.0.0.1` | MySQL 主机 |
| `port` | `3306` | MySQL 端口 |
| `credentials-source` | `config` | 从 `config.yml` (`config`)、`credentials.yml` (`file`) 或环境变量 (`env`) 读取用户名和密码 |
| `username` | `myUser` | `config` 模式下使用的数据库专用账号 |
| `password` | `myPassword` | `config` 模式下使用的数据库密码, 请保密 |
| `timeout` | `30` | 连接池获取连接的超时, 秒 |
| `lifetime` | `1800` | 连接最大存活秒数; 0 不限制, 小于 300 的正值会被提升 |
| `useSSL` | `true` | MySQL/MariaDB 按 `sslMode` 连接. 设为 `false` 会关闭 TLS 并忽略 `sslMode` |
| `sslMode` | `REQUIRED` | 默认要求加密连接, 不验证数据库服务器身份 |
| `allowPublicKeyRetrieval` | `false` | 允许驱动在密码认证时向数据库服务器请求 RSA 公钥 |
| `ServerRSAPublicKeyFile` | 未设置 | FLP 所在机器上的可信服务器公钥路径. 指定后优先使用文件并关闭在线获取 |

这些 FLP 选项不配置 EasyAuth 存储. Fabric 支持的组合使用 EasyAuth 本地 SQLite 并另外读取账号状态. 不要向 Fabric 后端本地 YAML 添加 `driver`.

## 在同一个数据库里分开保存名单

独立的名单优先使用不同的数据库. 如果托管商只提供一个数据库, 可以在各独立服或代理上设置不同的 `table-prefix`. 例如 `table-prefix: 'lobby_'` 使用表 `lobby_premium` 和索引 `idx_lobby_premium_uuid`. 默认使用表 `premium` 和索引 `idx_premium_uuid`. 前缀不影响认证插件账号, 也不能隔离数据库访问权限.

请用引号包住前缀. 最多 32 个字符, 只允许英文字母、数字和下划线. SQLite 保留以 `sqlite_` 开头的名称. 非法值会导致数据库初始化失败. 部分数据库不区分表名大小写, 请避免仅用大小写区分前缀.

### 修改前缀时保留原名单

{% hint style="warning" %}
先停止所有会写入名单的服务, 备份数据库和配置, 确认目标表名和索引名未被占用. 只改配置可能会打开一份空名单或其他服务器的名单.
{% endhint %}

1. 以下以从 `''` 改为 `'lobby_'` 为例. 按数据库类型执行相应命令. 先确认旧 UUID 索引属于原表. 如果没有该索引, 跳过删除索引的语句. FLP 会在启动时重建索引.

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

2. 在 `config.yml` 设置 `table-prefix: 'lobby_'` 并重启. 开放登录前检查启动日志、记录总数和几名已知玩家的名单状态.
3. 切换成功后如需回退, 再次停服, 对调改名语句中的两个表名, 删除 `premium` 表上的 `idx_lobby_premium_uuid`, 恢复 `table-prefix: ''` 并重启. 如果中途出错, 先核对实际表名和索引名再继续, 或恢复配套备份.

## MySQL/MariaDB 注意事项

新配置默认要求 TLS. 如果数据库不支持 TLS, FLP 将无法打开名单数据库. 刷新配置会保留已有的显式设置, 包括 `useSSL: false`. 要开启加密, 请先确认数据库支持 TLS, 再按示例设置这两项. 远程连接建议使用 `VERIFY_IDENTITY`, 配置信任的证书并填写与证书匹配的主机名.

如果在可信网络中确实需要关闭 TLS, 使用 `caching_sha2_password` 完整认证时可能需要 RSA 公钥. 请通过可信渠道取得数据库服务器公钥, 在 FLP 所在机器上设置 `ServerRSAPublicKeyFile`. 建议保持 `allowPublicKeyRetrieval: false`, 在线获取时攻击者可能替换公钥. RSA 只保护密码交换过程. 使用 TLS 时通常保留两项 RSA 默认值即可.

`lifetime` 应低于数据库服务器空闲超时. BungeeCord 和 Velocity 内置 SQLite、MySQL Connector/J 和 MariaDB Connector/J. Bukkit/Folia 通常使用服务器提供的 JDBC 驱动, 请确认驱动兼容当前 Java 版本和所选 TLS 模式.

## 备份与错误

应一起备份 FLP 记录, 认证账号, 待转发队列, 代理 ID 和玩家数据. 只备份 FLP 不能恢复密码或撤销世界数据变化. 读写失败后先检查错误和持久化状态, 再重试账号命令, 不能通过把所有名字当成新账号来"修复"数据库故障.

另见[备份与升级](../operations/upgrading.md), [名单语义](../accounts/lists.md).
