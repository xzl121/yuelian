package com.hmdp.controller;

import com.hmdp.dto.Result;
import com.hmdp.dto.SeckillRequest;
import com.hmdp.dto.UserDTO;
import com.hmdp.exception.BusinessException;
import com.hmdp.service.ISeckillService;
import com.hmdp.utils.UserHolder;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;

/**
 * 秒杀接口。
 *
 * 三分工：
 * - 活动详情：公开只读
 * - 抢券：需登录，返回 202 语义的「已受理」结果
 * - 查订单：需登录，只能查自己的
 */
@RestController
@RequestMapping("/seckill")
public class SeckillController {

    @Resource
    private ISeckillService seckillService;

    @GetMapping("/activities/{activityId}")
    public Result activity(@PathVariable("activityId") Long activityId) {
        return Result.ok(seckillService.activityDetail(activityId));
    }

    @PostMapping("/{activityId}/orders")
    @ResponseStatus(HttpStatus.CREATED)
    public Result submit(@PathVariable("activityId") Long activityId,
                         @RequestBody SeckillRequest request) {
        UserDTO user = UserHolder.getUser();
        if (user == null) {
            throw BusinessException.unauthorized("请先登录");
        }
        return Result.ok(seckillService.submit(activityId, user.getId(), request.getRequestId()));
    }

    @GetMapping("/orders/{orderId}")
    public Result order(@PathVariable("orderId") Long orderId) {
        UserDTO user = UserHolder.getUser();
        if (user == null) {
            throw BusinessException.unauthorized("请先登录");
        }
        return Result.ok(seckillService.queryOrder(orderId, user.getId()));
    }
}
