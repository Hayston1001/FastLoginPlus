# BungeeCord 与 Spigot/Paper/Folia

本页以 BungeeCord 代理和安装了认证插件的 Spigot/Paper/Folia 后端为例. 如果后端是 Fabric, 请使用 [Velocity 与 Fabric+EasyAuth 指南](fabric.md).

## 安装前

- 检查 [Java 与依赖要求](../overview/requirements.md).
- 选择一个[支持的认证插件](../integrations/auth-plugins.md).
- 备份世界, 玩家数据, 认证数据库和已有 FLP 数据. 首次登录前确定是否保留现有 UUID.

## 安装步骤

以下路径分别以代理或后端的根目录为起点. 新服如果还没有配置文件, 先分别启动 BungeeCord 和后端生成文件, 再停服. 修改 YAML 时保留已有配置, 在对应位置修改键值, 不要重复添加同名配置段.

{% stepper %}
{% step %}
### 安装插件

停止代理和所有后端, 将以下插件放入各自的 `plugins/` 目录:

| 插件 | 位置 |
| --- | --- |
| FLP 的 **BungeeCord** 版本 | BungeeCord 代理 |
| FLP 的 **Bukkit** 版本 | Spigot/Paper 认证后端 |
| FLP 的 **Folia** 版本 | Folia 认证后端 |
| 认证插件 | 参照插件要求 |

这个部署方式下 FLP 不需要 ProtocolLib.
{% endstep %}
{% step %}
### 配置 BungeeCord

打开 BungeeCord 根目录的 `config.yml`, 修改顶层的两个选项:

```yaml
online_mode: false
ip_forward: true
```

`online_mode: false` 允许 FLP 按需验证正版玩家. `ip_forward: true` 让代理向后端转发玩家的 IP 和 UUID.

在同一文件中核对 `servers` 下各后端的 `address`, 填写代理能访问的 `主机名或IP:端口`. 端口应与对应后端 `server.properties` 的 `server-port` 一致. 检查 `listeners` 中的 `priorities`, 确认首选服务器名与 `servers` 下的名称一致.

如果要允许没有签名公钥的旧版客户端登录, 请检查代理的 `enforce_secure_profile` 是否为 `false`.
{% endstep %}
{% step %}
### 在每个后端启用 BungeeCord 转发

在每个 Spigot/Paper/Folia 后端的 `server.properties` 中设置:

```properties
online-mode=false
```

在同一后端的 `spigot.yml` 中找到 `settings`, 将 `bungeecord` 设为 `true`:

```yaml
settings:
  bungeecord: true
```

{% endstep %}
{% step %}
### 仅 Paper/Folia: 设置代理在线模式并关闭 Velocity 转发

Spigot 跳过这一步. Paper 和 Folia 按实际生成的文件选择以下一种配置.

**使用 `config/paper-global.yml` 的 Paper 和 Folia:** 找到 `proxies`, 修改以下两项:

```yaml
proxies:
  bungee-cord:
    online-mode: false
  velocity:
    enabled: false
```

**使用 `paper.yml` 的旧版 Paper (如 1.18.2):** 找到 `settings`, 修改以下两项:

```yaml
settings:
  bungee-online-mode: false
  velocity-support:
    enabled: false
```

这里的 BungeeCord 在线模式要与代理的 `online_mode` 一致. 即使代理处于离线模式, `spigot.yml` 中的 `settings.bungeecord` 仍需保持 `true`.
{% endstep %}
{% step %}
### 将 BungeeCord 的代理 ID 加入每个认证后端的白名单

1. 暂不开放玩家连接. 启动代理和后端一次, 等待 FLP 生成配置文件, 然后停止两端. 首次启动时, 后端可能会提示 `allowed-proxies.txt` 中没有有效的代理 ID.
2. 打开 BungeeCord 根目录的 `config.yml`, 找到顶层的 `stats`, 只复制冒号后的 UUID. 保留原值并妥善保管, 不要公开.
3. 打开每个认证后端的 `plugins/FastLoginPlus/allowed-proxies.txt`, 将 UUID 单独写成一行, 不带 `stats:`, 引号或列表符号. 多个受信任的代理各占一行.
4. 如果后端没有生成该文件, 先检查 FLP 是否加载成功, 以及 `spigot.yml` 中的 `settings.bungeecord` 是否已设为 `true`. 修改白名单后需要重启后端.
{% endstep %}
{% step %}
### 配置代理上的 FLP 并启动

1. 打开代理上的 `plugins/FastLoginPlus/config.yml`, 保持 `verify-backend-messages: true`. 如果代理拒绝后端消息, 先核对白名单中的 UUID 与代理的 `stats` 是否一致.
2. 检查 `premiumUuid`. 默认值为 `true`; 已有离线服可能需要 `false` 来保留现有连接 UUID. 修改前先阅读 [UUID 与玩家数据](../accounts/uuid.md).
3. 根据需要调整 `autoRegister`, `autoLogin`, `offline-whitelist` 和 `language`. 完整配置项说明见 [BungeeCord 配置](../configuration/bungeecord.md).
4. 启动各后端, 等待认证插件和 FLP 加载完成, 再启动 BungeeCord.
{% endstep %}
{% endstepper %}

{% hint style="info" %}
账号命令在后端执行, 不在 BungeeCord 控制台执行. [命令说明](../accounts/commands.md)
{% endhint %}

## 验证

1. 检查代理和后端的启动日志, 确认插件加载成功. 在每个认证后端搜索 `Loaded` 和 `proxy IDs from allowed-proxies.txt`, 确认加载的代理数量与预期一致且大于 0.
2. 通过 BungeeCord 的地址连接, 分别测试正版登录和已有密码账号登录. 确认玩家无法从公网直接连接后端端口.

相关参考: [BungeeCord IP 转发指南](https://www.spigotmc.org/wiki/bungeecord-ip-forwarding/), [Paper 全局配置](https://docs.papermc.io/paper/reference/global-configuration/), [FLP 故障排查](../operations/troubleshooting.md).
