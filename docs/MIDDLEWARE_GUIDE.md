# 中间件学习指南（结合本项目）

目标：不是「为了用中间件而用」，而是**每个中间件解决项目里一个真实问题**，
并且把同一问题的不同解法放在一起对比。

## 一、路线总览

| 阶段 | 中间件 | 在本项目解决什么 | 核心学习点 | 状态 |
| --- | --- | --- | --- | --- |
| **1** | **Redisson** | 限流器、分布式锁 | 手写 Lua vs 客户端封装；令牌桶 vs 滑动窗口；看门狗续期 | ✅ 已落地并验证 |
| **2** | **RabbitMQ** | 秒杀异步下单（与 Redis List 可切换） | Exchange/Queue/Binding、手动 ACK、TTL+DLX 延迟重试、死信 | ✅ 已落地并验证（18/18） |
| **3** | **RocketMQ** | 订单完成后的事务消息通知 | 半消息、本地事务、事务回查、`brokerIP1` | ✅ 已落地并验证（事件 1→2） |
| **4** | **Kafka** | 抢券行为埋点 | 分区键、消费者组、offset、KRaft 模式 | ✅ 已落地并验证（埋点 0→1） |
| **5** | **Elasticsearch** | 场馆全文搜索 | 倒排索引、分词、multiMatch、索引同步 | ✅ 已落地并验证（命中/重建） |

**环境现状**：`redis 3.0.504`（无 Stream）；Docker 已装并能运行
（RabbitMQ 5672/15672、RocketMQ 9876/10911、Kafka 9092、ES 9200 均已实测跑通）。

五个阶段全部落地，验证结果见 `docs/TEST_EVIDENCE.md` 第 12～14 节。
注意本机 `wsl.exe` 偶尔会被安全策略拦截，导致 Docker Desktop 起不来——
此时需要放行 `wsl.exe` 或手动启动 Docker Desktop。
阶段 1 不需要额外服务，所以先落地；阶段 2 起需要先启动 Docker Desktop。

## 二、同一问题的不同解法（最值得学的部分）

### 2.1 限流

| 实现 | 算法 | 数据结构 | 优点 | 代价 |
| --- | --- | --- | --- | --- |
| `LuaSlidingWindowRateLimiter` | 滑动窗口 | ZSET（时间戳） | 行为完全可控、无额外依赖 | 每次请求一次 ZADD + ZREMRANGEBYSCORE + ZCARD，写放大明显 |
| `RedissonTokenBucketRateLimiter` | 令牌桶 | Redisson 私有 Hash | 允许突发、省掉自己维护脚本 | 多一个依赖；状态在私有结构里，`redis-cli` 看不出明细 |

**行为差异（关键）**：
- 滑动窗口：窗口内严格不超过 N 次，突发流量会被拒。
- 令牌桶：桶有容量，**允许突发**——攒了 5 个令牌时可以瞬间放 5 个。

**切换方式**：

```yaml
seckill:
  rate-limiter: lua      # 默认，手写滑动窗口
  # rate-limiter: redisson   # Redisson 令牌桶
```

或启动时覆盖：`--seckill.rate-limiter=redisson`

**⚠️ 踩过的坑**：两种实现共用 key 命名空间会互相污染——
令牌桶用 Hash、滑动窗口用 ZSET，切换实现后 Lua 脚本对 Redisson 留下的 Hash 执行
`ZREMRANGEBYSCORE` 会抛 `WRONGTYPE`，被限流器的 catch 捕获后**一律拒绝**，
表现为「所有请求 429」。

所以实现里必须分命名空间：

```java
Lua:      yuelian:seckill:rate:lua:{key}
Redisson: yuelian:seckill:rate:rb:{key}
```

### 2.2 互斥

| 实现 | 机制 | 适用 |
| --- | --- | --- |
| Lua / `SETNX` + 过期 | 手动续期 | 临界区很短、能容忍锁过期 |
| Redisson `RLock` | 可重入 + **看门狗自动续期** | 临界区时长不确定 |

本项目在对账补偿里用了 `RLock`：

