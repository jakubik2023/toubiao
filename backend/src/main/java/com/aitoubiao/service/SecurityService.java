package com.aitoubiao.service;

import com.aitoubiao.common.ApiException;
import com.aitoubiao.common.Db;
import com.aitoubiao.common.Time;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class SecurityService {
    public static final String SESSION_COOKIE = "bid_session";
    public static final int SESSION_DAYS = 7;
    public static final int ITERATIONS = 200_000;
    public static final Map<String, String> ROLES = new LinkedHashMap<>();
    static {
        ROLES.put("admin", "管理员");
        ROLES.put("manager", "负责人");
        ROLES.put("sales", "商务");
        ROLES.put("writer", "标书编写");
        ROLES.put("reviewer", "审核");
        ROLES.put("finance", "财务");
    }

    private final Db db;
    private final SecureRandom random = new SecureRandom();

    public SecurityService(Db db) { this.db = db; }

    public String hashPassword(String password) {
        byte[] salt = new byte[16];
        random.nextBytes(salt);
        byte[] dk = pbkdf2(password, salt, ITERATIONS);
        return "pbkdf2_sha256$" + ITERATIONS + "$" + HexFormat.of().formatHex(salt) + "$" + HexFormat.of().formatHex(dk);
    }

    public boolean verifyPassword(String password, String stored) {
        try {
            String[] parts = stored.split("\\$");
            if (parts.length != 4 || !"pbkdf2_sha256".equals(parts[0])) return false;
            byte[] salt = HexFormat.of().parseHex(parts[2]);
            byte[] dk = pbkdf2(password, salt, Integer.parseInt(parts[1]));
            return MessageDigest.isEqual(dk, HexFormat.of().parseHex(parts[3]));
        } catch (Exception e) {
            return false;
        }
    }

    private byte[] pbkdf2(String password, byte[] salt, int iterations) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, 256);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public void validatePasswordStrength(String password) {
        if (password == null) password = "";
        if (password.length() < 8) throw ApiException.bad("密码至少 8 位");
        boolean hasLetter = false, hasDigit = false;
        for (char c : password.toCharArray()) {
            if (Character.isLetter(c)) hasLetter = true;
            if (Character.isDigit(c)) hasDigit = true;
        }
        if (!hasLetter || !hasDigit) throw ApiException.bad("密码需同时包含字母和数字");
    }

    public String ensureAdmin(String adminPassword, java.nio.file.Path dataDir) {
        if (db.count("SELECT COUNT(*) FROM users") > 0) return null;
        String password = adminPassword;
        boolean generated = false;
        if (password == null || password.isEmpty()) {
            byte[] b = new byte[9];
            random.nextBytes(b);
            password = Base64.getUrlEncoder().withoutPadding().encodeToString(b) + "a1";
            generated = true;
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("username", "admin");
        row.put("password_hash", hashPassword(password));
        row.put("display_name", "系统管理员");
        row.put("role", "admin");
        row.put("active", 1);
        row.put("created_at", Time.nowStr());
        db.insert("users", row);
        if (generated) {
            try {
                java.nio.file.Files.createDirectories(dataDir);
                java.nio.file.Files.writeString(dataDir.resolve("初始管理员密码.txt"),
                        "管理员账号：admin\n初始密码：" + password + "\n\n请登录后在右上角「修改密码」里改掉，并删除本文件。\n");
            } catch (Exception e) {
                throw new IllegalStateException("写入初始管理员密码失败", e);
            }
        }
        return password;
    }

    public String createSession(long userId) {
        byte[] b = new byte[32];
        random.nextBytes(b);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        LocalDateTime expires = Time.now().plusDays(SESSION_DAYS);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("token", token);
        row.put("user_id", userId);
        row.put("expires_at", expires.format(Time.FULL));
        row.put("created_at", Time.nowStr());
        db.ex("INSERT INTO sessions (token, user_id, expires_at, created_at) VALUES (?, ?, ?, ?)",
                token, userId, row.get("expires_at"), Time.nowStr());
        db.ex("DELETE FROM sessions WHERE expires_at < ?", Time.nowStr());
        return token;
    }

    public void dropSession(String token) {
        db.ex("DELETE FROM sessions WHERE token = ?", token);
    }

    public String tokenFromRequest(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie c : cookies) if (SESSION_COOKIE.equals(c.getName()) && c.getValue() != null && !c.getValue().isEmpty()) return c.getValue();
        }
        String auth = request.getHeader("Authorization");
        if (auth != null && auth.toLowerCase().startsWith("bearer ")) return auth.substring(7).strip();
        return null;
    }

    public Map<String, Object> findUserByToken(String token) {
        if (token == null || token.isEmpty()) return null;
        Map<String, Object> row = db.q1("SELECT u.* FROM sessions s JOIN users u ON u.id = s.user_id "
                + "WHERE s.token = ? AND s.expires_at > ? AND u.active = 1", token, Time.nowStr());
        if (row != null) row.remove("password_hash");
        return row;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> currentUser(HttpServletRequest request) {
        Object u = request.getAttribute("currentUser");
        if (u == null) {
            Object err = request.getAttribute("authError");
            throw ApiException.unauthorized(err == null ? "请先登录" : String.valueOf(err));
        }
        return (Map<String, Object>) u;
    }

    public Map<String, Object> require(HttpServletRequest request, String... roles) {
        Map<String, Object> user = currentUser(request);
        if ("admin".equals(user.get("role")) || roles == null || roles.length == 0) return user;
        for (String r : roles) if (r.equals(user.get("role"))) return user;
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < roles.length; i++) {
            if (i > 0) names.append("、");
            names.append(ROLES.getOrDefault(roles[i], roles[i]));
        }
        throw ApiException.forbidden("该操作需要以下角色之一：" + names);
    }

    public Map<String, Object> publicUser(Map<String, Object> u) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", u.get("id"));
        out.put("username", u.get("username"));
        Object dn = u.get("display_name");
        out.put("display_name", dn == null || String.valueOf(dn).isEmpty() ? u.get("username") : dn);
        out.put("role", u.get("role"));
        out.put("role_name", ROLES.getOrDefault(String.valueOf(u.get("role")), String.valueOf(u.get("role"))));
        out.put("phone", u.get("phone") == null ? "" : u.get("phone"));
        out.put("active", u.get("active") == null ? 1 : u.get("active"));
        return out;
    }
}