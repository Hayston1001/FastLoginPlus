# ProtocolLib 与 ProtocolSupport

**新版 Spigot/Paper 和 Folia 独立服请使用兼容的 ProtocolLib 构建.** FLP 通过它处理登录数据包, 完成正版验证. 管理密码账号还需要[认证插件](auth-plugins.md).

如果使用 Velocity 或 BungeeCord 运行 FLP, 代理负责正版验证, 后端无需为 FLP 安装这两个插件. 其他插件可能仍需要它们.

{% hint style="warning" %}
请从 [ProtocolLib 构建页](https://ci.dmulloy2.net/job/ProtocolLib/) 下载最新版本. 旧版构建缺少 26.4 登录所需的数据包定义.
{% endhint %}

## ProtocolSupport

[ProtocolSupport 官方说明](https://github.com/ProtocolSupport/ProtocolSupport#readme)列出的服务端是 **Spigot/Paper 1.18.2**. 其中 1.4.7 至 1.18 指可连接的客户端版本. 上游未列出更新的服务端或 Folia.

在上述旧版环境中, 如果已使用 ProtocolSupport 兼容旧客户端, FLP 可通过它处理登录, 无需另装 ProtocolLib. 如果两者都已启用, FLP 优先使用 ProtocolSupport. 同时安装 ProtocolLib 不会让 FLP 自动改用它.

## 如何确认安装成功?

重启服务器, 检查启动日志中所选插件和 FLP 是否都已启用. 再用正版客户端连接, 确认登录结果符合服务器策略. 如遇 ProtocolLib 加密响应告警, 请查看[故障排查](../operations/troubleshooting.md).
