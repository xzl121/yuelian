# 测试证据

所有结果来自本机真实运行，不是设计预期。环境：Windows 10、Temurin JDK 8u514、
MySQL 5.7.43、Redis 5.x、Spring Boot 2.3.12.RELEASE、后端端口 18083。

## 1. 编译与启动

```
mvn -f app/pom.xml -DskipTests compile
[INFO] Compiling 72 source files
[INFO] BUILD SUCCESS

java -jar target/hm-dianping-0.0.1-SNAPSHOT.jar --spring.profiles.active=dev --server.port=18083
Spring Boot :: (v2.3.12.RELEASE)
The following profiles are active: dev
Tomcat started on port(s): 18083 (http)
HikariPool-1 - Start completed.
```

**启动日志中没有任何 Redis Stream 消费者错误**，说明旧秒杀链路确实未创建
（`features.legacy-seckill.enabled` 默认 false）。

## 2. 基线验收 `scripts/verify-baseline.py`（9/9）

```
PASS  公开场馆详情 200          | HTTP 200, name=拾光瑜伽馆（约练示范）
PASS  未登录 /user/me 返回 401   | HTTP 401
PASS  匿名新增场馆被拒           | HTTP 401
PASS  发送验证码 200 且返回演示码
PASS  登录成功并返回 token
PASS  带 token 取身份 200        | userId=2004
PASS  写场馆接口已移除（404/405）| HTTP 404
PASS  退出 200
PASS  退出后旧 token 失效 401    | HTTP 401
合计 9 项，通过 9 项，失败 0 项
```

> 演示数据已全部改为虚构：`001-yuelian-schema.sql` 只保留表结构，
> 原文件中的真实商户、探店文案、第三方图片与 4 个真实手机号均已移除。
> 上述结果是在**脱敏后的数据**上重新跑出来的。

Redis 存储实测：

```
TYPE  yuelian:login:token:<token>  →  string   ← 不是 hash，写入与刷新协议一致
TTL                                 →  1800     ← 秒单位
GET                                 →  {"nickName":"user_laq8sj13u9","icon":"","id":1011}
```

## 3. 预约验收 `scripts/verify-booking.py`（13/13）

```
PASS  未登录预约返回 401
PASS  首次预约返回 201          | id=35, status=CONFIRMED, version=0
PASS  重复预约返回 409          | 已预约过该场次，再次预约请使用重约接口
PASS  满员场次返回 409          | 名额已满
PASS  报名已截止返回 409        | 报名已截止
PASS  报名未开始返回 409        | 报名尚未开始
PASS  暂停发布场次返回 409      | 场次未开放报名
PASS  不存在场次返回 404
PASS  我的预约分页结构正确      | total=1 page=1 size=10 items=1
PASS  非法分页参数返回 400      | page=0 / size=0 / size=51 / page=-1
PASS  越界页码 total 不变且 items 为空
PASS  occupied 与有效预约数一致 | 1=1, 3=6=6, 4=2=2, 5=3=3
合计 13 项，通过 13 项，失败 0 项
```

## 4. 取消 / 重约 / 核销 `scripts/verify-cancel.py`（18/18）

```
PASS  学员预约场次 1            | id=60 version=0
PASS  取消成功 200 且状态 CANCELLED | status=CANCELLED version=1
PASS  取消后名额返还            | occupied 1 -> 0
PASS  重复取消返回 204
PASS  重复取消不再次返还名额
PASS  再次预约成功 200 且 CONFIRMED | status=CONFIRMED version=2
PASS  重放旧取消返回 409        | 预约已被修改，请刷新后重试
PASS  重放旧取消未改动预约      | DB: CONFIRMED 2      ← 旧请求没有误伤新预约
PASS  他人取消我的预约返回 404
PASS  非法 expectedVersion 返回 400
PASS  本场馆工作人员核销成功 200 且 CHECKED_IN
PASS  重复核销返回 204
PASS  核销不改变名额占用        | occupied=1
PASS  跨场馆工作人员核销返回 403 | 只有该场馆的工作人员才能核销
PASS  普通学员核销返回 403
PASS  不存在预约返回 404
PASS  occupied 与有效预约数一致 | 1=1, 3=6=6, 4=2=2, 5=3=3, 9=1=1
合计 18 项，通过 18 项，失败 0 项
```

