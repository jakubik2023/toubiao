package com.aitoubiao.service;

import com.aitoubiao.common.Db;
import com.aitoubiao.common.Json;
import com.aitoubiao.common.Time;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@Service
public class LlmService {
    private static final Logger log = LoggerFactory.getLogger(LlmService.class);
    private static final Pattern THINK = Pattern.compile("<think>.*?</think>", Pattern.DOTALL);
    private final SettingsService settings;
    private final Db db;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

    public static final Map<String, Map<String, String>> PRESETS = new LinkedHashMap<>();
    static {
        preset("deepseek", "DeepSeek", "openai", "https://api.deepseek.com/v1", "deepseek-chat");
        preset("qwen", "通义千问（阿里云百炼）", "openai", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-plus");
        preset("doubao", "豆包（火山方舟）", "openai", "https://ark.cn-beijing.volces.com/api/v3", "填写推理接入点ID或模型名");
        preset("zhipu", "智谱 GLM", "openai", "https://open.bigmodel.cn/api/paas/v4", "glm-4-plus");
        preset("moonshot", "Kimi（月之暗面）", "openai", "https://api.moonshot.cn/v1", "moonshot-v1-32k");
        preset("ollama", "本地 Ollama（私有化）", "openai", "http://localhost:11434/v1", "qwen2.5:14b");
        preset("openai", "OpenAI", "openai", "https://api.openai.com/v1", "gpt-4o-mini");
        preset("anthropic", "Anthropic Claude", "anthropic", "https://api.anthropic.com", "claude-sonnet-5-5");
    }
    private static void preset(String key, String label, String provider, String baseUrl, String model) {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("label", label); p.put("provider", provider); p.put("base_url", baseUrl); p.put("model", model);
        PRESETS.put(key, p);
    }

    public static class LlmException extends RuntimeException {
        public LlmException(String m) { super(m); }
    }
    public static class LlmNotConfigured extends LlmException {
        public LlmNotConfigured(String m) { super(m); }
    }

    public LlmService(SettingsService settings, Db db) {
        this.settings = settings;
        this.db = db;
    }

    public Map<String, Object> config() {
        Map<String, Object> s = settings.all();
        return normalizeConfig(s);
    }

    public Map<String, Object> normalizeConfig(Map<String, Object> s) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("provider", nvl(s.get("llm_provider"), "none"));
        c.put("base_url", String.valueOf(nvl(s.get("llm_base_url"), "")).strip().replaceAll("/+$", ""));
        c.put("api_key", nvl(s.get("llm_api_key"), ""));
        c.put("model", nvl(s.get("llm_model"), ""));
        double temp = 0.3;
        try { temp = Double.parseDouble(String.valueOf(s.getOrDefault("llm_temperature", 0.3))); } catch (Exception ignored) {}
        int timeout = 120;
        try { timeout = (int) Double.parseDouble(String.valueOf(s.getOrDefault("llm_timeout", 120))); } catch (Exception ignored) {}
        int maxTokens = 4096;
        try { maxTokens = (int) Double.parseDouble(String.valueOf(s.getOrDefault("llm_max_tokens", 4096))); } catch (Exception ignored) {}
        c.put("temperature", temp);
        c.put("timeout", timeout);
        c.put("max_tokens", maxTokens);
        return c;
    }

    public boolean enabled() {
        Map<String, Object> c = config();
        String provider = String.valueOf(c.get("provider"));
        if (!provider.equals("openai") && !provider.equals("anthropic")) return false;
        String base = String.valueOf(c.get("base_url"));
        String model = String.valueOf(c.get("model"));
        if (base.isEmpty() || model.isEmpty()) return false;
        return !String.valueOf(c.get("api_key")).isEmpty() || base.contains("localhost") || base.contains("127.0.0.1");
    }

    public static String nvl(Object v, String def) { return v == null ? def : String.valueOf(v); }

    private void logUsage(String feature, Map<String, Object> cfg, long pt, long ct, boolean ok, String err) {
        try {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("feature", feature);
            row.put("provider", cfg.get("provider"));
            row.put("model", cfg.get("model"));
            row.put("prompt_tokens", pt);
            row.put("completion_tokens", ct);
            row.put("ok", ok ? 1 : 0);
            row.put("error", err == null ? "" : err.substring(0, Math.min(500, err.length())));
            row.put("created_at", Time.nowStr());
            db.insert("ai_usage", row);
        } catch (Exception e) {
            log.warn("记录 AI 用量失败: {}", e.toString());
        }
    }

