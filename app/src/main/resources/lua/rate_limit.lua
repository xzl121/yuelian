-- 滑动窗口限流（毫秒精度）
-- KEYS[1] = zset key
-- ARGV[1] = 当前时间（毫秒）
-- ARGV[2] = 窗口长度（毫秒）
-- ARGV[3] = 窗口内允许的请求数
-- ARGV[4] = 本次请求的 member（保证同一时间点多次请求不冲突）
--
-- 返回：1 放行，0 拒绝

local now = tonumber(ARGV[1])
local window = tonumber(ARGV[2])
local limit = tonumber(ARGV[3])

-- 清掉窗口之外的历史记录
redis.call('ZREMRANGEBYSCORE', KEYS[1], 0, now - window)

local count = redis.call('ZCARD', KEYS[1])
if count >= limit then
    return 0
end

redis.call('ZADD', KEYS[1], now, ARGV[4])
-- 窗口外的记录会被下次清理，这里只需保证 key 不会永久驻留
redis.call('PEXPIRE', KEYS[1], window)
return 1
