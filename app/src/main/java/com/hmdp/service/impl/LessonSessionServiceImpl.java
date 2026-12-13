package com.hmdp.service.impl;

import com.hmdp.dto.LessonSessionResponse;
import com.hmdp.dto.Result;
import com.hmdp.entity.LessonSession;
import com.hmdp.exception.BusinessException;
import com.hmdp.mapper.LessonSessionMapper;
import com.hmdp.service.ILessonSessionService;
import com.hmdp.service.IShopService;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Service
public class LessonSessionServiceImpl implements ILessonSessionService {

    /** 单场馆一次最多返回的场次数，避免无限拉全表 */
    private static final int MAX_SESSIONS_PER_VENUE = 50;

    private static final String STATUS_PUBLISHED = "PUBLISHED";

    private final LessonSessionMapper lessonSessionMapper;
    private final IShopService shopService;
    private final Clock clock;

    public LessonSessionServiceImpl(LessonSessionMapper lessonSessionMapper,
                                    IShopService shopService,
                                    Clock clock) {
        this.lessonSessionMapper = lessonSessionMapper;
        this.shopService = shopService;
        this.clock = clock;
    }

    @Override
    public Result listByVenue(Long venueId) {
        if (venueId == null || venueId <= 0) {
            throw BusinessException.badRequest("场馆编号不合法");
        }
        if (shopService.getById(venueId) == null) {
            throw BusinessException.notFound("场馆不存在");
        }

        LocalDateTime now = LocalDateTime.now(clock);
        List<LessonSession> sessions =
                lessonSessionMapper.selectByVenue(venueId, now, MAX_SESSIONS_PER_VENUE);

        List<LessonSessionResponse> result = new ArrayList<>(sessions.size());
        for (LessonSession session : sessions) {
            result.add(toResponse(session, now));
        }
        return Result.ok(result);
    }

    private LessonSessionResponse toResponse(LessonSession session, LocalDateTime now) {
        LessonSessionResponse dto = new LessonSessionResponse();
        dto.setId(session.getId());
        dto.setVenueId(session.getVenueId());
        dto.setTitle(session.getTitle());
        dto.setCapacity(session.getCapacity());
        dto.setOccupied(session.getOccupied());

        int remaining = Math.max(0, session.getCapacity() - session.getOccupied());
        dto.setRemaining(remaining);

        dto.setSignupStart(session.getSignupStart());
        dto.setSignupEnd(session.getSignupEnd());
        dto.setStartAt(session.getStartAt());
        dto.setEndAt(session.getEndAt());
        dto.setStatus(session.getStatus());
        dto.setBookable(isBookable(session, now, remaining));
        return dto;
    }

    /**
     * 可预约 = 已发布 + 仍有名额 + 当前处于 [signup_start, signup_end) 区间。
     * 右端开区间：截止时刻起不再接受新预约。
     */
    private boolean isBookable(LessonSession session, LocalDateTime now, int remaining) {
        return STATUS_PUBLISHED.equals(session.getStatus())
                && remaining > 0
                && !now.isBefore(session.getSignupStart())
                && now.isBefore(session.getSignupEnd());
    }
}
