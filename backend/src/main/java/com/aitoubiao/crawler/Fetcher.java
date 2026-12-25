package com.aitoubiao.crawler;

import com.aitoubiao.service.SettingsService;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** HTTP 抓取器：限速、robots.txt、封禁识别、附件下载（移植自 app/crawler/base.py）。 */
public class Fetcher implements AutoCloseable {
    public static class StopCrawl extends RuntimeException {
        public StopCrawl(String message) { super(message); }
    }
    public static class RobotsDisallowed extends RuntimeException {
        public RobotsDisallowed(String message) { super(message); }
    }
    public static class FetchException extends RuntimeException {
        public FetchException(String message) { super(message); }
        public FetchException(String message, Throwable cause) { super(message, cause); }
    }

    /** POST 等的响应（仅需读取状态码、正文与响应头）。 */
    public static class Response {
        private final int status;
        private final String body;
        private final java.net.http.HttpHeaders headers;
        public Response(int status, String body, java.net.http.HttpHeaders headers) {
            this.status = status; this.body = body; this.headers = headers;
        }
        public int status() { return status; }
        public String body() { return body; }
        public java.net.http.HttpHeaders headers() { return headers; }
        public String header(String name) { return headers.firstValue(name).orElse(""); }
    }

    public static final List<String> BLOCK_MARKERS = List.of(
            "访问过于频繁", "操作过于频繁", "频繁访问", "请输入验证码",
            "人机验证", "安全验证", "访问受限", "拒绝访问");

