-- ============================================================
-- 秒杀子系统（004）
-- 目标库：yuelian_dev / yuelian_test
--
-- 设计要点：
-- 1. 不改动原有的 tb_voucher / tb_seckill_voucher / tb_voucher_order，
--    它们保留作对照；本子系统用独立三张表承载更完整的链路。
-- 2. activity 维护库存账本；order 用唯一键保证一人一单；
--    user_coupon 记录用户实际持有的券，支持后续核销。
-- 3. MySQL 5.7 + InnoDB，不使用 CHECK 约束。
-- ============================================================

CREATE TABLE IF NOT EXISTS `tb_seckill_activity` (
  `id`            BIGINT(20) UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '活动主键',
  `voucher_id`    BIGINT(20) UNSIGNED NOT NULL COMMENT '券模板 id，对应 tb_voucher.id',
  `title`         VARCHAR(128) NOT NULL COMMENT '活动名称',
  `stock_total`   INT(11)      NOT NULL COMMENT '总库存',
  `stock_remain`  INT(11)      NOT NULL COMMENT '数据库剩余库存（异步落库时扣减）',
  `per_user_limit` INT(11)     NOT NULL DEFAULT 1 COMMENT '每人限购数量，基础版为 1',
  `begin_at`      DATETIME     NOT NULL COMMENT '开抢时间',
  `end_at`        DATETIME     NOT NULL COMMENT '结束时间',
  `status`        VARCHAR(16)  NOT NULL DEFAULT 'INIT' COMMENT 'INIT / PREHEATED / CLOSED / OFFLINE',
  `preheated_at`  DATETIME     NULL DEFAULT NULL COMMENT '最近一次预热时间',
  `version`       INT(11)      NOT NULL DEFAULT 0 COMMENT '乐观版本，供管理端修改活动',
  `created_at`    DATETIME     NOT NULL COMMENT '创建时间',
  `updated_at`    DATETIME     NOT NULL COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_voucher` (`voucher_id`),
  KEY `idx_status_begin` (`status`, `begin_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='秒杀活动';

CREATE TABLE IF NOT EXISTS `tb_seckill_order` (
  `id`          BIGINT(20) UNSIGNED NOT NULL COMMENT '订单号，由 Redis 全局自增生成',
  `activity_id` BIGINT(20) UNSIGNED NOT NULL COMMENT '活动 id',
  `voucher_id`  BIGINT(20) UNSIGNED NOT NULL COMMENT '券模板 id',
  `user_id`     BIGINT(20) UNSIGNED NOT NULL COMMENT '下单用户',
  `request_id`  VARCHAR(64)  NOT NULL COMMENT '客户端幂等键，同一键只落一单',
  `status`      VARCHAR(16)  NOT NULL COMMENT 'PENDING / SUCCESS / FAILED / CANCELLED',
  `fail_reason` VARCHAR(128) NULL DEFAULT NULL COMMENT '失败原因（FAILED 时填写）',
  `retry_count` INT(11)      NOT NULL DEFAULT 0 COMMENT '落库重试次数',
  `created_at`  DATETIME     NOT NULL COMMENT '创建时间',
  `updated_at`  DATETIME     NOT NULL COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_activity` (`user_id`, `activity_id`),
  UNIQUE KEY `uk_request` (`request_id`),
  KEY `idx_activity_status` (`activity_id`, `status`),
  KEY `idx_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='秒杀订单';

CREATE TABLE IF NOT EXISTS `tb_user_coupon` (
  `id`         BIGINT(20) UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `user_id`    BIGINT(20) UNSIGNED NOT NULL COMMENT '持有用户',
  `voucher_id` BIGINT(20) UNSIGNED NOT NULL COMMENT '券模板 id',
  `order_id`   BIGINT(20) UNSIGNED NOT NULL COMMENT '来源订单',
  `status`     VARCHAR(16)  NOT NULL DEFAULT 'UNUSED' COMMENT 'UNUSED / USED / EXPIRED',
  `expire_at`  DATETIME     NOT NULL COMMENT '过期时间',
  `created_at` DATETIME     NOT NULL COMMENT '发放时间',
  `updated_at` DATETIME     NOT NULL COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order` (`order_id`),
  KEY `idx_user_status` (`user_id`, `status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户持有的优惠券';
