package com.hmdp.service.impl;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.hmdp.config.SeckillProperties;
import com.hmdp.dto.SeckillActivityView;
import com.hmdp.dto.SeckillOrderView;
import com.hmdp.dto.SeckillSubmitResponse;
import com.hmdp.entity.SeckillActivity;
import com.hmdp.entity.SeckillOrder;
import com.hmdp.entity.UserCoupon;
import com.hmdp.exception.BusinessException;
import com.hmdp.mapper.SeckillActivityMapper;
import com.hmdp.mapper.SeckillOrderMapper;
import com.hmdp.mapper.UserCouponMapper;
import com.hmdp.service.ISeckillService;
import com.hmdp.utils.RedisIdWorker;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
public class SeckillServiceImpl implements ISeckillService {

    private static final String STATUS_PENDING = "PENDING";
    private static final String STATUS_SUCCESS = "SUCCESS";
    private static final String STATUS_FAILED = "FAILED";

    private static final String ACTIVITY_PREHEATED = "PREHEATED";

    /** 用户券有效期（演示用 30 天） */
    private static final int COUPON_VALID_DAYS = 30;

    private static final DefaultRedisScript<Long> DEDUCT_SCRIPT = new DefaultRedisScript<>();
    private static final DefaultRedisScript<Long> RATE_LIMIT_SCRIPT = new DefaultRedisScript<>();

    static {
        DEDUCT_SCRIPT.setLocation(new ClassPathResource("lua/seckill_deduct.lua"));
        DEDUCT_SCRIPT.setResultType(Long.class);

        RATE_LIMIT_SCRIPT.setLocation(new ClassPathResource("lua/rate_limit.lua"));
        RATE_LIMIT_SCRIPT.setResultType(Long.class);
    }

    private final SeckillActivityMapper activityMapper;
    private final SeckillOrderMapper orderMapper;
    private final UserCouponMapper userCouponMapper;
    private final StringRedisTemplate redis;
    private final RedisIdWorker idWorker;
    private final SeckillProperties props;
    private final Clock clock;

