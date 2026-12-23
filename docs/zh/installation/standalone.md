# Spigot/Paper 独立服

本页只适用于玩家直接连接的服务器. 位于代理后面时, 应使用 [Velocity](velocity.md) 或 [BungeeCord](bungeecord.md) 指南.

## 安装前

- 检查 [Java 与依赖要求](../overview/requirements.md).
- 选择一个[支持的认证插件](../integrations/auth-plugins.md).
- 获取与服务端兼容的 ProtocolLib 构建. Spigot/Paper 1.18.2 已使用 [ProtocolSupport](../integrations/protocol-libraries.md) 时, 无需为 FLP 另装 ProtocolLib.
- 备份世界, 玩家数据, 认证数据库和已有 FLP 数据. 首次登录前确定是否保留现有 UUID.

## 安装步骤

新服先启动一次生成服务端配置文件, 再停服. 安装期间暂不开放玩家连接.

{% stepper %}
{% step %}
### 安装插件

停服后安装以下插件:

| 插件 | 位置 |
| --- | --- |
| FLP 的 **Bukkit** 版本 | Spigot/Paper 的 `plugins/` |
| ProtocolLib | Spigot/Paper 的 `plugins/` |
| 认证插件 | 参照插件要求 |
{% endstep %}
{% step %}
### 配置服务器

在 `server.properties` 中设置:

```properties
online-mode=false
```

在 `spigot.yml` 中关闭 BungeeCord 转发:

```yaml
settings:
  bungeecord: false
```

Paper 还需在 `config/paper-global.yml` 中将 `proxies.velocity.enabled` 设为 `false`. 使用 `paper.yml` 的旧版 Paper (如 1.18.2) 将 `settings.velocity-support.enabled` 设为 `false`.
{% endstep %}
{% step %}
### 配置 FLP 并启动

1. 启动服务器一次, 等待插件生成配置文件后停服. 打开 `plugins/FastLoginPlus/config.yml`.
2. 检查 `premiumUuid`. 默认值为 `true`; 已有离线服可能需要 `false` 来保留现有连接 UUID. 修改前先阅读 [UUID 与玩家数据](../accounts/uuid.md).
3. 根据需要调整 `autoRegister`, `autoLogin`, `offline-whitelist` 和 `language`. 完整配置项说明见 [Bukkit 和 Folia 配置](../configuration/bukkit.md).
4. 按认证插件的要求完成配置, 再启动服务器.
{% endstep %}
{% endstepper %}

## 验证

确认启动日志没有插件加载错误, 再用测试账号检查正版登录和已有密码账号登录. 参阅[故障排查](../operations/troubleshooting.md).
