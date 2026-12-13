package com.hmdp.controller;

import com.hmdp.dto.Result;
import com.hmdp.service.ISeckillService;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;

/**
 * 秒杀管理接口，仅本地 dev 环境启用。
 * 生产环境通过运维脚本或配置中心触发预热，不暴露公网写接口。
 */
@RestController
@RequestMapping("/seckill/admin")
@Profile("dev")
public class SeckillAdminController {

    @Resource
    private ISeckillService seckillService;

    @PostMapping("/activities/{activityId}/preheat")
    public Result preheat(@PathVariable("activityId") Long activityId) {
        boolean firstTime = seckillService.preheat(activityId);
        return Result.ok(firstTime ? "首次预热完成" : "已预热过，保留现有库存");
    }
}
