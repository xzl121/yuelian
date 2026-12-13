package com.hmdp.utils;

/**
 * Redis key 与 TTL 常量。
 *
 * 约定：
 * 1. 所有 key 统一带 yuelian: 前缀，与旧教程数据、旧库数据隔离。
 * 2. TTL 一律以秒为单位，变量名带 _SECONDS 后缀，杜绝秒/分钟混用。
 */
public final class RedisConstants {

    private static final String PREFIX = "yuelian:";

    // 登录验证码：2 分钟有效
    public static final String LOGIN_CODE_KEY = PREFIX + "login:code:";
    public static final Long LOGIN_CODE_TTL_SECONDS = 120L;

    // 登录令牌：初始约定 30 分钟，登录写入与刷新续期必须使用同一常量与同一单位
    public static final String LOGIN_USER_KEY = PREFIX + "login:token:";
    public static final Long LOGIN_USER_TTL_SECONDS = 1800L;

    // 场馆详情缓存：空值短缓存 60 秒，正常详情 10 分钟
    public static final String CACHE_SHOP_KEY = PREFIX + "cache:shop:";
    public static final Long CACHE_NULL_TTL_SECONDS = 60L;
    public static final Long CACHE_SHOP_TTL_SECONDS = 600L;

    public static final String LOCK_SHOP_KEY = PREFIX + "lock:shop:";
    public static final Long LOCK_SHOP_TTL_SECONDS = 10L;

    public static final String SECKILL_STOCK_KEY = PREFIX + "seckill:stock:";
    public static final String BLOG_LIKED_KEY = PREFIX + "blog:liked:";
    public static final String FEED_KEY = PREFIX + "feed:";
    public static final String SHOP_GEO_KEY = PREFIX + "shop:geo:";

    private RedisConstants() {
    }
}