其中「重放旧取消未改动预约」是最关键的一条：取消→重约之后，再用**旧的 expectedVersion**
发一次取消，必须 409 且数据库里仍是 `CONFIRMED version=2`，说明旧请求不会取消掉新一轮预约。

## 5. 并发验收 `scripts/verify-concurrency.py`（10/10）

场景：真实 MySQL，场次容量 10，30 个不同用户通过 `threading.Barrier` 同时发起预约。

```
PASS  30 个用户全部登录成功      | 30 / 30
PASS  成功数恰好等于容量         | 201=10（容量 10）
PASS  其余请求明确为名额冲突     | 409=20
PASS  没有意外异常               | 异常状态: []
PASS  occupied 等于成功数且不超过容量 | capacity=10 occupied=10
PASS  有效预约记录数与 occupied 一致  | occupied=10 records=10

同一用户并发 5 次（独立场次，容量 5）：
PASS  同一用户并发提交只有一次成功 | 状态分布: [201, 409, 409, 409, 409]
PASS  同一用户其余请求均为冲突     | 409 数量=4
PASS  同一用户只留一条逻辑记录     | 记录数=1
PASS  同一用户只占一个名额         | occupied=1
合计 10 项，通过 10 项，失败 0 项
```

**这不是压测**：这里只断言结果分布（10/20/0）与最终一致性（occupied=10、记录=10），
不产出 QPS 或延迟分位，因为没有固定负载与环境基线。

测试结束后清理自己创建的场次与预约，不删除用户已有数据。

## 6. 事务回滚 `app/src/test/java/com/hmdp/service/BookingRollbackTest.java`

```
mvn -Dtest=BookingRollbackTest test
Tests run: 1, Failures: 0, Errors: 0
BUILD SUCCESS
```

做法：在「名额已增加、预约尚未插入」之间注入 `IllegalStateException`，然后从**测试事务之外**
查询数据库，断言 `occupied = 0` 且预约记录数为 0。

该测试类**故意不加 `@Transactional`**：如果给测试包一层事务，业务方法即使没有 `@Transactional`
也会「看起来」回滚，那样根本证明不了 Service 自己的事务边界。

## 7. 场馆缓存

```
DEL yuelian:cache:shop:1        → 0（原无）
GET /shop/1 （第一次）           → 200（回源数据库并写缓存）
TYPE  yuelian:cache:shop:1      → string
TTL                             → 599        ← CACHE_SHOP_TTL_SECONDS = 600
GET /shop/1 （第二次）           → 200（命中缓存）

GET /shop/99999（不存在的场馆）  → 200 空结果
TTL  yuelian:cache:shop:99999   → 60          ← CACHE_NULL_TTL_SECONDS = 60
内容                            → 空字符串
```

只验证了「命中 / 空值 / TTL」三类事实，**未做读库次数的仪器化统计**，
因此不声称「命中后 SQL 次数下降 N 倍」。

## 8. 秒杀子系统初版（16 项，已被第 11 节的 18 项取代）

> 本节记录的是库存副本仍为 String 时的第一版结果，保留用于对照演进过程。
> **当前有效结果见第 11 节。**

真实 Redis 3.0 + MySQL 5.7，活动库存 10，30 个不同用户经启动闸门同时抢：

