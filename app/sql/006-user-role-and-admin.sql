-- ============================================================
-- 006：用户角色与系统管理员
--
-- 背景：tb_user 原先没有角色字段，身份靠 tb_venue_staff 关联推断
-- （有记录=该场馆工作人员，无记录=学生）。管理员角色无处安放，
-- 导致 /seckill/admin 这类接口只能靠 @Profile("dev") 限制，生产无从校验。
--
-- 本脚本：
--   1. 给 tb_user 增加 role 列（STUDENT / WORKER / ADMIN）
--   2. 把已有的两个场馆工作人员标记为 WORKER
--   3. 插入一个管理员账号（手机号 13800000004，密码 admin123）
--
-- 注意：ALTER TABLE 在 MySQL 5.7 不支持 IF NOT EXISTS，本脚本只需执行一次；
-- 重复执行会在第一步报「Duplicate column name 'role'」，忽略即可（后续语句用 INSERT IGNORE）。
-- ============================================================

ALTER TABLE `tb_user`
    ADD COLUMN `role` VARCHAR(16) NOT NULL DEFAULT 'STUDENT'
    COMMENT '角色：STUDENT=学生 / WORKER=场馆工作人员 / ADMIN=系统管理员';

-- 已有工作人员账号（tb_venue_staff 里存在的）统一标记为 WORKER
UPDATE `tb_user` SET `role` = 'WORKER'
WHERE `id` IN (SELECT `user_id` FROM `tb_venue_staff`);

-- 管理员账号
-- 密码 admin123，编码格式与 utils/PasswordEncoder 一致（salt@md5(password+salt)）；生产环境必须重置。
-- 不写死 id：演示库里 2004/2005 可能已被测试脚本占用，交给自增分配
INSERT IGNORE INTO `tb_user` (`phone`, `password`, `nick_name`, `icon`, `role`, `create_time`, `update_time`)
VALUES ('13800000004',
        'l5d4f50614g1pugwc6dj@0f77a684db3f85f39b25a4faa08babc6',
        '系统管理员', '', 'ADMIN', NOW(), NOW());

-- 校验：三个角色各至少一个账号
SELECT `id`, `phone`, `nick_name`, `role` FROM `tb_user`
WHERE `phone` IN ('13800000001','13800000002','13800000003','13800000004') ORDER BY `id`;
