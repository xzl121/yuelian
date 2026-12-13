-- 重试耗尽的消息原子转移：处理中队列 → 死信队列
-- KEYS[1] = 处理中队列（List）
-- KEYS[2] = 死信队列（List）
-- ARGV[1] = 原始消息（用于精确 LREM）
-- ARGV[2] = 新消息（带失败原因与死信时间）
--
-- 返回：1 转移成功，0 原始消息已不在处理中队列

if redis.call('LREM', KEYS[1], 1, ARGV[1]) == 0 then
    return 0
end
redis.call('LPUSH', KEYS[2], ARGV[2])
return 1
