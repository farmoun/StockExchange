# StockExchange 2.0 深度实机验证报告

日期：2026-12-06

## 环境

- 隔离 Spigot：1.11.2，Minecraft `25568`，RCON `25578`
- 真实客户端：`DeepClient2`、`DeepClient3`（Forge 1.11.2）
- 并发协议客户端：`DeepLoad01` 至 `DeepLoad18`
- 存储：FILE
- 生产服 `25565` 全程未用于故障或并发测试

## 深测结果

| 场景 | 结果 | 关键证据 |
| --- | --- | --- |
| 非法价格、步进、数量、非数字、库存不足 | PASS | 客户端逐条显示拒绝；余额不变；活动订单 0 |
| 自成交隔离 | PASS | 同账号买卖单均保持 OPEN，未生成成交文件 |
| 部分成交与双边 1% 手续费 | PASS | 5 数量拆成 2+3；买方余额 9994.95；卖方仓库增加 4.95 |
| 市价买/市价卖 | PASS | 按对手价成交；无对手盘时直接拒绝，未静默挂单 |
| 同一订单并发撤单 | PASS | 两个线程同时请求，最终活动订单 0、托管 0 |
| 聊天数量阶段并发 | PASS | 两条数量消息同时进入，仅生成 1 张订单 |
| 满背包单品种提取 | PASS | 剩 2 个空槽时提取 2 把，仓库保留 3 把 |
| 同名不同附魔 | PASS | Sharpness III/IV 得到不同品种 ID；错配卖单被拒绝 |
| 同名不同药水效果 | PASS | 速度/中毒得到不同品种 ID；错配卖单被拒绝 |
| 同名不同 Damage | PASS | Damage 0/5 得到不同品种 ID；错配卖单被拒绝 |
| GUI 50 品种分页 | PASS | 第 1/2 页切换；详情返回仍为第 2 页 |
| GUI 原地实时刷新 | PASS | 页面保持打开跨并发成交；新挂单数秒内出现；点击未失效 |
| GUI 权限拒绝 | PASS | 撤回 `exchange.info` 后点击详情被拒绝且停留原页 |
| 18 账号并发买单 | PASS | 18 张活动买单、18 条托管 |
| 18 账号并发卖单 | PASS | 36 张订单全部 CLOSED，18 笔成交，活动订单/托管均为 0 |
| FILE 成交文件回滚 | PASS | escrow 写盘失败后 trade 文件被删除，事务前卖单保留 |
| FILE 重启恢复 | PASS | 重启后无幽灵成交、journal 清除、买方余额未重复扣款 |
| ZIP 备份 | PASS | 生成并验证可读取的 `stockexchange-*.zip` |

## 截图与日志

- `E:\minecraft-tools\mcctl\deep_boundary_results.png`
- `E:\minecraft-tools\mcctl\deep_enchant_mismatch.png`
- `E:\minecraft-tools\mcctl\deep_potion_mismatch.png`
- `E:\minecraft-tools\mcctl\deep_gui_recent2.png`
- `E:\minecraft-tools\mcctl\deep_gui_info_denied.png`
- `E:\minecraft-tools\mcctl\deep_items_page2_direct.png`
- `E:\minecraft-tools\mcctl\deep_items_page2_return.png`
- `E:\minecraft-tools\mcctl\deep_page2_after_18trade.png`
- `E:\minecraft-deep-test\plugins\StockExchange\backups\stockexchange-20261206-113840.zip`

## 仍未覆盖

- Forge registry 内容模组需要混合端；纯 Spigot/Paper 不具备该运行环境。
- MySQL `COMMIT` 已到服务器但响应恰好丢失的网络代理故障未在本轮重新模拟；48 项 MySQL 集成和事务触发器回滚已通过。

## 跨版本运行验证

从 Paper Fill API 下载真实服务端，并用对应协议的 Mineflayer 玩家连接：

- 1.12.2：注册、跨账号成交、对账、主菜单/品种列表/详情 PASS。
- 1.16.5：注册、跨账号成交、对账、主菜单/品种列表/详情 PASS。
- 1.18.2：注册、跨账号成交、对账、主菜单/品种列表/详情 PASS。
- 1.20.1：注册、跨账号成交、对账、主菜单/品种列表/详情 PASS。
- 1.21.1：注册、跨账号成交、对账、主菜单/品种列表/详情 PASS。
- 1.11.2：补充 `api-version` 后重新启动、加载和数据恢复 PASS。
