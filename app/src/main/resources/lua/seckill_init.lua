-- 库存副本初始化（预热）
-- KEYS[1] = 库存副本 Hash   yuelian:seckill:stock:{activityId}
-- KEYS[2] = 已购用户 Set    yuelian:seckill:buyers:{activityId}
-- ARGV[1] = total   总库存（来自数据库账本）
-- ARGV[2] = remain  可抢余量（来自数据库账本）
-- ARGV[3] = now     当前时间戳（毫秒）
--
-- 返回：1 首次预热成功，0 已预热过（不覆盖）
--
-- 幂等性很关键：重启后如果用数据库的旧值覆盖 Redis 已扣减的余量，
-- 会出现「Redis 比数据库多卖」的严重超卖。所以只要副本已是 Hash 就绝不覆盖。

local keyType = redis.call('TYPE', KEYS[1])
if keyType.ok == 'hash' then
    return 0
end

-- 可能是旧版本的 String 副本，或不存在：一律重建
-- 注意：Redis 3.0 的 HSET 只接受单个 field-value，多字段要写多个 HSET 或用 HMSET
redis.call('DEL', KEYS[1])
redis.call('HMSET', KEYS[1],
        'total', ARGV[1],
        'remain', ARGV[2],
        'sold', 0,
        'updatedAt', ARGV[3])
redis.call('DEL', KEYS[2])
return 1
