\# 我的世界股票交易插件（StockExchange）开发计划



> \*\*版本\*\*: v1.0  

> \*\*目标\*\*: 在Minecraft服务器内实现高度仿真的股票交易系统，支持T+0机制、自定义物品、多版本兼容、手续费、涨跌停、停牌等现实规则。  

> \*\*兼容\*\*: Minecraft 1.12.2 \~ 1.20.x（重点适配1.12.2、1.16.5、1.18.2、1.20.1）



\---



\## 目录

1\. \[插件概述](#插件概述)

2\. \[核心功能列表](#核心功能列表)

3\. \[现实规则模拟](#现实规则模拟)

4\. \[多版本兼容策略](#多版本兼容策略)

5\. \[技术栈与依赖](#技术栈与依赖)

6\. \[数据模型设计](#数据模型设计)

7\. \[命令与权限系统](#命令与权限系统)

8\. \[GUI设计](#gui设计)

9\. \[交易撮合机制](#交易撮合机制)

10\. \[物品上架与自定义物品支持](#物品上架与自定义物品支持)

11\. \[交易历史与数据查询](#交易历史与数据查询)

12\. \[配置文件](#配置文件)

13\. \[核心类与包结构](#核心类与包结构)

14\. \[开发里程碑](#开发里程碑)

15\. \[潜在挑战与解决方案](#潜在挑战与解决方案)

16\. \[测试计划](#测试计划)



\---



\## 插件概述



\*\*StockExchange\*\* 是一个面向Minecraft服务器的股票交易插件，允许玩家对\*\*原版物品\*\*和\*\*带NBT的自定义物品\*\*进行挂单买卖。系统采用T+0交易制度（当日买入可立即卖出），完整记录每笔交易历史，并模拟真实股票市场的多种规则：手续费、涨跌停、停牌、最大挂单量等。通过Vault兼容任何经济插件，数据可存储于SQLite或MySQL。



\---



\## 核心功能列表



\- \*\*物品上架（卖单）\*\*：手持物品，指定单价和数量，物品从背包托管至插件。

\- \*\*物品下架\*\*：取消未成交卖单，物品退回。

\- \*\*挂买单\*\*：指定品种、单价、数量，托管对应金钱。

\- \*\*取消买单\*\*：退回托管金钱。

\- \*\*市价交易\*\*：按当前最优对手价立即成交。

\- \*\*订单簿撮合\*\*：价格优先、时间优先，自动匹配成交。

\- \*\*手续费系统\*\*：可分别设置买方、卖方手续费率，从成交金额中扣除（可归入系统或管理员账户）。

\- \*\*最大挂单量限制\*\*：可配置单笔订单最大数量，防止垄断。

\- \*\*涨跌停限制\*\*：基于昨日收盘价，限制当日挂单价格范围（百分比可配）。

\- \*\*停牌/复牌\*\*：管理员可暂停某品种交易，停牌期间禁止挂单，允许撤单。

\- \*\*品种管理\*\*：自动识别相同NBT的物品为同一品种；支持忽略耐久等配置。

\- \*\*交易历史\*\*：按玩家、品种、时间范围查询成交记录。

\- \*\*GUI行情界面\*\*：实时显示品种最新价、涨跌幅、买卖盘口、昨收、涨停跌停价。

\- \*\*多版本兼容\*\*：通过适配器模式支持1.12.2至1.20.1。

\- \*\*经济集成\*\*：Vault API。

\- \*\*数据持久化\*\*：SQLite/MySQL，记录订单、托管资产、交易历史。



\---



\## 现实规则模拟



\### 1. 手续费

\- \*\*买方手续费\*\*：成交时，买方额外支付 `成交金额 × 买方费率`，从买方账户扣除。

\- \*\*卖方手续费\*\*：成交时，卖方实际收到 `成交金额 × (1 - 卖方费率)`。

\- 手续费可配置为\*\*固定金额\*\*或\*\*百分比\*\*，也可设为0。

\- 手续费收入可存入\*\*系统账户\*\*（在配置中指定管理员UUID）或直接销毁。



\### 2. 涨跌停限制

\- 每个品种维护一个\*\*昨日收盘价\*\*（若无历史则使用首笔成交价）。

\- 当日挂单价格必须在 `\[昨收 × (1 - 跌停百分比), 昨收 × (1 + 涨停百分比)]` 区间内。

\- 市价单不受价格限制，但成交价仍受对手盘价格约束（对手价若超出涨跌停则无法成交）。

\- 可通过指令强制更新昨收或重置涨跌停。



\### 3. 停牌机制

\- 管理员可对指定品种执行\*\*停牌\*\*，停牌后：

&#x20; - 禁止新挂买单、卖单。

&#x20; - 已有挂单可正常撤单。

&#x20; - 市价单禁止。

&#x20; - 品种在GUI中标记为“停牌”。

\- \*\*复牌\*\*后恢复正常交易，并可选择是否重置涨跌停基准价。



\### 4. 最大挂单数量

\- 全局配置 `max\_order\_quantity`，限制单笔订单物品数量。

\- 可针对特定品种或玩家权限覆盖（如VIP更高上限）。



\### 5. 最小价格变动单位（Tick Size）

\- 配置 `price\_tick`，所有挂单价格必须是该值的整数倍（如0.01）。



\### 6. 开盘价与收盘价（可选扩展）

\- 每日首次成交价作为开盘价。

\- 每日最后一次成交价作为收盘价（或定时任务计算）。

\- 可用于K线图展示（未来版本）。



\---



\## 多版本兼容策略



\### 版本适配层

核心接口 `VersionAdapter` 定义版本相关操作，不同实现类在插件初始化时根据 `Bukkit.getVersion()` 动态加载。



```java

public interface VersionAdapter {

&#x20;   String itemToBase64(ItemStack item);

&#x20;   ItemStack itemFromBase64(String base64);

&#x20;   void setInventoryTitle(Player player, Inventory inv, String title);

&#x20;   String getItemName(ItemStack item);

}

```



\*\*实现模块\*\*（内部类或独立包）：

\- `v1\_12\_R1` – 基于NMS 1.12.2

\- `v1\_16\_R3` – 基于NMS 1.16.5

\- `v1\_18\_R2` – 基于1.18.2

\- `v1\_20\_R1` – 基于1.20.1



物品序列化统一为Base64，使用对应版本的 `CraftItemStack.asNMSCopy()` 和 `NBTTagCompound`。



\### 通用兼容工具

\- 使用 \*\*XSeries\*\* 库解决 Material 枚举跨版本差异。

\- 所有声音、粒子通过 XSound、XParticle 调用。

\- 库存事件使用标准Bukkit API。



\### 构建与分发

\- Maven多模块，最终使用 `maven-shade-plugin` 打包所有适配器。

\- 启动时自动检测版本并加载相应适配器，若无法匹配则安全降级。



\---



\## 技术栈与依赖



| 组件       | 技术                              |

|------------|-----------------------------------|

| 平台       | Spigot/Paper 1.12.2+              |

| 语言       | Java 8                            |

| 经济       | Vault API                         |

| 数据库     | SQLite (JDBC) / MySQL (HikariCP)  |

| 序列化     | 物品→Base64 (NMS)，配置→YAML      |

| 工具库     | XSeries (XMaterial, XSound等)     |

| 构建       | Maven + shade插件                 |



\---



\## 数据模型设计



\### 1. 物品品种表 `exchange\_items`

| 字段名       | 类型         | 说明 |

|--------------|--------------|------|

| id           | INT AUTO\_INCREMENT | 品种唯一ID |

| material     | VARCHAR(50)  | 物品材质枚举名 |

| nbt\_hash     | VARCHAR(64)  | 物品NBT的SHA-256哈希 |

| item\_base64  | TEXT         | 物品完整Base64 |

| display\_name | VARCHAR(255) | 显示名 |

| created\_at   | TIMESTAMP    | 首次上架时间 |



\*\*唯一索引\*\*: `(material, nbt\_hash)`



\### 2. 订单表 `exchange\_orders`

| 字段名       | 类型         | 说明 |

|--------------|--------------|------|

| id           | INT AUTO\_INCREMENT | 订单ID |

| order\_type   | ENUM('BUY','SELL') | 买单/卖单 |

| item\_id      | INT          | 品种ID |

| player\_uuid  | VARCHAR(36)  | 玩家UUID |

| price        | DECIMAL(15,2)| 单价 |

| quantity     | INT          | 数量 |

| filled\_qty   | INT          | 已成交数量 |

| status       | ENUM('OPEN','PARTIAL','CLOSED','CANCELLED') | 状态 |

| created\_at   | TIMESTAMP    | 创建时间 |

| updated\_at   | TIMESTAMP    | 更新时间 |



\*\*索引\*\*: `(item\_id, order\_type, price, created\_at)`



\### 3. 交易历史表 `exchange\_trades`

| 字段名       | 类型         | 说明 |

|--------------|--------------|------|

| id           | INT AUTO\_INCREMENT | 交易ID |

| item\_id      | INT          | 品种ID |

| buyer\_uuid   | VARCHAR(36)  | 买方UUID |

| seller\_uuid  | VARCHAR(36)  | 卖方UUID |

| price        | DECIMAL(15,2)| 成交单价 |

| quantity     | INT          | 成交数量 |

| total\_amount | DECIMAL(15,2)| 总金额（未扣除手续费） |

| buyer\_fee    | DECIMAL(15,2)| 买方手续费 |

| seller\_fee   | DECIMAL(15,2)| 卖方手续费 |

| buy\_order\_id | INT          | 对应买单ID |

| sell\_order\_id| INT          | 对应卖单ID |

| traded\_at    | TIMESTAMP    | 成交时间 |



\### 4. 托管资产表 `exchange\_escrow`

| 字段名       | 类型         | 说明 |

|--------------|--------------|------|

| order\_id     | INT          | 关联订单ID |

| player\_uuid  | VARCHAR(36)  | 所属玩家 |

| asset\_type   | ENUM('MONEY','ITEM') | 资产类型 |

| amount       | DECIMAL(15,2)| 金额（仅MONEY） |

| item\_base64  | TEXT         | 物品序列化（仅ITEM） |

| quantity     | INT          | 物品数量（仅ITEM） |



\### 5. 品种状态表 `exchange\_item\_status`

| 字段名       | 类型         | 说明 |

|--------------|--------------|------|

| item\_id      | INT PRIMARY KEY | 品种ID |

| is\_suspended | BOOLEAN      | 是否停牌 |

| last\_close   | DECIMAL(15,2)| 昨日收盘价 |

| last\_open    | DECIMAL(15,2)| 今日开盘价 |

| high\_today   | DECIMAL(15,2)| 今日最高价 |

| low\_today    | DECIMAL(15,2)| 今日最低价 |

| volume\_today | INT          | 今日成交量 |



\---



\## 命令与权限系统



\### 主命令 `/se` (别名 `/exchange`, `/ex`, `/stock`)



| 子命令 | 参数 | 说明 | 权限 |

|--------|------|------|------|

| `sell` | `<单价> \[数量]` | 手持物品上架出售 | `exchange.sell` |

| `buy` | `<品种ID> <单价> <数量>` | 挂买单 | `exchange.buy` |

| `market buy` | `<品种ID> <数量>` | 市价买入 | `exchange.market.buy` |

| `market sell` | `<品种ID> <数量>` | 市价卖出 | `exchange.market.sell` |

| `cancel` | `<订单ID>` | 取消自己的挂单 | `exchange.cancel` |

| `history` | `\[品种ID] \[页码]` | 个人交易历史 | `exchange.history` |

| `info` | `<品种ID>` | 品种行情（盘口、昨收、涨跌停） | `exchange.info` |

| `gui` | 无 | 打开主行情GUI | `exchange.gui` |

| `admin suspend` | `<品种ID>` | 停牌某品种 | `exchange.admin` |

| `admin resume` | `<品种ID>` | 复牌某品种 | `exchange.admin` |

| `admin setclose` | `<品种ID> <价格>` | 设置昨日收盘价 | `exchange.admin` |

| `admin reload` | 无 | 重载配置 | `exchange.admin` |

| `admin cancelorder` | `<订单ID>` | 强制撤销任意订单 | `exchange.admin` |



\### 权限节点

\- `exchange.\*` – 所有权限

\- 玩家默认拥有：`exchange.sell`, `exchange.buy`, `exchange.market.buy`, `exchange.market.sell`, `exchange.cancel`, `exchange.history`, `exchange.info`, `exchange.gui`

\- 管理员额外：`exchange.admin`



\---



\## GUI设计



\### 主行情界面 (`/se gui`)

\- \*\*大小\*\*: 54格（6行）

\- \*\*布局\*\*:

&#x20; - 第1行：标题 `\&b股票交易所`，装饰玻璃。

&#x20; - 第2-5行：品种列表，每格显示图标、名称、最新价、涨跌幅（与昨收比）、停牌标记。支持分页。

&#x20; - 第6行：上一页、下一页、刷新、搜索、个人信息。



\### 品种交易界面

\- \*\*大小\*\*: 54格

\- \*\*布局\*\*:

&#x20; - 上半部分（第1-3行）：

&#x20;   - 卖单盘口（前5档）：价格从低到高，数量。

&#x20;   - 买单盘口（前5档）：价格从高到低，数量。

&#x20;   - 中间大字显示最新成交价、昨收、涨停价、跌停价。

&#x20; - 下半部分（第4-6行）：

&#x20;   - 快速挂单按钮：`\[挂买单]` `\[挂卖单]` `\[市价买]` `\[市价卖]`

&#x20;   - 输入价格/数量的图标（点击后通过聊天框输入）。

&#x20;   - 返回主界面。

\- \*\*动态更新\*\*: 每秒刷新盘口（仅对打开界面的玩家）。



\### 挂单输入流程

玩家点击“挂买单” → 关闭GUI，提示“在聊天栏输入价格” → 捕获聊天事件（一次性）→ 验证格式与涨跌停 → 提示输入数量 → 再次捕获 → 验证最大数量 → 创建订单并托管资金/物品。



\---



\## 交易撮合机制



\### 订单簿

\- 每个品种维护两个有序集合：买单（价格降序，时间升序）、卖单（价格升序，时间升序）。

\- 新订单进入时立即撮合：

&#x20; - \*\*限价买单\*\*：若买入价 ≥ 最低卖价，则以卖价成交，数量为 min(买量, 卖量)，循环直至买量耗尽或无匹配卖单。

&#x20; - \*\*限价卖单\*\*：若卖出价 ≤ 最高买价，则以买价成交，逻辑同上。

\- 市价单：不指定价格，直接以最优对手价成交，若对手盘为空则失败。

\- 部分成交后剩余数量保留为挂单。



\### 资产交割与手续费

1\. 计算成交总金额 = 成交价 × 数量。

2\. 买方支付：总金额 + 买方手续费（从买方账户扣除）。

3\. 卖方收款：总金额 - 卖方手续费（加入卖方账户）。

4\. 手续费转入系统账户（配置项 `system\_account`）。

5\. 物品从卖方托管转移至买方背包（若背包满则交易失败并回滚）。

6\. 所有操作在数据库事务内完成。



\### 涨跌停检查

\- 限价单挂单时检查价格是否在 `\[跌停价, 涨停价]` 内，否则拒绝。

\- 撮合时，若对手方最优价超出涨跌停（理论上不可能，因为挂单已被限制），则不会匹配。

\- 市价单成交价以对手价为准，对手价必然在涨跌停内。



\---



\## 物品上架与自定义物品支持



\- 上架时序列化物品并计算NBT哈希（可配置忽略耐久、Unbreakable等标签）。

\- 品种唯一性由 `material + nbt\_hash` 确定。

\- 扣减玩家背包物品，存入托管表。

\- 自定义物品（MMOItems、ItemsAdder等）只要NBT可序列化即可支持。



\---



\## 交易历史与数据查询



\- 每笔成交写入 `exchange\_trades`，包含手续费明细。

\- `/se trades` 默认显示最近20条，支持品种过滤。

\- `/se info <id>` 显示24小时行情概要（成交量、最高/最低、昨收等）。

\- 管理员可导出完整数据。



\---



\## 配置文件



```yaml

\# 数据库

database:

&#x20; type: SQLite

&#x20; mysql:

&#x20;   host: localhost

&#x20;   port: 3306

&#x20;   database: exchange

&#x20;   username: root

&#x20;   password: pass



\# 交易规则

trading:

&#x20; price\_tick: 0.01           # 最小价格变动单位

&#x20; min\_price: 0.01

&#x20; max\_price: 99999999.99

&#x20; max\_order\_quantity: 2304   # 单笔最大数量

&#x20; order\_expire\_days: 30      # 挂单自动过期天数（0=永不过期）

&#x20; ignore\_durability: false   # 是否忽略耐久作为同一品种

&#x20; ignore\_tags:               # 序列化时忽略的NBT标签

&#x20;   - "Unbreakable"

&#x20;   - "Damage"



\# 手续费（百分比或固定值，优先使用百分比）

fees:

&#x20; buy\_fee\_percent: 0.001     # 买方手续费率（0.1%）

&#x20; sell\_fee\_percent: 0.001    # 卖方手续费率

&#x20; buy\_fee\_fixed: 0.0         # 固定手续费（若百分比为0则启用）

&#x20; sell\_fee\_fixed: 0.0

&#x20; system\_account: ""         # 手续费接收账户UUID（空则销毁）



\# 涨跌停

price\_limit:

&#x20; enabled: true

&#x20; limit\_up\_percent: 10.0     # 涨停百分比

&#x20; limit\_down\_percent: 10.0   # 跌停百分比



\# GUI

gui:

&#x20; update\_interval\_ticks: 20



\# 版本适配（自动检测）

version: auto

```



\---



\## 核心类与包结构



```

com.github.exchange

├── StockExchangePlugin.java

├── manager

│   ├── OrderManager.java

│   ├── TradeManager.java

│   ├── ItemManager.java

│   ├── EscrowManager.java

│   └── GUIManager.java

├── model

│   ├── ExchangeItem.java

│   ├── Order.java

│   ├── Trade.java

│   ├── EscrowEntry.java

│   └── ItemStatus.java

├── database

│   ├── DatabaseManager.java

│   ├── SQLiteProvider.java

│   └── MySQLProvider.java

├── command

│   ├── ExchangeCommand.java

│   └── ChatInputHandler.java

├── gui

│   ├── MainMenuGUI.java

│   ├── ItemTradeGUI.java

│   └── HistoryGUI.java

├── adapter

│   ├── VersionAdapter.java

│   ├── Adapter\_1\_12\_R1.java

│   ├── Adapter\_1\_16\_R3.java

│   ├── Adapter\_1\_18\_R2.java

│   └── Adapter\_1\_20\_R1.java

└── util

&#x20;   ├── ItemSerializer.java

&#x20;   ├── EconomyUtil.java

&#x20;   └── XMaterialUtil.java

```



\---



\## 开发里程碑



1\. \*\*基础架构\*\*（1-2天）：Maven项目、适配器（1.16.5, 1.20.1）、数据库建表、物品序列化。

2\. \*\*订单与撮合核心\*\*（2-3天）：挂单、撤单、撮合、托管、手续费计算、涨跌停检查。

3\. \*\*指令与GUI\*\*（2-3天）：所有子命令、行情GUI、交易GUI、聊天输入捕获、Vault集成。

4\. \*\*多版本扩展\*\*（1-2天）：1.12.2、1.18.2适配器，XMaterial兼容，多版本测试。

5\. \*\*高级规则与优化\*\*（1-2天）：停牌/复牌、历史查询GUI、配置文件完善、性能优化、文档编写。



\---



\## 潜在挑战与解决方案



| 挑战 | 解决方案 |

|------|----------|

| 跨版本NBT序列化不一致 | 标准化处理（数量=1，忽略配置指定标签），使用Gson解析NBT。 |

| 高版本箱子标题 | 适配器中封装反射调用 `InventoryView.setTitle()`。 |

| 聊天输入冲突 | 临时 `Map<UUID, ChatInputSession>`，超时5分钟自动取消。 |

| 并发撮合数据不一致 | 数据库事务 + 行锁，关键方法 `synchronized`。 |

| 自定义物品兼容 | 完全依赖NBT哈希，配置可忽略特定标签。 |

| 手续费计算精度 | 使用 `BigDecimal` 进行所有金额计算。 |



\---



\## 测试计划



\- \*\*单元测试\*\*：撮合逻辑、价格限制、手续费计算、物品哈希。

\- \*\*集成测试\*\*：在1.12.2、1.16.5、1.20.1 Paper端完整交易流程。

\- \*\*压力测试\*\*：100+虚拟玩家同时挂单，验证成交顺序与资金安全。

\- \*\*异常测试\*\*：掉线、背包满、经济插件失败、停牌期间操作等回滚机制。



\---



\*本计划已详尽至类级别与流程细节，可直接交付开发团队或AI编码实现。\*

