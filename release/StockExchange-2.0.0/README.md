# StockExchange 2.0

StockExchange 是一个基于 Vault 经济的 Minecraft 物品订单簿插件。玩家可以
交收完整物品快照、提交限价/市价单、查看盘口与成交记录，并从个人仓库提取
物品和资金。

## 支持范围

- 已实际运行回归：1.11.2、1.12.2、1.16.5、1.18.2、1.20.1、1.21.1；MySQL 8.4 隔离集成与 FILE 故障注入均通过。
- 插件产物为 Java 8 字节码，使用 Bukkit API，不依赖 NMS。
- 主代码不直接引用 1.13 前后的冲突 Material 常量；1.11 至 1.21 已用对应 Paper 服务端和真实协议客户端完成运行冒烟。
- Spigot 1.11.2 不能加载 Forge registry 模组。插件可保存和比较 Bukkit 可序列化
  的完整 NBT；MythicMobs、SX-Attribute、RandomForge 等 Bukkit 自定义物品需按
  实际服务端做回归。Forge 内容模组需要混合端或另行适配。
- 当前版本不包含拍卖/竞拍功能。

## 核心能力

- 限价买卖、部分成交、撤单、价格优先和时间优先撮合。
- 市价单读取对手盘，可成交数量不足时直接拒绝，不静默转为挂单。
- 买单本金和手续费共同托管；卖单按实际物品快照托管。
- 手续费支持百分比或固定值，并支持系统账户。
- 涨跌停、停牌、最小/最大价格、价格步进和数量上限统一校验。
- 涨跌停基准使用最近交易日收盘价；日开高低和成交量支持跨日重置。
- 每个玩家拥有独立物品仓库和金币仓库，不再使用全服共享仓库。
- 文件存储提交使用事务日志、内存快照回滚和原子文件替换；MySQL 使用 JDBC 事务。
- FILE 提交落盘失败会返回失败并补偿；事务日志保存提交前快照，重启不会让失败订单复活。
- MySQL 提交结果不确定时停止自动补偿并保留待处理日志，避免已提交订单被二次退款。
- FILE 目录锁与 MySQL advisory lock 默认限制为单写进程，避免多服务端同时结算。
- 旧版全局仓库会被冻结为 `__legacy__`，普通玩家无法提取，避免静默错发。
- GUI 包含主菜单、品种列表、品种详情、盘口、订单、成交、公告和个人仓库。
- 自动过期挂单、聊天输入超时清理；行情列表/详情/盘口默认每秒原地刷新，不重开窗口。

## 安装

1. 安装 `Vault` 和一个 Vault Economy 提供者。
2. 将 `StockExchange-2.0.0.jar` 放入 `plugins/`。
3. 启动服务器，生成 `plugins/StockExchange/config.yml`。
4. 默认使用文件存储。需要 MySQL 时再修改 `database.type`。
5. 执行 `/se admin diagnostics` 检查存储状态。

```yaml
database:
  type: FILE
```

MySQL 默认不会因驱动类冲突直接调用 `DriverManager`，而是由插件类加载器加载
独立 Driver 实例。默认示例密码仅为占位值，部署时必须修改。

## 玩家命令

| 命令 | 说明 | 权限 |
| --- | --- | --- |
| `/se gui` | 打开交易所主菜单 | `exchange.gui` |
| `/se list` | 列出上市品种 | `exchange.info` |
| `/se info <ID>` | 查看行情和买卖十档 | `exchange.info` |
| `/se buy <ID> <价格> <数量>` | 提交限价买单 | `exchange.buy` |
| `/se sell <ID> <价格> <数量>` | 提交限价卖单 | `exchange.sell` |
| `/se marketbuy <ID> <数量>` | 按对手盘市价买入 | `exchange.market.buy` |
| `/se marketsell <ID> <数量>` | 按对手盘市价卖出 | `exchange.market.sell` |
| `/se cancel <订单ID>` | 撤销自己的活动订单；管理员可撤销他人订单 | `exchange.cancel` 或 `exchange.admin` |
| `/se orders` | 查看活动订单 | `exchange.history` |
| `/se trades [页数]` | 查看成交记录 | `exchange.history` |
| `/se sellhand <价格> <数量>` | 出售主手匹配品种 | `exchange.sell` |
| `/se withdraw` | 打开个人仓库 | `exchange.gui` |
| `/se announcements` | 查看公告 | `exchange.info` |

别名：`/exchange`、`/ex`、`/stock`。

## 管理命令