    public SeckillServiceImpl(SeckillActivityMapper activityMapper,
                              SeckillOrderMapper orderMapper,
                              UserCouponMapper userCouponMapper,
                              StringRedisTemplate redis,
                              RedisIdWorker idWorker,
                              SeckillProperties props,
                              Clock clock) {
        this.activityMapper = activityMapper;
        this.orderMapper = orderMapper;
        this.userCouponMapper = userCouponMapper;
        this.redis = redis;
        this.idWorker = idWorker;
        this.props = props;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 预热

    @Override
    public void preheatAll() {
        if (!props.isEnabled()) {
            log.info("秒杀功能已关闭，跳过预热");
            return;
        }
        LocalDateTime now = LocalDateTime.now(clock);
        List<SeckillActivity> activities = activityMapper.selectPreheatable(now);
        int firstTime = 0;
        for (SeckillActivity activity : activities) {
            try {
                if (preheat(activity.getId())) {
                    firstTime++;
                }
            } catch (Exception e) {
                log.error("预热活动 {} 失败", activity.getId(), e);
            }
        }
        log.info("秒杀预热完成：可预热 {} 个，本次首次预热 {} 个", activities.size(), firstTime);
    }

    /**
     * 库存写入 Redis 用 setIfAbsent：重启后不会用数据库的旧值覆盖 Redis 已扣减的库存。
     * 只有当 Redis 数据确实丢失（key 不存在）时才重新灌入，此时一人一单记录也一并失效，
     * 由数据库唯一键兜底。
     */
    @Override
    public boolean preheat(Long activityId) {
        SeckillActivity activity = activityMapper.selectById(activityId);
        if (activity == null) {
            throw BusinessException.notFound("活动不存在");
        }
        Boolean created = redis.opsForValue()
                .setIfAbsent(props.stockKey(activityId), String.valueOf(activity.getStockRemain()));
        if (!Boolean.TRUE.equals(created)) {
            return false;
        }
        activityMapper.markStatus(activityId, ACTIVITY_PREHEATED, LocalDateTime.now(clock));
        return true;
    }

    // ---------------------------------------------------------------- 抢券

    @Override
    public SeckillSubmitResponse submit(Long activityId, Long userId, String requestId) {
        if (!props.isEnabled()) {
            throw BusinessException.serviceUnavailable("秒杀功能暂未开放");
        }
        if (activityId == null || userId == null) {
            throw BusinessException.badRequest("活动与用户不能为空");
        }
        if (StrUtil.isBlank(requestId) || requestId.length() > 64) {
            throw BusinessException.badRequest("requestId 必须是 1~64 位字符串");
        }

        // 1. 双维度限流：先用户后全局，避免单个用户打满全局配额
        acquireRate(props.userRateKey(userId), props.getUserQps());
        acquireRate(props.globalRateKey(), props.getGlobalQps());

        // 2. 幂等：同一 requestId 已受理过则原样返回，不重复消耗库存
        String idempotentKey = props.idempotentKey(requestId);
        String cached = redis.opsForValue().get(idempotentKey);
        if (StrUtil.isNotBlank(cached)) {
            IdempotentSnapshot snapshot = JSONUtil.toBean(cached, IdempotentSnapshot.class);
            if (snapshot.getUserId() != null && !snapshot.getUserId().equals(userId)) {
                // requestId 被另一个账号占用，不能返回他人订单
                throw BusinessException.conflict("requestId 已被占用，请更换");
            }
            return new SeckillSubmitResponse(snapshot.getOrderId(), snapshot.getStatus(),
                    snapshot.getMessage());
        }

        // 3. 活动时间窗口
        SeckillActivity activity = loadActivity(activityId);
        LocalDateTime now = LocalDateTime.now(clock);
        if (now.isBefore(activity.getBeginAt())) {
            throw BusinessException.conflict("活动尚未开始");
        }
        if (!now.isBefore(activity.getEndAt())) {
            throw BusinessException.conflict("活动已结束");
        }

        // 4. Lua 原子扣减 + 一人一单
        Long result = redis.execute(DEDUCT_SCRIPT,
                Arrays.asList(props.stockKey(activityId), props.buyerKey(activityId)),
                String.valueOf(userId));
        if (result == null) {
            throw BusinessException.serviceUnavailable("秒杀服务繁忙，请重试");
        }
        if (result == -2L) {
            throw BusinessException.serviceUnavailable("活动库存未就绪");
        }
        if (result == -1L) {
            throw BusinessException.conflict("每人限购 " + activity.getPerUserLimit() + " 件，您已参与");
        }
        if (result == 0L) {
            throw BusinessException.conflict("手慢了，库存已抢完");
        }

        // 5. 生成订单号并投递，落库交给消费者
        long orderId = idWorker.nextId("seckill");
        Map<String, String> message = new HashMap<>();
        message.put("msgId", UUID.randomUUID().toString());
        message.put("orderId", String.valueOf(orderId));
        message.put("activityId", String.valueOf(activityId));
        message.put("voucherId", String.valueOf(activity.getVoucherId()));
        message.put("userId", String.valueOf(userId));
        message.put("requestId", requestId);
        message.put("ts", String.valueOf(System.currentTimeMillis()));

        try {
            // 当前 Redis 为 3.0，无 Stream；用 List 做可靠队列（LPUSH + BRPOPLPUSH + 确认）
            redis.opsForList().leftPush(props.queueKey(), JSONUtil.toJsonStr(message));
        } catch (Exception e) {
            // 入队失败必须把预扣的库存还回去，否则 Redis 会永久少一个名额
            log.error("投递秒杀消息失败，回滚预扣 activity={} user={}", activityId, userId, e);
            releaseRedisQuota(activityId, userId);
            throw BusinessException.serviceUnavailable("排队失败，请重试");
        }

        // 6. 写入幂等快照（PENDING），客户端据此轮询
        SeckillSubmitResponse response =
                new SeckillSubmitResponse(orderId, STATUS_PENDING, "已受理，正在生成订单");
        saveIdempotent(requestId, userId, activityId, orderId, STATUS_PENDING, response.getMessage());
        return response;
    }

    // ---------------------------------------------------------------- 查询

    @Override
    public SeckillOrderView queryOrder(Long orderId, Long userId) {
        if (orderId == null || userId == null) {
            throw BusinessException.badRequest("订单号与用户不能为空");
        }
        SeckillOrder order = orderMapper.selectById(orderId);
        // 不是自己的订单按不存在处理，避免用订单号试探他人结果
        if (order == null || !userId.equals(order.getUserId())) {
            throw BusinessException.notFound("订单不存在");
        }
        SeckillOrderView view = new SeckillOrderView();
        view.setOrderId(order.getId());
        view.setActivityId(order.getActivityId());
        view.setVoucherId(order.getVoucherId());
        view.setStatus(order.getStatus());
        view.setFailReason(order.getFailReason());
        view.setCreatedAt(order.getCreatedAt());
        view.setUpdatedAt(order.getUpdatedAt());
        return view;
    }

    @Override
    public SeckillActivityView activityDetail(Long activityId) {
        SeckillActivity activity = loadActivity(activityId);
        Long redisStock = null;
        try {
            String raw = redis.opsForValue().get(props.stockKey(activityId));
            redisStock = raw == null ? null : Long.parseLong(raw);
        } catch (Exception e) {
            log.warn("读取 Redis 库存失败 activity={}", activityId, e);
        }

        SeckillActivityView view = new SeckillActivityView();
        view.setId(activity.getId());
        view.setVoucherId(activity.getVoucherId());
        view.setTitle(activity.getTitle());
        view.setStockTotal(activity.getStockTotal());
        view.setDbStockRemain(activity.getStockRemain());
        view.setRedisStock(redisStock);
        view.setPerUserLimit(activity.getPerUserLimit());
        view.setBeginAt(activity.getBeginAt());
        view.setEndAt(activity.getEndAt());
        view.setStatus(activity.getStatus());

        LocalDateTime now = LocalDateTime.now(clock);
        boolean inWindow = !now.isBefore(activity.getBeginAt()) && now.isBefore(activity.getEndAt());
        view.setSelling(inWindow && (redisStock == null || redisStock > 0));
        return view;
    }

    // ---------------------------------------------------------------- 异步落库

    /**
     * 落库：数据库条件扣库存 → 插订单 → 发券。
     *
     * 任何一步失败都必须在同一个事务里回滚，并把 Redis 预扣的配额还回去；
     * 不能 catch 后当成功返回，否则 Redis 与数据库会永久性偏离。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void handleMessage(Map<String, String> message) {
        Long orderId = Long.valueOf(message.get("orderId"));
        Long activityId = Long.valueOf(message.get("activityId"));
        Long voucherId = Long.valueOf(message.get("voucherId"));
        Long userId = Long.valueOf(message.get("userId"));
        String requestId = message.get("requestId");

        // 消息重投：已成功则直接返回
        SeckillOrder existing = orderMapper.selectById(orderId);
        if (existing != null && STATUS_SUCCESS.equals(existing.getStatus())) {
            return;
        }

        LocalDateTime now = LocalDateTime.now(clock);

        // 1. 数据库条件扣减（stock_remain > 0），这是防超卖的最后一道闸门
        int deducted = activityMapper.deductStock(activityId, now);
        if (deducted == 0) {
            markFailed(orderId, activityId, voucherId, userId, requestId, "数据库库存不足");
            return;
        }

        // 2. 插入订单，唯一键 (user_id, activity_id) 兜住重复下单
        SeckillOrder order = new SeckillOrder();
        order.setId(orderId);
        order.setActivityId(activityId);
        order.setVoucherId(voucherId);
        order.setUserId(userId);
        order.setRequestId(requestId);
        order.setStatus(STATUS_SUCCESS);
        order.setRetryCount(0);
        order.setCreatedAt(now);
        order.setUpdatedAt(now);

        try {
            orderMapper.insert(order);
        } catch (DuplicateKeyException e) {
            // 同一用户已有订单：本次作废，退回数据库库存与 Redis 配额
            activityMapper.restoreStock(activityId, now);
            releaseRedisQuota(activityId, userId);
            saveIdempotent(requestId, userId, activityId, orderId, STATUS_FAILED, "重复下单已拒绝");
            log.warn("重复下单被唯一键拦截 activity={} user={} order={}", activityId, userId, orderId);
            return;
        }

        // 3. 发券（order_id 唯一，重投不会重复发放）
        UserCoupon coupon = new UserCoupon();
        coupon.setUserId(userId);
        coupon.setVoucherId(voucherId);
        coupon.setOrderId(orderId);
        coupon.setStatus("UNUSED");
        coupon.setExpireAt(now.plusDays(COUPON_VALID_DAYS));
        coupon.setCreatedAt(now);
        coupon.setUpdatedAt(now);
        userCouponMapper.insert(coupon);

        // 4. 同步幂等快照为最终状态，客户端轮询立刻可见
        saveIdempotent(requestId, userId, activityId, orderId, STATUS_SUCCESS, "抢购成功");
    }

    // ---------------------------------------------------------------- 对账

    @Override
    public void reconcileAll() {
        LocalDateTime now = LocalDateTime.now(clock);
        List<SeckillActivity> activities = activityMapper.selectPreheatable(now);
        for (SeckillActivity activity : activities) {
            Long id = activity.getId();
            int effective = orderMapper.countEffective(id);
            int expectedRemain = activity.getStockTotal() - effective;

            if (activity.getStockRemain() != expectedRemain) {
                // 数据库账本内部不平：必须告警，说明有订单与库存不在同一事务里
                log.error("【对账异常】数据库账本不平 activity={} stockTotal={} stockRemain={} 有效订单={} 期望剩余={}",
                        id, activity.getStockTotal(), activity.getStockRemain(), effective, expectedRemain);
            }

            Long redisStock = null;
            try {
                String raw = redis.opsForValue().get(props.stockKey(id));
                redisStock = raw == null ? null : Long.parseLong(raw);
            } catch (Exception e) {
                log.warn("对账时读取 Redis 失败 activity={}", id, e);
            }

            if (redisStock != null && redisStock.longValue() != activity.getStockRemain().longValue()) {
                // Redis 与数据库短暂不一致是正常的（消息在途）；
                // 若长期差异且无在途消息，说明预扣没有补偿回来
                log.warn("【对账差异】activity={} redisStock={} dbStock={} 差值={}",
                        id, redisStock, activity.getStockRemain(),
                        redisStock - activity.getStockRemain().longValue());
            }
        }
    }

    // ---------------------------------------------------------------- 内部方法

    private void acquireRate(String key, int limit) {
        long nowMillis = System.currentTimeMillis();
        Long allowed;
        try {
            allowed = redis.execute(RATE_LIMIT_SCRIPT,
                    Collections.singletonList(key),
                    String.valueOf(nowMillis), "1000", String.valueOf(limit),
                    UUID.randomUUID().toString());
        } catch (Exception e) {
            // 限流依赖 Redis：不可用时宁可快速失败，也不放洪水进数据库
            log.error("限流脚本执行失败 key={}", key, e);
            throw BusinessException.serviceUnavailable("服务繁忙，请稍后重试");
        }
        if (allowed == null || allowed == 0L) {
            throw BusinessException.tooManyRequests("操作过于频繁，请稍后重试");
        }
    }

    private SeckillActivity loadActivity(Long activityId) {
        String cacheKey = props.activityCacheKey(activityId);
        try {
            String cached = redis.opsForValue().get(cacheKey);
            if (StrUtil.isNotBlank(cached)) {
                return JSONUtil.toBean(cached, SeckillActivity.class);
            }
        } catch (Exception e) {
            // 活动缓存故障不影响正确性，退回数据库即可
            log.warn("读取活动缓存失败 activity={}", activityId, e);
        }

        SeckillActivity activity = activityMapper.selectById(activityId);
        if (activity == null) {
            throw BusinessException.notFound("活动不存在");
        }
        try {
            redis.opsForValue().set(cacheKey, JSONUtil.toJsonStr(activity),
                    props.getActivityCacheSeconds(), TimeUnit.SECONDS);
        } catch (Exception e) {
            log.warn("写入活动缓存失败 activity={}", activityId, e);
        }
        return activity;
    }

    private void markFailed(Long orderId, Long activityId, Long voucherId, Long userId,
                            String requestId, String reason) {
        SeckillOrder failed = new SeckillOrder();
        failed.setId(orderId);
        failed.setActivityId(activityId);
        failed.setVoucherId(voucherId);
        failed.setUserId(userId);
        failed.setRequestId(requestId);
        failed.setStatus(STATUS_FAILED);
        failed.setFailReason(reason);
        failed.setRetryCount(0);
        LocalDateTime now = LocalDateTime.now(clock);
        failed.setCreatedAt(now);
        failed.setUpdatedAt(now);
        try {
            orderMapper.insert(failed);
        } catch (DuplicateKeyException ignore) {
            // 该用户已有订单，失败记录无法插入，保持原记录
        }
        releaseRedisQuota(activityId, userId);
        saveIdempotent(requestId, userId, activityId, orderId, STATUS_FAILED, reason);
    }

    /**
     * 把 Redis 预扣的配额还回去：库存 +1、从已购集合移除。
     * 这两步与扣减时顺序相反，且必须成对出现，否则用户下次会被判「已购买」。
     */
    private void releaseRedisQuota(Long activityId, Long userId) {
        try {
            redis.opsForValue().increment(props.stockKey(activityId));
            redis.opsForSet().remove(props.buyerKey(activityId), String.valueOf(userId));
        } catch (Exception e) {
            log.error("回滚 Redis 配额失败 activity={} user={}", activityId, userId, e);
        }
    }

    private void saveIdempotent(String requestId, Long userId, Long activityId,
                                Long orderId, String status, String message) {
        try {
            IdempotentSnapshot snapshot =
                    new IdempotentSnapshot(orderId, status, message, userId, activityId);
            redis.opsForValue().set(props.idempotentKey(requestId),
                    JSONUtil.toJsonStr(snapshot),
                    props.getIdempotentTtlSeconds(), TimeUnit.SECONDS);
        } catch (Exception e) {
            log.warn("写入幂等快照失败 requestId={}", requestId, e);
        }
    }

    /**
     * 幂等快照：记录 requestId → 订单的映射。
     * 带上 userId，防止不同账号复用同一 requestId 时读到他人订单。
     */
    @Data
    @NoArgsConstructor
    public static class IdempotentSnapshot {
        private Long orderId;
        private String status;
        private String message;
        private Long userId;
        private Long activityId;

        public IdempotentSnapshot(Long orderId, String status, String message,
                                  Long userId, Long activityId) {
            this.orderId = orderId;
            this.status = status;
            this.message = message;
            this.userId = userId;
            this.activityId = activityId;
        }
    }
}
