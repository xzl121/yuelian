-- ============================================================
-- 约练业务表（阶段 B）
-- 目标库：yuelian_dev / yuelian_test（由命令行指定，脚本内不写 USE）
-- 约定：MySQL 5.7 + InnoDB；不使用 CHECK 约束与部分唯一索引
--       时间是本地墙钟语义，全项目统一 Asia/Shanghai
-- ============================================================

-- 场次：预约的单位，容量有限，有报名窗口与开课时间
CREATE TABLE IF NOT EXISTS `tb_lesson_session` (
  `id`           BIGINT(20) UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `venue_id`     BIGINT(20) UNSIGNED NOT NULL COMMENT '场馆，对应 tb_shop.id',
  `title`        VARCHAR(64)  NOT NULL COMMENT '场次名称，如「周三晚瑜伽基础」',
  `capacity`     INT(11)      NOT NULL COMMENT '容量，必须为正',
  `occupied`     INT(11)      NOT NULL DEFAULT 0 COMMENT '已占名额，含 CONFIRMED 与 CHECKED_IN',
  `signup_start` DATETIME     NOT NULL COMMENT '报名开始',
  `signup_end`   DATETIME     NOT NULL COMMENT '报名截止',
  `start_at`     DATETIME     NOT NULL COMMENT '开课时间',
  `end_at`       DATETIME     NOT NULL COMMENT '结束时间',
  `status`       VARCHAR(16)  NOT NULL DEFAULT 'PUBLISHED' COMMENT 'PUBLISHED / SUSPENDED',
  `created_at`   DATETIME     NOT NULL COMMENT '创建时间',
  `updated_at`   DATETIME     NOT NULL COMMENT '更新时间',
  PRIMARY KEY (`id`),
  KEY `idx_venue_start` (`venue_id`, `start_at`, `id`),
  KEY `idx_status_signup` (`status`, `signup_start`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='课程场次';

-- 预约：一位用户与一个场次只有一条逻辑记录，取消后可复用并递增 version
CREATE TABLE IF NOT EXISTS `tb_booking` (
  `id`         BIGINT(20) UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `session_id` BIGINT(20) UNSIGNED NOT NULL COMMENT '场次',
  `user_id`    BIGINT(20) UNSIGNED NOT NULL COMMENT '预约用户',
  `status`     VARCHAR(16)  NOT NULL COMMENT 'CONFIRMED / CANCELLED / CHECKED_IN',
  `version`    INT(11)      NOT NULL DEFAULT 0 COMMENT '乐观版本，每次写成功 +1',
  `created_at` DATETIME     NOT NULL COMMENT '逻辑记录首次创建时间',
  `updated_at` DATETIME     NOT NULL COMMENT '最后更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_session_user` (`session_id`, `user_id`),
  KEY `idx_user_created` (`user_id`, `created_at`, `id`),
  KEY `idx_session_status` (`session_id`, `status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='场次预约';

-- 工作人员与场馆的关联：核销权限按具体场馆判断，不是「是工作人员就能核销」
CREATE TABLE IF NOT EXISTS `tb_venue_staff` (
  `user_id`  BIGINT(20) UNSIGNED NOT NULL COMMENT '工作人员账号',
  `venue_id` BIGINT(20) UNSIGNED NOT NULL COMMENT '可管理的场馆',
  PRIMARY KEY (`user_id`, `venue_id`),
  KEY `idx_venue` (`venue_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='场馆工作人员';
