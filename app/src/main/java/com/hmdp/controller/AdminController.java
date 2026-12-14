package com.hmdp.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.hmdp.dto.Result;
import com.hmdp.entity.SeckillActivity;
import com.hmdp.entity.User;
import com.hmdp.mapper.SeckillActivityMapper;
import com.hmdp.service.ISeckillService;
import com.hmdp.service.IUserService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 管理员接口（/admin/**）。
 *
 * 权限由 {@link com.hmdp.utils.AdminInterceptor} 统一把关：
 * 未登录 → 401；已登录但 role != ADMIN → 403。这里不再重复判断。
 *
 * 与 /seckill/admin/** 的区别：
 *   旧接口只在 dev profile 下存在、不校验身份，仅用于本地预调用；
 *   本控制器在所有环境可用，因此必须走角色校验。
 */
@Slf4j
@RestController
@RequestMapping("/admin")
public class AdminController {

    private final ISeckillService seckillService;
    private final SeckillActivityMapper activityMapper;
    private final IUserService userService;

    public AdminController(ISeckillService seckillService,
                           SeckillActivityMapper activityMapper,
                           IUserService userService) {
        this.seckillService = seckillService;
        this.activityMapper = activityMapper;
        this.userService = userService;
    }

    /**
     * 概览：各角色人数 + 秒杀活动数。管理员登录后的第一屏。
     */
    @GetMapping("/overview")
    public Result overview() {
        Map<String, Object> data = new LinkedHashMap<>();
        Map<String, Object> roles = new LinkedHashMap<>();
        roles.put("STUDENT", userService.count(
                new LambdaQueryWrapper<User>().eq(User::getRole, "STUDENT")));
        roles.put("WORKER", userService.count(
                new LambdaQueryWrapper<User>().eq(User::getRole, "WORKER")));
        roles.put("ADMIN", userService.count(
                new LambdaQueryWrapper<User>().eq(User::getRole, "ADMIN")));
        data.put("userCountByRole", roles);
        data.put("seckillActivityCount", activityMapper.selectCount(null));
        return Result.ok(data);
    }

    /**
     * 用户列表（最多 100 条）：用于核对角色分配是否符合预期。
     * 不返回密码字段。
     */
    @GetMapping("/users")
    public Result users() {
        List<User> users = userService.lambdaQuery()
                .orderByAsc(User::getId)
                .last("LIMIT 100")
                .list();
        // 明确剔除密码哈希，避免管理端把凭据带出去
        users.forEach(u -> u.setPassword(null));
        return Result.ok(users);
    }

    /**
     * 秒杀活动列表：活动编号、库存账本与窗口时间。
     */
    @GetMapping("/seckill/activities")
    public Result activities() {
        return Result.ok(activityMapper.selectList(null));
    }

    /**
     * 预热指定活动：把 DB 库存灌进 Redis 副本，并清空中途残留。
     * 生产上应改为定时任务 + 人工二次确认，这里保留手动入口便于演示。
     */
    @PostMapping("/seckill/activities/{activityId}/preheat")
    public Result preheat(@PathVariable Long activityId) {
        boolean ok = seckillService.preheat(activityId);
        if (!ok) {
            return Result.fail("活动不存在或预热失败");
        }
        log.info("【管理端】管理员预热秒杀活动 activity={}", activityId);
        return Result.ok("已预热活动 " + activityId);
    }
}
