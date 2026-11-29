# 事件与扩展边界

经典事件使用 core 接口和各平台实现. 注册监听器时依赖真实的平台事件类, core 接口本身不是 Bukkit `Event`. Folia 使用镜像的 Bukkit 事件类, 仍受自身线程约束.

| Core 契约 | 用途 | 重要边界 |
| --- | --- | --- |
| `FastLoginPreLoginEvent` | 在线路由动作前观察名字/来源/档案 | 不是认证证明, 没有通用取消契约 |
| `FastLoginAutoLoginEvent` | 拦截适用的强制自动登录 | 可取消, 不是覆盖所有注册/前置 AuthMe/Fabric 路径的通用事件 |
| `FastLoginPremiumToggleEvent` | 观察名单状态变更与原因 | 变更通知, 不是新的可信身份 |
| `FastLoginAntiBotEvent` | 拦截连接限制拒绝 | 取消后允许继续, 监听器可以削弱准入保护 |

实现位于各平台的 `event` 包. 事件可能在异步线程触发; 访问平台 API 时应遵守对应平台的线程和调度要求.

## 认证集成

`AuthPlugin` 和相关接口提供账号查询与登录动作. 集成需要区分读取失败和账号不存在, 检查账号归属, 并确认认证插件的动作结果.

自定义管理工具应使用经过授权的操作, 保留账号持有人的同意和密码保护, 不要通过直接修改数据库绕过它们.

### 接入自己的认证插件

后端在启用后 5 个 tick 才选择认证插件, 依赖它的插件可以在这个窗口内先注册钩子. 声明依赖并在 `onEnable` 中设置:

```java
// plugin.yml: depend: [FastLoginPlus]
FastLoginBukkit flp = JavaPlugin.getPlugin(FastLoginBukkit.class);
flp.getCore().setAuthPluginHook(new MyAuthHook(this));
```

窗口内只接受第一个钩子. 选择完成后入口关闭, 之后的调用只记录警告并忽略. 这个钩子优先于所有内置认证插件, 被跳过的插件会列在启动日志里.

{% hint style="warning" %}
这不是已发布的 API. 请针对 FastLoginPlus 的 JAR 编译, 并固定你构建时使用的版本; 接口可能随版本变化. 你的插件被禁用或重载后, FLP 会停止认证, 直到服务器重启.
{% endhint %}

`AuthPlugin` 有三个必需方法:

| 方法 | 契约 |
| --- | --- |
| `forceLogin(player)` | 返回时玩家必须已经处于认证状态; 返回 `true` 会发送自动登录消息并记录同意 |
| `forceRegister(player, password)` | 返回 `true` 之前必须写入这个密码, 生成密码消息会在调用后立即发送. 只有账号真的存下了密码才允许告知玩家, 由 `notifyGeneratedPassword` 控制 |
| `isRegistered(name)` | 账号无法读取时要抛异常. 返回 `false` 表示账号不存在, 这个名字就能被自动注册 |

两个登录动作运行在异步加入任务上. 账号查询也可能在玩家加入前执行, 经由 `inspectAccount`, 那里不要依赖 `Player`, 并让读取保持轻量.

`forceLogin` 和 `forceRegister` 返回 `false` 但 `isAuthenticated(player)` 报告已认证时, 仍会按成功处理. 这个方法要保持真实: 它决定是否记录同意, 而返回值决定玩家收到什么提示.

`inspectAccount` 默认使用 `isRegistered`. 只有当认证插件会创建"归已验证正版所有, 且没有可用密码"的账号时才覆盖它, 并为这类账号返回 `PREMIUM_OWNED`. 它改变两处决策. 开启自动登录时, 没有同意的已验证连接会免密登录, 而不是走密码流程. 未验证连接撞上这类账号时会被拒绝, 与同意无关. 如果账号本来有可用密码却这样上报, 管理员把名字切到 cracked 之后, 这个玩家就再也进不来.

Bedrock 的提前处理是另一套. 只有当钩子同时实现 `PreLoginAuthPlugin` 时, 代理的 Bedrock 路径才会启用; 那个接口额外提供按名字注册, 注册指纹和加入前的强制登录.

代理侧没有对应的钩子. 在代理网络中, 每个维护自己账号库的后端服务器都要安装后端插件.

## 协议变更

修改共享 `protocol` 契约, 同时测试 Velocity 和 Fabric 生成副本. 验证来源, 时效, 名字/UUID/连接关联, 策略完整性与重复处理. 使用 FLP 通道名不代表插件消息已经认证. 除非另行授权并设计兼容迁移, 保留既有 `fastloginplus:force` 格式.

Fabric 内部 gate/bridge 不是已承诺稳定的公开事件 API. 不要承诺与经典事件完全一致, 或在没有兼容契约时让第三方 Mod 依赖反射内部实现.

修改前请参考[构建与贡献](build.md)和[登录流程](../LOGIN-FLOW.md), 并针对受影响的行为添加或调整测试.
