# 约练项目技术报告

生成时间：2026-12-13（Asia/Shanghai）

## 1. 交付概览

把「黑马点评」的秒杀场景改造成运动体验课**场次预约与到店核销**：
场馆发布固定场次，用户占名额预约，开课前可取消返还，取消后可再次预约，
到店由该场馆工作人员核销。免费预约，不涉及真实支付。

五个业务动作全部实现并通过真实 HTTP 验收；并发正确性与事务回滚有可复现证据。
没有做真实支付、MQ、候补、分库分表，也没有声称任何吞吐量数字。

## 2. 来源与许可

基于「黑马点评」教学工程二次开发，原素材只读引用、未修改。
原教程未提供明确的开源许可，因此**不为整体代码套用任何开源许可证**。
复用与新增的边界见 `docs/ORIGIN.md`。

## 3. 版本与环境

| 项 | 值 | 说明 |
| --- | --- | --- |
| JDK | Temurin 8u514 | Boot 2.3.12 的 Lombok 不支持 JDK 17/21 |
| Spring Boot | 2.3.12.RELEASE | 未迁移 Boot 3 |
| MyBatis-Plus | 3.4.3 | 未升级 |
| MySQL | 5.7 | 库 `yuelian_dev` / `yuelian_test` |
| Redis | 5.x | key 前缀 `yuelian:` |
| 后端端口 | 18083 | |

## 4. 运行入口

```powershell
$env:JAVA_HOME="C:\path\to\jdk8"
mvn -f app/pom.xml -DskipTests package
java -jar app/target/hm-dianping-0.0.1-SNAPSHOT.jar --spring.profiles.active=dev --server.port=18083
```

页面：`web/yuelian-demo.html`。

## 5. 修改与新增文件清单

### 基线修复（修改原文件）

| 文件 | 改动 |
| --- | --- |
| `config/MvcConfig` | `/venues/**` 加入公开豁免；拦截器职责分离 |
| `utils/LoginInterceptor` | 去掉 Redis 依赖，只检查 `UserHolder` |
| `utils/RefreshTokenInterceptor` | Hash 读取改为 String/JSON；TTL 改为秒 |
| `utils/RedisConstants` | 全部 key 加 `yuelian:` 前缀；TTL 常量加 `_SECONDS` 后缀 |
| `service/IUserService` | 移除未实现的 `sign/signCount`，新增 `logout` |
| `service/impl/UserServiceImpl` | `IdUtil.fastSimpleUUID`；秒 TTL；实现 logout；验证码不写日志 |
| `controller/UserController` | 移除签到路由；实现 logout |
| `controller/ShopController` | 移除 `saveShop` / `updateShop` 写入口 |
| `service/impl/VoucherOrderServiceImpl` | 加 `@ConditionalOnProperty`，默认不启动 Stream 消费者 |
| `controller/VoucherOrderController` | 同上 |
| `config/RedissonConfig` | 读 `spring.redis.*`；条件启用 |
| `config/WebExceptionAdvice` | 真实 HTTP 状态、503、500、唯一键 409 |
| `utils/CacheClient`、`service/impl/ShopServiceImpl` | TTL 常量与单位统一 |
| `src/main/resources/application.yaml` | DB/Redis 外部化，日志降为 info，旧秒杀默认关闭 |

### 新增

