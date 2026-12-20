# 恰饭啦 Meal-Buddy

恰饭啦（Meal-Buddy）是一个打通 **AI 饮食推荐、线上模拟下单支付、线下自提/堂食核销** 的美食消费平台原型，按数据形态与一致性边界采用 **MySQL + MongoDB + Redis** 混合存储方案。

- **MySQL (`meal_buddy_trade`)**：订单、明细快照、模拟支付流水与核销凭证（InnoDB 事务 + 唯一约束，保障交易一致性）
- **MongoDB (`distributed_base`)**：用户、偏好、门店、菜品（含热量、口味与食材等动态字段）、收藏、推荐日志与系统日志
- **Redis (`DB 0`)**：门店/菜品详情热点缓存（TTL 300s，更新主动删键）与 AI 多轮对话短期记忆（List，最近 10 轮，TTL 24h）

---

## 目录结构

| 目录 | 说明 |
| --- | --- |
| `backend/` | Spring Boot 3.2 后端服务（REST API、JWT 鉴权、Spring AI / LangChain4j 智能体与 RAG 检索层、Apache CXF SOAP） |
| `frontend/` | uni-app（Vue 3 + TypeScript）H5 前端，含买家端、商家工作台与平台管理后台 |
| `mysql/` | MySQL 交易库建表脚本 `trade-schema.sql`（5 张表：订单、明细、支付、核销、配送同步待办） |
| `mongo-init/` | MongoDB 初始化脚本 `init.js`（最小权限账号与 `system_logs` 索引） |
| `redis/` | Redis 本地配置 `redis.conf`（256 MB、`allkeys-lru`、AOF + RDB） |
| `nginx/` | Nginx 反向代理与双实例负载均衡配置 |
| `docker-compose.yml` | 本地基础服务编排（`mysql-trade` 使用 `trade` profile） |

---

## 本地启动

### 1. 环境要求
- JDK 17+（推荐 17 / 21）、Maven 3.9+
- Node.js 18+、npm
- MySQL 8.0（交易库 `meal_buddy_trade`，导入 `mysql/trade-schema.sql`）
- MongoDB 7.0+（数据库 `distributed_base`）
- Redis 5.0+（`DB 0`）

### 2. 后端环境变量（切勿将真实密码提交到仓库）
```powershell
$env:MYSQL_TRADE_JDBC_URL = "jdbc:mysql://127.0.0.1:3306/meal_buddy_trade?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai"
$env:MYSQL_TRADE_USERNAME = "root"
$env:MYSQL_TRADE_PASSWORD = "<你的MySQL密码>"
```
> 若需启用真实大模型生成回复，可另行注入 `AI_BASE_URL`、`AI_API_KEY`、`AI_MODEL_NAME`；未配置时 Spring AI 智能体自动平滑降级到本地规则话术，不影响推荐与对话演示。

### 3. 启动前后端
```powershell
# 后端（默认端口 8080）
cd backend
mvn spring-boot:run -Dspring-boot.run.profiles=dev

# 前端（默认端口 5173）
cd ../frontend
npm install
npm run dev:h5
```
访问前端：`http://127.0.0.1:5173`｜Swagger 接口文档：`http://127.0.0.1:8080/swagger-ui.html`

---

## 本地演示账号

所有本地演示账号密码均为 **`demo26`**：

| 角色 | 账号 | 密码 | 说明 |
| --- | --- | --- | --- |
| 买家 | `buyer` | `demo26` | 浏览门店/菜品、AI 选餐、下单模拟支付、查看核销码 |
| 轻食商家 | `shop` | `demo26` | 轻食能量站店主（菜品维护、核销、经营看板） |
| 川菜商家 | `shop_chuan` | `demo26` | 川味小馆店主 |
| 粤菜商家 | `shop_yue` | `demo26` | 粤味茶餐厅店主 |
| 管理员 | `admin` | `demo26` | 平台管理后台（商户审核、用户启禁用，`Role=9`） |

> 前端登录页仅在开发环境（`import.meta.env.DEV`）展示账号名提示，不包含密码；管理后台受后端 RBAC 校验保护，普通用户访问会被拒绝。

---

## 页面与数据库映射

