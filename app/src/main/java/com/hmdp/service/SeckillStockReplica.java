package com.hmdp.service;

import com.hmdp.config.SeckillProperties;
import com.hmdp.dto.StockSnapshot;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Map;

/**
 * 库存副本：Redis 中的一份可抢余量账本。
 *
 * <pre>
 * yuelian:seckill:stock:{activityId}   Hash
 *   total      总库存（预热时写入，之后不再变）
 *   remain     可抢余量（预扣 -1，回滚 +1）
 *   sold       已确认落库的订单数
 *   updatedAt  最后变更时间（毫秒）
 *
 * yuelian:seckill:buyers:{activityId}  Set    已购用户，用于一人一单
 * </pre>
 *
 * 恒等式：total = remain + sold + 在途消息数
 *
 * 读写时机：
 *   预热       init      从数据库账本灌入，之后绝不覆盖
 *   抢券       deduct    同步阶段唯一的库存写操作
 *   落库成功   confirm   sold+1（不动 remain，remain 早已预扣）
 *   落库失败   rollback  remain+1 并移出已购集合，靠 SREM 幂等
 *   对账       snapshot  只读
 *   补偿       forceSync 以数据库为准修正 remain（仅在无在途消息时允许）
 *
 * 副本不是事实来源：数据库 stock_remain 才是。副本存在的意义是把
 * 「是否还有货」的判断从数据库行锁里挪出来，扛住峰值。
 */
@Slf4j
@Component
public class SeckillStockReplica {

    private static final DefaultRedisScript<Long> INIT_SCRIPT = new DefaultRedisScript<>();
    private static final DefaultRedisScript<Long> DEDUCT_SCRIPT = new DefaultRedisScript<>();
    private static final DefaultRedisScript<Long> ROLLBACK_SCRIPT = new DefaultRedisScript<>();
    private static final DefaultRedisScript<Long> CONFIRM_SCRIPT = new DefaultRedisScript<>();

    static {
        INIT_SCRIPT.setLocation(new ClassPathResource("lua/seckill_init.lua"));
        INIT_SCRIPT.setResultType(Long.class);
        DEDUCT_SCRIPT.setLocation(new ClassPathResource("lua/seckill_deduct.lua"));
        DEDUCT_SCRIPT.setResultType(Long.class);
        ROLLBACK_SCRIPT.setLocation(new ClassPathResource("lua/seckill_rollback.lua"));
        ROLLBACK_SCRIPT.setResultType(Long.class);
        CONFIRM_SCRIPT.setLocation(new ClassPathResource("lua/seckill_confirm.lua"));
        CONFIRM_SCRIPT.setResultType(Long.class);
    }

    private final StringRedisTemplate redis;
    private final SeckillProperties props;

    public SeckillStockReplica(StringRedisTemplate redis, SeckillProperties props) {
        this.redis = redis;
        this.props = props;
    }

    /**
     * 预热。返回 true 表示本次首次初始化，false 表示副本已存在、不覆盖。
     */
    public boolean init(Long activityId, int total, int remain) {
        Long result = redis.execute(INIT_SCRIPT,
                Arrays.asList(props.stockKey(activityId), props.buyerKey(activityId)),
                String.valueOf(total), String.valueOf(remain), now());
        return result != null && result == 1L;
    }

    /**
     * 预扣一个名额。返回值：1 成功、0 余量不足、-1 已购、-2 未预热。
     */
    public long deduct(Long activityId, Long userId) {
        Long result = redis.execute(DEDUCT_SCRIPT,
                Arrays.asList(props.stockKey(activityId), props.buyerKey(activityId)),
                String.valueOf(userId), now());
        return result == null ? -2L : result;
    }

    /**
     * 回滚一个名额。幂等：同一用户重复回滚只生效一次。
     */
    public boolean rollback(Long activityId, Long userId) {
        Long result = redis.execute(ROLLBACK_SCRIPT,
                Arrays.asList(props.stockKey(activityId), props.buyerKey(activityId)),
                String.valueOf(userId), now());
        return result != null && result == 1L;
    }

    /**
     * 确认落库成功：sold+1。
     */
    public void confirm(Long activityId) {
        redis.execute(CONFIRM_SCRIPT,
                java.util.Collections.singletonList(props.stockKey(activityId)), now());
    }

    /**
     * 读取副本快照。
     */
    public StockSnapshot snapshot(Long activityId) {
        StockSnapshot snapshot = new StockSnapshot();
        snapshot.setActivityId(activityId);
        snapshot.setPresent(false);

        Map<Object, Object> entries = redis.opsForHash().entries(props.stockKey(activityId));
        if (entries == null || entries.isEmpty()) {
            return snapshot;
        }
        snapshot.setPresent(true);
        snapshot.setTotal(toInt(entries.get("total")));
        snapshot.setRemain(toInt(entries.get("remain")));
        snapshot.setSold(toInt(entries.get("sold")));
        Object updatedAt = entries.get("updatedAt");
        snapshot.setUpdatedAt(updatedAt == null ? null : Long.parseLong(String.valueOf(updatedAt)));
        return snapshot;
    }

    /**
     * 强制把副本对齐到数据库账本。
     *
     * 只允许在「没有任何在途消息」的前提下调用，否则会把正在处理的预扣抹掉。
     * 调用方（对账任务）负责保证前置条件。
     */
    public void forceSync(Long activityId, int dbRemain) {
        redis.opsForHash().put(props.stockKey(activityId), "remain", String.valueOf(dbRemain));
        redis.opsForHash().put(props.stockKey(activityId), "updatedAt", now());
        log.warn("库存副本已强制对齐 activity={} remain={}", activityId, dbRemain);
    }

    /**
     * 已购用户数（对账时用于交叉校验）。
     */
    public long buyerCount(Long activityId) {
        Long size = redis.opsForSet().size(props.buyerKey(activityId));
        return size == null ? 0L : size;
    }

    private Integer toInt(Object value) {
        return value == null ? null : Integer.parseInt(String.valueOf(value));
    }

    private String now() {
        return String.valueOf(System.currentTimeMillis());
    }
}
