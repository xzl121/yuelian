-- 库存副本回滚（原子 + 幂等）
-- KEYS[1] = 库存副本 Hash
-- KEYS[2] = 已购用户 Set
-- ARGV[1] = userId
-- ARGV[2] = now（毫秒）
--
-- 返回：1 本次回滚生效，0 无需回滚（用户不在已购集合，说明已回滚过或从未预扣）
--
-- 用 SREM 的返回值做幂等闸门：同一条失败消息被重投时，
-- 第二次回滚不会把库存虚增，否则库存副本会永久比数据库多。

if redis.call('EXISTS', KEYS[1]) == 0 then
    return 0
end

local removed = redis.call('SREM', KEYS[2], ARGV[1])
if removed == 0 then
    return 0
end

redis.call('HINCRBY', KEYS[1], 'remain', 1)
redis.call('HSET', KEYS[1], 'updatedAt', ARGV[2])
return 1