| 文件 | 作用 |
| --- | --- |
| `app/sql/001-yuelian-schema.sql` | 原 10 张表结构（已脱敏，只保留 DDL） |
| `app/sql/002-yuelian-lesson-tables.sql` | `tb_lesson_session` / `tb_booking` / `tb_venue_staff` |
| `app/sql/003-demo-seed.sql` | 分类、2 场馆、3 身份、9 场次，相对时间，可重复执行 |
| `entity/LessonSession`、`Booking`、`VenueStaff` | 实体 |
| `mapper/LessonSessionMapper` | 场次查询、`FOR UPDATE`、条件加/减名额 |
| `mapper/BookingMapper` | 逻辑记录查询、`FOR UPDATE`、分页、对账计数 |
| `mapper/VenueStaffMapper` | 按场馆判权 |
| `dto/` 下五个返回体 | `LessonSessionResponse`、`BookingResponse`、`BookingPageResponse`、`BookingVersionRequest`、`BookingActionResult` |
| `service/ILessonSessionService` + `Impl` | 场次查询（实时名额 + 可约判定） |
| `service/IBookingService` + `Impl` | 预约 / 分页 / 取消 / 重约 / 核销 |
| `service/BookingFailureInjector` + `config/BookingFailureConfig` | 仅用于回滚测试的注入点（默认空实现） |
| `controller/LessonSessionController` | `GET /venues/{id}/sessions` |
| `controller/SessionBookingController` | `POST /sessions/{id}/bookings` |
| `controller/BookingController` | `/bookings/me`、cancel、rebook、check-in |
| `exception/BusinessException` | 带 HTTP 状态码的业务异常 |
| `config/TimeConfig` | `Clock`（Asia/Shanghai），便于边界测试 |
| `config/CorsConfig` | 仅 dev 生效，便于静态页面直连调试 |
| `src/test/.../BookingRollbackTest` | 事务回滚验证 |
| `scripts/verify-*.py` | 四个验收脚本 |
| `web/yuelian-demo.html` | 单页演示 |

## 6. 功能矩阵

| 功能 | 规则 | 状态码实测 |
| --- | --- | --- |
| 登录 | 验证码 + token 存 Redis（String/JSON，1800s） | 200 / 401 |
| 身份 | `GET /user/me` 从 `UserHolder` 取 | 200 / 401 |
| 退出 | 删除 token，旧 token 立即失效 | 200 / 401 |
| 场馆详情 | Redis cache-aside，空值短缓存 | 200 |
| 场次列表 | 仅 PUBLISHED 且未结束；按 `start_at` 升序；实时余量 | 200 / 404 |
| 首次预约 | 锁场次 → 窗口 → 查记录 → 条件加名额 → 插入 | 201 / 400 / 401 / 404 / 409 |
| 重复预约 | 已有逻辑记录 | 409 |
| 满员 | `occupied < capacity` 失败 | 409 |
| 我的预约 | 本人分页，`created_at DESC, id DESC` | 200 / 400 / 401 |
| 取消 | 本人 + 开课前 + CONFIRMED + version | 200 / 204 / 400 / 401 / 404 / 409 |
| 再次预约 | 本人 + CANCELLED + version + 窗口 + 容量 | 200 / 204 / 400 / 401 / 404 / 409 |
| 核销 | 该场馆工作人员 + 开课前 15 分钟至结束前 + version | 200 / 204 / 400 / 401 / 403 / 404 / 409 |
| **秒杀活动详情** | 公开只读，含 DB 账本与 Redis 副本余量 | 200 / 404 |
| **抢券** | 限流 → 幂等 → 窗口 → 副本预扣(Lua) → 投递队列 | 201 / 400 / 401 / 404 / 409 / 429 / 503 |
| 查询秒杀订单 | 只能查自己的，最终状态由异步落库决定 | 200 / 401 / 404 |

## 7. 测试命令与真实结果

| 命令 | 结果 |
| --- | --- |
| `mvn -f app/pom.xml -DskipTests compile` | 114 源文件，BUILD SUCCESS |
| `python scripts/verify-baseline.py` | **9/9 通过** |
| `python scripts/verify-booking.py` | **13/13 通过** |
| `python scripts/verify-cancel.py` | **18/18 通过** |
| `python scripts/verify-concurrency.py` | **10/10 通过** |
| `python scripts/verify-seckill.py` | **18/18 通过** |
| `mvn -Dtest=BookingRollbackTest test` | **1/1 通过** |

合计 **69 项全部通过**。明细输出见 `docs/TEST_EVIDENCE.md`。
所有结果均在脱敏后的数据上、在最终代码版本上重新跑过一遍。

## 8. 并发对账数据

场次容量 10，30 个不同用户同时预约：

| 指标 | 值 |
| --- | --- |
| 成功（201） | 10 |
| 名额冲突（409） | 20 |
| 意外异常 | 0 |
| `occupied` | 10 |
| CONFIRMED + CHECKED_IN 记录数 | 10 |

