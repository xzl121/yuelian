-- 库存副本预扣 + 一人一单（原子）
-- KEYS[1] = 库存副本 Hash   yuelian:seckill:stock:{activityId}
-- KEYS[2] = 已购用户 Set    yuelian:seckill:buyers:{activityId}
-- ARGV[1] = userId
-- ARGV[2] = now（毫秒）
--
-- 返回：
--   1  预扣成功（remain-1，用户记入已购集合）
--   0  余量不足
--  -1  该用户已购
--  -2  副本未预热
--
-- 只改 remain，不改 sold：sold 表示「已确认落库」的数量，
-- 预扣阶段订单尚未落库，因此不计入。恒等式：total = remain + sold + 在途。

if redis.call('EXISTS', KEYS[1]) == 0 then
    return -2
end

-- 先判重再判余量：已购用户重复请求不应消耗余量，也不应看到「已抢完」
if redis.call('SISMEMBER', KEYS[2], ARGV[1]) == 1 then
    return -1
end

local remain = tonumber(redis.call('HGET', KEYS[1], 'remain'))
if remain == nil then
    return -2
end
if remain <= 0 then
    return 0
end

redis.call('HINCRBY', KEYS[1], 'remain', -1)
redis.call('HSET', KEYS[1], 'updatedAt', ARGV[2])
redis.call('SADD', KEYS[2], ARGV[1])
return 1
