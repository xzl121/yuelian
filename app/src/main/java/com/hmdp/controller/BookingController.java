package com.hmdp.controller;

import com.hmdp.dto.BookingActionResult;
import com.hmdp.dto.BookingVersionRequest;
import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.exception.BusinessException;
import com.hmdp.service.IBookingService;
import com.hmdp.utils.UserHolder;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;

/**
 * 预约维度的操作：本人查询、取消、再次预约、核销。
 *
 * 成功分两种响应：
 *   - 有状态变化：200 + Result（含新 version，客户端据此继续操作）
 *   - 无状态变化的重复请求：204 无 body（前端不能按有 JSON 处理）
 */
@RestController
@RequestMapping("/bookings")
public class BookingController {

    @Resource
    private IBookingService bookingService;

    @GetMapping("/me")
    public Result mine(@RequestParam(value = "page", defaultValue = "1") int page,
                       @RequestParam(value = "size", defaultValue = "10") int size) {
        return Result.ok(bookingService.listMine(currentUserId(), page, size));
    }

    @PostMapping("/{bookingId}/cancel")
    public ResponseEntity<?> cancel(@PathVariable("bookingId") Long bookingId,
                                    @RequestBody BookingVersionRequest request) {
        BookingActionResult result = bookingService.cancel(
                bookingId, currentUserId(), request.getExpectedVersion());
        return respond(result);
    }

    @PostMapping("/{bookingId}/rebook")
    public ResponseEntity<?> rebook(@PathVariable("bookingId") Long bookingId,
                                    @RequestBody BookingVersionRequest request) {
        BookingActionResult result = bookingService.rebook(
                bookingId, currentUserId(), request.getExpectedVersion());
        return respond(result);
    }

    @PostMapping("/{bookingId}/check-in")
    public ResponseEntity<?> checkIn(@PathVariable("bookingId") Long bookingId,
                                     @RequestBody BookingVersionRequest request) {
        BookingActionResult result = bookingService.checkIn(
                bookingId, currentUserId(), request.getExpectedVersion());
        return respond(result);
    }

    private Long currentUserId() {
        UserDTO user = UserHolder.getUser();
        if (user == null) {
            throw BusinessException.unauthorized("请先登录");
        }
        return user.getId();
    }

    private ResponseEntity<?> respond(BookingActionResult action) {
        if (!action.isChanged()) {
            return ResponseEntity.noContent().build();
        }
        return ResponseEntity.ok(Result.ok(action.getBooking()));
    }
}