    private static final class DomainLimiter {
        private final Map<String, Long> last = new HashMap<>();
        synchronized void waitFor(String domain, double interval) {
            long iv = (long) (interval * 1_000_000_000L);
            long now = System.nanoTime();
            long previous = last.getOrDefault(domain, 0L);
            long sleepFor = previous + iv - now;
            last.put(domain, Math.max(now, previous + iv));
            if (sleepFor > 0) {
                try {
                    Thread.sleep(sleepFor / 1_000_000L, (int) (sleepFor % 1_000_000L));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private static final class Rule {
        final boolean allow;
        final String path;
        Rule(boolean allow, String path) { this.allow = allow; this.path = path; }
    }

    private static final class RobotsRules {
        private final Map<String, List<Rule>> groups = new LinkedHashMap<>();

        void parse(List<String> lines) {
            List<String> agents = new ArrayList<>();
            List<Rule> rules = new ArrayList<>();
            boolean inRules = false;
            for (String raw : lines) {
                if (raw == null) continue;
                int hash = raw.indexOf('#');
                String line = (hash >= 0 ? raw.substring(0, hash) : raw).trim();
                if (line.isEmpty()) continue;
                int idx = line.indexOf(':');
                if (idx < 0) continue;
                String field = line.substring(0, idx).trim().toLowerCase(Locale.ROOT);
                String value = line.substring(idx + 1).trim();
                if (field.equals("user-agent")) {
                    if (inRules) {
                        commit(agents, rules);
                        agents = new ArrayList<>();
                        rules = new ArrayList<>();
                        inRules = false;
                    }
                    if (!value.isEmpty()) agents.add(value.toLowerCase(Locale.ROOT));
                } else if (field.equals("allow") || field.equals("disallow")) {
                    if (!agents.isEmpty()) {
                        inRules = true;
                        if (field.equals("allow") || !value.isEmpty()) rules.add(new Rule(field.equals("allow"), value));
                    }
                }
            }
            commit(agents, rules);
        }

        private void commit(List<String> agents, List<Rule> rules) {
            if (agents.isEmpty()) return;
            for (String a : agents) groups.computeIfAbsent(a, k -> new ArrayList<>()).addAll(rules);
        }

        boolean canFetch(String userAgent, String url) {
            String ua = userAgent == null ? "" : userAgent.toLowerCase(Locale.ROOT);
            String bestAgent = null;
            List<Rule> rules = null;
            for (Map.Entry<String, List<Rule>> e : groups.entrySet()) {
                String agent = e.getKey();
                boolean match = agent.equals("*") || ua.startsWith(agent);
                if (match && (bestAgent == null || agent.length() > bestAgent.length())) {
                    bestAgent = agent;
                    rules = e.getValue();
                }
            }
            if (rules == null || rules.isEmpty()) return true;
            String path = "";
            try {
                URI u = URI.create(url);
                path = u.getRawPath() == null ? "" : u.getRawPath();
                if (u.getRawQuery() != null) path += "?" + u.getRawQuery();
            } catch (Exception e) {
                path = url;
            }
            Rule best = null;
            for (Rule rule : rules) {
                if (ruleApplies(rule.path, path)) {
                    if (best == null || rule.path.length() > best.path.length()
                            || (rule.path.length() == best.path.length() && rule.allow && !best.allow)) {
                        best = rule;
                    }
                }
            }
            return best == null || best.allow;
        }

        private boolean ruleApplies(String rulePath, String target) {
            if (rulePath.isEmpty()) return true;
            String p = rulePath;
            boolean end = p.endsWith("$");
            if (end) p = p.substring(0, p.length() - 1);
            StringBuilder rx = new StringBuilder("^");
            for (int i = 0; i < p.length(); i++) {
                char c = p.charAt(i);
                if (c == '*') rx.append(".*");
                else rx.append(Pattern.quote(String.valueOf(c)));
            }
            if (end) rx.append("$");
            try {
                return Pattern.compile(rx.toString()).matcher(target).find();
            } catch (Exception e) {
                return target.startsWith(p);
            }
        }
    }

    private static final class RobotsCacheEntry {
        final long at;
        final RobotsRules rules;
        RobotsCacheEntry(long at, RobotsRules rules) { this.at = at; this.rules = rules; }
    }

    private static final DomainLimiter LIMITER = new DomainLimiter();
    private static final Map<String, RobotsCacheEntry> ROBOTS_CACHE = new HashMap<>();
    private static final Object ROBOTS_LOCK = new Object();

    private final String ua;
    private final boolean respectRobots;
    private final double interval;
    private final double timeout;
    private int requestCount = 0;
    private final HttpClient client;

    public Fetcher(SettingsService settings, double interval, double timeout) {
        Map<String, Object> s = settings.all();
        String configuredUa = CrawlerValues.str(s.get("crawl_user_agent"));
        this.ua = configuredUa.isEmpty()
                ? String.valueOf(SettingsService.DEFAULTS.get("crawl_user_agent"))
                : configuredUa;
        Object rr = s.get("crawl_respect_robots");
        this.respectRobots = rr == null || CrawlerValues.truthy(rr);
        this.interval = Math.max(1.0, interval);
        this.timeout = timeout;
        long connect = Math.max(1L, (long) Math.ceil(timeout));
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(connect))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    public Fetcher(SettingsService settings) {
        this(settings, 4.0, 25.0);
    }

    public int requestCount() { return requestCount; }
    public String userAgent() { return ua; }

    @Override
    public void close() {
        // HttpClient 无需关闭
    }

    public static String looksBlocked(String text) {
        if (text == null) return "";
        String head = text.length() > 6000 ? text.substring(0, 6000) : text;
        for (String m : BLOCK_MARKERS) {
            if (head.contains(m)) return m;
        }
        return "";
    }

    private HttpRequest.Builder baseBuilder(String url) {
        return HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMillis((long) (timeout * 1000)))
                .header("User-Agent", ua)
                .header("Accept", "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "zh-CN,zh;q=0.9");
    }

    private void checkRobots(String url) {
        if (!respectRobots) return;
        RobotsRules rp = robots(url);
        if (rp != null && !rp.canFetch(ua, url)) {
            throw new RobotsDisallowed("robots.txt 不允许采集：" + url);
        }
    }

    private RobotsRules robots(String url) {
        String key;
        try {
            URI u = URI.create(url);
            String authority = u.getRawAuthority();
            if (authority == null) return null;
            key = u.getScheme() + "://" + authority;
        } catch (Exception e) {
            return null;
        }
        long now = System.currentTimeMillis() / 1000L;
        synchronized (ROBOTS_LOCK) {
            RobotsCacheEntry cached = ROBOTS_CACHE.get(key);
            if (cached != null && now - cached.at < 3600) return cached.rules;
        }
        RobotsRules rp = null;
        try {
            HttpRequest req = baseBuilder(key + "/robots.txt").timeout(Duration.ofSeconds(10)).GET().build();
            HttpResponse<byte[]> res = client.send(req, HttpResponse.BodyHandlers.ofByteArray());
            String body = res.statusCode() == 200 ? decodeBody(res.body(), res.headers().firstValue("content-type").orElse("")) : "";
            String head = body.length() > 500 ? body.substring(0, 500).toLowerCase(Locale.ROOT) : body.toLowerCase(Locale.ROOT);
            if (!body.isEmpty() && !head.contains("<html")) {
                rp = new RobotsRules();
                rp.parse(List.of(body.split("\\r?\\n")));
            }
        } catch (Exception e) {
            rp = null;
        }
        synchronized (ROBOTS_LOCK) {
            ROBOTS_CACHE.put(key, new RobotsCacheEntry(now, rp));
        }
        return rp;
    }

    private void guard(int status, String url) {
        if (status == 403 || status == 429) {
            throw new StopCrawl("站点返回 " + status + "（可能被限频），已停止本次采集：" + url);
        }
        if (status >= 400) {
            throw new FetchException("HTTP " + status);
        }
    }

    private static Charset charsetFromContentType(String contentType) {
        if (contentType == null) return null;
        Matcher m = Pattern.compile("(?i)charset\\s*=\\s*[\"']?([^;\\s\"']+)").matcher(contentType);
        if (m.find()) {
            try {
                return Charset.forName(m.group(1).trim());
            } catch (Exception ignored) {}
        }
        return null;
    }

    private static String decodeBody(byte[] bytes, String contentType) {
        Charset cs = charsetFromContentType(contentType);
        if (cs == null || cs.name().equalsIgnoreCase("iso-8859-1") || cs.name().equalsIgnoreCase("ascii")) {
            String text = new String(bytes, StandardCharsets.UTF_8);
            String head = text.length() > 2000 ? text.substring(0, 2000) : text;
            if (head.toLowerCase(Locale.ROOT).contains("charset=gb")) {
                return new String(bytes, Charset.forName("GB18030"));
            }
            return text;
        }
        return new String(bytes, cs);
    }

    public String get(String url) {
        return get(url, null, true);
    }

    public String get(String url, Double interval) {
        return get(url, interval, true);
    }

    public String get(String url, Double interval, boolean checkBlock) {
        checkRobots(url);
        String domain = Urls.host(url);
        LIMITER.waitFor(domain, interval != null ? interval : this.interval);
        requestCount++;
        try {
            HttpRequest req = baseBuilder(url).GET().build();
            HttpResponse<byte[]> res = client.send(req, HttpResponse.BodyHandlers.ofByteArray());
            guard(res.statusCode(), url);
            String text = decodeBody(res.body(), res.headers().firstValue("content-type").orElse(""));
            if (checkBlock) {
                String marker = looksBlocked(text);
                if (!marker.isEmpty() && text.length() < 20000) {
                    throw new StopCrawl("站点提示「" + marker + "」，已停止本次采集（系统不会绕过验证/限频）：" + url);
                }
            }
            return text;
        } catch (StopCrawl | RobotsDisallowed e) {
            throw e;
        } catch (RuntimeException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new FetchException("网络错误：InterruptedException " + e.getMessage(), e);
        } catch (Exception e) {
            throw new FetchException("网络错误：" + e.getClass().getSimpleName() + " " + e.getMessage(), e);
        }
    }

    public Response postForm(String url, Map<String, String> data, Map<String, String> headers, Double interval) {
        checkRobots(url);
        String domain = Urls.host(url);
        LIMITER.waitFor(domain, interval != null ? interval : this.interval);
        requestCount++;
        StringBuilder form = new StringBuilder();
        if (data != null) {
            for (Map.Entry<String, String> e : data.entrySet()) {
                if (form.length() > 0) form.append("&");
                form.append(URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8));
                form.append("=");
                form.append(URLEncoder.encode(e.getValue() == null ? "" : e.getValue(), StandardCharsets.UTF_8));
            }
        }
        try {
            HttpRequest.Builder b = baseBuilder(url)
                    .header("Content-Type", "application/x-www-form-urlencoded");
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    String key = e.getKey();
                    if (key == null) continue;
                    if (key.equalsIgnoreCase("Content-Type")) b.setHeader(key, e.getValue());
                    else b.header(key, e.getValue());
                }
            }
            b.POST(HttpRequest.BodyPublishers.ofString(form.toString(), StandardCharsets.UTF_8));
            HttpResponse<byte[]> res = client.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
            guard(res.statusCode(), url);
            String body = decodeBody(res.body(), res.headers().firstValue("content-type").orElse(""));
            return new Response(res.statusCode(), body, res.headers());
        } catch (StopCrawl | RobotsDisallowed e) {
            throw e;
        } catch (RuntimeException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new FetchException("网络错误：InterruptedException " + e.getMessage(), e);
        } catch (Exception e) {
            throw new FetchException("网络错误：" + e.getClass().getSimpleName() + " " + e.getMessage(), e);
        }
    }