| 命令 | 说明 |
| --- | --- |
| `/se register` | 注册主手物品为品种，数量规范化为 1 |
| `/se suspend <ID>` | 停牌 |
| `/se unsuspend <ID>` | 复牌 |
| `/se reload` | 重载配置并重建存储连接 |
| `/se reconnectdb` | 重连原存储；失败进入受限模式，不切换第二套账本 |
| `/se announce add/edit/del/addline/delline` | 管理公告 |
| `/se admin diagnostics` | 查看存储、活动订单和旧仓库诊断 |
| `/se admin reconcile` | 检查活动订单与托管记录是否一致 |
| `/se admin backup` | 创建 FILE 存储 ZIP 备份 |
| `/se admin pending` | 查看中断后待人工确认的外部操作 |
| `/se admin resolve <ID> <refund\|drop>` | 确认退回或丢弃待处理操作 |
| `/se admin warehouse <玩家> <ID>` | 查询玩家个人仓库数量 |
| `/se admin grant <玩家> <ID> <数量>` | 发放品种到指定玩家仓库 |
| `/se admin expire` | 立即执行过期订单回收 |

管理命令统一要求 `exchange.admin`。

## GUI 操作

- 左键品种：进入品种详情。
- 右键品种：在聊天栏显示最近成交。
- 详情页：选择买入、卖出或查看盘口。
- 我的订单：点击活动订单撤销。
- 个人仓库：点击物品提取；点击金币物品提取金币；也可一键提取。
- 所有交易所界面均取消原版取放物品事件。

## 存储与迁移

### FILE

默认模式。主要文件：

```text
plugins/StockExchange/
  items/
  orders/
  trades/
  escrow.yml
  status.yml
  warehouse.yml
  moneywarehouse.yml
  ids.yml
```

旧版本 `warehouse/*.yml` 会加载到冻结区域，不会被普通玩家看到。

### MySQL

- 表：`exchange_items`、`orders`、`trades`、`escrow`、`item_status`、
  `warehouse`、`money_warehouse`。
- `warehouse` 主键维度为 `(player_uuid, item_key)`。
- 旧的无玩家字段 `warehouse` 表会整体重命名为 `warehouse_legacy`，不会删除。
- 订单、托管、成交和状态更新由同一内部存储事务包裹；Vault 与背包通过补偿处理。

## 配置要点

- `trading.price_tick`：BigDecimal 精确步进。
- `trading.min_price` / `max_price`：所有入口统一校验。
- `trading.max_order_quantity`：单笔数量上限。
- `trading.max_active_orders_per_player`：每名玩家活动订单上限。
- `trading.order_cooldown_millis`：下单冷却毫秒数。
- `trading.order_expire_days`：活动挂单过期天数，0 为不过期。
- `trading.ignore_durability`：已废弃并强制按 false 处理；完整 NBT/属性必须参与品种身份。
- `fees.*`：买卖百分比/固定费率与系统手续费账户。
- `price_limit.*`：最近交易日收盘价涨跌停。
- `gui.update_interval_ticks`：行情页面原地刷新间隔；0 为关闭，最小值按 20 tick 执行。
- `backup.enabled` / `interval_hours` / `keep`：FILE 自动备份开关、周期和保留数量。

## 构建

```powershell
.\gradlew.bat clean build
```

测试产物：

```text
build/libs/StockExchange-2.0.0.jar
```

## 已执行回归

- 构建、领域单元测试、插件启动与命令注册。
- 自定义名称/Lore 物品注册，品种数量规范化为 1。
- 低于最低价、零价、非步进价格拒绝。
- 卖单托管、订单查询、撤单、个人仓库提取。
- 买单本金与手续费托管、撤单退回仓库、金币提取。
- A/B 双账户市价撮合，成交价、双边手续费、买方物品和卖方资金核对。
- 自买自卖隔离，不生成自成交。
- 玩家仓库隔离：A 无法看到 B 的仓库记录。
- 文件写入故障注入，订单提交失败后资金完整回滚。
- 锁定订单文件后真实客户端下单失败，活动订单为 0，重启后失败订单不复活。
- 停服重启后品种、订单、成交、仓库和余额恢复。
- 文件写入失败后事务日志恢复、旧文件替换和完整状态重建。
- ZIP 备份、订单/托管对账、GUI 品种详情和固定费多笔子成交。
- 外部操作日志只自动确认已持久化订单；模糊中断保留给管理员确认，避免自动重复发放。
- 18 个协议客户端同时提交卖单，并完成跨账号撮合与最终资产对账。
- 真实 GUI 覆盖分页、详情返回、最近成交、撤单确认、金币/物品提取确认和多账号仓库隔离。
- 100% 卖方费率、两步聊天输入期间撤权、管理员撤销他人订单均通过实机验证。

## 上线前检查

- 备份服务端目录、经济插件数据和 StockExchange 数据。
- 先在一个隔离服恢复生产数据的副本，运行完整回归。
- 如果启用 MySQL，先用独立数据库验证账号权限、表迁移和事务。
- 在目标主版本上验证 Material、GUI 标题和物品序列化往返。
- 不要让多个服务端进程同时写同一套文件存储。