| 页面（路由） | 主要功能 | 存储位置（库 → 集合 / 表 / 键） |
| --- | --- | --- |
| 首页（`pages/home/index`） | 门店列表、模式切换、分类浏览 | MongoDB `merchants`；详情缓存 Redis `cache:merchant:{id}` |
| 商家与选菜（`pages/merchant/detail`） | 门店菜品、热量/口味标签、详情 | MongoDB `dishes`；详情缓存 Redis `cache:dish:{id}` |
| AI 智能营养决策（`pages/recommend/index`） | 减脂/正常/放纵模式推荐及理由 | MongoDB `user_preferences`、`recommend_logs`、`dishes` |
| AI 营养决策助手（`pages/recommend/chat`） | 多轮问答咨询、最近 10 轮记忆 | Redis `ai:chat:history:{userId}`（List，TTL 24h） |
| 确认提交订单（`pages/order/confirm`） | 自提/堂食/外卖下单 | **MySQL** `orders`、`order_items`（外卖另写 `delivery_sync_tasks` → 异步同步 MongoDB `delivery_records`）；写 MongoDB `system_logs` |
| 我的订单中心（`pages/order/list`） | 按时间倒序查看订单 | **MySQL** `orders`、`order_items`（门店名读 MongoDB `merchants`） |
| 订单详情与凭据（`pages/order/detail`） | 模拟支付、查看 6 位核销码 | **MySQL** `orders`、`payments`、`order_verifications` |
| 个人中心与偏好（`pages/profile/index`） | 登录/注册、昵称、饮食偏好、收藏 | MongoDB `users`、`user_preferences`、`user_favorites` |
| 商家运营工作台（`pages/merchant/dashboard`） | 菜品维护、核销订单、经营看板 | 菜品写 MongoDB `dishes` 并清 Redis 缓存；核销与统计读写 **MySQL** `orders`、`order_verifications` |
| 平台管理后台（`pages/admin/index`） | 商户入驻审核、用户启禁用 | MongoDB `merchants`、`users`、`system_logs` |

---

## 数据存储演示查询命令

### 1. MongoDB（`distributed_base`）
```javascript
// 查看营业中的门店
db.merchants.find({ status: 1 }, { name: 1, category: 1, address: 1 }).sort({ category: 1 })

// 按口味标签 + 热量上限筛选（减脂模式核心查询）
db.dishes.find(
  { status: 1, is_deleted: { $ne: true }, flavor_tags: "川味", calorie: { $lte: 500 } },
  { name: 1, calorie: 1, flavor_tags: 1, price: 1 }
).sort({ calorie: 1 })

// 商家品类聚合统计
db.merchants.aggregate([
  { $match: { status: 1 } },
  { $group: { _id: "$category", count: { $sum: 1 } } },
  { $sort: { _id: 1 } }
])

// 查看菜品集合索引
db.dishes.getIndexes()
```

### 2. Redis（`DB 0`）
在 H5 点开任意菜品详情（并发送一条 AI 对话）后执行：
```bash
# 查看当前缓存键
KEYS cache:*

# 核对菜品详情缓存是否命中及剩余 TTL（秒，默认 300s）
EXISTS cache:dish:<dish_id>
TTL cache:dish:<dish_id>

# 核对 AI 多轮对话短期记忆（List 长度与 24h TTL）
KEYS ai:*
LLEN ai:chat:history:<user_id>
TTL ai:chat:history:<user_id>
```

### 3. MySQL（`meal_buddy_trade`）
完成一笔“下单 → 模拟支付 → 商家核销”后执行：
```sql
-- 订单与支付流水对账
SELECT o.order_no, o.status, o.total_amount, p.amount AS paid_amount, p.method, p.paid_at
FROM orders o
LEFT JOIN payments p ON p.order_id = o.id
ORDER BY o.created_at DESC
LIMIT 5;

-- 订单明细快照（独立于 MongoDB 当前菜品）
SELECT order_id, line_no, dish_id, dish_name, unit_price, quantity
FROM order_items
ORDER BY order_id DESC, line_no ASC
LIMIT 10;

-- 核销凭证记录
SELECT order_id, merchant_id, operator_name, verify_type, verified_at
FROM order_verifications
ORDER BY verified_at DESC
LIMIT 5;

-- 四表记录数一致性检查
SELECT
  (SELECT COUNT(*) FROM orders) AS orders_cnt,
  (SELECT COUNT(*) FROM order_items) AS items_cnt,
  (SELECT COUNT(*) FROM payments) AS payments_cnt,
  (SELECT COUNT(*) FROM order_verifications) AS verify_cnt;
```

---

## 核心实测摘要

- **MongoDB 8.2.12 三节点副本集故障切换**（隔离回环端口 `52443 / 52444 / 52445`）：停止原主 `localhost:52443` 后约 **13.34 秒**选出新主 `localhost:52445`，故障前后 `w: majority` 写入成功且 `readConcern: majority` 回读 2 条记录完整。
- **隔离三库并发压测**（`dev` 提交 `e212ff7`，40 家门店 / 20,000 道合成菜品 / JVM 256–512 MiB，每档 1,200 次查询 + 160 条交易）：

| 并发 | 查询 次/s | 查询 P95/ms | 查询错误 | 交易 条/s | 交易 P95/ms | 交易错误 | 下单/支付/核销 P95 (ms) |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: | --- |
| 1 | 54.72 | 32.83 | 0/1200 | 14.97 | 93.96 | 0/160 | 38.67 / 36.43 / 37.04 |
| 8 | 363.81 | 45.40 | 0/1200 | 72.11 | 198.49 | 0/160 | 69.04 / 52.39 / 71.99 |
| 24 | 563.76 | 100.50 | 0/1200 | 119.37 | 260.92 | 0/160 | 102.42 / 111.83 / 101.83 |

  扣除 16 笔预热交易后，MySQL `orders`、`order_items`、`payments`、`order_verifications` 各净增 **480** 条，全档错误率 **0%**，最终状态均为已核销。