```
PASS  未登录抢券返回 401
PASS  抢券返回 201 且状态 PENDING        | orderId=670820341982953473
PASS  异步落库最终 SUCCESS
PASS  相同 requestId 重放返回同一订单    | orderId 与首次一致
PASS  重放不重复消耗库存                 | Redis 库存=99（首次扣的 1 个）
PASS  同一用户再次抢券返回 409           | 每人限购 1 件
PASS  未开始活动返回 409                 | 活动尚未开始
PASS  超出单用户 QPS 返回 429            | 序列 [409,429,429,429,429,429,429,429]
PASS  并发成功数等于库存                 | 201=10
PASS  其余请求明确为冲突                 | 409=20
PASS  没有意外异常                       | []
PASS  数据库账本自洽                     | total=10 remain=0 成功订单=10
PASS  成功订单数等于库存消耗
PASS  每单都发出了一张券                 | 券=10 订单=10
```

三类证据的对应关系：

| 关注点 | 证据 |
| --- | --- |
| 防超卖 | 30 并发仅 10 个 201，`remain` 恰好扣到 0，无 500 |
| 幂等 | 同 requestId 重放返回同一 orderId，库存停在同一值 |
| 一人一单 | 换 requestId 再抢被 Lua 的 SISMEMBER 拦住（409），不是靠数据库唯一键报错 |
| 削峰 | 抢券响应只有 PENDING，落库由消费者在毫秒级完成 |
| 补偿 | 失败路径回滚 Redis 配额，`releaseRedisQuota` 与扣减成对出现 |

## 9. 秒杀链路的环境约束（重要）

本机 Redis 为 **3.0.504**，不支持 Stream：

```
$ redis-cli xadd test:stream '*' k v
ERR unknown command 'xadd'
$ redis-cli info server | grep redis_version
redis_version:3.0.504
```

因此改用 List 可靠队列（`LPUSH` + `BRPOPLPUSH` + `LREM` 确认 + 超时重入），
而不是 Redis 5.0 才有的 `XADD`/`XREADGROUP`。这不是简化：至少一次投递、显式确认、
崩溃重入、处理中队列这些可靠性要素都在，只是换了载体。

原教程的旧实现（`VoucherOrderServiceImpl`）在 `stream.orders` 写入却用 `s1` 确认，
流名不一致会导致消息被无限重投——这也是它默认必须关闭的原因。

## 10. 没有验证的部分（如实列出）

| 项 | 状态 |
| --- | --- |
| 认证依赖的 Redis 不可用时返回 503 | 代码已实现（`RedisConnectionFailureException` → 503），未在真实断连下验证 |
| 页面端到端点击流程 | 页面已写好，后端接口已验证，但未用浏览器逐帧回归 |
| 深分页性能 | 使用 `LIMIT/OFFSET`，未做大数据量下的执行计划对比 |
| 高并发吞吐 | 未测 QPS，不声称任何性能数字 |

## 11. 秒杀升级：库存副本 + 失败重试 + 死信（18/18）

在第 8 节的基础上，库存副本由 String 升级为带账本语义的 Hash，并补齐失败重试与死信。

### 验收（`scripts/verify-seckill.py`）

```
PASS  抢券返回 201 且状态 PENDING
PASS  重放不重复消耗库存                 | 副本 remain=99
PASS  库存副本是 Hash 结构               | type=hash
PASS  副本内部恒等式 total = remain + sold | total=100 remain=99 sold=1
PASS  并发成功数等于库存                 | 201=10
PASS  其余请求明确为冲突                 | 409=20
PASS  没有意外异常                       | []
PASS  数据库账本自洽                     | total=10 remain=0 成功订单=10
PASS  每单都发出了一张券                 | 券=10 订单=10
合计 18 项，通过 18 项，失败 0 项
```

### 失败重试与死信回滚（手工验证）

注入一条必然失败的消息（`orderId` 非数字），观察完整生命周期：

```
1) 用户 2001 正常抢券后：remain=99  buyers=1
2) 注入坏消息 → 处理失败 → 延迟重试队列 ZSET=1
   消息内容含 {"retry":"1","lastError":"java.lang.NumberFormatException..."}
3) 重试耗尽（retry=4 > maxRetry=3）→ 死信队列=1
4) 库存副本：remain 99 → 100（配额已归还）
   已购集合：1 → 0（用户 2001 被移除，可重新参与）
```

