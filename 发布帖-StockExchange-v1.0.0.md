# [原创插件] [综合|经济] StockExchange —— 真实感交易所玩法插件 [1.12-1.21]

面向生存服 / 经济服的交易所插件：支持挂单、撮合、市价成交、仓库提取、手续费、涨跌停与停复牌。  
如果你想做一个“可博弈、可持续”的玩家经济系统，StockExchange 就是为此设计的。

---

## 概要信息

- **插件名：** StockExchange
- **当前版本：** v1.0.0
- **作者：** FarMoun
- **适用核心：** Bukkit / Spigot / Paper（建议 Paper）
- **兼容版本：** 1.12+（已在 1.12~1.21 区间适配使用）
- **前置依赖：** Vault（必需）
- **存储方式：** 文件 / MySQL（可切换）
- **语言：** 简体中文

---

## 插件定位

和传统“商店定价”不同，StockExchange 采用订单簿模型：

- 玩家可以自己报价挂单
- 系统按**价格优先 + 时间优先**自动撮合
- 成交会进入历史记录并更新行情

你可以把它理解成服务器里的“迷你交易市场”。

---

## 核心功能

- ✅ 限价买入 / 限价卖出
- ✅ 市价买入 / 市价卖出
- ✅ 订单簿撮合（价格优先、时间优先）
- ✅ 买卖双方手续费（独立配置）
- ✅ 涨跌停限制（抑制恶意拉盘/砸盘）
- ✅ 品种停牌 / 复牌
- ✅ 我的订单管理 + 手动撤单
- ✅ 成交记录查询（分页）
- ✅ 交易仓库提取（`/se withdraw` / `/se warehouse`）
- ✅ 管理员注册品种（按材质+NBT识别品种）
- ✅ 公告系统（新增、编辑、删除、展示）
- ✅ 数据持久化（文件 / MySQL）

---

## 玩家指令

> 主命令：`/se`（别名：`/exchange`、`/ex`、`/stock`）

- `/se gui` 打开交易 GUI
- `/se list` 查看上市品种
- `/se info <品种ID>` 查看品种行情
- `/se buy <品种ID> <价格> <数量>` 限价买入
- `/se sell <品种ID> <价格> <数量>` 限价卖出
- `/se marketbuy <品种ID> <数量>` 市价买入
- `/se marketsell <品种ID> <数量>` 市价卖出
- `/se orders` 查看我的订单
- `/se cancel <订单ID>` 取消自己的订单
- `/se trades [页数]` 查看我的成交记录
- `/se sellhand <价格> <数量>` 快捷卖出手中物品
- `/se withdraw` 提取仓库资产（或 `/se warehouse`）
- `/se announcements` 查看公告列表

---

## 管理员指令（OP 或 `exchange.admin`）

- `/se register` 手持物品注册为品种
- `/se suspend <品种ID>` 停牌
- `/se unsuspend <品种ID>` 复牌
- `/se reload` 重载配置
- `/se reconnectdb` 重新连接数据库
- `/se announce add <内容>` 新增公告
- `/se announce addline <公告ID> <内容>` 公告追加一行
- `/se announce edit <公告ID> <内容>` 编辑公告
- `/se announce del <公告ID>` 删除公告
- `/se announce delline <公告ID>` 删除公告末行

---

## 权限节点

- `exchange.*` 全权限（默认 OP）
- `exchange.sell` 限价卖出
- `exchange.buy` 限价买入
- `exchange.market.buy` 市价买入
- `exchange.market.sell` 市价卖出
- `exchange.cancel` 取消自己的订单
- `exchange.history` 查看成交记录
- `exchange.info` 查看品种信息
- `exchange.gui` 打开 GUI
- `exchange.admin` 管理权限（默认 OP）

---

## 安装方法

1. 确保服务端已安装并启用 **Vault**
2. 将 `StockExchange-1.0.0.jar` 放入 `plugins/`
3. 重启服务器
4. 首次进入后先用管理员账号执行 `/se register` 注册可交易品种
5. 玩家通过 `/se list` 与 `/se gui` 开始交易

---

## v1.0.0 更新日志

- 首个公开版本发布
- 完成限价 / 市价交易链路
- 完成订单撮合与成交记录
- 完成仓库提取流程
- 完成涨跌停与停复牌机制
- 优化成交后状态维护逻辑，行情基准更新更稳定

---

## 下载

- `StockExchange-1.0.0.jar`
- 下载地址：（请在此处替换为你的实际下载链接）

---

## 使用建议

- 新服初期建议先开放少量高流通物品
- 手续费先设低，优先培养交易活跃度
- 合理设置涨跌停，防止短时极端波动
- 可结合任务/活动系统持续提供“货源与资金流”

---

## 反馈与后续计划

如遇问题，反馈时请附：

- 服务端核心与版本
- StockExchange 版本
- 报错日志与复现步骤

后续可考虑方向：K线展示、排行榜、税率阶梯、更多风控规则等。  
如果你希望继续更新，欢迎在帖内留言你的需求 🙌
