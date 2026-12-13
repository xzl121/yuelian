-- ============================================================
-- 秒杀活动演示种子（005）
-- 目标库：yuelian_dev / yuelian_test
--
-- 时间一律用 NOW() 相对偏移，任何时刻执行都有效。
-- 可重复执行：先删本脚本自建的记录。
-- ============================================================

DELETE FROM tb_user_coupon WHERE order_id IN (
    SELECT id FROM tb_seckill_order WHERE activity_id IN (9001, 9002, 9003)
);
DELETE FROM tb_seckill_order WHERE activity_id IN (9001, 9002, 9003);
DELETE FROM tb_seckill_activity WHERE id IN (9001, 9002, 9003);
DELETE FROM tb_voucher WHERE id IN (9001, 9002, 9003);

-- 券模板（面值单位：分）
INSERT INTO tb_voucher (id, shop_id, title, sub_title, rules, pay_value, actual_value, type, status)
VALUES
(9001, 1001, '瑜伽体验券 50 元', '满 100 可用', '仅限本场馆使用', 100, 5000, 1, 1),
(9002, 1001, '瑜伽次卡 8 折券', '适用于所有团课', '有效期 30 天', 0, 2000, 1, 1),
(9003, 1002, '攀岩体验券 30 元', '满 80 可用', '仅限本场馆使用', 100, 3000, 1, 1);

-- 三个活动：库存 100（常规）、库存 10（并发验收）、未开始（拒绝）
INSERT INTO tb_seckill_activity
(id, voucher_id, title, stock_total, stock_remain, per_user_limit,
 begin_at, end_at, status, version, created_at, updated_at)
VALUES
(9001, 9001, '周三 20:00 瑜伽体验券秒杀', 100, 100, 1,
 NOW() - INTERVAL 1 MINUTE, NOW() + INTERVAL 2 HOUR, 'INIT', 0, NOW(), NOW()),
(9002, 9002, '并发验收专用（库存 10）', 10, 10, 1,
 NOW() - INTERVAL 1 MINUTE, NOW() + INTERVAL 2 HOUR, 'INIT', 0, NOW(), NOW()),
(9003, 9003, '明天 10:00 攀岩体验券秒杀', 50, 50, 1,
 NOW() + INTERVAL 1 DAY, NOW() + INTERVAL 1 DAY + INTERVAL 2 HOUR, 'INIT', 0, NOW(), NOW());
