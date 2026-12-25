package com.aitoubiao.service;

import com.aitoubiao.common.ApiException;
import com.aitoubiao.common.Db;
import com.aitoubiao.common.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class SettingsService {
    private static final Logger log = LoggerFactory.getLogger(SettingsService.class);
    private final Db db;
    private final SecretCrypto crypto;

    public static final Map<String, Object> DEFAULTS = new LinkedHashMap<>();
    public static final Set<String> SECRET_KEYS = new LinkedHashSet<>(List.of(
            "llm_api_key", "notify_wecom_webhook", "notify_dingtalk_webhook",
            "notify_dingtalk_secret", "notify_feishu_webhook", "notify_feishu_secret"));
    static {
        DEFAULTS.put("llm_provider", "none");
        DEFAULTS.put("llm_preset", "");
        DEFAULTS.put("llm_base_url", "");
        DEFAULTS.put("llm_api_key", "");
        DEFAULTS.put("llm_model", "");
        DEFAULTS.put("llm_temperature", 0.3);
        DEFAULTS.put("llm_timeout", 120);
        DEFAULTS.put("llm_max_tokens", 4096);
        DEFAULTS.put("ai_auto_check_top_n", 10);
        DEFAULTS.put("crawl_enabled", true);
        DEFAULTS.put("crawl_hours", "8,9,10,11,12,13,14,15,16,17,18,19,20,22");
        DEFAULTS.put("crawl_respect_robots", true);
        DEFAULTS.put("crawl_user_agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36 AIBidAssistant/1.0");
        DEFAULTS.put("crawl_detail_policy", "matched");
        DEFAULTS.put("crawl_lookback_days", 3);
        DEFAULTS.put("crawl_keep_days", 180);
        DEFAULTS.put("digest_time", "08:30");
        DEFAULTS.put("reminder_time", "09:00");
        DEFAULTS.put("notify_wecom_webhook", "");
        DEFAULTS.put("notify_dingtalk_webhook", "");
        DEFAULTS.put("notify_dingtalk_secret", "");
        DEFAULTS.put("notify_feishu_webhook", "");
        DEFAULTS.put("notify_feishu_secret", "");
        DEFAULTS.put("digest_top_n", 15);
        DEFAULTS.put("remind_days", "7,3,1");
        DEFAULTS.put("expire_warn_days", 30);
        DEFAULTS.put("system_name", "AI智能投标系统");
    }

    public SettingsService(Db db, SecretCrypto crypto) {
        this.db = db;
        this.crypto = crypto;
    }

    public boolean isDefaultKey(String key) { return DEFAULTS.containsKey(key); }
    public Set<String> defaultKeys() { return DEFAULTS.keySet(); }
    public boolean isSecret(String key) { return SECRET_KEYS.contains(key); }

    private Object decode(String key, String raw) {
        if (raw == null) return null;
        if (isSecret(key)) {
            try {
                String dec = crypto.decrypt(raw);
                return Json.parse(dec, dec);
            } catch (Exception e) {
                log.warn("设置项 {} 解密失败，按明文读取", key);
                return Json.parse(raw, raw);
            }
        }
        return Json.parse(raw, raw);
    }

    public Map<String, Object> all() {
        Map<String, Object> out = new LinkedHashMap<>(DEFAULTS);
        for (Map<String, Object> r : db.q("SELECT key, value FROM settings")) {
            String k = String.valueOf(r.get("key"));
            Object raw = r.get("value");
            out.put(k, decode(k, raw == null ? null : String.valueOf(raw)));
        }
        return out;
    }

    public Map<String, Object> masked() {
        Map<String, Object> s = all();
        for (String k : SECRET_KEYS) s.put(k, mask(s.get(k) == null ? "" : String.valueOf(s.get(k))));
        return s;
    }

    public static String mask(Object value) {
        String v = value == null ? "" : String.valueOf(value);
        if (v.isEmpty()) return "";
        return v.length() > 10 ? v.substring(0, 4) + "…" + v.substring(v.length() - 4) : "已设置";
    }

    public Object get(String key) {
        Map<String, Object> row = db.q1("SELECT value FROM settings WHERE key = ?", key);
        if (row == null) return DEFAULTS.get(key);
        String raw = row.get("value") == null ? null : String.valueOf(row.get("value"));
        return decode(key, raw);
    }

    public String getString(String key) {
        Object v = get(key);
        if (v == null) return "";
        return String.valueOf(v);
    }

    public boolean getBool(String key) {
        Object v = get(key);
        if (v instanceof Boolean b) return b;
        if (v instanceof Number n) return n.doubleValue() != 0;
        return v != null && ("true".equalsIgnoreCase(String.valueOf(v)) || "1".equals(String.valueOf(v)));
    }

    public int getInt(String key) {
        Object v = get(key);
        if (v instanceof Number n) return n.intValue();
        try { return Integer.parseInt(String.valueOf(v)); } catch (Exception e) { return 0; }
    }

    public double getDouble(String key) {
        Object v = get(key);
        if (v instanceof Number n) return n.doubleValue();
        try { return Double.parseDouble(String.valueOf(v)); } catch (Exception e) { return 0; }
    }

    public void set(String key, Object value) {
        String encoded = Json.encode(value);
        if (isSecret(key) && value != null && !String.valueOf(value).isEmpty()) encoded = crypto.encrypt(encoded);
        db.ex("INSERT INTO settings(key, value) VALUES(?, ?) ON CONFLICT(key) DO UPDATE SET value = EXCLUDED.value", key, encoded);
    }

    public List<String> putAll(Map<String, Object> payload) {
        List<String> changed = new ArrayList<>();
        if (payload == null) return changed;
        for (Map.Entry<String, Object> e : payload.entrySet()) {
            String k = e.getKey();
            if (!DEFAULTS.containsKey(k)) continue;
            Object v = e.getValue();
            if (SECRET_KEYS.contains(k)) {
                if (v == null || (v instanceof String s && (s.contains("…") || s.equals("已设置")))) continue;
            }
            Object def = DEFAULTS.get(k);
            if (def instanceof Boolean) {
                v = com.aitoubiao.common.Payload.truthy(v);
            } else if (def instanceof Integer) {
                try {
                    if (v instanceof Number n) v = n.intValue();
                    else v = Integer.parseInt(String.valueOf(v).strip());
                } catch (Exception ex) {
                    throw ApiException.bad(k + " 需要是整数");
                }
            } else if (def instanceof Double) {
                try {
                    if (v instanceof Number n) v = n.doubleValue();
                    else v = Double.parseDouble(String.valueOf(v).strip());
                } catch (Exception ex) {
                    throw ApiException.bad(k + " 需要是数字");
                }
            }
            set(k, v);
            changed.add(k);
        }
        return changed;
    }

    public void reloadDefaults() {
        for (var e : DEFAULTS.entrySet()) {
            if (db.q1("SELECT key FROM settings WHERE key = ?", e.getKey()) == null) set(e.getKey(), e.getValue());
        }
    }
}