    private boolean configured(Map<String, Object> cfg) {
        String provider = String.valueOf(cfg.get("provider"));
        return (provider.equals("openai") || provider.equals("anthropic"))
                && !String.valueOf(cfg.get("base_url")).isEmpty()
                && !String.valueOf(cfg.get("model")).isEmpty();
    }

    public String chat(String prompt, String system, String feature, Integer maxTokens, Double temperature, int retries) {
        Map<String, Object> cfg = config();
        if (!configured(cfg)) throw new LlmNotConfigured("尚未配置 AI 模型，请到「系统设置 → AI 模型」中配置");
        return chatWithConfig(cfg, prompt, system, feature, maxTokens, temperature, retries);
    }

    public String chat(String prompt, String system, String feature) {
        return chat(prompt, system, feature, null, null, 2);
    }

    private String chatWithConfig(Map<String, Object> cfg, String prompt, String system, String feature,
                                  Integer maxTokens, Double temperature, int retries) {
        int mt = maxTokens != null ? maxTokens : ((Number) cfg.get("max_tokens")).intValue();
        double temp = temperature != null ? temperature : ((Number) cfg.get("temperature")).doubleValue();
        String lastErr = "";
        for (int attempt = 0; attempt <= retries; attempt++) {
            try {
                CallResult r;
                if ("anthropic".equals(cfg.get("provider"))) r = callAnthropic(cfg, system, prompt, mt, temp);
                else r = callOpenai(cfg, system, prompt, mt, temp);
                logUsage(feature, cfg, r.pt, r.ct, true, "");
                return r.text;
            } catch (LlmException e) {
                lastErr = e.getMessage();
                if (lastErr != null && lastErr.matches("(?s).*HTTP 4(0[0-9]|1[0-9]|2[0-8]).*")) break;
                if (attempt < retries) sleep(2000L * (attempt + 1));
            } catch (Exception e) {
                lastErr = "网络错误：" + e.getClass().getSimpleName() + " " + e.getMessage();
                if (attempt < retries) sleep(2000L * (attempt + 1));
            }
        }
        logUsage(feature, cfg, 0, 0, false, lastErr);
        throw new LlmException(lastErr.isEmpty() ? "AI 调用失败" : lastErr);
    }

    private void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private record CallResult(String text, long pt, long ct) {}

