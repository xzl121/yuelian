# 秒杀子系统设计（库存副本 + 异步下单）

本文说明库存副本的数据结构、读写时机、同步与异步的职责边界，
以及超卖防护、重复下单、失败重试与最终一致性的完整处理。

## 1. 整体架构

```text
                    ┌──────────────── 同步阶段（请求线程，微秒级）────────────────┐
 客户端 ──POST──▶  限流 ─▶ 幂等 ─▶ 窗口校验 ─▶ 库存副本预扣(Lua) ─▶ 投递队列 ─▶ 201 PENDING
                    │        │         │              │                 │
                   429     命中即返回  409          409/503            失败即回滚
                    └──────────────────── 不触碰数据库库存 ────────────────────┘

                    ┌──────────────── 异步阶段（消费者线程）────────────────┐
 队列 ──BRPOPLPUSH──▶ 处理中队列 ──▶ DB 条件扣减 ─▶ 落订单 ─▶ 发券 ─▶ 副本 confirm
                         │                                    │
                         │ 失败且可重试 → 延迟重试队列(ZSET) ──┘
                         │ 失败且重试耗尽 → 死信队列 + 回滚副本配额
                         └─ 超时无人认领 → 重新入队（至少一次投递）

                    ┌──────────────── 对账（每分钟）────────────────┐
 数据库自洽 ──▶ 副本自洽 ──▶ 副本与 DB 对齐 ──▶ 无在途且连续不一致才强制补偿
```

## 2. 模块划分

| 模块 | 类 | 职责 |
| --- | --- | --- |
| 库存副本 | `SeckillStockReplica` | 封装副本的全部原子操作：预热、预扣、回滚、确认、快照、强制对齐 |
| 抢券主链路 | `SeckillServiceImpl.submit` | 限流、幂等、窗口、预扣、投递 |
| 异步落库 | `SeckillServiceImpl.handleMessage` | 数据库扣减、落订单、发券、失败补偿 |
| 消费与重试 | `SeckillOrderConsumer` | 可靠队列消费、确认、延迟重试、死信、超时重入 |
| 对账与补偿 | `SeckillReconcileTask` + `reconcileAll` | 三层校验、受控自动补偿 |
| 配置 | `SeckillProperties` | key 前缀、QPS、队列名、退避、补偿阈值 |

## 3. 关键数据结构

### 3.1 库存副本（Redis Hash）

```text
yuelian:seckill:stock:{activityId}
├── total      总库存（预热写入，之后不变）
├── remain     可抢余量（预扣 -1，回滚 +1）
├── sold       已确认落库的订单数（confirm +1）
└── updatedAt  最后变更时间（毫秒）

yuelian:seckill:buyers:{activityId}   Set   已购用户，用于一人一单
```

**恒等式**：`total = remain + sold + 在途消息数`

`remain` 由预扣脚本独占修改；`sold` 只在订单真正落库后加一。
这个区分让副本具备自检能力——对账时能判断「副本少了还是多了」。

### 3.2 队列（Redis）

| key | 类型 | 说明 |
| --- | --- | --- |
| `yuelian:queue:seckill` | List | 待处理 |
| `yuelian:queue:seckill:processing` | List | 处理中（`BRPOPLPUSH` 原子移入） |
| `yuelian:queue:seckill:retry` | ZSET | 延迟重试，score = 下次可执行时间 |
| `yuelian:queue:seckill:dlq` | List | 死信，保留现场 |

### 3.3 消息体

```json
{
  "msgId": "uuid",
  "orderId": "670829915465056269",
  "activityId": "9001",
  "voucherId": "9001",
  "userId": "2001",
  "requestId": "客户端幂等键",
  "ts": "1797156192415",
  "retry": "0",
  "lastError": "失败原因（重试后才有）"
}
```

### 3.4 数据库

| 表 | 关键约束 |
| --- | --- |
| `tb_seckill_activity` | `stock_total` / `stock_remain`；`UNIQUE(voucher_id)` |
| `tb_seckill_order` | `UNIQUE(user_id, activity_id)`、`UNIQUE(request_id)` |
| `tb_user_coupon` | `UNIQUE(order_id)`，防止重复发券 |

## 4. 库存副本的读写时机

| 时机 | 操作 | 是否改 remain | 说明 |
| --- | --- | --- | --- |
| 预热 | `seckill_init.lua` | 初始化 | 已是 Hash 则**绝不覆盖**，重启不会把已扣的余量改回去 |
| 抢券 | `seckill_deduct.lua` | −1 | 同步阶段唯一的库存写操作 |
| 落库成功 | `seckill_confirm.lua` | 不改 | 只 `sold + 1`，remain 早已预扣 |
| 落库失败 | `seckill_rollback.lua` | +1 | 靠 `SREM` 返回值做幂等，重复回滚不会虚增 |
| 死信 | 同回滚 | +1 | 消息永远不会成功，不能永久占名额 |
| 对账 | `snapshot()` | 只读 | 三层校验的输入 |
| 补偿 | `forceSync()` | 覆盖 | 仅在无在途消息且连续不一致时 |

**副本不是事实来源**：`tb_seckill_activity.stock_remain` 才是。
副本的意义是把「是否还有货」的判断从数据库行锁里挪出来，扛住峰值。

## 5. 同步与异步的职责边界