```java
RLock lock = redisson.getLock("yuelian:lock:reconcile:" + activityId);
// 等待 0 秒：拿不到说明别的实例正在处理，本次直接跳过
if (lock.tryLock(0, 10, TimeUnit.SECONDS)) {
    try { stockReplica.forceSync(activityId, dbRemain); }
    finally { lock.unlock(); }
}
```

**为什么要锁**：多实例部署时对账任务同时运行，不加锁可能两个实例来回改写副本。
**为什么 `tryLock(0, ...)`**：不排队等待，拿不到就跳过——补偿本来就该只由一个实例做。

### 2.3 异步下单

| 方案 | 状态 | 说明 |
| --- | --- | --- |
| Redis List 可靠队列 | ✅ 已落地 | `BRPOPLPUSH` 原子移入 + 确认 + 延迟重试 + 死信 |
| Redis Stream 消费者组 | ❌ 需要 Redis 5.0+ | 原生支持消费者组、ACK 计数、消息回溯 |
| RabbitMQ | 阶段 2 | 完整 AMQP 语义、延迟插件、多消费者分片 |
| RocketMQ | 阶段 3 | 事务消息、顺序消息、阿里生态 |

### 2.4 延迟重试

| 方案 | 实现 | 特点 |
| --- | --- | --- |
| 手写 ZSET | ✅ 已落地 | score = 下次可执行时间，`ZRANGEBYSCORE` 取到期 + 原子转移 |
| Redisson `RDelayedQueue` | 可选 | 封装好但依赖 Redisson 内部轮询 |
| RabbitMQ 延迟插件 | 阶段 2 | 消息级 TTL + 死信交换器，或 `rabbitmq_delayed_message_exchange` |

## 三、阶段 1：Redisson（已落地）

### 3.1 落地内容

| 文件 | 作用 |
| --- | --- |
| `config/SeckillRedissonConfig` | 秒杀专用的 RedissonClient（与旧秒杀链路的配置分开） |
| `service/ratelimit/SeckillRateLimiter` | 限流器抽象接口 |
| `service/ratelimit/LuaSlidingWindowRateLimiter` | 手写滑动窗口实现 |
| `service/ratelimit/RedissonTokenBucketRateLimiter` | Redisson 令牌桶实现 |
| `SeckillServiceImpl.acquireRate` | 改为依赖接口，不关心具体算法 |
| `SeckillServiceImpl.forceSyncWithLock` | 对账补偿加分布式锁 |

### 3.2 验证结果

```text
Redisson 令牌桶：连发 8 次 → [409,409,409,409,409,429,429,429]
                  前 5 次放行（被一人一单拦成 409），后 3 次被限流

Lua 滑动窗口（默认）：verify-seckill 18/18 全通过
```

限流在业务判断**之前**——这点从「前 5 次是 409 而不是 429」可以确认。

### 3.3 学习要点

1. **为什么 Redisson 不能替代 Lua**：库存扣减是「判重 + 判余量 + 扣减 + 记已购」四步必须原子，
   Redisson 没有现成的高级结构，仍然要写脚本。Redisson 的价值在锁、延迟队列这类**通用**能力。
2. **看门狗**：`RLock` 默认 30 秒过期，如果业务没执行完会自动续期；手写 `SETNX` 做不到。
3. **可重入**：同一线程重复加锁不会死锁，手写方案需要自己维护重入计数。
4. **令牌桶 vs 滑动窗口**不是优劣问题，是**业务需求**：允许突发选令牌桶，严格限速选滑动窗口。

## 四、阶段 2：RabbitMQ（待 Docker 启动）

### 4.1 改造点

把秒杀下单从 Redis List 换成 RabbitMQ：

```text
现在：LPUSH yuelian:queue:seckill  →  BRPOPLPUSH 消费
换成：rabbitTemplate.convertAndSend(exchange, routingKey, message)  →  @RabbitListener 消费
```

业务代码 `handleMessage(Map<String,String>)` **不需要改**——这正是接口抽象的价值。

### 4.2 关键概念

