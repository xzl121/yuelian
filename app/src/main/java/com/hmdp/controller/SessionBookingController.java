package com.hmdp.controller;

import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.exception.BusinessException;
import com.hmdp.service.IBookingService;
import com.hmdp.utils.UserHolder;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;

/**
 * 场次维度下的预约创建。
 * 路由前缀与 BookingController 不同，但业务都交给同一个 IBookingService，不复制实现。
 */
@RestController
@RequestMapping("/sessions")
public class SessionBookingController {

    @Resource
    private IBookingService bookingService;

    @PostMapping("/{sessionId}/bookings")
    @ResponseStatus(HttpStatus.CREATED)
    public Result book(@PathVariable("sessionId") Long sessionId) {
        // 身份只取登录上下文，不接受请求里的 userId
        UserDTO user = UserHolder.getUser();
        if (user == null) {
            throw BusinessException.unauthorized("请先登录");
        }
        return Result.ok(bookingService.book(sessionId, user.getId()));
    }
}
