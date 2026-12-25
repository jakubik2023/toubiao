package com.aitoubiao.controller;

import com.aitoubiao.common.ApiException;
import com.aitoubiao.common.Db;
import com.aitoubiao.common.Payload;
import com.aitoubiao.common.Time;
import com.aitoubiao.service.SecurityService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class UserController {
    private final Db db;
    private final SecurityService security;
    public UserController(Db db, SecurityService security) { this.db = db; this.security = security; }

    @GetMapping("/users")
    public List<Map<String, Object>> list(HttpServletRequest request) {
        security.currentUser(request);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> u : db.q("SELECT * FROM users ORDER BY id")) out.add(security.publicUser(u));
        return out;
    }

    @PostMapping("/users")
    public Map<String, Object> create(@RequestBody(required = false) Map<String, Object> payload, HttpServletRequest request) {
        Map<String, Object> actor = security.require(request, "admin");
        Map<String, Object> data = Payload.pick(payload, List.of("username", "display_name", "role", "phone"));
        if (data.get("username") == null || String.valueOf(data.get("username")).isEmpty()) throw ApiException.bad("请填写用户名");
        if (!SecurityService.ROLES.containsKey(String.valueOf(data.get("role")))) throw ApiException.bad("角色不正确");
        if (db.q1("SELECT id FROM users WHERE username = ?", data.get("username")) != null) throw ApiException.bad("用户名已存在");
        String pw = payload == null || payload.get("password") == null ? "" : String.valueOf(payload.get("password"));
        security.validatePasswordStrength(pw);
        data.put("password_hash", security.hashPassword(pw));
        data.put("active", 1);
        data.put("created_at", Time.nowStr());
        long uid = db.insert("users", data);
        db.audit(actor, "新建用户", String.valueOf(data.get("username")));
        return security.publicUser(db.get("users", uid));
    }

    @PutMapping("/users/{uid}")
    public Map<String, Object> update(@PathVariable long uid, @RequestBody(required = false) Map<String, Object> payload, HttpServletRequest request) {
        Map<String, Object> actor = security.require(request, "admin");
        Payload.must(db.get("users", uid), "用户");
        Map<String, Object> data = Payload.pick(payload, List.of("display_name", "role", "phone", "active"));
        if (data.containsKey("role") && !SecurityService.ROLES.containsKey(String.valueOf(data.get("role")))) throw ApiException.bad("角色不正确");
        Integer activeFlag = data.containsKey("active") ? Payload.flag(data.get("active")) : null;
        boolean self = ((Number) actor.get("id")).longValue() == uid;
        if (self && ((activeFlag != null && activeFlag == 0) || (data.get("role") != null && !"admin".equals(data.get("role"))))) {
            throw ApiException.bad("不能停用或降级自己的管理员账号");
        }
        if (data.containsKey("active")) data.put("active", activeFlag);
        if (payload != null && payload.get("password") != null && !String.valueOf(payload.get("password")).isEmpty()) {
            String pw = String.valueOf(payload.get("password"));
            security.validatePasswordStrength(pw);
            data.put("password_hash", security.hashPassword(pw));
        }
        db.update("users", uid, data);
        if (activeFlag != null && activeFlag == 0) db.ex("DELETE FROM sessions WHERE user_id = ?", uid);
        db.audit(actor, "修改用户", String.valueOf(uid));
        return security.publicUser(db.get("users", uid));
    }
}
