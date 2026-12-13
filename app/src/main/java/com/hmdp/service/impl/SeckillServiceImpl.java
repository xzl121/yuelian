package com.hmdp.service.impl;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.hmdp.config.SeckillProperties;
import com.hmdp.dto.SeckillActivityView;
import com.hmdp.dto.SeckillOrderView;
import com.hmdp.dto.SeckillSubmitResponse;
import com.hmdp.dto.StockSnapshot;
import com.hmdp.entity.SeckillActivity;
import com.hmdp.entity.SeckillOrder;
import com.hmdp.entity.UserCoupon;
import com.hmdp.exception.BusinessException;
import com.hmdp.mapper.SeckillActivityMapper;
import com.hmdp.mapper.SeckillOrderMapper;
import com.hmdp.mapper.UserCouponMapper;
import com.hmdp.service.ISeckillService;
import com.hmdp.service.SeckillStockReplica;
import com.hmdp.service.mq.SeckillOrderPublisher;
import com.hmdp.service.ratelimit.SeckillRateLimiter;
import com.hmdp.utils.RedisIdWorker;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Arrays;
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

    /** 演示用：用户券有效期 */
    private static final int COUPON_VALID_DAYS = 30;

    /**
     * 记录每个活动「副本与数据库不一致」的连续次数。
     * 只有连续多次不一致、且确认没有在途消息时才允许强制对齐，避免瞬时误判。
     */
    private final java.util.concurrent.ConcurrentHashMap<Long, Integer> mismatchCounter =
            new java.util.concurrent.ConcurrentHashMap<>();

    private final SeckillActivityMapper activityMapper;
    private final SeckillOrderMapper orderMapper;
    private final UserCouponMapper userCouponMapper;
    private final StringRedisTemplate redis;
    private final SeckillStockReplica stockReplica;
    private final SeckillRateLimiter rateLimiter;
    private final SeckillOrderPublisher publisher;
    private final org.redisson.api.RedissonClient redisson;
    private final org.springframework.beans.factory.ObjectProvider<com.hmdp.service.mq.SeckillMetricProducer> metricProducerProvider;
    private final org.springframework.beans.factory.ObjectProvider<com.hmdp.service.mq.SeckillEventProducer> eventProducerProvider;
    private final RedisIdWorker idWorker;
    private final SeckillProperties props;
    private final Clock clock;

    public SeckillServiceImpl(SeckillActivityMapper activityMapper,
                              SeckillOrderMapper orderMapper,
                              UserCouponMapper userCouponMapper,
                              StringRedisTemplate redis,
                              SeckillStockReplica stockReplica,
                              SeckillRateLimiter rateLimiter,
                              SeckillOrderPublisher publisher,
                              org.redisson.api.RedissonClient redisson,
                              org.springframework.beans.factory.ObjectProvider<com.hmdp.service.mq.SeckillMetricProducer> metricProducerProvider,
                              org.springframework.beans.factory.ObjectProvider<com.hmdp.service.mq.SeckillEventProducer> eventProducerProvider,
                              RedisIdWorker idWorker,
                              SeckillProperties props,
                              Clock clock) {
        this.activityMapper = activityMapper;
        this.orderMapper = orderMapper;
        this.userCouponMapper = userCouponMapper;
        this.redis = redis;
        this.stockReplica = stockReplica;
        this.rateLimiter = rateLimiter;
        this.publisher = publisher;
        this.redisson = redisson;
        this.metricProducerProvider = metricProducerProvider;
        this.eventProducerProvider = eventProducerProvider;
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
     * 库存副本写入用 Lua 的 TYPE 判断：副本已是 Hash 就绝不覆盖。
     * 重启后如果用数据库的旧值覆盖 Redis 已扣减的余量，会出现「Redis 比数据库多卖」。
     */
    @Override
    public boolean preheat(Long activityId) {
        SeckillActivity activity = activityMapper.selectById(activityId);
        if (activity == null) {
            throw BusinessException.notFound("活动不存在");
        }
        boolean firstTime = stockReplica.init(activityId,
                activity.getStockTotal(), activity.getStockRemain());
        if (!firstTime) {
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
        acquireRate("user:" + userId, props.getUserQps());
        acquireRate("global", props.getGlobalQps());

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

        // 4. 库存副本原子预扣 + 一人一单（同步阶段唯一的库存写操作）
        long result = stockReplica.deduct(activityId, userId);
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
            // 投递由 SeckillOrderPublisher 的实现决定：Redis List 或 RabbitMQ
            publisher.publish(message);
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

        // 旁路：埋点（Kafka 未启用时为空操作）
        recordMetric(userId, activityId, "ACCEPTED", null);
        return response;
    }

    @Override
    public void rollbackQuota(Long activityId, Long userId) {
        if (activityId == null || userId == null) {
            return;
        }
        releaseRedisQuota(activityId, userId);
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
        StockSnapshot snapshot;
        try {
            snapshot = stockReplica.snapshot(activityId);
        } catch (Exception e) {
            log.warn("读取库存副本失败 activity={}", activityId, e);
            snapshot = new StockSnapshot();
            snapshot.setPresent(false);
        }

        SeckillActivityView view = new SeckillActivityView();
        view.setId(activity.getId());
        view.setVoucherId(activity.getVoucherId());
        view.setTitle(activity.getTitle());
        view.setStockTotal(activity.getStockTotal());
        view.setDbStockRemain(activity.getStockRemain());
        view.setRedisStock(snapshot.isPresent() && snapshot.getRemain() != null
                ? snapshot.getRemain().longValue() : null);
        view.setPerUserLimit(activity.getPerUserLimit());
        view.setBeginAt(activity.getBeginAt());
        view.setEndAt(activity.getEndAt());
        view.setStatus(activity.getStatus());

        LocalDateTime now = LocalDateTime.now(clock);
        boolean inWindow = !now.isBefore(activity.getBeginAt()) && now.isBefore(activity.getEndAt());
        view.setSelling(inWindow && (!snapshot.isPresent()
                || snapshot.getRemain() == null || snapshot.getRemain() > 0));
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

        // 4. 副本确认：sold+1（remain 已在预扣阶段减过，这里不动）
        stockReplica.confirm(activityId);

        // 5. 同步幂等快照为最终状态，客户端轮询立刻可见
        saveIdempotent(requestId, userId, activityId, orderId, STATUS_SUCCESS, "抢购成功");

        // 5.1 写「已提交」标记：RocketMQ 事务回查时据此判定 COMMIT
        try {
            redis.opsForValue().set("yuelian:seckill:order:committed:" + orderId, "1", 1, java.util.concurrent.TimeUnit.HOURS);
        } catch (Exception e) {
            log.warn("写已提交标记失败 orderId={}", orderId, e);
        }

        // 6. 旁路：事务消息通知下游（RocketMQ 未启用时为空操作）
        publishOrderEvent(order);
    }

    // ---------------------------------------------------------------- 对账

    /**
     * 三层对账。
     *
     * 第一层  数据库自洽：stock_total - 有效订单 == stock_remain
     *         不平说明订单与库存不在同一事务里，属于严重缺陷，只告警。
     *
     * 第二层  副本自洽：total == remain + sold + 在途消息数
     *         在途数按 activityId 精确统计（待处理 + 处理中 + 延迟重试）。
     *
     * 第三层  副本对齐：remain + 在途 == 数据库 stock_remain
     *         不等先告警；只有在「该活动无在途消息」且「连续多次不一致」时才
     *         以数据库为准强制对齐，避免把瞬时状态当成泄漏修掉。
     */
    @Override
    public void reconcileAll() {
        LocalDateTime now = LocalDateTime.now(clock);
        List<SeckillActivity> activities = activityMapper.selectPreheatable(now);
        Map<Long, Long> inFlight = countInFlightByActivity();

        for (SeckillActivity activity : activities) {
            Long id = activity.getId();
            long pending = inFlight.getOrDefault(id, 0L);

            // ---- 第一层：数据库账本自洽 ----
            int effective = orderMapper.countEffective(id);
            int expectedDbRemain = activity.getStockTotal() - effective;
            if (activity.getStockRemain() != expectedDbRemain) {
                log.error("【对账异常】数据库账本不平 activity={} stockTotal={} stockRemain={} 有效订单={} 期望剩余={}",
                        id, activity.getStockTotal(), activity.getStockRemain(), effective, expectedDbRemain);
            }

            // ---- 第二层：副本内部自洽 ----
            StockSnapshot snapshot;
            try {
                snapshot = stockReplica.snapshot(id);
            } catch (Exception e) {
                log.warn("对账读取副本失败 activity={}", id, e);
                continue;
            }
            if (!snapshot.isPresent()) {
                log.warn("【对账差异】活动 {} 未预热副本", id);
                continue;
            }

            int total = snapshot.getTotal() == null ? 0 : snapshot.getTotal();
            int remain = snapshot.getRemain() == null ? 0 : snapshot.getRemain();
            int sold = snapshot.getSold() == null ? 0 : snapshot.getSold();

            if (total != remain + sold + pending) {
                log.error("【对账异常】副本内部不平 activity={} total={} remain={} sold={} 在途={}",
                        id, total, remain, sold, pending);
            }

            // ---- 第三层：副本与数据库对齐 ----
            long expectedReplicaRemain = activity.getStockRemain() - pending;
            if (remain == expectedReplicaRemain) {
                mismatchCounter.remove(id);
                continue;
            }

            int consecutive = mismatchCounter.merge(id, 1, Integer::sum);
            log.warn("【对账差异】activity={} 副本remain={} 期望={} 在途={} 连续不一致{}次",
                    id, remain, expectedReplicaRemain, pending, consecutive);

            if (pending == 0 && consecutive >= props.getReconcileConfirmTimes()) {
                // 没有任何在途消息却持续不等，说明有预扣泄漏；以数据库为准修正副本
                forceSyncWithLock(id, activity.getStockRemain());
                mismatchCounter.remove(id);
            }
        }
    }

    /**
     * 按活动统计在途消息数（待处理 + 处理中 + 延迟重试）。
     * 队列通常很短，直接全量扫描换取精确度，比在消息里维护计数更可靠。
     */
    private Map<Long, Long> countInFlightByActivity() {
        Map<Long, Long> result = new HashMap<>();
        try {
            List<String> queue = redis.opsForList().range(props.queueKey(), 0, -1);
            if (queue != null) {
                for (String payload : queue) {
                    accumulate(result, payload);
                }
            }
            List<String> processing = redis.opsForList().range(props.processingKey(), 0, -1);
            if (processing != null) {
                for (String payload : processing) {
                    accumulate(result, payload);
                }
            }
            java.util.Set<String> retry = redis.opsForZSet().range(props.retryKey(), 0, -1);
            if (retry != null) {
                for (String payload : retry) {
                    accumulate(result, payload);
                }
            }
        } catch (Exception e) {
            log.warn("统计在途消息失败", e);
        }
        return result;
    }

    private void accumulate(Map<Long, Long> counter, String payload) {
        try {
            Long activityId = JSONUtil.parseObj(payload).getLong("activityId");
            if (activityId != null) {
                counter.merge(activityId, 1L, Long::sum);
            }
        } catch (Exception e) {
            // 格式损坏的消息无法归类，忽略；它会在消费者侧进入死信流程
        }
    }

    // ---------------------------------------------------------------- 内部方法

    private void acquireRate(String key, int limit) {
        // 具体算法由 SeckillRateLimiter 的实现决定（滑动窗口 or 令牌桶）
        if (!rateLimiter.tryAcquire(key, limit, 1L)) {
            throw BusinessException.tooManyRequests("操作过于频繁，请稍后重试");
        }
    }

    /**
     * 旁路埋点：Kafka 未启用时 ObjectProvider 拿不到 bean，直接跳过。
     * 埋点失败绝不影响抢券主流程。
     */
    private void recordMetric(Long userId, Long activityId, String result, String reason) {
        com.hmdp.service.mq.SeckillMetricProducer producer = metricProducerProvider.getIfAvailable();
        if (producer == null) {
            return;
        }
        try {
            producer.record(userId, activityId, result, reason);
        } catch (Exception e) {
            log.warn("埋点失败（忽略）userId={} activity={}", userId, activityId, e);
        }
    }

    /**
     * 旁路事件：RocketMQ 未启用时跳过。
     * 订单已落库，事件发不出去也不影响业务，由对账兜底。
     */
    private void publishOrderEvent(SeckillOrder order) {
        com.hmdp.service.mq.SeckillEventProducer producer = eventProducerProvider.getIfAvailable();
        if (producer == null) {
            return;
        }
        try {
            producer.sendOrderCompleted(order.getId(), order.getUserId(),
                    order.getActivityId(), order.getVoucherId());
        } catch (Exception e) {
            log.warn("订单事件发送失败（忽略）orderId={}", order.getId(), e);
        }
    }

    /**
     * 强制对齐副本前先拿分布式锁。
     *
     * 多实例部署时对账任务会同时运行，不加锁可能出现两个实例同时补偿，
     * 把副本来回改写。RLock 的看门狗机制保证持有期间锁不会意外过期。
     */
    private void forceSyncWithLock(Long activityId, int dbRemain) {
        org.redisson.api.RLock lock = redisson.getLock("yuelian:lock:reconcile:" + activityId);
        boolean locked = false;
        try {
            // 等待 0 秒：拿不到就说明别的实例正在处理，本次直接跳过
            locked = lock.tryLock(0, 10, java.util.concurrent.TimeUnit.SECONDS);
            if (!locked) {
                log.warn("【对账补偿】跳过：另一个实例正在处理 activity={}", activityId);
                return;
            }
            stockReplica.forceSync(activityId, dbRemain);
            log.warn("【对账补偿】activity={} 副本已对齐到数据库 remain={}", activityId, dbRemain);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (locked) {
                lock.unlock();
            }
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
     * 把库存副本预扣的配额还回去。
     * 回滚脚本用 SREM 的返回值做幂等闸门：重复回滚不会把库存虚增。
     */
    private void releaseRedisQuota(Long activityId, Long userId) {
        try {
            stockReplica.rollback(activityId, userId);
        } catch (Exception e) {
            log.error("回滚库存副本失败 activity={} user={}", activityId, userId, e);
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
