# Fabric 配置

可开启[身份声明专用密钥](identity-claim-secret.md)验证. `identity-claim-secret` 默认 `false`, `identity-claim-secret-directory` 默认 `"secrets"`.

配置文件: Fabric 后端的 `config/fastloginplus-fabric.yml`. 停服修改后重启后端. 本文件只控制本地设置; Java 和 Bedrock 登录策略在 [Velocity 配置](velocity.md)中设置.

| 选项 | 默认值 | 作用 |
| --- | --- | --- |
| `language` | `en` | 后端默认消息语言, 可选[内置或自定义语言](../operations/languages.md). 例如 `it` 对应 `config/fastloginplus-fabric/lang/messages/messages_it.yml` |
| `use-client-language` | `false` | 仅玩家消息跟随[客户端语言](../operations/languages.md). 登录早期提示和控制台更新通知使用 `language`. 启动和诊断日志使用英文. |
| `debug` | `false` | 输出排障日志 |
| `check-update` | `true` | 在后台检查新版本, 不自动下载安装 |
| `update-check-interval` | `24` | 更新检查间隔, 单位为小时; 小于 1 时使用 24 |
| `allowed-proxy-ids` | 空 | 受信任的 Velocity 代理 UUID, 多个 UUID 用逗号分隔; 从代理 `plugins/fastloginplus/proxyId.txt` 获取 |

`allowed-proxy-ids` 不是转发密钥. 留空会影响依赖可信代理身份的 Bedrock 登录和正版绑定. 代理的 `forwarding.secret` 则填写在 FabricProxy-Lite 配置中. 安装与 EasyAuth 配置见 [Fabric 安装指南](../installation/fabric.md).
