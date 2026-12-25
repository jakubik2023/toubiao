package com.aitoubiao.service;

import com.aitoubiao.common.Db;
import com.aitoubiao.common.Json;
import com.aitoubiao.common.Time;
import com.aitoubiao.crawler.CrawlerValues;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 站内通知 + 企业微信/钉钉/飞书群机器人推送 + 每日早报 + 节点提醒（移植自 app/notify.py）。 */
@Service
public class NotifyService {
    private final Db db;
    private final SettingsService settings;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    public NotifyService(Db db, SettingsService settings) {
        this.db = db;
        this.settings = settings;
    }

    private static String nvl(String s) { return s == null ? "" : s; }

    private static String cut(String s, int n) {
        if (s == null) return "";
        return s.length() > n ? s.substring(0, n) : s;
    }

    private static boolean pyTruthy(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        if (v instanceof Number n) return n.doubleValue() != 0;
        return !(v instanceof String s) || !s.isEmpty();
    }

    private static String nonEmptySetting(Map<String, Object> s, String key) {
        Object v = s.get(key);
        return v == null ? "" : String.valueOf(v);
    }

    /** Python int(s.get(k) or def) 语义。 */
    private static int intOr(Object v, int def) {
        if (v == null) return def;
        if (v instanceof Number n) return n.doubleValue() == 0 ? def : n.intValue();
        if (v instanceof String s0) {
            String s = s0.strip();
            if (s.isEmpty()) return def;
            try { return (int) Double.parseDouble(s); } catch (Exception e) { return def; }
        }
        return def;
    }

    private static String str(Object v) { return v == null ? "" : String.valueOf(v); }

    // ---------------------------------------------------------------- 站内通知

    public void add(String title, String body, String kind, String link, Long userId, String dedupKey) {
        if (title == null) title = "";
        if (body == null) body = "";
        if (kind == null) kind = "info";
        if (link == null) link = "";
        String t = cut(title, 200);
        String b = cut(body, 2000);
        db.ex("INSERT INTO notifications (user_id, kind, title, body, link, dedup_key, \"read\", created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, 0, ?) ON CONFLICT (dedup_key) DO NOTHING",
                userId, kind, t, b, link, dedupKey, Time.nowStr());
    }

    public void add(String title, String body, String kind, String link, Long userId) {
        add(title, body, kind, link, userId, null);
    }

    public void add(String title, String body, String kind, String link) {
        add(title, body, kind, link, null, null);
    }

    public void add(String title, String body) {
        add(title, body, "info", "", null, null);
    }

    // ---------------------------------------------------------------- 群机器人

