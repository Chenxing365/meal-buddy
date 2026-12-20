# 恰饭啦 Meal-Buddy 数据存储演示查询手册

整理了**核心功能 → 存储库 → 现成查询命令 → 预期实现效果**，适合现场答辩或本地联调时直接复制执行。

- **MongoDB**：`127.0.0.1:27017` / 数据库 `distributed_base`
- **Redis**：`127.0.0.1:6379` / `DB 0`
- **MySQL**：`127.0.0.1:3306` / 数据库 `meal_buddy_trade`

---

## 一、MongoDB（`distributed_base`）：半结构化业务文档

### 1. 门店列表与品类浏览（对应 H5 首页）
```javascript
db.merchants.find(
  { status: 1 },
  { name: 1, category: 1, address: 1, status: 1 }
).sort({ category: 1 })
```
- **实现效果**：仅返回审核通过且营业中（`status=1`）的门店；如 `川菜 / 川味小馆`、`粤菜 / 粤味茶餐厅`、`轻食 / 轻食能量站`。

### 2. 菜品动态属性查询（热量 + 口味标签 + 食材）
```javascript
// 减脂筛选：在售、未软删、川味且热量 ≤ 500 kcal
db.dishes.find(
  {
    status: 1,
    is_deleted: { $ne: true },
    flavor_tags: "川味",
    calorie: { $lte: 500 }
  },
  { name: 1, calorie: 1, flavor_tags: 1, ingredient_tags: 1, price: 1 }
).sort({ calorie: 1 })
```
- **实现效果**：命中 `麻婆豆腐（380 kcal）`，过滤掉高热量的 `水煮牛肉（680 kcal）` 和非川味的 `清炒时蔬（120 kcal）`。说明文档模型可直接内嵌 `flavor_tags` / `ingredient_tags` 数组，无需多表 JOIN。

### 3. 商家品类聚合统计
```javascript
db.merchants.aggregate([
  { $match: { status: 1 } },
  { $group: { _id: "$category", count: { $sum: 1 } } },
  { $sort: { _id: 1 } }
])
```
- **实现效果**：返回各品类营业门店数量（`川菜: 1`、`粤菜: 1`、`轻食: 1`）。

### 4. 查看菜品集合索引与执行计划
```javascript
db.dishes.getIndexes()

db.dishes.find({
  merchant_id: "<merchant_id>",
  status: 1,
  is_deleted: { $ne: true }
}).sort({ created_at: -1 }).limit(10).explain("executionStats")
```
- **实现效果**：确认 `merchant_id`、`calorie`、`flavor_tags`、`status` 等索引已建；在 20,000 条合成菜品对照实测中，使用 `{merchant_id: 1, created_at: -1}` 复合索引后扫描文档由 **20,000 条降至 11 条**。

### 5. AI 推荐记录与系统审计日志
```javascript
// 查看最近 5 条 AI 推荐结果与规则快照（含推荐理由）
db.recommend_logs.find(
  {},
  { mode: 1, dish_ids: 1, match_reason: 1, "rule_snapshot.engine": 1, created_at: 1 }
).sort({ created_at: -1 }).limit(5)

// 查看下单/支付/核销链路审计日志
db.system_logs.find(
  { module: "ORDER" },
  { action: 1, result: 1, content: 1, created_at: 1 }
).sort({ created_at: -1 }).limit(5)
```
- **实现效果**：每次 AI 推荐均记录模式、命中的菜品 ID 列表与可解释推荐理由；每笔交易关键动作（`CREATE` / `PAY` / `VERIFY`）均留痕可追溯。

---

## 二、Redis（`DB 0`）：热点缓存与短期对话记忆

### 1. 菜品 / 门店详情缓存命中与 TTL
在 H5 点开任意一家门店及其菜品详情后执行：
```bash
# 查看已生成的热点缓存键
KEYS cache:*

# 核对菜品详情缓存是否存在与剩余有效期（默认 300 秒）
EXISTS cache:dish:<dish_id>
TTL cache:dish:<dish_id>

# 核对门店详情缓存
EXISTS cache:merchant:<merchant_id>
TTL cache:merchant:<merchant_id>
```
- **实现效果**：`EXISTS` 返回 `1`，`TTL` 显示 `0 < ttl <= 300` 倒计时。商家修改/删除菜品时后端会主动删除旧缓存键，下次查询自动回源 MongoDB 并重新写入。