    private CallResult callOpenai(Map<String, Object> cfg, String system, String prompt, int maxTokens, double temperature) throws Exception {
        String url = cfg.get("base_url") + "/chat/completions";
        List<Map<String, Object>> messages = new ArrayList<>();
        if (system != null && !system.isEmpty()) messages.add(Map.of("role", "system", "content", system));
        messages.add(Map.of("role", "user", "content", prompt));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", cfg.get("model"));
        body.put("messages", messages);
        body.put("max_tokens", maxTokens);
        body.put("temperature", temperature);
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(((Number) cfg.get("timeout")).longValue()))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Json.encode(body)));
        if (!String.valueOf(cfg.get("api_key")).isEmpty()) b.header("Authorization", "Bearer " + cfg.get("api_key"));
        HttpResponse<String> res = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) throw new LlmException("HTTP " + res.statusCode() + ": " + cut(res.body(), 300));
        JsonNode data = Json.MAPPER.readTree(res.body());
        String text;
        try {
            text = data.path("choices").get(0).path("message").path("content").asText("");
        } catch (Exception e) {
            throw new LlmException("返回格式异常：" + cut(res.body(), 300));
        }
        JsonNode usage = data.path("usage");
        return new CallResult(stripThink(text), usage.path("prompt_tokens").asLong(0), usage.path("completion_tokens").asLong(0));
    }

    private CallResult callAnthropic(Map<String, Object> cfg, String system, String prompt, int maxTokens, double temperature) throws Exception {
        String url = cfg.get("base_url") + "/v1/messages";
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", cfg.get("model"));
        body.put("max_tokens", maxTokens);
        body.put("temperature", temperature);
        body.put("messages", List.of(Map.of("role", "user", "content", prompt)));
        if (system != null && !system.isEmpty()) body.put("system", system);
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(((Number) cfg.get("timeout")).longValue()))
                .header("Content-Type", "application/json")
                .header("x-api-key", String.valueOf(cfg.get("api_key")))
                .header("anthropic-version", "2023-06-01")
                .POST(HttpRequest.BodyPublishers.ofString(Json.encode(body))).build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) throw new LlmException("HTTP " + res.statusCode() + ": " + cut(res.body(), 300));
        JsonNode data = Json.MAPPER.readTree(res.body());
        StringBuilder sb = new StringBuilder();
        for (JsonNode block : data.path("content")) {
            if ("text".equals(block.path("type").asText())) sb.append(block.path("text").asText(""));
        }
        JsonNode usage = data.path("usage");
        return new CallResult(sb.toString(), usage.path("input_tokens").asLong(0), usage.path("output_tokens").asLong(0));
    }

    public static String stripThink(String text) {
        return THINK.matcher(text == null ? "" : text).replaceAll("").strip();
    }

    private static String cut(String s, int n) { return s == null ? "" : s.substring(0, Math.min(n, s.length())); }

    public Object extractJson(String text) {
        String t = stripThink(text == null ? "" : text).strip();
        String fence = String.valueOf((char) 96).repeat(3);
        if (t.startsWith(fence)) {
            t = t.substring(3).strip();
            if (t.startsWith("json")) t = t.substring(4).strip();
        }
        if (t.endsWith(fence)) t = t.substring(0, t.length() - 3).strip();
        int a = t.indexOf('{'), b = t.indexOf('[');
        int s = a < 0 ? b : (b < 0 ? a : Math.min(a, b));
        if (s < 0) throw new LlmException("AI 没有返回 JSON：" + cut(t, 200));
        char closer = t.charAt(s) == '{' ? '}' : ']';
        int e = t.lastIndexOf(closer);
        if (e <= s) throw new LlmException("AI 返回的 JSON 不完整：" + cut(t, 200));
        String body = t.substring(s, e + 1);
        try {
            return Json.MAPPER.readValue(body, Object.class);
        } catch (Exception ex) {
            String fixed = body.replaceAll(",\\s*([}\\]])", "$1");
            long quotes = fixed.chars().filter(c -> c == '"').count();
            if (quotes < 2) fixed = fixed.replace('“', '"').replace('”', '"');
            try { return Json.MAPPER.readValue(fixed, Object.class); }
            catch (Exception ex2) { throw new LlmException("AI 返回的 JSON 无法解析：" + ex2.getMessage()); }
        }
    }

    private static Object rejectErrorEnvelope(Object value) {
        if (value instanceof Map<?, ?> m) {
            Object err = m.get("error");
            if (err != null && !String.valueOf(err).isBlank()) {
                throw new LlmException("AI 返回错误：" + String.valueOf(err));
            }
        }
        return value;
    }

    public Object chatJson(String prompt, String system, String feature, Integer maxTokens) {
        String sys = (system == null ? "" : system) + (system != null && !system.isEmpty() ? "\n\n" : "") + "只输出合法 JSON，不要输出解释、不要代码围栏。";
        String text = chat(prompt, sys, feature, maxTokens, 0.1, 2);
        try {
            return rejectErrorEnvelope(extractJson(text));
        } catch (LlmException e) {
            if (e.getMessage() != null && e.getMessage().startsWith("AI 返回错误：")) throw e;
            String text2 = chat("把下面内容修正为合法 JSON，只输出 JSON：\n" + cut(text, 12000),
                    "你是 JSON 修复器。", feature + ":fix", maxTokens, 0.0, 2);
            return rejectErrorEnvelope(extractJson(text2));
        }
    }

    public Map<String, Object> testConnection(Map<String, Object> cfg) {
        long started = System.currentTimeMillis();
        if (!configured(cfg)) throw new LlmNotConfigured("尚未配置 AI 模型，请到「系统设置 → AI 模型」中配置");
        String text = chatWithConfig(cfg, "请只回复：连接成功", "你是测试助手。", "test", 30, null, 0);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("reply", cut(text, 100));
        out.put("seconds", Math.round((System.currentTimeMillis() - started) / 10.0) / 100.0);
        return out;
    }
}
