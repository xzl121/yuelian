package com.hmdp.dto;

/**
 * 写操作结果。
 *
 * changed=false 表示这是一次「无状态变化的重复请求」：
 * 例如对已取消的预约重复取消、对已核销的预约重复核销，
 * 且 version 恰好是 expectedVersion+1。
 * 这种情况返回 204，避免客户端把成功重试当成新的状态变化。
 */
public class BookingActionResult {

    private final BookingResponse booking;

    private final boolean changed;

    public BookingActionResult(BookingResponse booking, boolean changed) {
        this.booking = booking;
        this.changed = changed;
    }

    public BookingResponse getBooking() {
        return booking;
    }

    public boolean isChanged() {
        return changed;
    }
}
