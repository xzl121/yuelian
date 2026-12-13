package com.hmdp.service;

import com.hmdp.entity.LessonSession;
import com.hmdp.mapper.LessonSessionMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 事务回滚验证。
 *
 * 关键点：本测试类**没有** @Transactional。
 * 如果用测试事务包住，业务方法即便没有 @Transactional 也会「看起来」回滚，
 * 那样根本证明不了 Service 自己的事务边界。
 *
 * 注入点位于「名额已增加、预约尚未插入」之间，异常抛出后必须两样都回滚。
 */
@SpringBootTest
@ActiveProfiles("dev")
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/yuelian_test"
                + "?useSSL=false&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
})
@Import(BookingRollbackTest.FailingInjectorConfig.class)
class BookingRollbackTest {

    private static final long USER_ID = 99002L;

    @Autowired
    private IBookingService bookingService;

    @Autowired
    private LessonSessionMapper lessonSessionMapper;

    @Autowired
    private JdbcTemplate jdbc;

    private Long sessionId;

    @TestConfiguration
    static class FailingInjectorConfig {
        @Bean
        @Primary
        BookingFailureInjector failingInjector() {
            return new BookingFailureInjector() {
                @Override
                public void beforeInsert(Long sessionId, Long userId) {
                    throw new IllegalStateException("模拟预约写入失败");
                }
            };
        }
    }

    @BeforeEach
    void prepareSession() {
        LocalDateTime now = LocalDateTime.now();
        LessonSession session = new LessonSession();
        session.setVenueId(1001L);
        session.setTitle("回滚验证场次");
        session.setCapacity(5);
        session.setOccupied(0);
        session.setSignupStart(now.minusDays(1));
        session.setSignupEnd(now.plusDays(1));
        session.setStartAt(now.plusDays(2));
        session.setEndAt(now.plusDays(2).plusHours(1));
        session.setStatus("PUBLISHED");
        session.setCreatedAt(now);
        session.setUpdatedAt(now);
        // id 由数据库自增，不能用固定值：实体主键策略是 AUTO，手写的 id 会被忽略
        lessonSessionMapper.insert(session);
        sessionId = session.getId();
    }

    @AfterEach
    void cleanUp() {
        if (sessionId != null) {
            jdbc.update("DELETE FROM tb_booking WHERE session_id = ?", sessionId);
            jdbc.update("DELETE FROM tb_lesson_session WHERE id = ?", sessionId);
        }
    }

    @Test
    void insertFailureShouldRollbackBothOccupiedAndBookingRow() {
        assertThrows(IllegalStateException.class,
                () -> bookingService.book(sessionId, USER_ID));

        // 从测试事务之外观察已提交结果
        Integer occupied = jdbc.queryForObject(
                "SELECT occupied FROM tb_lesson_session WHERE id = ?", Integer.class, sessionId);
        Integer rows = jdbc.queryForObject(
                "SELECT COUNT(*) FROM tb_booking WHERE session_id = ?", Integer.class, sessionId);

        // 名额增加与预约插入属于同一个事务：插入失败后名额必须一起回滚
        assertEquals(0, occupied, "插入失败后 occupied 应回滚为 0");
        assertEquals(0, rows, "插入失败后不应留下预约记录");
    }
}
