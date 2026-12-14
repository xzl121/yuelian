# 约练：运动体验课预约与核销平台

基于「黑马点评」已有工程改造：保留登录、场馆查询与 Redis 缓存，新增**真实的课程名额预约、
取消返还、再次预约与场馆核销规则**。免费预约，不涉及真实支付。

**当前状态：已实现并可运行**（2026-12-13）。原规划与交接文档保留在 `docs/`，见文末「阅读顺序」。

## 与原教程的差别

| 原教程 | 本项目 |
| --- | --- |
| 优惠券、秒杀、Lua 抢购 | 场次、报名窗口、容量、取消与重约 |
| Redis 存库存副本 + 异步下单 | **名额只由 MySQL 维护**，与预约记录同一事务提交 |
| 订单状态 | 预约状态机 CONFIRMED / CANCELLED / CHECKED_IN + version |
| 无核销 | 工作人员按**具体场馆**核销，开课前 15 分钟开放 |

设计取舍见 [docs/DESIGN_DECISIONS.md](docs/DESIGN_DECISIONS.md)，来源与许可见
[docs/ORIGIN.md](docs/ORIGIN.md)，测试证据见 [docs/TEST_EVIDENCE.md](docs/TEST_EVIDENCE.md)。

秒杀子系统（库存副本、可靠队列、重试与死信）见
[docs/SECKILL_DESIGN.md](docs/SECKILL_DESIGN.md)；
中间件学习路线与「同一问题的两种实现」见
[docs/MIDDLEWARE_GUIDE.md](docs/MIDDLEWARE_GUIDE.md)。

## 技术栈

| 组件 | 版本 | 说明 |
| --- | --- | --- |
| JDK | **8u514** | 源码目标 Java 8；Boot 2.3.12 在 JDK 17/21 上不可用 |
| Spring Boot | 2.3.12.RELEASE | 保持原版本，未迁移 Boot 3 |
| MyBatis-Plus | 3.4.3 | 保持原版本 |
| MySQL | 5.7.43 | `yuelian_dev` / `yuelian_test` |
| Redis | 5.x | 登录 token 与场馆详情缓存，key 统一 `yuelian:` 前缀 |
| 前端 | 原生 HTML + fetch | 单页演示，不引入新的构建链 |

## 快速启动

### 1. 建库与表

```powershell
mysql -uroot -p -e "CREATE DATABASE IF NOT EXISTS yuelian_dev DEFAULT CHARACTER SET utf8mb4;"

# 导入必须带 --default-character-set=utf8mb4，否则客户端默认 gbk 会让中文报 Data too long
mysql --default-character-set=utf8mb4 -uroot -p yuelian_dev < app/sql/001-yuelian-schema.sql
mysql --default-character-set=utf8mb4 -uroot -p yuelian_dev < app/sql/002-yuelian-lesson-tables.sql
mysql --default-character-set=utf8mb4 -uroot -p yuelian_dev < app/sql/003-demo-seed.sql
```

`003` 可重复执行：先删本脚本自建记录，不触碰原有 14 个场馆与旧用户。

### 2. 配置

```powershell
Copy-Item app/src/main/resources/application-dev.yaml.example app/src/main/resources/application-dev.yaml
```

填入本机数据库口令。该文件已被 `.gitignore` 排除，不会提交。

### 3. 运行

需要 **JDK 8** 与 **Maven 3.9+**（Boot 2.3.12 不支持 JDK 17/21）。

```powershell
$env:JAVA_HOME="C:\path\to\jdk8"
mvn -f app/pom.xml -DskipTests package
java -jar app/target/hm-dianping-0.0.1-SNAPSHOT.jar --spring.profiles.active=dev --server.port=18083
```

开发时可选用国内镜像加速（`mvn -s your-settings.xml`），仓库内不提供。

打开 `web/yuelian-demo.html`（或经 Nginx 的 `/api` 代理）。

### 演示身份（虚构）

| 手机号 | 角色 |
| --- | --- |
| 13800000001 | 瑜伽馆（场馆 1001）工作人员 |
| 13800000002 | 攀岩馆（场馆 1002）工作人员 |
| 13800000003 | 演示学员 |

