package com.hmdp.service;

import com.hmdp.dto.Result;

public interface ILessonSessionService {

    /**
     * 查询指定场馆的场次列表（已发布、未结束），含实时剩余名额。
     * 场馆不存在时抛 404，而不是返回空列表。
     */
    Result listByVenue(Long venueId);
}
