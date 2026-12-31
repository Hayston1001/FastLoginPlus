# 反机器人与 Mojang 网络请求

## 连接限制

独立服在本机配置连接限制; 代理网络在代理上配置, 不会在代理后端重复执行. 这不能替代网络层攻击防护.

| 选项 | 默认值 | 单位/用途 |
| --- | --- | --- |
| `anti-bot.enabled` | `true` | 启用 FLP 连接检查 |
| `anti-bot.connections` | `600` | 全局窗口连接数 |
| `anti-bot.expire` | `10` | 全局窗口, 分钟 |
| `anti-bot.per-ip-connections` | `20` | 每 IP 长窗口连接数 |
| `anti-bot.per-ip-expire` | `5` | 每 IP 长窗口, 分钟 |
| `anti-bot.burst-limit` | `10` | 每 IP 短窗口连接数 |
| `anti-bot.burst-window` | `10` | 突发窗口, 秒 |
| `anti-bot.ban-duration` | `5` | 临时 IP 封禁, 分钟 |
| `anti-bot.trusted-ips` | 空 | 明确配置的地址跳过全部反机器人检查, 包括临时 IP 封禁; 封禁仅存于内存, 重启后清空 |

达到限制时, FLP 会拒绝连接并显示 `kick-antibot` 消息. 旧版的 `anti-bot.action` 选项已经移除, 不要添加回配置.

无效限制/时长会被诊断并规范化, 应使用合理正值而不是依赖回退. IP 转发错误可能让所有玩家共享代理地址并触发限制. 提高阈值或把代理 IP 整体加入信任之前, 应先检查转发.

## Mojang 请求

| 选项 | 默认值 | 用途 |
| --- | --- | --- |
| `mojang-retry-count` | `3` | 总尝试次数, 不是额外重试三次 |
| `mojang-retry-delay` | `500` | 基础等待毫秒数, 指数退避上限 10 秒 |
| `mojang-request-limit` | `600` | 每 10 分钟直连名字请求数, 限制到 `0..600` |
| `ip-addresses` | 空 | 请求使用的本地出口地址, 不能伪造任意公网 IP |
| `proxies` | 空 | 当前 FLP 实例主动发起的所有 HTTP/HTTPS 请求使用的 HTTP 代理 |

FLP 独立服重试覆盖名字查询及其会话验证. 代理上只覆盖 FLP 名字查询, **不控制**代理软件原生会话握手. 限流错误不会像临时 I/O 错误一样盲目重试.

后端的重试设置不会控制代理请求. 部分 Paper 兼容路径仍可能使用后端的 `ip-addresses` 和 `mojang-request-limit` 设置.

## HTTP 代理

在每个运行 FLP 的服务端分别配置 `proxies`. HTTP 代理需要支持 HTTPS 隧道 (`CONNECT`). 将示例地址换成实际地址:

```yaml
proxies:
  - '127.0.0.1:8080'
  - '127.0.0.1:8081'
```

从第一次请求起, FLP 就按顺序轮换有效代理, 包括 Mojang 查名、FLP 自行发起的会话验证和 GitHub 更新检查. 代理连接失败或全部条目无效时, FLP 不会回退到直连, 正版登录可能因此失败. 此设置不影响数据库连接、其他插件或服务端软件自身发起的请求.

列表非空时, FLP 忽略 `mojang-request-limit`. 将 `proxies` 留空可保留默认联网方式, 此时直连查名额度设为 `0` 会重置为 `600`.

查询不可达或限流不代表玩家是 cracked. 检查 DNS, TLS, 出站规则和服务可用性. 关闭账号保护或反复重连可能加重限流.