| 概念 | 要理解什么 |
| --- | --- |
| Exchange | 消息路由规则：direct / fanout / topic / headers |
| Queue + Binding | 队列与交换器的绑定关系、routingKey 匹配 |
| ACK 机制 | auto / manual ack，**手动 ACK 才是可靠投递的前提** |
| 死信队列 | 消息被拒绝 / TTL 到期 / 队列满 → 转入 DLX |
| 延迟消息 | 插件实现，或「TTL + 死信」变通 |
| 幂等消费 | 消息可能重复投递，消费端必须幂等（唯一键） |

### 4.3 本项目的实现（已编码，配置切换即可启用）

```yaml
seckill:
  transport: rabbitmq   # redis（默认）| rabbitmq
```

**拓扑**（`RabbitMqSeckillConfig`）：

```text
yuelian.seckill.exchange (direct, durable)
  ├─ order  → yuelian.seckill.order.queue     ← RabbitMqSeckillConsumer 监听
  └─ retry  → yuelian.seckill.retry.queue     ← 刻意不安排消费者
                                               消息在此等 TTL(5s) 到期
                                               到期后经死信回 order.queue
yuelian.seckill.dlx (direct)
  └─ dead   → yuelian.seckill.dlq.queue       ← 重试耗尽
```

**延迟重试用「TTL 队列 + 死信」实现，不装插件**——这是 RabbitMQ 原生做法，
必须理解的一点：**没有消费者的队列不会投递，消息只会在里面静静等到 TTL 到期**。

**失败处理**（`RabbitMqSeckillConsumer`）：

```text
处理成功 → basicAck
处理失败且 retry < max
   → publish 到 retry 队列（带 retry+1 头）+ basicAck 原消息
处理失败且 retry >= max
   → publish 到 dlx/dead + 回滚库存副本配额 + basicAck
```

**为什么用「ACK + 另投一条」而不是 `nack(requeue=true)`**：
requeue 是**立即**重投，失败消息会立刻回到队首形成忙等循环，把消费者 CPU 打满。
TTL 队列才真正实现了「等一会儿再试」。

**关键配置**（`application.yaml`）：

```yaml
spring:
  rabbitmq:
    listener:
      simple:
        acknowledge-mode: manual   # 必须手动 ACK，否则失败消息会被自动确认
        prefetch: 10               # 每个消费者最多预取 10 条，避免倾斜
```

### 4.4 与 Redis List 实现的对照

| 维度 | Redis List | RabbitMQ |
| --- | --- | --- |
| 投递 | `LPUSH` | `convertAndSend` + 持久化 |
| 消费 | `BRPOPLPUSH` 轮询 | `@RabbitListener` 推送 |
| 确认 | `LREM processing` | `basicAck` |
| 延迟重试 | ZSET（score=下次时间） | TTL 队列 + 死信 |
| 死信 | 自建 DLQ List | DLX 路由到 dlq 队列 |
| 多消费者 | 需自己分片 | 原生竞争消费 |
| 运维界面 | `redis-cli` 看 List | 管理台看队列深度、速率 |

**业务代码完全不改**：两种实现都调用同一个 `handleMessage(Map<String,String>)`。

### 4.3 启动步骤（Docker 启动后）

```powershell
docker run -d --name rabbitmq -p 5672:5672 -p 15672:15672 rabbitmq:3.12-management
# 管理台 http://localhost:15672  guest/guest
```

然后引入 `spring-boot-starter-amqp`，把 `SeckillOrderConsumer` 的消费端替换掉。

## 五、阶段 3～5 要点

### RocketMQ（事务消息）

解决「下单」和「扣库存」不在同一事务的最终一致性：

```text
1. 发送半消息（消费者不可见）
2. 执行本地事务（落订单）
3. commit / rollback
4. 若超时未 commit → broker 回查本地事务状态
```

学习要点：半消息机制、回查、顺序消息、消息堆积处理。

### Kafka（埋点）

把「谁在什么时候浏览了哪个场馆」这类高频、可丢失的数据投给 Kafka：

```text
分区键 = userId（保证同一用户顺序）
消费者组 = 不同业务各自消费，互不影响
```

学习要点：分区与顺序的权衡、offset 提交、重平衡、为什么不适合做业务事务消息。

### Elasticsearch（搜索）

场馆搜索从 `LIKE %keyword%` 换成 ES：

