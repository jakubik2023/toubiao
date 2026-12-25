package com.aitoubiao.controller;

import com.aitoubiao.common.ApiException;
import com.aitoubiao.common.Db;
import com.aitoubiao.common.Time;
import com.aitoubiao.config.AppProperties;
import com.aitoubiao.service.CaptchaService;
import com.aitoubiao.service.LlmService;
import com.aitoubiao.service.SecurityService;
import com.aitoubiao.service.SettingsService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@RestController
@RequestMapping("/api")
public class AuthController {
    private final Db db;
    private final SecurityService security;
    private final SettingsService settings;
    private final LlmService llm;
    private final CaptchaService captchaService;
    private final AppProperties props;
    private final Map<String, List<Long>> failures = new ConcurrentHashMap<>();

    public AuthController(Db db, SecurityService security, SettingsService settings, LlmService llm,
                          CaptchaService captcha, AppProperties props) {
        this.db = db; this.security = security; this.settings = settings; this.llm = llm;
        this.captchaService = captcha; this.props = props;
    }

    @GetMapping("/auth/captcha")
    public Map<String, Object> captcha() {
        return captchaService.create();
    }

    @PostMapping("/auth/login")
    public Map<String, Object> login(@RequestBody(required = false) Map<String, Object> payload,
                                     HttpServletRequest request, HttpServletResponse response) {
        Map<String, Object> body = payload == null ? Map.of() : payload;
        String username = body.get("username") == null ? "" : String.valueOf(body.get("username")).strip();
        String password = body.get("password") == null ? "" : String.valueOf(body.get("password"));
        String captchaId = body.get("captcha_id") == null ? "" : String.valueOf(body.get("captcha_id")).strip();
        String captchaCode = body.get("captcha_code") == null ? "" : String.valueOf(body.get("captcha_code")).strip();
        if (captchaId.isEmpty() || captchaCode.isEmpty()) throw ApiException.bad("请输入图形验证码");
        if (!captchaService.verify(captchaId, captchaCode)) throw ApiException.bad("验证码错误或已过期");
        String ip = request.getRemoteAddr();
        String key = ip + ":" + username;
        long now = System.currentTimeMillis();
        List<Long> recent = new ArrayList<>();
        for (Long t : failures.getOrDefault(key, List.of())) if (now - t < 600_000) recent.add(t);
        if (recent.size() >= 8) throw ApiException.tooMany("失败次数过多，请 10 分钟后再试");
        Map<String, Object> u = db.q1("SELECT * FROM users WHERE username = ? AND active = 1", username);
        if (u == null || !security.verifyPassword(password, String.valueOf(u.get("password_hash")))) {
            recent.add(now);
            failures.put(key, recent);
            throw ApiException.bad("用户名或密码错误");
        }
        failures.remove(key);
        String token = security.createSession(((Number) u.get("id")).longValue());
        ResponseCookie cookie = ResponseCookie.from(SecurityService.SESSION_COOKIE, token)
                .httpOnly(true).sameSite("Lax").path("/").maxAge(Duration.ofDays(SecurityService.SESSION_DAYS)).build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
        db.audit(u, "登录", ip);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("user", security.publicUser(u));
        out.put("token", token);
        return out;
    }

    @GetMapping("/auth/desktop")
    public void desktop(HttpServletRequest request, HttpServletResponse response) {
        if (!props.isDesktop()) throw ApiException.notFound("Not Found");
        String host = request.getRemoteAddr();
        if (!(host.equals("127.0.0.1") || host.equals("::1") || host.equals("localhost"))) throw ApiException.forbidden("只允许本机访问");
        throw ApiException.forbidden("桌面模式在本版本中未启用");
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("version", props.getVersion());
        out.put("desktop", props.isDesktop());
        return out;
    }

    @PostMapping("/auth/logout")
    public Map<String, Object> logout(HttpServletRequest request, HttpServletResponse response) {
        String token = security.tokenFromRequest(request);
        if (token != null && !token.isEmpty()) security.dropSession(token);
        ResponseCookie cookie = ResponseCookie.from(SecurityService.SESSION_COOKIE, "").httpOnly(true).sameSite("Lax").path("/").maxAge(0).build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
        return Map.of("ok", true);
    }

    @GetMapping("/auth/me")
    public Map<String, Object> me(HttpServletRequest request) {
        Map<String, Object> user = security.currentUser(request);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("user", security.publicUser(user));
        out.put("roles", SecurityService.ROLES);
        out.put("system_name", settings.get("system_name"));
        out.put("llm_enabled", llm.enabled());
        out.put("desktop", props.isDesktop());
        out.put("data_dir", props.isDesktop() ? String.valueOf(props.getDataDir()) : "");
        return out;
    }

    @PostMapping("/auth/password")
    public Map<String, Object> changePassword(@RequestBody(required = false) Map<String, Object> payload, HttpServletRequest request) {
        Map<String, Object> user = security.currentUser(request);
        Map<String, Object> u = db.get("users", ((Number) user.get("id")).longValue());
        String oldPw = payload == null || payload.get("old_password") == null ? "" : String.valueOf(payload.get("old_password"));
        if (!security.verifyPassword(oldPw, String.valueOf(u.get("password_hash")))) throw ApiException.bad("原密码不正确");
        String newPw = payload == null || payload.get("new_password") == null ? "" : String.valueOf(payload.get("new_password"));
        security.validatePasswordStrength(newPw);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("password_hash", security.hashPassword(newPw));
        db.update("users", ((Number) user.get("id")).longValue(), data);
        db.audit(user, "修改密码");
        return Map.of("ok", true);
    }
}
