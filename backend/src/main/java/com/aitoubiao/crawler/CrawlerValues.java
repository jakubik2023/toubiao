package com.aitoubiao.crawler;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 小工具：安全读取 Map 值（数据库行 / JSON 配置）。 */
public final class CrawlerValues {
    private CrawlerValues() {}

    public static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    public static String str(Map<String, Object> m, String key) {
        if (m == null) return "";
        return str(m.get(key));
    }

    public static String firstNonEmpty(String a, String b) {
        return (a != null && !a.isEmpty()) ? a : b;
    }

    public static boolean truthy(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        if (v instanceof Number n) return n.doubleValue() != 0;
        String s = String.valueOf(v);
        return !s.isEmpty() && !s.equals("0") && !s.equalsIgnoreCase("false");
    }

    public static int intOr(Object v, int def) {
        if (v == null) return def;
        if (v instanceof Number n) return n.intValue();
        String s = String.valueOf(v).strip();
        if (s.isEmpty()) return def;
        try { return (int) Double.parseDouble(s); } catch (Exception e) { return def; }
    }

    public static double doubleOr(Object v, double def) {
        if (v == null) return def;
        if (v instanceof Number n) return n.doubleValue();
        String s = String.valueOf(v).strip();
        if (s.isEmpty()) return def;
        try { return Double.parseDouble(s); } catch (Exception e) { return def; }
    }

    public static Long longOrNull(Object v) {
        if (v == null) return null;
        if (v instanceof Number n) return n.longValue();
        String s = String.valueOf(v).strip();
        if (s.isEmpty()) return null;
        try { return (long) Double.parseDouble(s); } catch (Exception e) { return null; }
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> map(Object v) {
        if (v instanceof Map<?, ?> m) return (Map<String, Object>) m;
        return null;
    }

    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> mapList(Object v) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (v instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m) out.add((Map<String, Object>) m);
            }
        }
        return out;
    }

    public static List<Object> list(Object v) {
        List<Object> out = new ArrayList<>();
        if (v instanceof List<?> list) out.addAll(list);
        return out;
    }

    public static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) out.put(String.valueOf(kv[i]), kv[i + 1]);
        return out;
    }
}
