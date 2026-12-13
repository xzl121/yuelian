-- 订单落库成功后的副本确认
-- KEYS[1] = 库存副本 Hash
-- ARGV[1] = now（毫秒）
--
-- 只把 sold 加一，不动 remain：remain 已经由预扣脚本减过。
-- sold 的意义是让副本具备自检能力：total = remain + sold + 在途。

if redis.call('EXISTS', KEYS[1]) == 0 then
    return 0
end
redis.call('HINCRBY', KEYS[1], 'sold', 1)
redis.call('HSET', KEYS[1], 'updatedAt', ARGV[1])
return 1
