package com.hmdp.service;

/**
 * 预约写入前的钩子，默认实现为空。
 *
 * 存在的唯一目的是让测试能在「事务已开启、名额已增加、预约尚未插入」的位置
 * 注入运行时异常，从而验证 occupied 与预约记录会一起回滚。
 * 生产环境使用默认空实现，不产生任何行为。
 */
public interface BookingFailureInjector {

    void beforeInsert(Long sessionId, Long userId);
}
