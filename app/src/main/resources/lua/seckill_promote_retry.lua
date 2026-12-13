-- 到期的重试消息原子转移：延迟重试队列 → 待处理队列
-- KEYS[1] = 延迟重试队列（ZSET）
-- KEYS[2] = 待处理队列（List）
-- ARGV[1] = 当前时间戳（毫秒）
-- ARGV[2] = 单次最多取出条数
--
-- 返回：本次成功转移的条数
--
-- ZREM 必须与 LPUSH 绑定：否则多消费者会各自取到同一条重试消息，
-- 导致同一条订单被重复处理（虽然业务侧有幂等，但会浪费数据库事务）。

local due = redis.call('ZRANGEBYSCORE', KEYS[1], 0, ARGV[1], 'LIMIT', 0, ARGV[2])
local moved = 0
for i = 1, #due do
    if redis.call('ZREM', KEYS[1], due[i]) == 1 then
        redis.call('LPUSH', KEYS[2], due[i])
        moved = moved + 1
    end
end
return moved
