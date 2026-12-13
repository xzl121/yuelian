-- ============================================================
-- 约练演示种子（阶段 B）
-- 目标库：yuelian_dev / yuelian_test
--
-- 设计要点：
-- 1. 全部使用明确虚构的身份与演示编号（场馆 1001/1002、工作人员 2001/2002），
--    不导入未知真实手机号。
-- 2. 时间一律用 NOW() 相对偏移生成，任何时刻执行都有效，不会几天后全部过期。
-- 3. 可重复执行：先删除本脚本自建的记录，再插入。
-- 4. 001 只提供表结构（原文件中的真实商户、探店文案与真实手机号已全部移除），
--    因此本脚本也负责写入场馆分类与全部演示场馆。
-- ============================================================

-- 清理本脚本自建数据（顺序：预约 → 场次 → 人员 → 场馆 → 账号）
DELETE FROM tb_booking WHERE session_id IN (
    SELECT id FROM tb_lesson_session WHERE venue_id IN (1001, 1002)
);
DELETE FROM tb_lesson_session WHERE venue_id IN (1001, 1002);
DELETE FROM tb_venue_staff WHERE venue_id IN (1001, 1002);
DELETE FROM tb_shop WHERE id IN (1001, 1002);
DELETE FROM tb_user WHERE id IN (2001, 2002, 2003);
DELETE FROM tb_shop_type WHERE id BETWEEN 1 AND 10;

-- 场馆分类（通用行业分类，不含任何商户信息）
INSERT INTO tb_shop_type (id, name, icon, sort) VALUES
(1, '美食', '', 1),
(2, 'KTV', '', 2),
(3, '丽人·美发', '', 3),
(4, '健身运动', '', 4),
(5, '按摩·足疗', '', 5),
(6, '美容SPA', '', 6),
(7, '亲子游乐', '', 7),
(8, '酒吧', '', 8),
(9, '轰趴馆', '', 9),
(10, '美睫·美甲', '', 10);

-- 两个运动场馆（type_id = 4 健身运动）
INSERT INTO tb_shop (id, name, type_id, images, area, address, x, y, avg_price, sold, comments, score, open_hours)
VALUES
(1001, '拾光瑜伽馆（约练示范）', 4, '', '示范片区', '示范路 1 号', 120.10, 30.20, 0, 0, 0, 45, '09:00-21:00'),
(1002, '岩点攀岩馆（约练示范）', 4, '', '示范片区', '示范路 2 号', 120.20, 30.30, 0, 0, 0, 45, '10:00-22:00');

-- 两名工作人员账号（虚构手机号，仅用于演示核销权限）
INSERT INTO tb_user (id, phone, password, nick_name, icon, create_time, update_time)
VALUES
(2001, '13800000001', '', '瑜伽馆工作人员', '', NOW(), NOW()),
(2002, '13800000002', '', '攀岩馆工作人员', '', NOW(), NOW()),
(2003, '13800000003', '', '演示学员', '', NOW(), NOW());

-- 工作人员与场馆的关联：各自只管自己的场馆
INSERT INTO tb_venue_staff (user_id, venue_id) VALUES (2001, 1001), (2002, 1002);

-- 场次：覆盖「可报名 / 报名未开始 / 已截止 / 满员 / 已结束」五类
-- 瑜伽馆 1001
INSERT INTO tb_lesson_session
(id, venue_id, title, capacity, occupied, signup_start, signup_end, start_at, end_at, status, created_at, updated_at)
VALUES
-- 可报名，容量 5，尚无人占
(1, 1001, '周三晚 瑜伽基础', 5, 0,
 NOW() - INTERVAL 1 DAY, NOW() + INTERVAL 2 DAY, NOW() + INTERVAL 3 DAY, NOW() + INTERVAL 3 DAY + INTERVAL 1 HOUR,
 'PUBLISHED', NOW(), NOW()),
-- 报名尚未开始
(2, 1001, '周六晨 流瑜伽', 8, 0,
 NOW() + INTERVAL 1 DAY, NOW() + INTERVAL 4 DAY, NOW() + INTERVAL 6 DAY, NOW() + INTERVAL 6 DAY + INTERVAL 1 HOUR,
 'PUBLISHED', NOW(), NOW()),
