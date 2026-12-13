package com.hmdp.utils;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.hmdp.dto.UserDTO;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.servlet.HandlerInterceptor;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.util.concurrent.TimeUnit;

import static com.hmdp.utils.RedisConstants.LOGIN_USER_KEY;
import static com.hmdp.utils.RedisConstants.LOGIN_USER_TTL_SECONDS;

/**
 * 对全部路径生效：有 token 就尝试恢复身份并续期，没有或无效则静默放行。
 *
 * 与登录写入的协议必须一致——String 类型存放 UserDTO 的 JSON，
 * 续期使用秒单位。旧实现在这里按 Hash 读取、按分钟续期，与写入方相反。
 */
public class RefreshTokenInterceptor implements HandlerInterceptor {

    private final StringRedisTemplate stringRedisTemplate;

    public RefreshTokenInterceptor(StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response,
                             Object handler) throws Exception {
        String token = request.getHeader(AuthConstants.TOKEN_HEADER);
        if (StrUtil.isBlank(token)) {
            return true;
        }

        String key = LOGIN_USER_KEY + token;
        String userJson = stringRedisTemplate.opsForValue().get(key);
        if (StrUtil.isBlank(userJson)) {
            return true;
        }

        UserDTO userDTO = JSONUtil.toBean(userJson, UserDTO.class);
        if (userDTO.getId() == null) {
            // 内容损坏时不当作已登录，也不删 key，交给过期自然清理
            return true;
        }

        UserHolder.saveUser(userDTO);
        stringRedisTemplate.expire(key, LOGIN_USER_TTL_SECONDS, TimeUnit.SECONDS);
        return true;
    }

    /**
     * 必须在这里清理：本拦截器对所有路径生效，afterCompletion 一定会执行，
     * 包括后续拦截器返回 401 而被拒绝的请求。
     */
    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) throws Exception {
        UserHolder.removeUser();
    }
}