本地 `yuelian.demo.expose-code=true` 时，`/user/code` 会把验证码直接放在响应里，方便离线联调；
该开关不得在生产开启，验证码也不写日志。

## 角色与示例账号

系统只有三种角色，**没有独立的角色表**：

- `tb_user.role` 决定「能调哪类接口」（`STUDENT` / `WORKER` / `ADMIN`）
- `tb_venue_staff` 决定「工作人员具体管哪个场馆」

两者必须同时满足：只有 `WORKER` 角色但没绑定场馆，核销任何场馆的预约都会 403。

| 角色 | 值 | 能做什么 | 示例账号 | 登录方式 |
| --- | --- | --- | --- | --- |
| 学生 | `STUDENT` | 查场次、预约、取消、重约、查本人预约 | `13800000003`（演示学员） | 验证码 |
| 场馆工作人员 | `WORKER` | 学生权限 + 在自己绑定的场馆内核销 | `13800000001`（场馆 1001）、`13800000002`（场馆 1002） | 验证码 |
| 系统管理员 | `ADMIN` | 全部管理员接口（见下） | `13800000004` | **手机号 + 密码** |

> 验证码登录是演示模式：`/user/code` 会把验证码直接返回（`yuelian.demo.expose-login-code=true`），
> 生产环境必须关闭。密码登录仅对已设置密码的账号有效（当前只有管理员）。

### 管理员账号

| 项 | 值 |
| --- | --- |
| 用户名（手机号） | `13800000004` |
| 密码 | `admin123` |
| 存储形式 | `salt@md5(password+salt)`，实现见 `utils/PasswordEncoder` |
| 登录入口 | 演示页登录卡切到「密码登录（管理员）」；或 `POST /user/login` 传 `{phone, password}` |
| 登录后 | 顶栏显示「用户 2073 · 系统管理员」，页面底部出现「系统管理」面板 |

**权限范围**（全部由 `AdminInterceptor` 在服务端校验，`/admin/**`）

| 接口 | 功能 |
| --- | --- |
| `GET /admin/overview` | 各角色人数、秒杀活动数 |
| `GET /admin/users` | 用户列表（最多 100 条，**已剔除密码字段**） |
| `GET /admin/seckill/activities` | 秒杀活动与库存账本 |
| `POST /admin/seckill/activities/{id}/preheat` | 预热：把 DB 库存灌进 Redis 副本 |

**权限边界**：未登录访问 `/admin/**` → 401；已登录非管理员 → 403（学生实测返回 403）。
前端隐藏入口只是体验，不是安全措施——直接 `curl` 也过不去。

**测试库说明**：演示库里 `2004`/`2005` 等 id 可能已被验收脚本占作普通用户，
因此管理员账号由 `app/sql/006-user-role-and-admin.sql` **按手机号自增插入**（当前 id=2073），不写死 id。

## 界面清单

| 界面 | 入口 | 主要功能 | 可直接用？ |
| --- | --- | --- | --- |
| **场次预约演示页**（Vue 3） | `http://127.0.0.1:18083/yuelian-demo.html` | 登录（验证码/密码）、场馆场次、预约/取消/重约、核销、管理员面板 | ✅ 同源，推荐 |
| 首页（`index.html`） | `web/index.html` | 店铺列表、登录后进入个人中心 | ⚠️ 需 Nginx 反代 `/api` |
| 店铺列表（`shop-list.html`） | 首页进入 | 按分类浏览店铺 | ⚠️ 同上 |
| 店铺详情（`shop-detail.html`） | 列表点击 | 店铺信息、优惠券 | ⚠️ 同上 |
| 登录（`login.html` / `login2.html`） | 首页右上角 | 手机号验证码登录 | ⚠️ 同上 |
| 个人中心（`info.html`） | 登录后跳转 | 个人资料、我的博客 | ⚠️ 同上 |
| 编辑资料（`info-edit.html`） | 个人中心 | 修改昵称/头像 | ⚠️ 同上 |
| 他人主页（`other-info.html`） | 点击作者 | 查看他人信息与博客 | ⚠️ 同上 |
| 博客详情（`blog-detail.html`） | 首页/个人中心 | 图文详情、点赞、关注 | ⚠️ 同上 |
| 发布博客（`blog-edit.html`） | 个人中心 | 发布图文 | ⚠️ 同上 |

