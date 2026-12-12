# StockExchange 2.0 跨版本运行验证

日期：2026-12-06

## 结论

以下版本均使用真实 Paper 服务端和对应协议的 Mineflayer 客户端完成运行验证：

| 版本 | 服务端 | 注册与交易 | GUI 主菜单/列表/详情 | 结果 |
| --- | --- | --- | --- | --- |
| 1.11.2 | Spigot | PASS | 真实 Forge 客户端 PASS | PASS |
| 1.12.2 | Paper 1.12.2 | PASS | PASS | PASS |
| 1.16.5 | Paper 1.16.5 | PASS | PASS | PASS |
| 1.18.2 | Paper 1.18.2 | PASS | PASS | PASS |
| 1.20.1 | Paper 1.20.1 | PASS | PASS | PASS |
| 1.21.1 | Paper 1.21.1 | PASS | PASS | PASS |

所有版本均执行了：

- 通过 RCON 给真实在线协议玩家发放物品。
- 通过 TestSupport 调用 StockExchange 注册品种。
- 真实玩家 A 挂限价卖单，真实玩家 B 限价买入。
- `/se admin diagnostics` 和 `/se admin reconcile` 检查活动订单与托管。
- `/se gui` 打开主菜单，点击品种列表，再点击品种进入详情。
- 等待 GUI 原地刷新后确认窗口仍存在。

## 兼容修复

主插件和测试插件均增加：

```yaml
api-version: '1.13'
```

1.16.5、1.18.2、1.20.1、1.21.1 不再进入 Legacy Material 兼容层；1.11.2 仍能正常加载。

## 运行环境

服务端 JAR 来自 PaperMC Fill API，使用各版本要求的 Java：

- 1.12.2 / 1.16.5：JDK 11
- 1.18.2 / 1.20.1：JDK 17
- 1.21.1：JDK 21

客户端使用 Mineflayer 对应版本协议。1.21.1 的 Mineflayer 会打印自身 `PartialReadError` 解析告警，但玩家登录、交易、窗口打开、槽位读取和点击均正常，服务端没有对应异常。

## 证据位置

服务端与日志：

```text
E:\minecraft-tools\mc-versions\servers\1.12.2
E:\minecraft-tools\mc-versions\servers\1.16.5
E:\minecraft-tools\mc-versions\servers\1.18.2
E:\minecraft-tools\mc-versions\servers\1.20.1
E:\minecraft-tools\mc-versions\servers\1.21.1
```

测试客户端：

```text
E:\minecraft-tools\mc-versions\hold_bots.js
E:\minecraft-tools\mc-versions\gui_probe.js
```