### 2. AI 饭搭子多轮对话记忆（List）
在 H5「AI 营养决策助手」发送一条消息后执行：
```bash
KEYS ai:*
LLEN ai:chat:history:<user_id>
TTL ai:chat:history:<user_id>
```
- **实现效果**：`LLEN` 返回当前保留的对话条数（最多保留最近 10 轮），`TTL` 刷新为 `86400` 秒（24 小时）。

---

## 三、MySQL（`meal_buddy_trade`）：强一致交易与核销

### 1. 订单与模拟支付流水联合对账
```sql
SELECT o.order_no, o.fulfill_type, o.status, o.total_amount,
       p.amount AS paid_amount, p.method, p.paid_at
FROM orders o
LEFT JOIN payments p ON p.order_id = o.id
ORDER BY o.created_at DESC
LIMIT 5;
```
- **实现效果**：已支付订单（`status >= 1`）与 `payments` 一一对应，金额均为 `DECIMAL(14,2)` 定点数，避免浮点误差。

### 2. 订单明细快照（与 MongoDB 解耦）
```sql
SELECT order_id, line_no, dish_id, dish_name, unit_price, quantity
FROM order_items
ORDER BY order_id DESC, line_no ASC
LIMIT 10;
```
- **实现效果**：`dish_name` 与 `unit_price` 在下单时刻固化为 MySQL 快照；后续 MongoDB 调整菜品名称或价格不会篡改历史订单。

### 3. 到店自提 / 堂食核销凭证
```sql
SELECT order_id, merchant_id, operator_name, verify_type, verified_at
FROM order_verifications
ORDER BY verified_at DESC
LIMIT 5;
```
- **实现效果**：以 `order_id` 为主键并与 `orders.status` 在同一 InnoDB 事务内提交，确保一单只能核销一次。

### 4. 四表数量一致性核对
```sql
SELECT
  (SELECT COUNT(*) FROM orders) AS orders_cnt,
  (SELECT COUNT(*) FROM order_items) AS items_cnt,
  (SELECT COUNT(*) FROM payments) AS payments_cnt,
  (SELECT COUNT(*) FROM order_verifications) AS verify_cnt;
```
- **实现效果**：对于全部完成“下单 → 支付 → 核销”的订单，四表记录数应严格相等；隔离并发压测（1/8/24 并发，扣除 16 笔预热）后四表各净增 **480 条**，零错误、零掉单。

---

## 四、核心实测摘要

- **MongoDB 8.2.12 三节点副本集故障切换**（隔离回环端口 `52443 / 52444 / 52445`）：停止原主 `localhost:52443` 后约 **13.34 秒**选出新主 `localhost:52445`，故障前后 `w: majority` 写入成功且 `readConcern: majority` 回读 2 条记录完整。
- **隔离三库并发压测**（`dev` 提交 `e212ff7`，40 家门店 / 20,000 道合成菜品 / JVM 256–512 MiB，每档 1,200 次查询 + 160 条交易）：

| 并发 | 查询 次/s | 查询 P95/ms | 查询错误 | 交易 条/s | 交易 P95/ms | 交易错误 | 下单/支付/核销 P95 (ms) |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- |
| 1 | 54.72 | 32.83 | 0/1200 | 14.97 | 93.96 | 0/160 | 38.67 / 36.43 / 37.04 |
| 8 | 363.81 | 45.40 | 0/1200 | 72.11 | 198.49 | 0/160 | 69.04 / 52.39 / 71.99 |
| 24 | 563.76 | 100.50 | 0/1200 | 119.37 | 260.92 | 0/160 | 102.42 / 111.83 / 101.83 |

  扣除 16 笔预热交易后，MySQL `orders`、`order_items`、`payments`、`order_verifications` 各净增 **480** 条，全档错误率 **0%**，最终状态均为已核销。
