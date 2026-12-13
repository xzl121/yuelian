-- 失败消息原子转移：处理中队列 → 延迟重试队列
-- KEYS[1] = 处理中队列（List）
-- KEYS[2] = 延迟重试队列（ZSET）
-- ARGV[1] = 原始消息（用于精确 LREM）
-- ARGV[2] = 新消息（retry 次数已递增）
-- ARGV[3] = 下次可执行时间戳（毫秒，作为 ZSET score）
--
-- 返回：1 转移成功，0 原始消息已不在处理中队列（被其它路径处理过）
--
-- 必须是原子的：先 LREM 再 ZADD 如果中间崩溃，消息就彻底丢了。
-- 用 LREM 的返回值做闸门，保证同一条消息只会被转移一次。

if redis.call('LREM', KEYS[1], 1, ARGV[1]) == 0 then
    return 0
end
redis.call('ZADD', KEYS[2], ARGV[3], ARGV[2])
return 1
