package com.aitoubiao.common;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class Payload {
    private Payload() {}
    public static Map<String, Object> pick(Map<String, Object> payload, List<String> allowed) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (payload == null) return out;
        for (String k : allowed) {
            if (payload.containsKey(k)) {
                Object v = payload.get(k);
                if (v instanceof String s) v = s.strip();
                out.put(k, v);
            }
        }
        return out;
    }
    public static Double numOrNone(Object v) {
        if (v == null) return null;
        if (v instanceof String s && (s.isBlank() || "null".equals(s.strip()))) return null;
        if (v instanceof Number n) return n.doubleValue();
        if (v instanceof String s) {
            try { return Double.parseDouble(s.strip()); }
            catch (NumberFormatException e) { throw ApiException.bad("数字格式不正确：" + s); }
        }
        throw ApiException.bad("数字格式不正确：" + v);
    }
    public static Integer intOrNone(Object v) {
        if (v == null) return null;
        String s = String.valueOf(v).strip();
        if (s.isEmpty()) return null;
        try { return (int) Double.parseDouble(s); }
        catch (NumberFormatException e) { throw ApiException.bad("数字格式不正确：" + s); }
    }
    public static int flag(Object v) {
        if (v instanceof Boolean b) return b ? 1 : 0;
        if (v instanceof Number n) return n.doubleValue() != 0 ? 1 : 0;
        String s = String.valueOf(v).strip().toLowerCase();
        return (s.equals("1") || s.equals("true") || s.equals("on")) ? 1 : 0;
    }
    public static boolean truthy(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        if (v instanceof Number n) return n.doubleValue() != 0;
        String s = String.valueOf(v);
        return !s.isEmpty() && !s.equals("0") && !s.equalsIgnoreCase("false");
    }
    public static Map<String, Object> must(Map<String, Object> row, String what) {
        if (row == null) throw ApiException.notFound(what + "不存在");
        return row;
    }
}
