package com.hmdp.controller;

import com.hmdp.dto.Result;
import com.hmdp.service.ILessonSessionService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;

/**
 * 场次查询。公开读接口，在 MvcConfig 中对 /venues/** 免登录。
 * 预约等写操作走 /sessions 与 /bookings，必须登录。
 */
@RestController
@RequestMapping("/venues")
public class LessonSessionController {

    @Resource
    private ILessonSessionService lessonSessionService;

    @GetMapping("/{venueId}/sessions")
    public Result sessions(@PathVariable("venueId") Long venueId) {
        return lessonSessionService.listByVenue(venueId);
    }
}
