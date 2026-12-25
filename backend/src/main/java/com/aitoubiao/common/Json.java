package com.aitoubiao.common;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.util.Map;

public final class Json {
    public static final ObjectMapper MAPPER = new ObjectMapper();
    static {
        MAPPER.configure(SerializationFeature.FAIL_ON_EMPTY_BEANS, false);
    }
    private Json() {}
    public static String encode(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
    public static Object parse(String text, Object fallback) {
        if (text == null || text.isBlank()) return fallback;
        try {
            return MAPPER.readValue(text, Object.class);
        } catch (Exception e) {
            return fallback;
        }
    }
    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseMap(String text) {
        Object o = parse(text, Map.of());
        if (o instanceof Map<?, ?> m) return (Map<String, Object>) m;
        return Map.of();
    }
    public static String encodeOrNull(Object value) {
        if (value == null) return null;
        return encode(value);
    }
}
