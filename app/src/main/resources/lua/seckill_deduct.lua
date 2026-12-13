-- 秒杀库存预扣 + 一人一单，必须原子完成
-- KEYS[1] = 库存 key        yuelian:seckill:stock:{activityId}
-- KEYS[2] = 已购用户 set    yuelian:seckill:buyers:{activityId}
-- ARGV[1] = userId
--
-- 返回：
--   1  抢购成功（库存已减、用户已记录）
--   0  库存不足
--  -1  该用户已购买过
--  -2  活动未预热（库存 key 不存在）

local stock = tonumber(redis.call('GET', KEYS[1]))
if stock == nil then
    return -2
end

-- 先判重再判库存：已购用户重复请求不应消耗库存，也不应看到「库存不足」
if redis.call('SISMEMBER', KEYS[2], ARGV[1]) == 1 then
    return -1
end

if stock <= 0 then
    return 0
end

redis.call('DECR', KEYS[1])
redis.call('SADD', KEYS[2], ARGV[1])
return 1
