# StockExchange `config.yml` 注释说明（阅读版）

> 这是一份**用于阅读和理解配置项**的文档，不会被插件直接加载。  
> 你可以配合 `src/main/resources/config.yml` 一起使用。

---

## 一、使用说明

- 修改配置后可执行：`/se reload`
- 如果改了数据库连接，建议再执行：`/se reconnectdb`
- 手续费百分比是小数写法：
  - `0.001 = 0.1%`
  - `0.01 = 1%`

---

## 二、完整配置示例（带注释）

```yaml
# ==========================================================
# StockExchange 配置文件（详细注释版）
# ==========================================================

database:
  # 存储类型：FILE 或 MYSQL
  # FILE  = 本地文件存储
  # MYSQL = MySQL 数据库存储
  type: MYSQL

  mysql:
    # MySQL 主机
    host: localhost
    # MySQL 端口
    port: 3306
    # 数据库名
    database: exchange
    # 用户名
    username: root
    # 密码
    password: "pass"

trading:
  # 最小价格变动单位（Tick）
  # 价格必须是该值的整数倍，例如 0.01
  price_tick: 0.01

  # 最低允许挂单价（含）
  min_price: 0.01

  # 最高允许挂单价（含）
  max_price: 99999999.99

  # 单笔订单最大数量
  max_order_quantity: 2304

  # 挂单过期天数
  # 0 = 永不过期
  order_expire_days: 30

  # 是否忽略耐久值识别品种
  # true  = 同材质不同耐久视为同品种
  # false = 会被区分为不同品种
  ignore_durability: false

  # 序列化时忽略的 NBT 标签
  ignore_tags:
    - "Unbreakable"
    - "Damage"

fees:
  # 买方手续费率（优先于固定手续费）
  buy_fee_percent: 0.001

  # 卖方手续费率（优先于固定手续费）
  sell_fee_percent: 0.001

  # 当百分比为 0 时，启用固定手续费
  buy_fee_fixed: 0.0
  sell_fee_fixed: 0.0

  # 手续费归集账户 UUID
  # 空字符串表示不归集到账户（等价销毁）
  system_account: ""

price_limit:
  # 是否启用涨跌停
  enabled: true

  # 涨停百分比（相对昨收）
  limit_up_percent: 10.0

  # 跌停百分比（相对昨收）
  limit_down_percent: 10.0

gui:
  # GUI 刷新间隔（tick）
  # 20 tick = 1 秒
  update_interval_ticks: 20

announcements:
  # 公告列表，可在 /se announcements 中查看
  - "欢迎使用 StockExchange 交易所系统！"
  - "交易有风险，挂单请谨慎定价。"

# 版本适配，建议保持 auto
version: auto
```

---

## 三、字段详解

### 1) `database`

#### `database.type`
- **作用**：选择存储后端
- **可选值**：`FILE` / `MYSQL`
- **建议**：
  - 小服、单机测试：`FILE`
  - 中大型服、长期运营：`MYSQL`

#### `database.mysql.*`
- **作用**：MySQL 连接参数
- **注意**：
  - 数据库建议提前创建
  - 账号需要建表/读写权限
  - 填错后插件将无法正常使用交易功能

---

### 2) `trading`

#### `trading.price_tick`
- **作用**：价格步进单位
- **示例**：`0.01` 时，合法价格如 `1.23`、`100.00`
- **建议**：
  - 经济体系精细：`0.01`
  - 经济体系粗放：`0.1` 或 `1.0`

#### `trading.min_price` / `trading.max_price`
- **作用**：限制挂单价格区间，防止异常价格
- **建议**：按你服内货币规模设置

#### `trading.max_order_quantity`
- **作用**：限制单笔订单量
- **意义**：防止一次性超大单影响市场深度

#### `trading.order_expire_days`
- **作用**：控制历史挂单清理周期
- `0`：永不过期
- `>0`：超期订单会清理

#### `trading.ignore_durability`
- **作用**：是否把耐久差异视为同品种
- **典型场景**：工具类物品（镐、剑）是否要按耐久分品种

#### `trading.ignore_tags`
- **作用**：忽略指定 NBT 标签，合并相似物品
- **风险提示**：
  - 忽略过多标签会导致“本不相同的物品”被当成同一品种
  - 建议只忽略你明确理解的标签

---

### 3) `fees`

#### `buy_fee_percent` / `sell_fee_percent`
- **作用**：按成交金额比例收取手续费
- **优先级**：高于 `*_fee_fixed`
- **示例**：
  - `0.001` = 0.1%
  - `0.005` = 0.5%

#### `buy_fee_fixed` / `sell_fee_fixed`
- **作用**：固定手续费
- **生效条件**：对应的百分比费率为 `0`

#### `system_account`
- **作用**：手续费归集目标账户（UUID）
- 空字符串：不归集到账户

---

### 4) `price_limit`

#### `price_limit.enabled`
- **作用**：总开关，控制是否启用涨跌停

#### `limit_up_percent` / `limit_down_percent`
- **作用**：相对昨收价的涨跌幅限制
- **示例**：10.0 表示 ±10%

---

### 5) `gui`

#### `gui.update_interval_ticks`
- **作用**：GUI 自动刷新频率
- **换算**：20 tick = 1 秒
- **建议**：
  - 想更实时：10~20
  - 想更省性能：20~40

---

### 6) `announcements`

- **作用**：公告文本列表
- **显示**：可通过 `/se announcements` 查看
- **维护方式**：
  - 直接改配置
  - 或使用 `/se announce ...` 在线维护

---

### 7) `version`

- **作用**：版本适配策略
- **建议**：保持 `auto`

---

## 四、推荐预设

### 生存服（重活跃）

```yaml
fees:
  buy_fee_percent: 0.0005
  sell_fee_percent: 0.0005
price_limit:
  enabled: true
  limit_up_percent: 15.0
  limit_down_percent: 15.0
```

### 经济服（重风控）

```yaml
fees:
  buy_fee_percent: 0.002
  sell_fee_percent: 0.002
price_limit:
  enabled: true
  limit_up_percent: 8.0
  limit_down_percent: 8.0
trading:
  max_order_quantity: 1024
```

---

如果你愿意，我还可以再给你补一份：
- **“从旧配置迁移到新配置”的对照表**（适合后续版本升级时使用）。
