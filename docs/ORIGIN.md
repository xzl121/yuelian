# 代码来源、复用边界与许可状态

## 1. 源素材

| 项 | 内容 |
| --- | --- |
| 素材 | 「黑马点评」教学课程的配套工程（后端 + 静态前端 + 两份 SQL） |
| 后端技术栈 | Spring Boot 2.3.12 / Java 8 / MyBatis-Plus 3.4.3 |
| 后端 Maven 根 | 含 `pom.xml` 的那一层目录 |
| 静态前端 | Nginx 的 `html/hmdp` 目录 |
| SQL | 两份且内容不同：外层素材一份（约 153KB，含 `tb_sign`）、后端 `src/main/resources/db` 一份（约 27KB） |
| 使用方式 | 只读引用，未修改原素材；工作副本见仓库 `app/` 与 `web/` |

## 2. 许可证状态

**未取得明确的开放许可声明。** 课程配套代码通常不作为独立开源项目发布，
因此本项目：

- **不**为整体代码套用任何开源许可证；
- **不**声称原始代码为本人原创；
- 公开展示时说明「基于黑马点评教学工程二次开发」，区分复用与个人实现；
- 若需公开发布仓库，须先确认课程方的使用条款与素材范围。

素材中的场馆图片为第三方 CDN 链接，仅随演示数据出现，不主张任何权利。

## 3. 复用与新增的边界

### 直接复用（未改动或仅外部化配置）

- 用户表 `tb_user`、场馆表 `tb_shop`、`tb_shop_type`，以及 `User`/`Shop` 实体
- 登录主链路：验证码 + token 存 Redis + `authorization` 裸 token 协议
- `Result` 统一包装（`success/errorMsg/data/total`）
- 场馆详情 cache-aside 查询（`CacheClient.queryWithPassThrough`）
- 静态前端的页面骨架与 `common.js` 请求方式

### 修复（原工程存在缺陷，见源码审查文档）

- `MvcConfig` 与 `LoginInterceptor` 构造不匹配
- `IUserService` 声明 `sign/signCount` 未实现
- 登录写 JSON、刷新按 Hash 读的协议冲突
- TTL 秒/分钟混用
- 所有异常统一返回 HTTP 200
- `/shop/**` 公开豁免覆盖了写接口
- 旧秒杀 `@PostConstruct` 消费者默认启动

### 个人新增

| 内容 | 位置 |
| --- | --- |
| 场次 / 预约 / 场馆人员三张表与索引 | `app/sql/002-yuelian-lesson-tables.sql` |
| 演示种子（相对时间、可重复执行） | `app/sql/003-demo-seed.sql` |
| 场次查询（含实时名额与可约判定） | `LessonSession*` |
| 预约事务（锁场次 + 条件加名额 + 唯一键兜底） | `BookingServiceImpl.book` |
| 取消 / 再次预约 / 核销（version 条件 + 幂等重试） | `BookingServiceImpl.cancel/rebook/checkIn` |
| 我的预约分页 | `BookingServiceImpl.listMine` |
| 统一错误状态码与 `BusinessException` | `WebExceptionAdvice`、`exception/` |
| 失败注入点（仅供事务回滚测试） | `BookingFailureInjector` |
| 四个验收脚本 | `scripts/` |
| 单页演示 | `web/yuelian-demo.html` |

## 4. 数据来源

- 表结构来自后端资源版 `hmdp.sql`（10 张表；外素材版多一张 `tb_sign`，本版本不做签到）。
- **原 SQL 中的演示数据已全部移除**，包括真实商户名称与地址、第三方 CDN 图片地址、
  探店文案，以及 4 个真实手机号。`app/sql/001-yuelian-schema.sql` 现在只保留 DDL。
- 全部演示数据由 `app/sql/003-demo-seed.sql` 提供，且为明确虚构：
  场馆 1001 / 1002、手机号 `13800000001`~`13800000003`、场次标题自拟。
- 旧秒杀 / 博客 / 关注 / 签到相关表与代码保留作对照，**默认不启用**，不计入个人新增能力。
