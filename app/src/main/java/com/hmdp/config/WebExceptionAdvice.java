package com.hmdp.config;

import com.hmdp.dto.Result;
import com.hmdp.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 统一异常出口。
 *
 * 与原实现的区别：原版把所有 RuntimeException 都当 HTTP 200 返回，
 * 前端只能靠 success 字段猜，监控也看不到真实失败率。
 * 这里保留 Result 包装（兼容旧前端），同时给出真实 HTTP 状态。
 */
@Slf4j
@RestControllerAdvice
public class WebExceptionAdvice {

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<Result> handleBusiness(BusinessException e) {
        log.warn("业务异常: status={}, message={}", e.getStatus().value(), e.getMessage());
        return ResponseEntity.status(e.getStatus()).body(Result.fail(e.getMessage()));
    }

    /**
     * 认证依赖的 Redis 不可用时返回 503，而不是放行或伪装成业务失败。
     */
    @ExceptionHandler(RedisConnectionFailureException.class)
    public ResponseEntity<Result> handleRedisUnavailable(RedisConnectionFailureException e) {
        log.error("Redis 连接失败", e);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Result.fail("服务暂不可用，请稍后重试"));
    }

    /**
     * 唯一键冲突：并发下两个请求同时通过「查无记录」检查，
     * 由数据库唯一约束兜住，归为业务冲突而不是 500。
     */
    @ExceptionHandler(DuplicateKeyException.class)
    public ResponseEntity<Result> handleDuplicate(DuplicateKeyException e) {
        log.warn("唯一键冲突: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Result.fail("请勿重复操作"));
    }

    @ExceptionHandler({MethodArgumentTypeMismatchException.class,
            HttpMessageNotReadableException.class,
            IllegalArgumentException.class})
    public ResponseEntity<Result> handleBadRequest(Exception e) {
        log.warn("请求参数不合法: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Result.fail("请求参数不合法"));
    }

    /**
     * 兜底：未预期异常保持真实 500，堆栈只进服务端日志。
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result> handleUnexpected(Exception e) {
        log.error("未处理异常", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Result.fail("服务器异常"));
    }
}
