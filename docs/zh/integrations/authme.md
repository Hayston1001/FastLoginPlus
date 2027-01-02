# AuthMeReloaded

AuthMe 安装在 Bukkit/Paper/Folia 服务器上. 代理网络中, 每个需要认证的后端都需要安装兼容版本的 AuthMe 和 FLP; 不要把后端 AuthMe 插件放进代理的 `plugins/`.

## 选择版本

| 项目 | AuthMe 5.x | AuthMe 6.x |
| --- | --- | --- |
| 密码账号 | 支持注册和密码登录, FLP 可配合自动登录 | 同样支持 |
| 正版账号管理 | 使用 FLP 的账号命令 | FLP 协调 AuthMe 的正版账号功能, 使用 FLP 的账号命令 |
| 登录前对话框 | 不具备 AuthMe 6 的对话框功能 | 适用版本的 Paper/Folia 可显示登录前对话框 |
| Bedrock 自动注册和登录 | 不保证支持新版提前登录流程 | 需要对应的 AuthMe 接口; 6.0.1 提供所需能力 |

选择与服务器兼容的构建, 并在启动日志中确认 AuthMe 和 FLP 都成功加载. 各版本和服务端的具体兼容性应在自己的服务器上验证.

## 账号命令和设置

- 使用 `/flp premium` 绑定正版账号, 使用 `/flp cracked` 切回密码登录. 操作前请阅读[绑定与切换](../accounts/binding.md).
- 使用 AuthMe 6 时, FLP 会管理其正版功能; 不要同时配置另一套相互冲突的正版验证或代理自动登录.
- 如果使用 AuthMe 的代理伴生插件, FLP 管理该插件时会设置 `premium.keepOfflineUuidCompatibility: false`. 玩家使用哪种 UUID 由 FLP 的 `premiumUuid` 设置决定.
- 要遵守 AuthMe 的每 IP 注册数量限制, 在后端 FLP 配置中启用 `respectIpLimit`.

### FLP 何时处理 AuthMe 命令

如果用启动脚本执行账号命令, 请等后端选中 AuthMe 6 并成功接管正版验证. 服务器可能更早就显示 `Done`. 如果使用 AuthMe 5.x, 或者接管尚未完成或已失败, FLP 不干预这些命令.

FLP 会检查输入的命令归哪个插件所有. 如果其他插件占用了 `/premium`, 仍由该插件执行. 要明确指定 AuthMe, 可以使用 `/authme:premium`. FLP 不处理归属不明或已被取消的命令.

- **默认关闭 (`replace-authme-commands: false`)**: FLP 拦截[表中的 AuthMe 命令](../accounts/commands.md), 提示使用对应的 FLP 命令. 对游戏内玩家, 只有具备对应 AuthMe 权限时才显示提示: `authme.player.premium`, `authme.player.freemium`, `authme.admin.setpremium` 或 `authme.admin.setfreemium`. 没有对应权限时由 AuthMe 处理.
- **开启 (`true`)**: FLP 按原执行者的 FLP 权限处理, 无需上述 AuthMe 权限. 游戏内玩家必须先登录. 自助绑定的二次确认和代理转发规则与直接执行 `/flp` 相同.

## 切换前请备份

`/flp cracked` 只在 AuthMe 记录已标记正版或没有密码时删除该记录; 从未标记正版的密码账号会保留原密码. 正版账号保存的密码可能是 FLP 生成的, 玩家并不知晓, 因此仍需要重新注册. 操作前备份认证数据库. EasyAuth 在同样情况下会保留原密码.

已有密码账号不会仅因为名字属于正版玩家就被自动接管. 玩家需要先登录并同意绑定. 如果登录对话框阻止玩家进入, 请检查代理和后端日志, 参阅[故障排查](../operations/troubleshooting.md).