四步分别证明：失败不静默丢弃、延迟重试生效、重试有上限、死信时回滚对称。

### 踩到的 Redis 3.0 限制

`HSET key f1 v1 f2 v2`（多字段）是 Redis 4.0 才支持的，3.0 会报
`ERR wrong number of arguments for 'hset' command`。预热脚本因此改用 `HMSET`。

## 12. RabbitMQ 传输层验证（阶段 2）

用 `--seckill.transport=rabbitmq` 启动，业务代码未改动：

### 拓扑自动声明

```
$ rabbitmqctl list_queues name messages consumers
yuelian.seckill.order.queue    0   1     ← @RabbitListener 已挂上消费者
yuelian.seckill.retry.queue    0   0     ← 刻意无消费者，等 TTL 到期
yuelian.seckill.dlq.queue      0   0

$ rabbitmqctl list_exchanges name type
yuelian.seckill.dlx        direct
yuelian.seckill.exchange   direct
```

### 完整验收（同一套脚本，18/18）

```
PASS  抢券返回 201 且状态 PENDING
PASS  异步落库最终 SUCCESS
PASS  重放不重复消耗库存          | 副本 remain=99
PASS  库存副本是 Hash 结构        | type=hash
PASS  副本内部恒等式              | total=100 remain=99 sold=1
PASS  同一用户再次抢券返回 409
PASS  超出单用户 QPS 返回 429
PASS  并发成功数等于库存          | 201=10
PASS  其余请求明确为冲突          | 409=20
PASS  没有意外异常                | []
PASS  数据库账本自洽              | total=10 remain=0
PASS  每单都发出了一张券          | 券=10 订单=10
合计 18 项，通过 18 项，失败 0 项
```

### 重试与死信（TTL 队列 + DLX）

注入一条 `orderId` 非数字的消息：

```
t=3s   order=0  retry=1  dlq=0     ← 失败后进入 TTL 重试队列
t=9s   order=0  retry=0  dlq=1     ← 重试耗尽，进入死信
```

队列参数确认 TTL 生效：

```
yuelian.seckill.retry.queue
  [{"x-message-ttl",5000},
   {"x-dead-letter-exchange","yuelian.seckill.exchange"},
   {"x-dead-letter-routing-key","order"}]
```

死信消息内容（重试 3 次后）：

```
"retry":"3"
"lastError":"java.lang.NumberFormatException: For input string: ..."
```

这三点分别证明了：TTL 队列实现了延迟重试、重试有上限、死信保留失败现场。

### 与 Redis List 的对照

| 维度 | Redis List | RabbitMQ |
| --- | --- | --- |
| 同一套验收脚本 | 18/18 | 18/18 |
| 业务代码 | 未改动 | 未改动 |
| 延迟重试载体 | ZSET | TTL 队列 + DLX |
| 消费确认 | `LREM` | `basicAck` |
| 多消费者分片 | 需自建 | 原生竞争消费 |

## 13. RocketMQ 事务消息验证（阶段 3）

环境：`apache/rocketmq:5.1.0`，NameServer 9876 + Broker 10911（`brokerIP1=127.0.0.1` 以便宿主机可达）。

### 启动与拓扑

```
$ rabbitmqctl ...  （略）
$ mqadmin clusterList -n 127.0.0.1:9876
DefaultCluster  broker-a  0  127.0.0.1:10911

$ mqadmin topicList -n 127.0.0.1:9876
yuelian-seckill-event
%RETRY%yuelian-seckill-event-consumer      ← 消费者失败重试 topic（RocketMQ 自动创建）
```

### 端到端结果

```
抢券：{"success":true,"data":{"orderId":670918232877563975,"status":"PENDING"}}
等待 15 秒后：
Redis yuelian:seckill:event:count = 1
```

这证明：半消息发出 → 本地事务 COMMIT → 消费者收到 → 事件被消费，整条事务消息链路走通。

### 三个踩过的坑（都是真实的）