**为什么只有演示页能直接用**：原工程页面统一用 `web/js/common.js` 里的 `commonURL = "/api"`，
依赖 Nginx 把 `/api` 反代到 `18083`。Nginx 配置是原教程素材，未随仓库提供（见 `docs/ORIGIN.md`）。
演示页走的是同源直连（也兼容 `file://` 打开，但 `file://` 下登录态存不住，建议用上面的 HTTP 地址）。

**关于日志**：界面**不展示任何请求日志**。前端仅把请求结果打到浏览器控制台（`console.debug/warn/error`，
前缀 `[yuelian]`），服务端日志由 Logback 输出到控制台与 `logs/` 文件。排查问题以服务端日志为准。

## 接口

| 方法与路径 | 说明 | 成功 |
| --- | --- | --- |
| `POST /user/code?phone=` | 获取验证码 | 200 |
| `POST /user/login` | 登录，返回裸 token | 200 |
| `POST /user/logout` | 删除 token | 200 |
| `GET /user/me` | 当前身份 | 200 |
| `GET /shop/{id}` | 场馆详情（Redis 缓存） | 200 |
| `GET /venues/{venueId}/sessions` | 场次 + 实时剩余名额（公开） | 200 |
| `POST /sessions/{sessionId}/bookings` | 首次预约 | 201 |
| `GET /bookings/me?page&size` | 本人预约分页 | 200 |
| `POST /bookings/{id}/cancel` | 取消（带 expectedVersion） | 200 / 204 |
| `POST /bookings/{id}/rebook` | 再次预约（带 expectedVersion） | 200 / 204 |
| `POST /bookings/{id}/check-in` | 本场馆工作人员核销 | 200 / 204 |

保留原 `Result` 包装（`success/data/errorMsg`），分页放在 `data={total,page,size,items}`。
**200 表示有状态变化并返回新 version；204 表示无状态变化的重复请求（无 body）。**
401 未登录、403 角色或场馆不符、404 不存在或无权查看、409 状态/版本/名额冲突、400 参数不合法。

## 秒杀子系统

与场次预约并存的第二条业务线，专门体现 Redis 在高并发抢购里的作用。

### 三层防超卖

| 层 | 机制 | 作用 |
| --- | --- | --- |
| Redis 层 | Lua 脚本原子执行「判库存 + 判重 + 扣减 + 记录用户」 | 扛住峰值，绝大多数请求在这里被判定 |
| 数据库层 | `UPDATE ... SET stock_remain = stock_remain - 1 WHERE stock_remain > 0` | 条件更新，永远不扣成负数 |
| 约束层 | `UNIQUE(user_id, activity_id)` | 兜住重复下单，Redis 数据丢失时也不会多单 |

### 完整链路

```text
启动预热  →  stock_remain 写入 Redis（setIfAbsent，重启不覆盖已扣减的库存）
抢券请求  →  双维度限流（用户 5/s、全局 2000/s，滑动窗口 Lua）→ 超限 429
          →  幂等查表（requestId → 订单快照）→ 命中则原样返回，不消耗库存
          →  活动窗口校验（未开始/已结束 → 409）
          →  Lua 原子扣减 + 一人一单（已购 → 409，无库存 → 409，未预热 → 503）
          →  生成订单号（Redis 全局自增）→ LPUSH 入队 → 返回 201 + PENDING
异步消费  →  BRPOPLPUSH 原子移入「处理中」队列 → 数据库条件扣库存 → 落订单 → 发券
          →  成功 LREM 确认；失败保留在处理中，超时自动重入，不静默丢弃
补偿      →  任一步失败：回滚 DB 库存 + 归还 Redis 配额 + 幂等快照置 FAILED
对账      →  每分钟校验 total - 有效订单 == remain，并报告 Redis 与 DB 的偏差
```