| | 同步阶段（请求线程） | 异步阶段（消费者） |
| --- | --- | --- |
| 做什么 | 身份、限流、幂等、时间窗口、**副本预扣**、投递 | **数据库扣减**、落订单、发券、失败补偿 |
| 碰数据库吗 | **否**（只读活动缓存与副本） | 是，且在一个事务里 |
| 失败意味着 | 该用户本次没抢到，立即返回明确状态码 | 需要重试或补偿，不影响用户体验 |
| 响应 | 201 + `PENDING` | 无（客户端轮询订单） |

**边界原则**：同步阶段绝不触碰数据库库存，异步阶段绝不修改「是否还有货」的判断依据。
这样峰值压力落在 Redis，数据库只处理真正抢到的那一小部分。

## 6. 主要流程

### 6.1 抢券（同步）

```text
1. 参数校验（activityId / userId / requestId）
2. 限流：用户 5/s → 全局 2000/s（滑动窗口 Lua）→ 超限 429
3. 幂等：查 requestId 快照 → 命中则原样返回（不预扣、不投递）
4. 窗口：now < beginAt 或 now >= endAt → 409
5. 预扣：seckill_deduct.lua
     -2 副本未预热   → 503
     -1 该用户已购   → 409
      0 余量不足     → 409
      1 成功：remain-1、SADD buyers
6. 投递：LPUSH queue；失败则立即回滚副本并返回 503
7. 写幂等快照（PENDING）→ 返回 201
```

### 6.2 落库（异步，单事务）

```text
1. 幂等：订单已 SUCCESS → 直接返回（消息重投安全）
2. DB 条件扣减：UPDATE ... SET stock_remain = stock_remain - 1
                WHERE id = ? AND stock_remain > 0
   影响 0 行 → 记 FAILED 订单 + 回滚副本 + 幂等快照置 FAILED
3. 插入订单：撞 UNIQUE(user_id, activity_id) → 退回 DB 库存 + 回滚副本 + FAILED
4. 发券：UNIQUE(order_id) 兜底
5. 副本 confirm（sold+1）+ 幂等快照置 SUCCESS
```

### 6.3 失败处理

```text
技术故障（抛异常）
  ├─ retry <= maxRetry  → 原子转移（seckill_to_retry.lua）到 ZSET
  │                      score = now + retryDelaySeconds
  │                      到期后 promote 回 queue
  └─ retry >  maxRetry  → 原子转移（seckill_to_dlq.lua）到死信
                         + 回滚副本配额（remain+1、SREM buyers）

业务失败（库存不足、重复下单）
  └─ handleMessage 内部消化：记 FAILED 订单 + 回滚副本，不抛异常
     → 消费者正常确认，消息不会反复重试

消费者崩溃
  └─ 消息留在 processing，超过 processingTimeoutSeconds 未确认
     → requeueStale 重新入队（至少一次投递）
```

**队列之间的转移全部用 Lua 原子完成**：先 `LREM`/`ZREM` 成功才写入目标，
否则进程在两步之间崩溃就会丢消息。

## 7. 一致性保证

### 7.1 三层对账

| 层 | 校验 | 不一致时 |
| --- | --- | --- |
| 数据库自洽 | `stock_total - 有效订单 == stock_remain` | ERROR 日志（严重缺陷） |
| 副本自洽 | `total == remain + sold + 在途` | ERROR 日志 |
| 副本对齐 | `remain + 在途 == DB stock_remain` | WARN + 连续计数 |

在途消息数按 `activityId` 精确统计（待处理 + 处理中 + 延迟重试），
不是用全局队列长度近似。

### 7.2 自动补偿的触发条件

```text
副本与数据库不一致
  AND 该活动在途消息数 == 0
  AND 连续不一致次数 >= reconcileConfirmTimes（默认 2）
  → forceSync：以数据库为准修正 remain
```

三个条件缺一不可：
- 有在途消息说明差异是正常的（预扣尚未落库），修了反而会超卖；
- 只出现一次可能是瞬时状态，连续出现才说明有泄漏。

### 7.3 为什么不用分布式锁

Lua 脚本本身就是原子的：判重、判余量、扣减、记已购在一次执行内完成，
不存在「判断之后、扣减之前被插队」的窗口。加分布式锁只会多两次网络往返，
并且在锁失效时仍然会超卖——真正的兜底是数据库的条件更新和唯一键。

## 8. 超卖与重复下单的防线

| 风险 | 防线 | 生效位置 |
| --- | --- | --- |
| 超卖 | Lua 原子判余量 | Redis（峰值） |
| 超卖 | `WHERE stock_remain > 0` | 数据库（兜底） |
| 超卖 | `total = remain + sold + 在途` 恒等式 | 对账（发现泄漏） |
| 重复下单 | `SISMEMBER` 已购集合 | Redis（快速拒绝） |
| 重复下单 | `UNIQUE(user_id, activity_id)` | 数据库（兜底） |
| 重复下单 | `requestId` 幂等快照 | Redis（重放不重复扣） |
| 重复发券 | `UNIQUE(order_id)` | 数据库 |
| 重复回滚 | 回滚脚本用 `SREM` 返回值做闸门 | Redis |

## 9. 配置

```yaml
seckill:
  enabled: true
  user-qps: 5
  global-qps: 2000
  consume-batch: 10
  consume-block-ms: 2000
  idempotent-ttl-seconds: 86400
  activity-cache-seconds: 5
  max-retry: 3
  retry-delay-seconds: 5
  processing-timeout-seconds: 60
  reconcile-confirm-times: 2
```
