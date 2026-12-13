package com.hmdp.service.impl;

import com.hmdp.dto.BookingActionResult;
import com.hmdp.dto.BookingPageResponse;
import com.hmdp.dto.BookingResponse;
import com.hmdp.entity.Booking;
import com.hmdp.entity.LessonSession;
import com.hmdp.exception.BusinessException;
import com.hmdp.mapper.BookingMapper;
import com.hmdp.mapper.LessonSessionMapper;
import com.hmdp.mapper.VenueStaffMapper;
import com.hmdp.service.BookingFailureInjector;
import com.hmdp.service.IBookingService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Service
public class BookingServiceImpl implements IBookingService {

    private static final String STATUS_CONFIRMED = "CONFIRMED";
    private static final String STATUS_CANCELLED = "CANCELLED";
    private static final String STATUS_CHECKED_IN = "CHECKED_IN";
    private static final String SESSION_PUBLISHED = "PUBLISHED";

    private static final int MAX_PAGE_SIZE = 50;
    /** 核销窗口：开课前 15 分钟开放 */
    private static final int CHECKIN_EARLY_MINUTES = 15;

    private final LessonSessionMapper lessonSessionMapper;
    private final BookingMapper bookingMapper;
    private final VenueStaffMapper venueStaffMapper;
    private final BookingFailureInjector failureInjector;
    private final Clock clock;