    public Map<String, Object> download(String url, Path dest, int maxMb, Double interval) {
        checkRobots(url);
        String domain = Urls.host(url);
        LIMITER.waitFor(domain, interval != null ? interval : this.interval);
        requestCount++;
        try {
            if (dest.getParent() != null) Files.createDirectories(dest.getParent());
            HttpRequest req = baseBuilder(url).GET().build();
            HttpResponse<InputStream> res = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
            int status = res.statusCode();
            guard(status, url);
            String contentType = res.headers().firstValue("content-type").orElse("");
            String disposition = res.headers().firstValue("content-disposition").orElse("");
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            long size = 0;
            try (InputStream in = res.body(); OutputStream out = Files.newOutputStream(dest)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    size += n;
                    if (size > (long) maxMb * 1024 * 1024) {
                        throw new IllegalArgumentException("附件超过 " + maxMb + "MB，已跳过");
                    }
                    md.update(buf, 0, n);
                    out.write(buf, 0, n);
                }
            }
            StringBuilder hex = new StringBuilder();
            for (byte b : md.digest()) hex.append(String.format("%02x", b));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("size", size);
            out.put("sha256", hex.toString());
            out.put("content_type", contentType);
            out.put("disposition", disposition);
            return out;
        } catch (StopCrawl | RobotsDisallowed e) {
            throw e;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new FetchException("网络错误：InterruptedException " + e.getMessage(), e);
        } catch (Exception e) {
            throw new FetchException("网络错误：" + e.getClass().getSimpleName() + " " + e.getMessage(), e);
        }
    }

    public Map<String, Object> download(String url, Path dest, int maxMb) {
        return download(url, dest, maxMb, null);
    }
}
