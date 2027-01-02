# 命令与权限

## 在哪里执行

在 **Bukkit/Folia 或 Fabric 后端**执行 `/flp`, 按支持范围使用游戏内或后端控制台. 当前 Velocity/BungeeCord 插件没有注册原生 `/flp`. 代理部署由后端把名单变更转发给代理, 不维护第二套 FLP 名单.

## Bukkit 与 Folia

下表 `<prefix>` 在 Bukkit/Paper 为 `fastloginplus.bukkit.command`, 在 Folia 为 `fastloginplus.folia.command`.

| 命令 | 权限 | 默认与作用 |
| --- | --- | --- |
| `/flp premium` | `<prefix>.premium` | 所有人; 请求自己的正版路径, 按配置确认 |
| `/flp premium <玩家>` | `<prefix>.premium.other` | 默认管理员; 授权其他名字 |
| `/flp cracked` | `<prefix>.cracked` | 管理员; 切换自己的名字为 cracked |
| `/flp cracked <玩家>` | `<prefix>.cracked.other` | 默认管理员; 修改其他名字 |
| `/flp delete <玩家>` | `<prefix>.delete` | 管理员; 删除非 premium FLP 记录 |
| `/flp` | 直接检查管理员身份 | 版本与用法 |

**没有实现 `delete.other` 检查**. Delete 必须指定名字, 只检查基础权限. Premium/cracked 的 `.other` 节点在描述符中包含基础权限. 权限插件可以修改实际授予结果.

`/flp` 子命令的别名为 `prem`, `unpremium`, `del`. 只有玩家可以切换自己的登录方式, 控制台必须指定玩家名.

代理模式下, Bukkit/Folia 后端需要在线玩家才能向代理发送账号变更. 没有玩家时, 请求会保存在 `pending-relay.json` 中, 等到该后端有玩家在线后发送; 重启不会清除待处理请求. 发送不代表操作已完成, 请检查最终反馈后再重复操作.

### AuthMe 6 命令

FLP 接管正版验证后, 默认会提示你使用对应的 `/flp` 命令. 在[后端配置](../configuration/bukkit.md)中设置 `replace-authme-commands: true` 后, 输入下表中的 AuthMe 命令就会直接执行对应的 FLP 命令.

{% hint style="warning" %}
切回离线模式前请备份 AuthMe 数据库. 开启替代后, `freemium` 和 `setfreemium` 可能删除 AuthMe 账号, 玩家需要重新注册. 详见 [AuthMe 账号处理规则](../integrations/authme.md).
{% endhint %}

| AuthMe 命令 | 带命名空间的写法 | 对应的 FLP 命令 |
| --- | --- | --- |
| `/premium` | `/authme:premium` | `/flp premium` |
| `/freemium` | `/authme:freemium` | `/flp cracked` |
| `/authme premium <玩家名>` | `/authme:authme premium <玩家名>` | `/flp premium <玩家名>` |
| `/authme setpremium <玩家名>` | `/authme:authme setpremium <玩家名>` | `/flp premium <玩家名>` |
| `/authme freemium <玩家名>` | `/authme:authme freemium <玩家名>` | `/flp cracked <玩家名>` |
| `/authme setfreemium <玩家名>` | `/authme:authme setfreemium <玩家名>` | `/flp cracked <玩家名>` |

前两条命令只操作自己, 不接受参数. 后四条管理员命令必须指定一个 Java 玩家名 (1 至 16 位, 仅限英文字母, 数字和下划线), 可以在游戏内, 后端控制台或 RCON 执行. 控制台输入时省略开头的 `/`. 漏填或格式错误时不会切换自己的账号.

在游戏内使用替代命令前必须先登录. 替代后按上表检查 FLP 权限, 管理员命令需要对应的 `.other` 权限. 仅有 AuthMe 权限不能获得 FLP 权限. 默认所有玩家都能申请正版登录, 只有管理员能切回离线模式.

## Fabric

| 命令 | 要求 |
| --- | --- |
| `/flp premium` | 玩家已登录状态正常的 EasyAuth 密码账号 |
| `/flp premium <玩家>` | 原版 gamemaster/管理员命令权限 |
| `/flp cracked` | gamemaster/管理员权限, 且自己的账号已经登录 |
| `/flp cracked <玩家>` | gamemaster/管理员命令权限 |
| `/flp delete <玩家>` | gamemaster/管理员命令权限, 本地账号不能仍处于绑定状态 |

Fabric 不使用 Bukkit 权限节点或经典别名, 没有注册裸 `/flp` 的版本/帮助处理和 `/flp reload`. 控制台指定玩家的命令需要在线玩家承载消息, 空服时报告失败, 不会持久化排队. 代理最终结果与后端即时转交提示不同.

## 破坏性与延迟影响

授予权限之前先看[绑定与切换](binding.md). AuthMe cracked 清理只删除已标记正版或没有密码的记录; 从未标记正版的密码账号保留原密码. EasyAuth 解绑保留已有密码, 无密码账号释放需要 30 秒内再次操作. FLP delete 不删除世界或所有认证记录.

`kick-toggle` 影响踢出行为, 不提供认证证明. 所有命令都不会 transfer 或自动重连玩家. 管理员应核对目标名字, 确认最终写入并测试下一次登录.