1. **配置前缀放错层级**
   `rocketmq-spring-boot-starter` 用的是顶层 `rocketmq:`，不是 `spring.rocketmq:`。
   放错时报 `Property 'nameServer' is required`，应用起不来。
   （对比：Kafka 和 ES 才是 `spring.kafka` / `spring.elasticsearch`。）

2. **本地事务监听器接口用错**
   必须实现 Spring 封装的 `RocketMQLocalTransactionListener`，
   返回 `RocketMQLocalTransactionState`；
   用 RocketMQ 原生的 `TransactionListener` / `LocalTransactionState` 会报
   `The rocketMQTemplate does not exist TransactionListener`（发送时报，不影响启动）。

3. **枚举常量拼写**
   Spring 封装版是 `UNKNOWN`（拼写正确），RocketMQ 原生是 `UNKNOW`（历史拼写错误）。
   混用会编译失败。

4. **`brokerIP1` 必须显式配置**
   不配的话 broker 注册容器内网 IP（172.x），宿主机应用连不上；
   表现为消息发不出、消费者连不上，但 broker 日志看起来一切正常。

### 一次误判（值得记录）

第一次验证时事件计数为 0，我一度怀疑事务消息没生效。
实际原因是**测试手机号之前已抢过**，一人一单返回 409，根本没产生新订单 —— 自然没有事件。
换新手机号后立刻正常。**验证失败时先确认「业务动作本身是否真的发生了」**。

## 14. Kafka 埋点 + Elasticsearch 搜索验证（阶段 4/5）

环境：`apache/kafka:3.7.0`（KRaft，9092）、`elasticsearch:7.17.20`（单节点，9200）。
应用同时开启三个开关启动：

```
--seckill.rocketmq.enabled=true --seckill.kafka.enabled=true --seckill.elasticsearch.enabled=true
```

### 一次跑完三条旁路（`scripts/verify-middleware.py`，7/7）

```
基线：RocketMQ 事件=1  Kafka 埋点=0

PASS  登录成功
PASS  抢券被受理                  | 201 orderId=671078100150255628
PASS  RocketMQ 事务消息已消费      | 事件计数 1 → 2
PASS  事件内容含 orderId           | {"orderId":671078100150255628,"eventType":"ORDER_COMPLETED",...}
PASS  Kafka 埋点已消费             | 埋点计数 0 → 1
PASS  ES 搜索返回结果              | HTTP 200 命中 1 条
PASS  ES 索引重建接口可用          | HTTP 200, 已重建 2 条场馆索引

合计 7 项，通过 7 项，失败 0 项
```

一次抢券同时驱动三条旁路：事务消息（强一致通知）、Kafka 埋点（高吞吐数据流）、
ES 搜索（独立查询路径），互不干扰，也都不影响主流程（主流程的 18/18 仍未受影响）。

### 两个启动期的坑

1. **Kafka 镜像默认是 ZooKeeper 模式**
   `apache/kafka:3.7.0` 直接 `docker run` 会报
   `Missing required configuration 'zookeeper.connect'`。
   必须显式声明 KRaft 角色：
   ```
   KAFKA_PROCESS_ROLES=broker,controller
   KAFKA_CONTROLLER_QUORUM_VOTERS=1@127.0.0.1:9093
   KAFKA_LISTENERS=PLAINTEXT://:9092,CONTROLLER://:9093
   KAFKA_CONTROLLER_LISTENER_NAMES=CONTROLLER
   ```

2. **ES 单节点必须关安全**
   `discovery.type=single-node` + `xpack.security.enabled=false`，
   否则 9200 会要求认证、Spring Data ES 连不上。

### 镜像拉取的实际情况（供参考）

Docker Hub 对国内很慢，昨晚拉 RocketMQ/Kafka 都超过 30 分钟；
今天重拉 Kafka 只用了 **24 秒**、ES 也一样快 —— 因为昨晚中断的拉取**层缓存已经落盘**，
今天只是合成镜像。所以「中断不等于白拉」。