    private static String hmacSha256Base64(byte[] key, byte[] message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return Base64.getEncoder().encodeToString(mac.doFinal(message));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String dingtalkUrl(String url, String secret) {
        if (secret == null || secret.isEmpty()) return url;
        String ts = String.valueOf(Math.round(System.currentTimeMillis()));
        String sign = hmacSha256Base64(secret.getBytes(StandardCharsets.UTF_8),
                (ts + "\n" + secret).getBytes(StandardCharsets.UTF_8));
        String sep = url.contains("?") ? "&" : "?";
        return url + sep + "timestamp=" + ts + "&sign=" + URLEncoder.encode(sign, StandardCharsets.UTF_8);
    }

    private static Map<String, Object> feishuSign(String secret) {
        String ts = String.valueOf(System.currentTimeMillis() / 1000L);
        String sign = hmacSha256Base64((ts + "\n" + secret).getBytes(StandardCharsets.UTF_8), new byte[0]);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("timestamp", ts);
        out.put("sign", sign);
        return out;
    }

    private HttpResponse<String> postJson(String url, Map<String, Object> body) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Json.encode(body), StandardCharsets.UTF_8))
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
    }

    /** 推送到已配置的群机器人，返回各渠道结果。 */
    public List<String> push(String title, String markdown) {
        Map<String, Object> s = settings.all();
        List<String> results = new ArrayList<>();
        String wecom = nonEmptySetting(s, "notify_wecom_webhook");
        if (!wecom.isEmpty()) {
            try {
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("msgtype", "markdown");
                Map<String, Object> md = new LinkedHashMap<>();
                md.put("content", cut("**" + title + "**\n" + markdown, 4000));
                body.put("markdown", md);
                results.add("企业微信：" + result(postJson(wecom, body)));
            } catch (Exception e) {
                results.add("企业微信：失败 " + e.getMessage());
            }
        }
        String ding = nonEmptySetting(s, "notify_dingtalk_webhook");
        if (!ding.isEmpty()) {
            try {
                String url = dingtalkUrl(ding, nonEmptySetting(s, "notify_dingtalk_secret"));
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("msgtype", "markdown");
                Map<String, Object> md = new LinkedHashMap<>();
                md.put("title", title);
                md.put("text", cut("### " + title + "\n" + markdown, 5000));
                body.put("markdown", md);
                results.add("钉钉：" + result(postJson(url, body)));
            } catch (Exception e) {
                results.add("钉钉：失败 " + e.getMessage());
            }
        }
        String feishu = nonEmptySetting(s, "notify_feishu_webhook");
        if (!feishu.isEmpty()) {
            try {
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("msg_type", "text");
                Map<String, Object> content = new LinkedHashMap<>();
                content.put("text", cut(title + "\n" + markdown, 4000));
                body.put("content", content);
                String secret = nonEmptySetting(s, "notify_feishu_secret");
                if (!secret.isEmpty()) body.putAll(feishuSign(secret));
                results.add("飞书：" + result(postJson(feishu, body)));
            } catch (Exception e) {
                results.add("飞书：失败 " + e.getMessage());
            }
        }
        return results;
    }

    private static String result(HttpResponse<String> r) {
        Object parsed = Json.parse(r.body(), null);
        if (!(parsed instanceof Map)) return "HTTP " + r.statusCode();
        Map<String, Object> data = CrawlerValues.map(parsed);
        Object code;
        if (data.containsKey("errcode")) code = data.get("errcode");
        else if (data.containsKey("code")) code = data.get("code");
        else if (data.containsKey("StatusCode")) code = data.get("StatusCode");
        else code = 0;
        boolean codeOk = code == null || (code instanceof Number n && n.doubleValue() == 0);
        if (r.statusCode() == 200 && codeOk) return "成功";
        Object err = data.get("errmsg");
        if (!pyTruthy(err)) err = data.get("msg");
        if (!pyTruthy(err)) err = data;
        return "失败 " + (err instanceof String s ? s : Json.encode(err));
    }

    public boolean hasChannels() {
        Map<String, Object> s = settings.all();
        return !nonEmptySetting(s, "notify_wecom_webhook").isEmpty()
                || !nonEmptySetting(s, "notify_dingtalk_webhook").isEmpty()
                || !nonEmptySetting(s, "notify_feishu_webhook").isEmpty();
    }

    // ---------------------------------------------------------------- 新标讯推送

    private static Double doubleOrNull(Object v) {
        if (v instanceof Number n) return n.doubleValue();
        if (v == null) return null;
        try { return Double.parseDouble(String.valueOf(v)); } catch (Exception e) { return null; }
    }

    public int pushNewMatches() { return pushNewMatches(60); }

    public int pushNewMatches(double minScore) {
        List<Map<String, Object>> rows = db.q(
                "SELECT m.id, m.score, m.level, c.short_name, c.name AS cname, n.title, n.deadline, n.budget, n.region "
                        + "FROM matches m JOIN notices n ON n.id = m.notice_id JOIN companies c ON c.id = m.company_id "
                        + "WHERE m.notified = 0 AND m.status = 'new' AND m.score >= ? AND n.notice_type = 'tender' "
                        + "ORDER BY m.score DESC LIMIT 30",
                minScore);
        if (rows.isEmpty()) return 0;
        List<String> lines = new ArrayList<>();
        int limit = Math.min(rows.size(), 15);
        for (int i = 0; i < limit; i++) {
            Map<String, Object> r = rows.get(i);
            String who = CrawlerValues.firstNonEmpty(str(r.get("short_name")), str(r.get("cname")));
            String dl = CrawlerValues.firstNonEmpty(str(r.get("deadline")), "未知");
            dl = cut(dl, 16);
            Double budget = doubleOrNull(r.get("budget"));
            String budgetText = TextUtil.fmtAmount(budget);
            if (budgetText.isEmpty()) budgetText = "未知";
            int score = r.get("score") instanceof Number n ? (int) n.doubleValue() : 0;
            lines.add("- 【" + str(r.get("level")) + "·" + score + "分】" + cut(str(r.get("title")), 40)
                    + "｜" + who + "｜" + str(r.get("region")) + "｜预算" + budgetText + "｜截止" + dl);
        }
        if (rows.size() > 15) {
            lines.add("……另有 " + (rows.size() - 15) + " 条，请登录系统查看");
        }
        String md = String.join("\n", lines);
        String title = "新增 " + rows.size() + " 条匹配标讯";
        add(title, md, "match", "#/notices", null, "newmatch:" + cut(Time.nowStr(), 16));
        if (hasChannels()) push(title, md);
        StringBuilder ids = new StringBuilder();
        for (Map<String, Object> r : rows) {
            if (ids.length() > 0) ids.append(',');
            ids.append(str(r.get("id")));
        }
        db.ex("UPDATE matches SET notified = 1 WHERE id IN (" + ids + ")");
        return rows.size();
    }

    // ---------------------------------------------------------------- 每日早报 & 节点提醒

    public String dailyDigest() {
        Map<String, Object> s = settings.all();
        int topN = intOr(s.get("digest_top_n"), 15);
        String since = Time.now().minusDays(1).format(Time.FULL);
        long newNotices = db.count("SELECT COUNT(*) FROM notices WHERE created_at >= ?", since);
        List<Map<String, Object>> rows = db.q(
                "SELECT m.score, m.level, c.short_name, c.name AS cname, n.title, n.deadline, n.budget "
                        + "FROM matches m JOIN notices n ON n.id = m.notice_id JOIN companies c ON c.id = m.company_id "
                        + "WHERE m.created_at >= ? AND m.status IN ('new','fav') AND n.notice_type = 'tender' AND m.level != '不能投' "
                        + "ORDER BY m.score DESC LIMIT ?",
                since, topN);
        List<String> lines = new ArrayList<>();
        lines.add("过去 24 小时新采集公告 " + newNotices + " 条，匹配到 " + rows.size() + " 条值得关注：");
        for (Map<String, Object> r : rows) {
            String who = CrawlerValues.firstNonEmpty(str(r.get("short_name")), str(r.get("cname")));
            String dl = CrawlerValues.firstNonEmpty(str(r.get("deadline")), "未知");
            lines.add("- 【" + str(r.get("level")) + "】" + cut(str(r.get("title")), 42)
                    + "（" + who + "，截止 " + cut(dl, 10) + "）");
        }
        List<Map<String, Object>> upcoming = upcomingDeadlines(3);
        if (!upcoming.isEmpty()) {
            lines.add("");
            lines.add("近 3 天的投标节点：");
            for (int i = 0; i < Math.min(upcoming.size(), 10); i++) {
                Map<String, Object> u = upcoming.get(i);
                lines.add("- " + cut(str(u.get("when")), 16) + " " + str(u.get("what")) + "：" + str(u.get("project")));
            }
        }
        String md = String.join("\n", lines);
        String nowStr = Time.nowStr();
        add("每日标讯早报", md, "digest", "#/dashboard", null, "digest:" + cut(nowStr, 10));
        if (hasChannels()) push("每日标讯早报 " + cut(nowStr, 10), md);
        return md;
    }

    public List<Map<String, Object>> upcomingDeadlines() { return upcomingDeadlines(7); }

    public List<Map<String, Object>> upcomingDeadlines(int days) {
        String end = Time.now().plusDays(days).format(HM);
        String start = Time.now().format(HM);
        List<Map<String, Object>> out = new ArrayList<>();
        String[][] fields = {
                {"signup_deadline", "报名/获取文件截止"},
                {"clarify_deadline", "答疑/澄清截止"},
                {"bond_deadline", "保证金缴纳截止"},
                {"deadline", "投标截止"},
                {"open_time", "开标"}
        };
        List<Map<String, Object>> projects = db.q(
                "SELECT id, name, company_id, status, signup_deadline, clarify_deadline, bond_deadline, deadline, open_time "
                        + "FROM projects WHERE status IN ('evaluating','preparing','reviewing','submitted')");
        for (Map<String, Object> p : projects) {
            String status = str(p.get("status"));
            for (String[] f : fields) {
                String v = str(p.get(f[0]));
                if (v.isEmpty()) continue;
                String v16 = cut(v, 16);
                if (start.compareTo(v16) <= 0 && v16.compareTo(end) <= 0) {
                    boolean isEarly = f[0].equals("signup_deadline") || f[0].equals("clarify_deadline")
                            || f[0].equals("bond_deadline") || f[0].equals("deadline");
                    if (isEarly && status.equals("submitted") && !f[0].equals("deadline")) continue;
                    Map<String, Object> u = new LinkedHashMap<>();
                    u.put("project_id", p.get("id"));
                    u.put("project", p.get("name"));
                    u.put("what", f[1]);
                    u.put("when", v);
                    out.add(u);
                }
            }
        }
        out.sort(Comparator.comparing(m -> str(m.get("when"))));
        return out;
    }

    private static int weekOfYearMondayZeroBased(LocalDate d) {
        int yday = d.getDayOfYear() - 1;
        int wday = d.getDayOfWeek().getValue() - 1;
        return (yday + 7 - wday) / 7;
    }

    public int dailyReminders() {
        Map<String, Object> s = settings.all();
        Object remindObj = s.get("remind_days");
        String remindStr = pyTruthy(remindObj) ? String.valueOf(remindObj) : "7,3,1";
        if (remindStr.isEmpty()) remindStr = "7,3,1";
        List<Integer> remindDays = new ArrayList<>();
        for (String x : remindStr.split(",")) {
            String t = x.strip();
            if (!t.isEmpty() && t.chars().allMatch(Character::isDigit)) {
                try { remindDays.add(Integer.parseInt(t)); } catch (Exception ignored) {}
            }
        }
        int warnDays = intOr(s.get("expire_warn_days"), 30);
        int count = 0;
        LocalDateTime today = Time.now();
        LocalDate todayDate = today.toLocalDate();
        String todayStr = today.format(Time.DAY);

        int maxDays = remindDays.isEmpty() ? 7 : Collections.max(remindDays);
        for (Map<String, Object> u : upcomingDeadlines(maxDays)) {
            LocalDateTime dt = TextUtil.toDt(str(u.get("when")));
            if (dt == null) continue;
            long left = ChronoUnit.DAYS.between(dt.toLocalDate(), todayDate);
            if (remindDays.contains((int) left) || left == 0) {
                String pid = str(u.get("project_id"));
                String key = "remind:" + pid + ":" + str(u.get("what")) + ":" + left;
                add(str(u.get("what")) + "还有 " + left + " 天：" + str(u.get("project")),
                        "时间：" + str(u.get("when")), "deadline", "#/projects/" + pid, null, key);
                count++;
            }
        }

        String limit = today.plusDays(warnDays).format(Time.DAY);
        List<Map<String, Object>> rows = db.q(
                "SELECT l.id, l.name, l.valid_to, l.category, c.name AS cname FROM library_items l JOIN companies c ON c.id = l.company_id "
                        + "WHERE l.valid_to != '' AND l.valid_to <= ? ORDER BY l.valid_to",
                limit);
        for (Map<String, Object> r : rows) {
            String validTo = str(r.get("valid_to"));
            String state = validTo.compareTo(todayStr) < 0 ? "已过期" : "即将到期";
            String key = "expire:" + str(r.get("id")) + ":" + validTo + ":" + state;
            add(state + "：" + str(r.get("cname")) + "「" + str(r.get("name")) + "」",
                    "有效期至 " + validTo + "，请及时续期，避免投标时资质失效", "expire", "#/library", null, key);
            count++;
        }

        rows = db.q(
                "SELECT p.id, p.platform_name, p.ca_expire, p.ca_holder, c.name AS cname FROM platform_accounts p JOIN companies c ON c.id = p.company_id "
                        + "WHERE p.ca_expire != '' AND p.ca_expire <= ?",
                limit);
        for (Map<String, Object> r : rows) {
            String caExpire = str(r.get("ca_expire"));
            String key = "ca:" + str(r.get("id")) + ":" + caExpire;
            String holder = CrawlerValues.firstNonEmpty(str(r.get("ca_holder")), "未填");
            add("CA 证书即将到期：" + str(r.get("platform_name")),
                    str(r.get("cname")) + "，持有人 " + holder + "，到期 " + caExpire,
                    "expire", "#/accounts", null, key);
            count++;
        }

        rows = db.q(
                "SELECT id, name, bond_amount, open_time FROM projects WHERE bond_status = 'paid' AND result IN ('won','lost') "
                        + "AND open_time != '' AND open_time <= ?",
                today.minusDays(15).format(Time.DAY));
        String weekKey = String.format(Locale.ROOT, "%d-%02d", todayDate.getYear(), weekOfYearMondayZeroBased(todayDate));
        for (Map<String, Object> r : rows) {
            String key = "bond:" + str(r.get("id")) + ":" + weekKey;
            Double bondAmount = doubleOrNull(r.get("bond_amount"));
            add("保证金待退还：" + str(r.get("name")),
                    "金额 " + TextUtil.fmtAmount(bondAmount) + "，开标已超过 15 天，请跟进退还",
                    "bond", "#/projects/" + str(r.get("id")), null, key);
            count++;
        }

        if (count > 0 && hasChannels()) {
            rows = db.q("SELECT title FROM notifications WHERE created_at >= ? AND kind IN ('deadline','expire','bond')", todayStr);
            if (!rows.isEmpty()) {
                List<String> titles = new ArrayList<>();
                for (int i = 0; i < Math.min(rows.size(), 20); i++) titles.add("- " + str(rows.get(i).get("title")));
                push("今日提醒", String.join("\n", titles));
            }
        }
        return count;
    }
}
