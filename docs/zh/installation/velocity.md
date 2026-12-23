# Velocity 与 Spigot/Paper/Folia

本页介绍 Velocity 连接 Spigot/Paper/Folia 服务器的安装方法. 如果后端是 Fabric, 请使用 [Fabric 指南](fabric.md).

## 安装前

- 检查 [Java 与依赖要求](../overview/requirements.md).
- 选择一个[支持的认证插件](../integrations/auth-plugins.md).
- 同一台 Velocity 只能选择一种转发方式. Paper/Folia 推荐使用 `modern`. 如果有原生 Spigot 后端, 使用 `legacy`.
- 用防火墙限制后端端口, 只允许受信任的 Velocity 代理连接.
- 备份世界, 玩家数据, 认证数据库和已有 FLP 数据. 首次登录前确定是否保留现有 UUID.

## 安装步骤

以下路径分别以代理或后端的根目录为起点. 新服先分别启动 Velocity 和后端生成配置文件, 再停服. 安装期间暂不开放玩家连接.

{% stepper %}
{% step %}
### 安装插件

停止代理和所有后端, 将以下插件放入各自的 `plugins/` 目录:

| 插件 | 位置 |
| --- | --- |
| FLP 的 **Velocity** 版本 | Velocity 代理 |
| FLP 的 **Bukkit** 版本 | Spigot/Paper 认证后端 |
| FLP 的 **Folia** 版本 | Folia 认证后端 |
| 认证插件 | 参照插件要求 |

这个部署方式下 FLP 不需要 ProtocolLib.
{% endstep %}
{% step %}
### 配置 Velocity

打开代理根目录的 `velocity.toml`, 修改顶层选项. 以下以 `modern` 为例:

```toml
online-mode = false
player-info-forwarding-mode = "modern"
```

使用 `legacy` 时, 将 `player-info-forwarding-mode` 改为 `"legacy"`, 保持 `online-mode = false`.

在 `[servers]` 中核对各后端的地址和端口, 确认 `try` 列表中的服务器名与上面定义的名称一致.

启动 Velocity 一次, 等待 FLP 生成配置文件后停止代理. 使用 `modern` 时, 打开 `forwarding-secret-file` 指定的密钥文件 (默认 `forwarding.secret`), 下一步需要用到其中的内容.
{% endstep %}
{% step %}
### 配置每个后端

在 `server.properties` 中设置:

```properties
online-mode=false
```

在 `spigot.yml` 中找到 `settings.bungeecord`. 使用 `modern` 时设为 `false`, 使用 `legacy` 时设为 `true`.
{% endstep %}
{% step %}
### 仅 Paper/Folia: 配置转发方式

Spigot 跳过这一步. 按代理的转发方式选择以下一种配置.

**使用 `modern` 时**, 在 `config/paper-global.yml` 中找到 `proxies.velocity`, 将 `secret` 替换为代理密钥文件的内容:

```yaml
proxies:
  velocity:
    enabled: true
    online-mode: false
    secret: "填写转发密钥"
```

使用 `paper.yml` 的旧版 Paper (如 1.18.2) 在 `settings.velocity-support` 下修改相同的三个选项.

**使用 `legacy` 时**, 按实际生成的文件将以下两项都设为 `false`:

| 文件 | 关闭 Velocity 转发 | 设置代理在线模式 |
| --- | --- | --- |
| `config/paper-global.yml` | `proxies.velocity.enabled` | `proxies.bungee-cord.online-mode` |
| 旧版 `paper.yml` | `settings.velocity-support.enabled` | `settings.bungee-online-mode` |
{% endstep %}
{% step %}
### 将 Velocity 的代理 ID 加入每个认证后端的白名单

1. 启动各后端一次, 等待 FLP 生成配置文件后停服. 首次启动时, 后端可能会提示 `allowed-proxies.txt` 中没有有效的代理 ID.
2. 打开代理的 `plugins/fastloginplus/proxyId.txt`, 复制其中的 UUID.
3. 将 UUID 写入每个认证后端的 `plugins/FastLoginPlus/allowed-proxies.txt`, 每行一个 UUID. 修改后需要重启后端.

{% hint style="warning" %}
代理 ID 与转发密钥不能互换, 请勿公开.
{% endhint %}
{% endstep %}
{% step %}
### 配置代理上的 FLP 并启动

1. 打开代理上的 `plugins/fastloginplus/config.yml`, 保持 `verify-backend-messages: true`.
2. 检查 `premiumUuid`. 默认值为 `true`; 已有离线服可能需要 `false` 来保留现有连接 UUID. 修改前先阅读 [UUID 与玩家数据](../accounts/uuid.md).
3. 根据需要调整 `autoRegister`, `autoLogin`, `offline-whitelist` 和 `language`. 完整配置项说明见 [Velocity 配置](../configuration/velocity.md).
4. 启动各后端, 等待认证插件和 FLP 加载完成, 再启动 Velocity.
{% endstep %}
{% endstepper %}

{% hint style="info" %}
账号命令在后端执行, 不在 Velocity 控制台执行. [命令说明](../accounts/commands.md)
{% endhint %}

## 验证

1. 检查代理和后端的启动日志, 确认插件加载成功. 在每个认证后端搜索 `proxy IDs from allowed-proxies.txt`, 确认加载的代理数量与预期一致且大于 0.
2. 通过 Velocity 的地址连接, 分别测试正版登录和已有密码账号登录. 确认玩家无法从公网直接连接后端端口.

相关参考: [Velocity 转发指南](https://docs.papermc.io/velocity/player-information-forwarding/), [网络安全指南](https://docs.papermc.io/velocity/security/), [FLP 故障排查](../operations/troubleshooting.md).
