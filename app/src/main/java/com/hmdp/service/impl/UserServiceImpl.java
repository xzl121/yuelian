package com.hmdp.service.impl;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.RandomUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.dto.LoginFormDTO;
import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.User;
import com.hmdp.mapper.UserMapper;
import com.hmdp.service.IUserService;
import com.hmdp.utils.PasswordEncoder;
import com.hmdp.utils.RedisConstants;
import com.hmdp.utils.RegexUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import javax.servlet.http.HttpSession;
import java.util.concurrent.TimeUnit;

/**
 * <p>
 * 服务实现类
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
@Service
@Slf4j
public class UserServiceImpl extends ServiceImpl<UserMapper, User> implements IUserService {

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    /**
     * 本地演示开关：为 true 时把验证码放进响应体，方便离线联调。
     * 默认 false，非本地环境不得开启。开启时也不写日志，避免凭证落盘。
     */
    @Value("${yuelian.demo.expose-code:false}")
    private boolean exposeLoginCode;

    @Override
    public Result sendCode(String phone, HttpSession session) {
        if (RegexUtils.isPhoneInvalid(phone)) {
            return Result.fail("手机号格式错误");
        }

        String code = RandomUtil.randomNumbers(6);
        stringRedisTemplate.opsForValue().set(
                RedisConstants.LOGIN_CODE_KEY + phone,
                code,
                RedisConstants.LOGIN_CODE_TTL_SECONDS,
                TimeUnit.SECONDS);

        log.debug("验证码已生成: phone={}", phone);
        if (exposeLoginCode) {
            return Result.ok(code);
        }
        return Result.ok();
    }

    @Override
    public Result login(LoginFormDTO loginForm, HttpSession session) {
        String phone = loginForm.getPhone();
        if (RegexUtils.isPhoneInvalid(phone)) {
            return Result.fail("手机号格式错误");
        }

        User user;
        String password = loginForm.getPassword();

        if (StrUtil.isNotBlank(password)) {
            // 密码登录：面向已设置密码的账号（管理员 / 演示工作人员）。
            // 没有密码的账号（验证码自助注册的学生）一律拒绝，避免空密码绕过。
            user = query().eq("phone", phone).one();
            if (user == null || StrUtil.isBlank(user.getPassword())
                    || !PasswordEncoder.matches(user.getPassword(), password)) {
                return Result.fail("手机号或密码错误");
            }
        } else {
            // 验证码登录：演示模式，验证码由 /user/code 直接返回
            String cacheCode = stringRedisTemplate.opsForValue()
                    .get(RedisConstants.LOGIN_CODE_KEY + phone);
            String code = loginForm.getCode();
            if (cacheCode == null || !cacheCode.equals(code)) {
                return Result.fail("验证码错误");
            }
            user = query().eq("phone", phone).one();
            if (user == null) {
                user = createUserWithPhone(phone);
            }
            // 验证码一次性使用，登录成功后删除
            stringRedisTemplate.delete(RedisConstants.LOGIN_CODE_KEY + phone);
        }

        // token 使用无横线 UUID，与旧数据的 token 形态保持一致
        String token = IdUtil.fastSimpleUUID();
        UserDTO userDTO = BeanUtil.copyProperties(user, UserDTO.class);
        stringRedisTemplate.opsForValue().set(
                RedisConstants.LOGIN_USER_KEY + token,
                JSONUtil.toJsonStr(userDTO),
                RedisConstants.LOGIN_USER_TTL_SECONDS,
                TimeUnit.SECONDS);
        return Result.ok(token);
    }

    @Override
    public Result logout(String token) {
        if (StrUtil.isBlank(token)) {
            // 没有 token 视为已退出，不报错
            return Result.ok();
        }
        stringRedisTemplate.delete(RedisConstants.LOGIN_USER_KEY + token);
        return Result.ok();
    }

    private User createUserWithPhone(String phone) {
        User user = new User();
        user.setPhone(phone);
        user.setNickName("user_" + RandomUtil.randomString(10));
        save(user);
        return user;
    }
}
