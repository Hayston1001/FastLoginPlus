# 语言, 日志与更新检查

## 选择语言

经典平台在各自的 `config.yml` 中设置 `language`, 代理和后端可以使用不同语言. FLP 内置 `en` 和 `zh`. 如需自定义日语翻译, 将 UTF-8 文件保存到插件目录下的 `lang/messages/messages_ja.yml`, 再设置 `language: ja`. 无效的语言代码会回退到英文.

Fabric 在 `config/fastloginplus-fabric.yml` 中设置 `language`. 如需自定义消息, 编辑 `config/fastloginplus-fabric/lang/messages/` 下的 `messages_en.yml` 或 `messages_zh.yml`. Fabric 支持 `en` 和 `zh`, 其他非空值会触发警告并使用英文. 重启后端后生效.

## 自动迁移语言文件

启动时, FLP 先将插件根目录下的 `messages_*.yml` 移到 `lang/messages/`, 将 `webui_*.json` 移到 `lang/webui/`, 再生成缺少的默认文件. 自定义语言包也会一起迁移. Fabric 只迁移 `config/fastloginplus-fabric/` 下的消息文件. 配置文件位置不变.

如果新旧目录中有同名文件, FLP 会保留两份并输出警告, 使用 `lang/` 下的文件. 请对比两份文件, 将要保留的翻译补到新文件中. 如果移动失败, FLP 会继续读取可用的旧文件, 下次启动时重试.

## 缺失与过期消息

语言文件带 `_messages-version`. 启动时优先按内置选定语言补齐缺键, 英文兜底. 版本迁移可刷新能识别的旧默认值或误填英文默认值, 不覆盖真正自定义的值. 多余键保留并诊断, 不会静默删除. 不要手改版本标记来压制迁移.

YAML 损坏会报告并使用内置消息, 不使整个插件失效, 但不代表自定义文件已修好. 应修正语法并重启. 配置模板刷新与语言升级是不同机制, 语言覆盖文件保留注释/顺序, 不会整份重生成.

保留消息键与替换标记拼写. 经典平台有自己的颜色/多行约定, Fabric 玩家消息支持 `&` 颜色代码 (日志保持纯文本). 不要假设各平台对空值, 多行转义和标记处理完全一致, 应参照对应平台生成/内置文件.

## 诊断日志

在需要排查的进程设置 `debug: true` 并重启. 诊断消息使用插件常规日志级别, 不必调整日志框架 DEBUG 阈值. 代理问题要收集同一次连接的两端日志.

在 Bukkit, Folia, Velocity 和 BungeeCord 上, FLP 默认在连接日志中隐藏玩家 IP 和端口, 即使开启 `debug` 也一样. 排查 IP 转发时, 在需要查看地址的一端设置 `log-player-ip: true` 并重启该端. 此设置不会隐藏[面板审计日志](../web-panel/security.md)中的来源地址或封禁目标地址. 数据库, IP 封禁和管理面板仍使用实际地址. 服务器, 代理和其他插件也可能自行记录地址.

复现后关闭诊断和地址记录. 发布日志/配置前移除数据库密码, forwarding secret, 代理 ID 和个人信息. 不公开生成的认证凭据或整个认证数据库.

## 更新检查

`check-update: true` 开启后台 GitHub 发布检查. `update-check-interval: 24` 的单位是**小时**. 它不会下载/安装 JAR 或重启服务器. 经典后端可以通知管理员, Fabric 在日志报告更新. 检查器网络失败不代表玩家认证失败.

开发构建的版本标签可能与发布构建不同. 报告问题时记录实际版本, 提交和构建来源, 见[问题反馈](reporting.md).