同一用户并发 5 次：`201×1 + 409×4`，逻辑记录 1 条，`occupied=1`。

**秒杀并发**（库存 10，30 人抢）：

| 指标 | 值 |
| --- | --- |
| 成功（201） | 10 |
| 名额冲突（409） | 20 |
| 意外异常 | 0 |
| 数据库 `stock_remain` | 0 |
| Redis 副本 `remain` | 0 |
| 成功订单 / 发出的券 | 10 / 10 |

## 9. 关键实现

- **名额唯一事实来源是 MySQL**：`occupied` 与预约记录同一事务提交，不在 Redis 维护副本。
- **统一加锁顺序**：先锁场次行（`FOR UPDATE`），再访问预约行，避免反向加锁死锁。
- **条件更新兜底**：`UPDATE ... WHERE occupied < capacity`，影响行数为 0 即冲突。
- **唯一键 + version 分工**：`UNIQUE(session_id,user_id)` 防重复创建，`version` 防旧请求改动新状态。
- **幂等重试**：目标状态且 `version == expectedVersion + 1` → 204，不重复产生副作用。
- **权限到场馆**：`tb_venue_staff(user_id, venue_id)`，不是「是工作人员就能核销」。
- **不可见资源返回 404**：避免用状态码枚举他人预约编号。

### 秒杀子系统（库存副本 + 异步下单）

- **副本是 Hash 不是 String**：`total / remain / sold / updatedAt`，
  恒等式 `total = remain + sold + 在途消息数` 让副本具备自检能力。
- **三层防超卖**：Lua 原子判余量（峰值）→ `WHERE stock_remain > 0`（兜底）→ 唯一键（约束）。
- **幂等三件套**：`requestId` 快照（重放不重复扣）、`SISMEMBER` 已购集合（快速拒绝）、
  `UNIQUE(user_id, activity_id)`（数据库兜底）。
- **可靠队列**：`BRPOPLPUSH` 原子移入处理中 → 成功后 `LREM` 确认 → 超时重新入队。
- **失败重试与死信**：ZSET 延迟重试 → 重试耗尽进 DLQ 并回滚副本配额，
  队列间转移全部 Lua 原子完成。
- **对账三层 + 受控补偿**：DB 自洽 / 副本自洽 / 副本对齐；
  仅在「无在途消息」且「连续 N 次不一致」时才以 DB 为准强制对齐。
- **限流双实现**：`SeckillRateLimiter` 策略接口，Lua 滑动窗口 / Redisson 令牌桶配置切换，
  两者分命名空间避免数据结构互相污染。
- **分布式锁**：对账补偿用 `RLock` 互斥，多实例部署时不会来回改写副本。

## 10. 未完成事项

| 项 | 说明 |
| --- | --- |
| 中间件阶段 2～5 | RabbitMQ / RocketMQ / Kafka / Elasticsearch 需 Docker 引擎，当前未启动；设计与改造点已写入 `docs/MIDDLEWARE_GUIDE.md` |
| 页面端到端浏览器回归 | 单页已写好，接口全部验证；浏览器点击流程未逐帧验证 |
| 认证 Redis 断连返回 503 | 代码已实现，未在真实断连下验证 |
| 深分页性能 | 使用 LIMIT/OFFSET，未做大数量执行计划对比 |

## 11. 文件索引

| 文件 | 用途 |
| --- | --- |
| `README.md` | 项目说明、启动、接口 |
| `docs/SECKILL_DESIGN.md` | 秒杀子系统设计（副本、队列、重试、对账） |
| `docs/MIDDLEWARE_GUIDE.md` | 中间件学习路线与双实现对比 |
| `docs/ORIGIN.md` | 来源、许可、复用边界 |
| `docs/PROJECT_SPEC.md` | 业务规则与验收口径 |
| `docs/DESIGN_DECISIONS.md` | 9 条设计取舍 |
| `docs/TEST_EVIDENCE.md` | 全部真实测试输出 |
| `docs/DEMO.md` | 3~5 分钟演示脚本与追问回答 |
| `reports/FINAL_REPORT.md` | 本文件 |
| `reports/FINAL_STATUS.json` | 机器可读状态 |