学习要点：倒排索引、分词器（IK）、相关性打分、聚合、索引与数据库的同步（双写 / CDC）。

## 六、学习方法建议

1. **先跑通再优化**：每个中间件先用最简配置跑通链路，再理解它的可靠性机制。
2. **对比式学习**：同一个问题（本项目里的「限流」「延迟重试」）用两种方案实现，
   对比数据结构、行为差异、故障模式——比只学一种记得牢。
3. **用 redis-cli 看内部状态**：手写实现的状态能直接看（ZSET 的成员、分数），
   Redisson 的私有结构看不到，这个差异本身就是选型依据之一。
4. **故意制造故障**：让消费者崩溃、让消息处理失败，观察重试与死信的行为。
   本项目已经验证过：坏消息 → 延迟重试 → 死信 → 库存回滚。

## 七、阶段 3～5 的实现（已编码，开关控制）

三个都是**旁路能力**：默认关闭，打开后不影响核心链路。
代码已就绪，验证需要各自的服务端（镜像拉取中）。

### 阶段 3：RocketMQ 事务消息

```yaml
seckill:
  rocketmq:
    enabled: false      # 打开后订单落库会发事务消息
    topic: yuelian-seckill-event
```

**为什么用事务消息**：订单落库成功后要通知下游（本项目的发券/积分延伸）。
普通消息做不到「落库成功则消息必达」——落库后进程崩了，消息就丢了。

```text
1. 发半消息（broker 暂存，消费者不可见）
2. 执行本地事务（本项目：确认订单确实已落库）
3. COMMIT → 消费者可见 ／ ROLLBACK → 丢弃
4. 若生产者没送来 COMMIT，broker 回查 checkLocalTransaction
```

| 类 | 职责 |
| --- | --- |
| `SeckillEventProducer` | `sendMessageInTransaction` 发半消息 |
| `SeckillTransactionListener` | `executeLocalTransaction` 判定 COMMIT/ROLLBACK；`checkLocalTransaction` 回查 |
| `SeckillEventConsumer` | `@RocketMQMessageListener` 消费事件 |

**要点**：回查不能贸然 ROLLBACK。查不到状态时返回 `UNKNOW` 让 broker 稍后再问，
返回 ROLLBACK 会把真实订单的事件永久丢掉。

### 阶段 4：Kafka 埋点

```yaml
seckill:
  kafka:
    enabled: false
```

**为什么用 Kafka 而不是前两个**：埋点是高吞吐、可容忍少量丢失、不需要事务的数据流，
典型链路是「应用 → Kafka → 数仓/实时计算」。

```java
// 分区键用 userId：同一用户的行为落在同一分区，保证顺序
kafkaTemplate.send(topic, String.valueOf(userId), json);
```

| 类 | 职责 |
| --- | --- |
| `SeckillMetricProducer` | 抢券成功后异步发埋点（分区键 = userId） |
| `SeckillMetricConsumer` | `@KafkaListener` 消费并计数 |

**与 Redis List 的差别**：Kafka 的位点由 consumer group 管理，重启后从上次 offset 继续；
Redis List 需要自己维护「处理中队列 + 确认」。

### 阶段 5：Elasticsearch 搜索

```yaml
seckill:
  elasticsearch:
    enabled: false
```

**为什么用 ES**：`LIKE '%瑜伽%'` 无法走索引，全表扫描；ES 的倒排索引把
「文档 → 词」反转为「词 → 文档」，配合分词器还能命中同根词。

```java
// 多字段全文搜索
QueryBuilders.multiMatchQuery(keyword, "name", "address")
```

| 类 | 职责 |
| --- | --- |
| `VenueDoc` | `@Document(indexName="yuelian_venue")`，name/address 用 Text + standard 分词 |
| `VenueSearchService` | 全量重建索引（从 `tb_shop` 读）+ multiMatch 搜索 |
| `VenueIndexRunner` | 启动时重建一次索引 |
| `VenueSearchController` | `GET /venues/search?keyword=`、`POST /venues/search/reindex` |

**索引与数据源的同步**：本项目用「启动全量重建」，生产环境更常见的是
双写 + 定时全量对账，或 CDC（Canal / Debezium）。