    public BookingServiceImpl(LessonSessionMapper lessonSessionMapper,
                              BookingMapper bookingMapper,
                              VenueStaffMapper venueStaffMapper,
                              BookingFailureInjector failureInjector,
                              Clock clock) {
        this.lessonSessionMapper = lessonSessionMapper;
        this.bookingMapper = bookingMapper;
        this.venueStaffMapper = venueStaffMapper;
        this.failureInjector = failureInjector;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 首次预约

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BookingResponse book(Long sessionId, Long userId) {
        if (sessionId == null || sessionId <= 0) {
            throw BusinessException.badRequest("场次编号不合法");
        }
        if (userId == null) {
            throw BusinessException.unauthorized("请先登录");
        }

        LocalDateTime now = LocalDateTime.now(clock);

        // 1. 锁定场次行（所有写路径统一先锁场次）
        LessonSession session = lessonSessionMapper.selectForUpdate(sessionId);
        if (session == null) {
            throw BusinessException.notFound("场次不存在");
        }

        // 2. 发布状态与报名窗口（右端开区间）
        requireSignupWindowOpen(session, now);

        // 3. 本人已有逻辑记录则拒绝首次创建
        Booking existing = bookingMapper.selectBySessionAndUser(sessionId, userId);
        if (existing != null) {
            throw BusinessException.conflict("已预约过该场次，再次预约请使用重约接口");
        }

        // 4. 有条件占用名额
        if (lessonSessionMapper.tryOccupy(sessionId, now) == 0) {
            throw BusinessException.conflict("名额已满");
        }

        // 测试注入点：默认空实现；注入异常时下列插入不会执行，整个事务回滚
        failureInjector.beforeInsert(sessionId, userId);

        // 5. 插入预约，唯一键兜底
        Booking booking = new Booking();
        booking.setSessionId(sessionId);
        booking.setUserId(userId);
        booking.setStatus(STATUS_CONFIRMED);
        booking.setVersion(0);
        booking.setCreatedAt(now);
        booking.setUpdatedAt(now);
        bookingMapper.insert(booking);

        return toResponse(booking);
    }

    // ---------------------------------------------------------------- 我的预约

    @Override
    public BookingPageResponse listMine(Long userId, int page, int size) {
        if (userId == null) {
            throw BusinessException.unauthorized("请先登录");
        }
        if (page < 1 || size < 1 || size > MAX_PAGE_SIZE) {
            throw BusinessException.badRequest("分页参数不合法：page>=1，size 取 1~" + MAX_PAGE_SIZE);
        }

        long offset = (long) (page - 1) * size;
        long total = bookingMapper.countByUser(userId);
        List<Booking> rows = bookingMapper.selectByUser(userId, offset, size);

        List<BookingResponse> items = new ArrayList<>(rows.size());
        for (Booking row : rows) {
            items.add(toResponse(row));
        }

        BookingPageResponse response = new BookingPageResponse();
        response.setTotal(total);
        response.setPage(page);
        response.setSize(size);
        response.setItems(items);
        return response;
    }

    // ---------------------------------------------------------------- 取消

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BookingActionResult cancel(Long bookingId, Long userId, Integer expectedVersion) {
        Booking snapshot = loadOwnedSnapshot(bookingId, userId, expectedVersion);

        LessonSession session = lockSession(snapshot.getSessionId());
        Booking booking = bookingMapper.selectForUpdate(bookingId);

        LocalDateTime now = LocalDateTime.now(clock);

        // 无状态变化的重复取消：已取消且版本恰好推进了一步
        if (STATUS_CANCELLED.equals(booking.getStatus())
                && booking.getVersion() == expectedVersion + 1) {
            return new BookingActionResult(toResponse(booking), false);
        }

        if (!STATUS_CONFIRMED.equals(booking.getStatus())) {
            throw BusinessException.conflict("当前预约状态不能取消");
        }
        if (!now.isBefore(session.getStartAt())) {
            throw BusinessException.conflict("课程已开始，不能取消");
        }
        requireVersion(booking, expectedVersion);

        booking.setStatus(STATUS_CANCELLED);
        booking.setVersion(expectedVersion + 1);
        booking.setUpdatedAt(now);
        bookingMapper.updateById(booking);

        // 返还一个名额；occupied > 0 由 SQL 保证
        if (lessonSessionMapper.release(session.getId(), now) == 0) {
            throw BusinessException.conflict("名额状态异常，请刷新后重试");
        }

        return new BookingActionResult(toResponse(booking), true);
    }

    // ---------------------------------------------------------------- 再次预约

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BookingActionResult rebook(Long bookingId, Long userId, Integer expectedVersion) {
        Booking snapshot = loadOwnedSnapshot(bookingId, userId, expectedVersion);

        LessonSession session = lockSession(snapshot.getSessionId());
        Booking booking = bookingMapper.selectForUpdate(bookingId);

        LocalDateTime now = LocalDateTime.now(clock);

        // 同一重试：已恢复 CONFIRMED 且版本恰好推进一步
        if (STATUS_CONFIRMED.equals(booking.getStatus())
                && booking.getVersion() == expectedVersion + 1) {
            return new BookingActionResult(toResponse(booking), false);
        }

        if (!STATUS_CANCELLED.equals(booking.getStatus())) {
            throw BusinessException.conflict("只有已取消的预约才能再次预约");
        }
        requireVersion(booking, expectedVersion);

        // 再次预约与首次预约共用同一套资格规则
        requireSignupWindowOpen(session, now);

        if (lessonSessionMapper.tryOccupy(session.getId(), now) == 0) {
            throw BusinessException.conflict("名额已满");
        }

        booking.setStatus(STATUS_CONFIRMED);
        booking.setVersion(expectedVersion + 1);
        booking.setUpdatedAt(now);
        bookingMapper.updateById(booking);

        return new BookingActionResult(toResponse(booking), true);
    }

    // ---------------------------------------------------------------- 核销

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BookingActionResult checkIn(Long bookingId, Long staffUserId, Integer expectedVersion) {
        if (bookingId == null || bookingId <= 0) {
            throw BusinessException.badRequest("预约编号不合法");
        }
        if (staffUserId == null) {
            throw BusinessException.unauthorized("请先登录");
        }
        if (expectedVersion == null || expectedVersion < 0) {
            throw BusinessException.badRequest("expectedVersion 必须是非负整数");
        }

        Booking snapshot = bookingMapper.selectById(bookingId);
        if (snapshot == null) {
            throw BusinessException.notFound("预约不存在");
        }

        LessonSession session = lockSession(snapshot.getSessionId());

        // 权限按具体场馆判断：必须是该场次所属场馆的工作人员
        if (venueStaffMapper.countByUserAndVenue(staffUserId, session.getVenueId()) == 0) {
            throw BusinessException.forbidden("只有该场馆的工作人员才能核销");
        }

        Booking booking = bookingMapper.selectForUpdate(bookingId);

        LocalDateTime now = LocalDateTime.now(clock);

        // 无状态变化的重复核销
        if (STATUS_CHECKED_IN.equals(booking.getStatus())
                && booking.getVersion() == expectedVersion + 1) {
            return new BookingActionResult(toResponse(booking), false);
        }

        if (!STATUS_CONFIRMED.equals(booking.getStatus())) {
            throw BusinessException.conflict("当前预约状态不能核销");
        }
        requireVersion(booking, expectedVersion);

        LocalDateTime windowStart = session.getStartAt().minusMinutes(CHECKIN_EARLY_MINUTES);
        if (now.isBefore(windowStart)) {
            throw BusinessException.conflict("核销尚未开放，开课前 " + CHECKIN_EARLY_MINUTES + " 分钟开始");
        }
        if (!now.isBefore(session.getEndAt())) {
            throw BusinessException.conflict("课程已结束，不能核销");
        }

        booking.setStatus(STATUS_CHECKED_IN);
        booking.setVersion(expectedVersion + 1);
        booking.setUpdatedAt(now);
        bookingMapper.updateById(booking);

        // 核销不释放名额
        return new BookingActionResult(toResponse(booking), true);
    }

    // ---------------------------------------------------------------- 内部方法

    /**
     * 取本人预约的快照并校验归属。
     * 不是本人的预约按「不存在」处理，避免用状态码枚举他人的预约编号。
     */
    private Booking loadOwnedSnapshot(Long bookingId, Long userId, Integer expectedVersion) {
        if (bookingId == null || bookingId <= 0) {
            throw BusinessException.badRequest("预约编号不合法");
        }
        if (userId == null) {
            throw BusinessException.unauthorized("请先登录");
        }
        if (expectedVersion == null || expectedVersion < 0) {
            throw BusinessException.badRequest("expectedVersion 必须是非负整数");
        }

        Booking snapshot = bookingMapper.selectById(bookingId);
        if (snapshot == null || !userId.equals(snapshot.getUserId())) {
            throw BusinessException.notFound("预约不存在");
        }
        return snapshot;
    }

    /**
     * 统一加锁顺序的第一步：锁场次行。
     * 取消、重约、核销都必须走这里，避免与预约路径反向加锁。
     */
    private LessonSession lockSession(Long sessionId) {
        LessonSession session = lessonSessionMapper.selectForUpdate(sessionId);
        if (session == null) {
            throw BusinessException.notFound("场次不存在");
        }
        return session;
    }

    private void requireSignupWindowOpen(LessonSession session, LocalDateTime now) {
        if (!SESSION_PUBLISHED.equals(session.getStatus())) {
            throw BusinessException.conflict("场次未开放报名");
        }
        if (now.isBefore(session.getSignupStart())) {
            throw BusinessException.conflict("报名尚未开始");
        }
        if (!now.isBefore(session.getSignupEnd())) {
            throw BusinessException.conflict("报名已截止");
        }
    }

    private void requireVersion(Booking booking, Integer expectedVersion) {
        if (booking.getVersion() == null || !booking.getVersion().equals(expectedVersion)) {
            throw BusinessException.conflict("预约已被修改，请刷新后重试");
        }
    }

    private BookingResponse toResponse(Booking booking) {
        BookingResponse dto = new BookingResponse();
        dto.setId(booking.getId());
        dto.setSessionId(booking.getSessionId());
        dto.setStatus(booking.getStatus());
        dto.setVersion(booking.getVersion());
        dto.setCreatedAt(booking.getCreatedAt());
        dto.setUpdatedAt(booking.getUpdatedAt());
        return dto;
    }
}
