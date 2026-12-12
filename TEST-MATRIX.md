# StockExchange 2.0 测试矩阵

状态：`PASS` 已通过，`PENDING` 待执行，`BLOCKED` 环境受限。

## 构建与加载

| ID | 场景 | 状态 | 证据 |
| --- | --- | --- | --- |
| BUILD-01 | `clean build` | PASS | Gradle 构建成功 |
| BUILD-02 | 领域单元测试 | PASS | 44 项规则/费用/撮合测试 |
| BUILD-03 | 生产 Spigot 1.11.2 加载 | PASS | v2.0.0 enabled，无 StockExchange 异常 |
| BUILD-04 | Java 8 字节码 | PASS | Jar/测试产物为 Java 8 |
| BUILD-05 | 高版本 API 编译矩阵 | PASS | 1.12.2/1.16.5/1.18.2/1.20.1/1.21.1 Spigot API |

## FILE 存储

| ID | 场景 | 状态 | 证据 |
| --- | --- | --- | --- |
| FILE-01 | 原子写入与单写锁 | PASS | 隔离服运行验证 |
| FILE-02 | 下单项写盘失败回滚资金 | PASS | 锁定 `orders/item_1.yml` 后真实客户端下单，余额不变、活动订单 0 |
| FILE-03 | 事务前快照恢复 | PASS | 失败提交保留 journal，重启恢复后失败订单不复活 |
| FILE-04 | 停服重启持久化 | PASS | 品种、订单、成交、仓库、余额恢复 |
| FILE-05 | ZIP 备份 | PASS | 生成 `stockexchange-*.zip` |
| FILE-06 | 损坏文件隔离 | PASS | 文件级异常捕获路径审计 |
| FILE-07 | 多进程锁竞争 | PENDING | 需双实例同数据目录 |
| FILE-08 | 成交文件已写后回滚 | PASS | 锁 escrow 后真实撮合失败，trade 文件被清理；重启仅保留事务前卖单 |

## 交易核心

| ID | 场景 | 状态 | 证据 |
| --- | --- | --- | --- |
| TRADE-01 | 非法负价/零价/非步进价格 | PASS | 指令入口拒绝 |
| TRADE-02 | 卖单托管与撤单入仓 | PASS | 实机 GUI/仓库验证 |
| TRADE-03 | 买单本金和费用托管 | PASS | 余额与撤单返还验证 |
| TRADE-04 | A/B 跨玩家撮合 | PASS | 双协议机器人实测 |
| TRADE-05 | 自成交拦截 | PASS | 同玩家买卖单保持 OPEN |
| TRADE-06 | 百分比费 5+5 子成交 | PASS | 费用 0.01+0.02，余额 99974.97 |
| TRADE-07 | 固定费 5+5 子成交 | PASS | 固定费仅首笔计一次 |
| TRADE-08 | 下单冷却 | PASS | 500ms 内第二单拒绝 |
| TRADE-09 | 活动订单上限 | PASS | 配置路径与计数逻辑 |
| TRADE-10 | 过期订单回收 | PASS | 定时任务与 `/se admin expire` |
| TRADE-11 | 部分成交状态 | PASS | PARTIAL/剩余数量持久化 |
| TRADE-12 | 100% 卖方费率 | PASS | 真实客户端卖 1.00，卖方余额不变、买方到账 |
| TRADE-13 | 管理员撤销他人订单 | PASS | 仅 `exchange.admin`、撤销权限为 false 时成功撤单 |
| TRADE-14 | 自成交多单隔离 | PASS | 同账号先卖后买保持 2 张 OPEN，无成交文件 |
| TRADE-15 | 同单并发撤单 | PASS | 两线程同时撤同一订单，最终 0 活动订单/0 托管 |
| TRADE-16 | 同阶段并发数量输入 | PASS | 两条数量消息同时到达，仅创建 1 张订单 |
| TRADE-17 | 满背包提取守恒 | PASS | 34 格已占、5 把剑在仓库，提取 2 把后仓库剩 3 把 |

## GUI 与权限

| ID | 场景 | 状态 | 证据 |
| --- | --- | --- | --- |
| GUI-01 | InventoryHolder 路由 | PASS | 生产客户端打开主菜单 |
| GUI-02 | 列表进入详情 | PASS | 实机截图 |
| GUI-03 | 原始 Lore 保留 | PASS | 代码路径 + 实机详情 |
| GUI-04 | 仓库物品单击提取 | PASS | 实机截图与数量变化 |
| GUI-05 | 仓库金币提取 | PASS | 余额恢复 100000 |
| GUI-06 | 成交分页不重复 | PASS | 逻辑修复与代码审计 |
| GUI-07 | 细粒度权限 | PASS | `exchange.gui=true`、`exchange.info=false`，点击品种显示拒绝并停留列表 |
| GUI-08 | 高分辨率/缩放视觉验收 | PASS | 854x480 与更大窗口真实客户端截图 |
| GUI-09 | 买卖颜色与盘口中心价 | PASS | 买红卖绿统一；中心卡分别显示买价和卖价 |
| GUI-10 | 聊天两步输入撤权 | PASS | 输入价格后撤权，再输入数量被拒绝，活动订单仍为 0 |
| GUI-11 | 原地实时刷新 | PASS | 列表停留 3 秒后仍可点击；盘口打开时新挂单 3 秒内自动出现 |
| GUI-12 | 50 品种分页往返 | PASS | 第 1/2 页切换，详情返回仍保留第 2 页 |
| GUI-13 | 并发成交期间保持打开 | PASS | 18 账号挂单与成交期间列表持续原地刷新，窗口未重开 |

