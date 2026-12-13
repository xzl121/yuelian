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