### 接口

| 方法与路径 | 说明 | 成功 |
| --- | --- | --- |
| `GET /seckill/activities/{id}` | 活动详情（含 DB 账本与 Redis 实时库存） | 200 |
| `POST /seckill/{activityId}/orders` | 抢券，体为 `{requestId}`（客户端 UUID） | 201 + PENDING |
| `GET /seckill/orders/{orderId}` | 查询最终状态，只能查自己的 | 200 |
| `POST /seckill/admin/activities/{id}/preheat` | 手动预热，仅 dev 环境存在 | 200 |

**抢券返回 201 只代表「已受理」**，最终结果靠轮询订单接口；这是削峰的关键，
不让数据库事务卡在用户请求里。同一 `requestId` 重放返回同一订单号，且不重复扣库存。

### 为什么用 List 而不是 Stream

当前环境 Redis 为 **3.0.504**，`XADD`/`XREADGROUP` 在 5.0 才引入，直接使用会得到
`ERR unknown command 'XREADGROUP'`（原教程的旧实现正是因此只能被开关关掉）。

因此采用 List 可靠队列：`LPUSH` 投递 → `BRPOPLPUSH` 原子移入处理中 → 成功后 `LREM` 确认 →
超时未确认则重新入队。语义上等价于「至少一次投递 + 显式确认」，且不依赖 Redis 5.0。

配置集中在 `application.yaml` 的 `seckill` 段（开关、QPS、队列 key、确认超时）。

### 传输层可选：Redis List 或 RabbitMQ

```yaml
seckill:
  transport: redis      # 默认，Redis List 可靠队列，无需额外服务
  # transport: rabbitmq # 换成 RabbitMQ（需 Docker 起 broker）
```

切换后由对应的 Consumer 接管，**业务代码 `handleMessage` 完全不改**：

| | Redis List | RabbitMQ |
| --- | --- | --- |
| 投递 | `LPUSH` | `convertAndSend` + 持久化 |
| 消费 | `BRPOPLPUSH` 轮询 | `@RabbitListener` 推送 |
| 确认 | `LREM processing` | `basicAck`（手动） |
| 延迟重试 | ZSET | TTL 队列 + 死信交换机 |
| 死信 | 自建 DLQ | DLX 路由 |

RabbitMQ 版起法：

```powershell
docker run -d --name yuelian-rabbitmq -p 5672:5672 -p 15672:15672 \
  -e RABBITMQ_DEFAULT_USER=yuelian -e RABBITMQ_DEFAULT_PASS=yuelian123 \
  rabbitmq:3.12-management
java -jar app/target/*.jar --spring.profiles.active=dev --seckill.transport=rabbitmq
```

管理台 <http://localhost:15672>（yuelian / yuelian123）。

### 库存副本

```text
yuelian:seckill:stock:{activityId}   Hash
├── total      总库存（预热写入，之后不变）
├── remain     可抢余量（预扣 -1，回滚 +1）
├── sold       已确认落库的订单数
└── updatedAt  最后变更时间

yuelian:seckill:buyers:{activityId}  Set   已购用户
```

恒等式 `total = remain + sold + 在途消息数`，对账时用它判断副本是多了还是少了。
`remain` 只由预扣/回滚脚本修改，`sold` 只在订单真正落库后加一。

预热用 Lua 的 `TYPE` 判断：**副本已是 Hash 就绝不覆盖**，
否则重启会把已扣减的余量改回数据库的旧值，直接造成超卖。

### 失败重试与死信```text
处理中 processing
  ├─ 成功 → LREM 确认
  ├─ 失败且 retry <= maxRetry → 原子转移进延迟重试队列（ZSET，score = 下次可执行时间）
  │                            → 到期后原子转移回待处理队列
  ├─ 失败且 retry >  maxRetry → 原子转移进死信队列 + 回滚库存副本配额
  └─ 超时未确认（消费者崩溃）→ 重新入队（至少一次投递）
