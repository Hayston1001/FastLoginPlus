# Velocity 与 Fabric+EasyAuth

在 Velocity 和 Fabric 后端分别安装 FLP, Java 客户端无需安装. 后端需要 EasyAuth, 并通过 FabricProxy-Lite 使用 Velocity modern forwarding. 不支持 Fabric 独立服或 BungeeCord 转发.

## 安装前

- Fabric 后端使用 Java 25 和兼容的 Fabric API. 详见 [Java 与依赖要求](../overview/requirements.md).
- 按下表选择与后端版本匹配的 FLP 和 [EasyAuth](../integrations/auth-plugins.md). 每个后端只安装一个 FLP JAR.
- 用防火墙限制后端端口, 只允许受信任的 Velocity 代理连接.
- 备份世界, 玩家数据, 认证数据库和已有 FLP 数据. 首次登录前确定是否保留现有 UUID.

| Minecraft | FLP 文件后缀 | Fabric Loader 最低版本 | FabricProxy-Lite | EasyAuth |
| --- | --- | --- | --- | --- |
| 26.2 | `-fabric-26.2.jar` | 0.19.3 | 兼容版本 | 3.4.x (参考版本: 3.4.4) |
| 26.3 (FLP 测试版) | `-fabric-26.3.jar` | 0.20.1 | >=2.12.0 | 3.5.3 |
| 26.4 (FLP 测试版) | `-fabric-26.4.jar` | 0.20.1 | >=2.13.0 | 3.5.3 |

## 安装步骤

以下路径分别以代理或后端的根目录为起点. 新服先分别启动 Velocity 和 Fabric 生成配置文件, 再停服. 安装期间暂不开放玩家连接.

{% stepper %}
{% step %}
### 安装插件和 Mod

停止代理和后端, 安装以下插件和 Mod:

| 插件 | 位置 |
| --- | --- |
| FLP 的 **Velocity** 版本 | Velocity 代理的 `plugins/` |
| FLP 的 **Fabric** 版本 | Fabric 后端的 `mods/` |
| Fabric API, FabricProxy-Lite 和 EasyAuth | Fabric 后端的 `mods/` |

{% hint style="warning" %}
不要同时安装 FabricProxy 和 FabricProxy-Lite.
{% endhint %}
{% endstep %}
{% step %}
### 配置 Velocity

打开代理根目录的 `velocity.toml`, 修改顶层选项:

```toml
online-mode = false
player-info-forwarding-mode = "modern"
```

在 `[servers]` 中核对 Fabric 后端的地址和端口, 确认 `try` 列表中的服务器名与上面定义的名称一致.

启动 Velocity 一次, 等待 FLP 生成配置文件后停止代理. 打开 `forwarding-secret-file` 指定的密钥文件 (默认 `forwarding.secret`), 下一步需要用到其中的内容.
{% endstep %}
{% step %}
### 配置 Fabric 后端

在后端的 `server.properties` 中设置:

```properties
online-mode=false
```

启动后端一次, 等待各 Mod 生成配置文件后停服. 打开 `config/FabricProxy-Lite.toml`, 将 `secret` 设为代理密钥文件的内容, 保留双引号.
{% endstep %}
{% step %}
### 配置 EasyAuth

新服在后端的 `config/EasyAuth/storage.conf` 中使用 `database-type=sqlite`. 其他 EasyAuth 存储尚未验证. 已有账号的服务器请先备份并迁移数据, 不要直接切换存储.

在 `config/EasyAuth/main.conf` 中设置:

| 选项 | 必要值 |
| --- | --- |
| `premium-auto-login` | `false` |
| `offline-by-default` | `false` |
| `floodgate-auto-login` | `false` |
| `session-timeout` | `-1` |
| `enable-global-password` | 建议 `false`; 若启用, `single-use-global-password` 必须为 `true` |

在 `config/EasyAuth/extended.conf` 中设置:

| 选项 | 必要值 |
| --- | --- |
| `skip-all-auth-checks` | `false` |
| `allow-all-packets` | `false` |
{% endstep %}
{% step %}
### 将 Velocity 的代理 ID 加入后端白名单

1. 打开代理的 `plugins/fastloginplus/proxyId.txt`, 复制其中的 UUID.
2. 打开后端的 `config/fastloginplus-fabric.yml`, 将 `allowed-proxy-ids` 设为该 UUID. 多个 UUID 用英文逗号分隔.

{% hint style="warning" %}
代理 ID 与转发密钥不能互换, 请勿公开.
{% endhint %}
{% endstep %}
{% step %}
### 配置代理上的 FLP 并启动

1. 打开代理上的 `plugins/fastloginplus/config.yml`, 保持 `verify-backend-messages: true`.
2. 检查 `premiumUuid`. 默认值为 `true`; 已有离线服可能需要 `false` 来保留现有连接 UUID. 修改前先阅读 [UUID 与玩家数据](../accounts/uuid.md).
3. 根据需要调整 `autoRegister`, `autoLogin`, `offline-whitelist` 和 `language`. 完整配置项说明见 [Velocity 配置](../configuration/velocity.md).
4. 启动 Fabric 后端, 等待 EasyAuth 和 FLP 加载完成, 再启动 Velocity.
{% endstep %}
{% endstepper %}

{% hint style="info" %}
修改 [Fabric 后端配置](../configuration/fabric.md)后需要重启后端. 不支持 `/flp reload`.
{% endhint %}

## 验证

1. 检查代理和后端的启动日志. 如果后端提示 `EasyAuth is unavailable`, 按日志核对 EasyAuth 配置和数据库, 修正后重启后端.
2. 通过 Velocity 的地址连接, 分别测试正版登录和已有密码账号登录. 未[绑定正版](../accounts/binding.md)的密码账号仍需输入密码. 确认玩家无法从公网直接连接后端端口.

相关参考: [Velocity 转发指南](https://docs.papermc.io/velocity/player-information-forwarding/), [FabricProxy-Lite](https://github.com/OKTW-Network/FabricProxy-Lite), [Bedrock 集成](../integrations/bedrock.md), [FLP 故障排查](../operations/troubleshooting.md).