-- 报名已截止，但课程还没开始
(3, 1001, '已截止的 阴瑜伽', 6, 6,
 NOW() - INTERVAL 6 DAY, NOW() - INTERVAL 1 DAY, NOW() + INTERVAL 1 DAY, NOW() + INTERVAL 1 DAY + INTERVAL 1 HOUR,
 'PUBLISHED', NOW(), NOW()),
-- 满员（容量 2，已占 2），窗口仍然开放
(4, 1001, '满员的 热瑜伽（小班）', 2, 2,
 NOW() - INTERVAL 1 DAY, NOW() + INTERVAL 2 DAY, NOW() + INTERVAL 4 DAY, NOW() + INTERVAL 4 DAY + INTERVAL 1 HOUR,
 'PUBLISHED', NOW(), NOW()),
-- 已结束，不应出现在列表
(5, 1001, '已结束的 放松课', 10, 3,
 NOW() - INTERVAL 10 DAY, NOW() - INTERVAL 8 DAY, NOW() - INTERVAL 2 DAY, NOW() - INTERVAL 2 DAY + INTERVAL 1 HOUR,
 'PUBLISHED', NOW(), NOW());

-- 攀岩馆 1002
INSERT INTO tb_lesson_session
(id, venue_id, title, capacity, occupied, signup_start, signup_end, start_at, end_at, status, created_at, updated_at)
VALUES
-- 可报名，容量 3（并发测试常用）
(6, 1002, '周五晚 攀岩入门', 3, 0,
 NOW() - INTERVAL 1 DAY, NOW() + INTERVAL 2 DAY, NOW() + INTERVAL 3 DAY, NOW() + INTERVAL 3 DAY + INTERVAL 2 HOUR,
 'PUBLISHED', NOW(), NOW()),
-- 可报名，容量 1（用于验证只剩一个名额的情形）
(7, 1002, '周日 抱石体验（单人位）', 1, 0,
 NOW() - INTERVAL 1 DAY, NOW() + INTERVAL 2 DAY, NOW() + INTERVAL 5 DAY, NOW() + INTERVAL 5 DAY + INTERVAL 2 HOUR,
 'PUBLISHED', NOW(), NOW()),
-- 暂停发布，不应出现在列表
(8, 1002, '暂停的 难度攀岩', 6, 0,
 NOW() - INTERVAL 1 DAY, NOW() + INTERVAL 2 DAY, NOW() + INTERVAL 7 DAY, NOW() + INTERVAL 7 DAY + INTERVAL 2 HOUR,
 'SUSPENDED', NOW(), NOW());

-- 已截止场次的占位预约：让 occupied=6 与预约数一致，便于对账
INSERT INTO tb_booking (session_id, user_id, status, version, created_at, updated_at)
VALUES
(3, 1, 'CONFIRMED', 0, NOW(), NOW()),
(3, 2, 'CONFIRMED', 0, NOW(), NOW()),
(3, 4, 'CONFIRMED', 0, NOW(), NOW()),
(3, 5, 'CONFIRMED', 0, NOW(), NOW()),
(3, 1010, 'CONFIRMED', 0, NOW(), NOW()),
(3, 1011, 'CONFIRMED', 0, NOW(), NOW()),
(4, 1, 'CONFIRMED', 0, NOW(), NOW()),
(4, 2, 'CONFIRMED', 0, NOW(), NOW()),
(5, 4, 'CHECKED_IN', 1, NOW(), NOW()),
(5, 5, 'CHECKED_IN', 1, NOW(), NOW()),
(5, 1010, 'CONFIRMED', 0, NOW(), NOW());

-- 专门用于演示核销的「临近开课」场次：
-- start_at 在 10 分钟后，核销窗口（开课前 15 分钟起）已开放；报名已截止，不能再约。
INSERT INTO tb_lesson_session
(id, venue_id, title, capacity, occupied, signup_start, signup_end, start_at, end_at, status, created_at, updated_at)
VALUES
(9, 1001, '即将开始的 晨间拉伸', 5, 1,
 NOW() - INTERVAL 3 DAY, NOW() - INTERVAL 1 MINUTE,
 NOW() + INTERVAL 10 MINUTE, NOW() + INTERVAL 70 MINUTE,
 'PUBLISHED', NOW(), NOW());

-- 演示学员对该场次的预约，供核销使用
INSERT INTO tb_booking (session_id, user_id, status, version, created_at, updated_at)
VALUES (9, 2003, 'CONFIRMED', 0, NOW(), NOW());