```

队列之间的转移全部用 Lua 原子完成（先 `LREM`/`ZREM` 成功才写入目标），
进程在两步之间崩溃不会丢消息。死信时必须回滚副本配额——
消息永远不会成功，不能让它永久占着一个名额。

完整设计见 [docs/SECKILL_DESIGN.md](docs/SECKILL_DESIGN.md)。

## 中间件

五个中间件都以「解决项目的真实问题」的方式接入，全部实测跑通，详见
[docs/MIDDLEWARE_GUIDE.md](docs/MIDDLEWARE_GUIDE.md)。

| 中间件 | 在项目里解决什么 | 开关 |
| --- | --- | --- |
| **Redisson** | 限流器（令牌桶）、对账补偿的分布式锁 | `seckill.rate-limiter: redisson` |
| **RabbitMQ** | 秒杀下单传输（可替代 Redis List） | `seckill.transport: rabbitmq` |
| **RocketMQ** | 订单完成的事务消息通知 | `seckill.rocketmq.enabled: true` |
| **Kafka** | 抢券行为埋点 | `seckill.kafka.enabled: true` |
| **Elasticsearch** | 场馆全文搜索（替代 `LIKE '%x%'`） | `seckill.elasticsearch.enabled: true` |

除 RabbitMQ/Redisson 是「替换实现」外，后三个都是**旁路**：默认关闭，
开启后不影响抢券主流程（回归 18/18 证明）。

启动示例（三个旁路全开）：

```powershell
java -jar app/target/*.jar --spring.profiles.active=dev `
  --seckill.rocketmq.enabled=true --seckill.kafka.enabled=true --seckill.elasticsearch.enabled=true
```

搜索接口：`GET /venues/search?keyword=瑜伽`、`POST /venues/search/reindex`。

## 数据模型

```text
tb_shop（复用）  1 ──── n  tb_lesson_session（容量 / 报名窗口 / 开课时间）
                                  │ 1
                                  n
                            tb_booking（UNIQUE session_id + user_id，带 version）
tb_user（复用）  1 ──── n  tb_venue_staff（user_id + venue_id，按场馆判权）
```

```text
首次预约 → CONFIRMED → CANCELLED
                     ↑    │
                     └────┘ 再次预约（仍受报名窗口与容量限制）
          CONFIRMED → CHECKED_IN（核销，不释放名额）
```

恒等式：`occupied = 同场次 CONFIRMED + CHECKED_IN 数量`，且 `0 <= occupied <= capacity`。

## 验收

四个脚本，均可重复执行（会重置自己造的测试数据）：

```powershell
python scripts/verify-baseline.py      # 9 项：登录/身份/退出/旧写入口关闭
python scripts/verify-booking.py       # 13 项：预约/重复/满员/窗口/分页/对账
python scripts/verify-cancel.py        # 18 项：取消/重约/核销/权限/重放
python scripts/verify-concurrency.py   # 10 项：30 人争 10 名额 + 同用户并发
python scripts/verify-seckill.py       # 16 项：秒杀幂等/限购/限流/防超卖/账本对账
```

脚本会自动探测 MySQL 客户端（环境变量 `MYSQL_CLIENT` → `PATH` → 常见安装路径）。
需要本地存在可用的 `application-dev.yaml`（脚本从中读取连接口令，不会打印）。

另有事务回滚测试：`mvn -Dtest=BookingRollbackTest test`（连 `yuelian_test`）。

真实输出见 [docs/TEST_EVIDENCE.md](docs/TEST_EVIDENCE.md)，演示步骤见 [docs/DEMO.md](docs/DEMO.md)。

## 与 campus-help 的边界

新项目独立维护：**不推送到 `xzl121/campus-help`**，不改动其数据库。
新仓库创建与公开前，须确认源项目许可证与实际内容范围。

## 五天内不做

真实支付、短信供应商、候补队列、消息队列、分库分表、微服务、Agent 或 RAG。
项目价值优先体现在业务规则、数据一致性、权限与可复现测试。

## 需求规格

业务规则与验收口径整理在 [docs/PROJECT_SPEC.md](docs/PROJECT_SPEC.md)：
身份与资源归属、场次时间约束、预约状态机、重复操作的处理方式、数据模型与验收矩阵。
