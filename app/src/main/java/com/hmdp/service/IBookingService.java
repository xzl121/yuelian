package com.hmdp.service;

import com.hmdp.dto.BookingActionResult;
import com.hmdp.dto.BookingPageResponse;
import com.hmdp.dto.BookingResponse;

public interface IBookingService {

    /**
     * 首次预约：锁场次行 → 校验窗口 → 查本人记录 → 有条件加名额 → 插入预约。
     * 任意一步失败整体回滚。
     */
    BookingResponse book(Long sessionId, Long userId);

    /**
     * 我的预约分页，只按当前登录用户过滤。
     */
    BookingPageResponse listMine(Long userId, int page, int size);

    /**
     * 取消预约：仅本人、开课前、CONFIRMED 且版本匹配；成功后返还一个名额。
     * 对已取消的相同重试（version 恰为 expectedVersion+1）返回 changed=false。
     */
    BookingActionResult cancel(Long bookingId, Long userId, Integer expectedVersion);

    /**
     * 再次预约：仅本人、CANCELLED 且版本匹配、场次仍可报名且有容量。
     * 成功后恢复 CONFIRMED、占用一个名额、版本 +1。
     */
    BookingActionResult rebook(Long bookingId, Long userId, Integer expectedVersion);

    /**
     * 核销：仅该场次所属场馆的工作人员，在开课前 15 分钟至结束前执行。
     * CHECKED_IN 不改变名额占用。
     */
    BookingActionResult checkIn(Long bookingId, Long userId, Integer expectedVersion);
}