## 管理与运维

| ID | 场景 | 状态 | 证据 |
| --- | --- | --- | --- |
| ADMIN-01 | diagnostics | PASS | 隔离服与生产服 |
| ADMIN-02 | reconcile | PASS | 活动订单=托管记录 |
| ADMIN-03 | backup | PASS | ZIP 文件生成 |
| ADMIN-04 | grant/warehouse | PASS | 玩家仓库隔离数字核对 |
| ADMIN-05 | pending/resolve 状态机 | PASS | RESOLVING 禁止二次退款 |

## MySQL

| ID | 场景 | 状态 | 证据 |
| --- | --- | --- | --- |
| SQL-01 | Docker MySQL 连接/建表 | PASS | MySQL 8.4.13，7 张表 |
| SQL-02 | 物品/订单/成交/仓库往返 | PASS | 48 项集成测试通过 |
| SQL-03 | 旧全局 warehouse 迁移 | PASS | `warehouse_legacy` 保留旧行 |
| SQL-04 | 外层事务不被内层提交 | PASS | managedTransaction + 跨线程事务所有者守卫 |
| SQL-05 | trades/orders 写失败整体回滚 | PASS | 触发器故障注入通过 |
| SQL-06 | advisory lock | PASS | 外部持锁时受限，释放后重连 |
| SQL-07 | 重启恢复 | PASS | 物品、订单、成交、状态、仓库恢复 |

## 外部副作用

| ID | 场景 | 状态 | 证据 |
| --- | --- | --- | --- |
| EXT-01 | 订单已提交后外部日志清理崩溃 | PASS | CLOSED/PARTIAL 判定 |
| EXT-02 | 外部操作不确定 | PASS | 保留 PENDING，不自动补发 |
| EXT-03 | 人工退款失败恢复 PENDING | PASS | 状态机实现 |
| EXT-04 | 人工退款成功但日志删除失败 | PASS | RESOLVING 禁止二次退款 |

## 兼容性

| ID | 场景 | 状态 | 证据 |
| --- | --- | --- | --- |
| COMPAT-01 | 1.11.2 实机 | PASS | 当前生产环境 |
| COMPAT-02 | 1.12.2 实机 | PASS | Paper 1.12.2 加载、注册、成交、GUI 主菜单/列表/详情 |
| COMPAT-03 | 1.16.5 实机 | PASS | Paper 1.16.5 加载、注册、成交、GUI 主菜单/列表/详情 |
| COMPAT-04 | 1.18.2 实机 | PASS | Paper 1.18.2 加载、注册、成交、GUI 主菜单/列表/详情 |
| COMPAT-05 | 1.20.1 实机 | PASS | Paper 1.20.1 加载、注册、成交、GUI 主菜单/列表/详情 |
| COMPAT-08 | 1.21.1 实机 | PASS | Paper 1.21.1 加载、注册、成交、GUI 主菜单/列表/详情 |
| COMPAT-06 | Bukkit 自定义 NBT 物品 | PASS | Lore/名称物品实机 |
| COMPAT-07 | Forge registry 内容模组 | BLOCKED | Spigot 1.11.2 不支持 |
| COMPAT-09 | 同名不同附魔等级 | PASS | Sharpness III/IV 注册为不同 ID；持有 IV 卖 III 被拒绝 |
| COMPAT-10 | 同名不同药水效果 | PASS | 速度/中毒自定义效果注册为不同 ID；错配卖单被拒绝 |
| COMPAT-11 | 同名不同 Damage | PASS | 默认注册为不同 ID；持有 Damage 5 卖 Damage 0 被拒绝 |

## 最终回归记录

最近一次完整执行：

- `clean build`：PASS，44 项领域测试通过。
- 五目标 Spigot API 编译：1.12.2 / 1.16.5 / 1.18.2 / 1.20.1 / 1.21.1 全部 PASS。
- MySQL 8.4 + Spigot 1.11.2：48 项 PASS，0 FAIL。
- 18 账号同时卖单：真实协议客户端并发，屏障同时发令，最终对账 0 活动订单 / 0 托管。
- 真实 GUI：列表第 2 页、详情返回来源页、右键最近成交、撤单确认、金币提取确认、一键提取确认、双账号仓库隔离均 PASS。
- 深度隔离服：50 品种、18 账号双侧并发、同名附魔/药水/Damage 区分、满背包提取、并发撤单/聊天输入、ZIP 备份与 FILE 幽灵文件重启恢复均 PASS。
- 六版本真实服务端运行：1.11.2、1.12.2、1.16.5、1.18.2、1.20.1、1.21.1 均完成协议玩家成交与 GUI 页面点击。
