package com.aitoubiao.common;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class Db {
    private final JdbcTemplate jdbc;

    public Db(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public JdbcTemplate jdbc() { return jdbc; }

    public List<Map<String, Object>> q(String sql, Object... args) {
        List<Map<String, Object>> rows = jdbc.queryForList(sql, args);
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) out.add(new LinkedHashMap<>(row));
        return out;
    }

    public Map<String, Object> q1(String sql, Object... args) {
        List<Map<String, Object>> rows = q(sql, args);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public Object scalar(String sql, Object... args) {
        List<Object> rows = jdbc.query(sql, (rs, n) -> rs.getObject(1), args);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public long count(String sql, Object... args) {
        Object v = scalar(sql, args);
        return v == null ? 0L : ((Number) v).longValue();
    }

    public int ex(String sql, Object... args) {
        return jdbc.update(sql, args);
    }

    public long insert(String table, Map<String, Object> data) {
        if (data.isEmpty()) throw new IllegalArgumentException("empty insert");
        List<String> cols = new ArrayList<>(data.keySet());
        String sql = "INSERT INTO " + table + " (" + String.join(", ", cols) + ") VALUES ("
                + String.join(", ", cols.stream().map(c -> "?").toList()) + ") RETURNING id";
        Object[] args = cols.stream().map(data::get).toArray();
        Long id = jdbc.queryForObject(sql, Long.class, args);
        return id == null ? 0L : id;
    }

    public void update(String table, long id, Map<String, Object> data) {
        if (data == null || data.isEmpty()) return;
        List<String> cols = new ArrayList<>(data.keySet());
        String sql = "UPDATE " + table + " SET " + String.join(", ", cols.stream().map(c -> c + " = ?").toList()) + " WHERE id = ?";
        List<Object> args = new ArrayList<>();
        for (String c : cols) args.add(data.get(c));
        args.add(id);
        jdbc.update(sql, args.toArray());
    }

    public Map<String, Object> get(String table, long id) {
        return q1("SELECT * FROM " + table + " WHERE id = ?", id);
    }

    public void audit(Map<String, Object> user, String action, String target, String detail) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("user_id", user == null ? null : ((Number) user.get("id")).longValue());
        row.put("username", user == null ? "system" : user.get("username"));
        row.put("action", action);
        row.put("target", target == null ? "" : target);
        String d = detail == null ? "" : detail;
        row.put("detail", d.length() > 2000 ? d.substring(0, 2000) : d);
        row.put("created_at", Time.nowStr());
        insert("audit_logs", row);
    }

    public void audit(Map<String, Object> user, String action) { audit(user, action, "", ""); }
    public void audit(Map<String, Object> user, String action, String target) { audit(user, action, target, ""); }
}
