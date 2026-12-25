package com.aitoubiao.controller;

import com.aitoubiao.common.ApiException;
import com.aitoubiao.common.Db;
import com.aitoubiao.common.Json;
import com.aitoubiao.common.Payload;
import com.aitoubiao.common.Time;
import com.aitoubiao.config.AppProperties;
import com.aitoubiao.service.JobsService;
import com.aitoubiao.service.LlmService;
import com.aitoubiao.service.NotifyService;
import com.aitoubiao.service.SchedulerService;
import com.aitoubiao.service.SecurityService;
import com.aitoubiao.service.SettingsService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.time.format.DateTimeFormatter;
import java.util.*;

@RestController
@RequestMapping("/api")
public class SystemController {
    private final Db db;
    private final SecurityService security;
    private final SettingsService settings;
    private final LlmService llm;
    private final NotifyService notify;
    private final JobsService jobs;
    private final SchedulerService scheduler;
    private final AppProperties props;

    public SystemController(Db db, SecurityService security, SettingsService settings, LlmService llm,
                            NotifyService notify, JobsService jobs, SchedulerService scheduler, AppProperties props) {
        this.db = db; this.security = security; this.settings = settings; this.llm = llm;
        this.notify = notify; this.jobs = jobs; this.scheduler = scheduler; this.props = props;
    }

    private Map<String, Object> user(HttpServletRequest req) { return security.currentUser(req); }

    @GetMapping("/settings")
    public Map<String, Object> getSettings(HttpServletRequest req) {
        security.require(req, "admin");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("settings", settings.masked());
        out.put("presets", LlmService.PRESETS);
        out.put("llm_enabled", llm.enabled());
        out.put("next_runs", scheduler.nextRuns());
        return out;
    }

    @PutMapping("/settings")
    public Map<String, Object> putSettings(@RequestBody(required = false) Map<String, Object> payload, HttpServletRequest req) {
        Map<String, Object> u = security.require(req, "admin");
        if (payload == null) payload = Map.of();
        List<String> changed = settings.putAll(payload);
        scheduler.configure();
        String joined = String.join("、", changed);
        db.audit(u, "修改系统设置", joined.length() > 500 ? joined.substring(0, 500) : joined);
        return getSettings(req);
    }

    @PostMapping("/settings/llm_test")
    public Map<String, Object> llmTest(@RequestBody(required = false) Map<String, Object> payload, HttpServletRequest req) {
        security.require(req, "admin");
        if (payload == null) payload = Map.of();
        Map<String, Object> cfg = llm.config();
        for (String k : new String[]{"provider", "base_url", "model"}) {
            Object v = payload.get(k);
            if (v != null && !String.valueOf(v).isBlank()) {
                String s = String.valueOf(v);
                if (k.equals("base_url")) s = s.replaceAll("/+$", "");
                cfg.put(k, s);
            }
        }
        Object key = payload.get("api_key");
        if (key != null && !String.valueOf(key).isBlank() && !String.valueOf(key).contains("…")) cfg.put("api_key", String.valueOf(key));
        try {
            return llm.testConnection(cfg);
        } catch (Exception e) {
            throw ApiException.bad("连接失败：" + e.getMessage());
        }
    }

    @PostMapping("/settings/notify_test")
    public Map<String, Object> notifyTest(HttpServletRequest req) {
        security.require(req, "admin");
        if (!notify.hasChannels()) throw ApiException.bad("还没有配置任何群机器人地址");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("results", notify.push("AI智能投标系统 · 推送测试", "如果你在群里看到这条消息，说明推送配置成功。"));
        return out;
    }

    @PostMapping("/desktop/quit")
    public Map<String, Object> desktopQuit(HttpServletRequest req) {
        Map<String, Object> u = security.require(req, "admin");
        if (!props.isDesktop()) throw ApiException.notFound("只有本机版可以从网页退出程序");
        db.audit(u, "退出程序");
        new Thread(() -> { try { Thread.sleep(800); } catch (InterruptedException ignored) { } Runtime.getRuntime().halt(0); }).start();
        return Map.of("ok", true);
    }

    @PostMapping("/digest/run")
    public Map<String, Object> runDigest(HttpServletRequest req) {
        security.require(req, "admin", "manager");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("markdown", notify.dailyDigest());
        out.put("reminders", notify.dailyReminders());
        return out;
    }

    @GetMapping("/stats/dashboard")
    public Map<String, Object> dashboard(@RequestParam(value = "company_id", required = false, defaultValue = "0") long companyId, HttpServletRequest req) {
        user(req);
        String today = Time.today();
        String since7 = Time.daysAgo(7);
        String cf = companyId != 0 ? " AND m.company_id = ?" : "";
        List<Object> cp = companyId != 0 ? List.of(companyId) : List.of();
        String pf = companyId != 0 ? " AND company_id = ?" : "";
        String nowMin = Time.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("notices_today", db.count("SELECT COUNT(*) FROM notices WHERE created_at >= ?", today));
        data.put("notices_7d", db.count("SELECT COUNT(*) FROM notices WHERE created_at >= ?", since7));
        Object[] a1 = prepend(today, cp);
        data.put("matches_today", db.count("SELECT COUNT(*) FROM matches m WHERE m.created_at >= ?" + cf, a1));
        Object[] a2 = prepend(nowMin, cp);
        data.put("matches_new", db.count("SELECT COUNT(*) FROM matches m JOIN notices n ON n.id = m.notice_id WHERE m.status = 'new' AND n.notice_type = 'tender' AND (n.deadline = '' OR n.deadline >= ?)" + cf, a2));
        data.put("projects_active", db.count("SELECT COUNT(*) FROM projects WHERE status IN ('evaluating','preparing','reviewing','ready')" + pf, cp.toArray()));
        data.put("projects_submitted", db.count("SELECT COUNT(*) FROM projects WHERE status IN ('submitted','opened')" + pf, cp.toArray()));
        data.put("bond_outstanding", db.scalar("SELECT COALESCE(SUM(bond_amount),0) FROM projects WHERE bond_status = 'paid'" + pf, cp.toArray()));
        data.put("llm_enabled", llm.enabled());
        List<Object> args3 = new ArrayList<>(); args3.add(nowMin); args3.addAll(cp); args3.add(since7);
        data.put("top_matches", db.q("SELECT m.id AS match_id, m.score, m.level, m.company_id, c.short_name, c.name AS company_name, n.id, n.title, n.deadline, n.budget, n.region " +
                "FROM matches m JOIN notices n ON n.id = m.notice_id JOIN companies c ON c.id = m.company_id " +
                "WHERE m.status IN ('new','fav') AND n.notice_type = 'tender' AND m.level != '不能投' AND (n.deadline = '' OR n.deadline >= ?)" + cf +
                " ORDER BY (CASE WHEN m.created_at >= ? THEN 0 ELSE 1 END), m.score DESC LIMIT 10", args3.toArray()));
        List<Map<String, Object>> upcoming = new ArrayList<>(notify.upcomingDeadlines(10));
        if (companyId != 0) upcoming = upcoming.stream().filter(x -> {
            Object v = db.scalar("SELECT company_id FROM projects WHERE id = ?", x.get("project_id"));
            return v instanceof Number n && n.longValue() == companyId;
        }).toList();
        data.put("upcoming", upcoming.size() > 15 ? upcoming.subList(0, 15) : upcoming);
        String expSql = "SELECT l.id, l.name, l.valid_to, c.name AS company_name FROM library_items l JOIN companies c ON c.id = l.company_id " +
                "WHERE l.valid_to != '' AND l.valid_to <= ?" + (companyId != 0 ? " AND l.company_id = ?" : "") + " ORDER BY l.valid_to LIMIT 10";
        List<Object> expArgs = new ArrayList<>(); expArgs.add(Time.plusDays(60)); expArgs.addAll(cp);
        data.put("expiring", db.q(expSql, expArgs.toArray()));
        data.put("sources", db.q("SELECT id, name, enabled, last_run_at, last_status, last_message, paused_until FROM sources ORDER BY id"));
        Map<String, Object> setup = new LinkedHashMap<>();
        setup.put("companies", db.count("SELECT COUNT(*) FROM companies"));
        setup.put("subscriptions", db.count("SELECT COUNT(*) FROM subscriptions WHERE enabled = 1"));
        setup.put("library", db.count("SELECT COUNT(*) FROM library_items"));
        setup.put("notify", notify.hasChannels());
        data.put("setup", setup);
        return data;
    }

    private static Object[] prepend(Object first, List<Object> rest) {
        List<Object> all = new ArrayList<>(); all.add(first); all.addAll(rest); return all.toArray();
    }

    @GetMapping("/stats/overview")
    public Map<String, Object> overview(@RequestParam(value = "months", required = false, defaultValue = "6") int months,
                                        @RequestParam(value = "company_id", required = false, defaultValue = "0") long companyId, HttpServletRequest req) {
        user(req);
        String since = Time.now().minusDays(30L * months).format(DateTimeFormatter.ofPattern("yyyy-MM")) + "-01";
        String pf = companyId != 0 ? " AND company_id = ?" : "";
        List<Object> cp = companyId != 0 ? List.of(companyId) : List.of();
        Object[] a = prepend(since, cp);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("by_status", db.q("SELECT status, COUNT(*) AS n FROM projects WHERE created_at >= ?" + pf + " GROUP BY status", a));
        List<Map<String, Object>> monthly = db.q("SELECT substr(created_at,1,7) AS month, COUNT(*) AS projects, " +
                "SUM(CASE WHEN status IN ('submitted','opened','won','lost') THEN 1 ELSE 0 END) AS submitted, " +
                "SUM(CASE WHEN status = 'won' THEN 1 ELSE 0 END) AS won, " +
                "SUM(CASE WHEN status = 'won' THEN COALESCE(result_amount, bid_amount, 0) ELSE 0 END) AS won_amount " +
                "FROM projects WHERE created_at >= ?" + pf + " GROUP BY month ORDER BY month", a);
        Map<String, Long> fm = new LinkedHashMap<>();
        for (Map<String, Object> r : db.q("SELECT substr(created_at,1,7) AS month, COUNT(*) AS n FROM notices WHERE created_at >= ? GROUP BY month", since))
            fm.put(String.valueOf(r.get("month")), ((Number) r.get("n")).longValue());
        Map<String, Long> mm = new LinkedHashMap<>();
        for (Map<String, Object> r : db.q("SELECT substr(created_at,1,7) AS month, COUNT(*) AS n FROM matches WHERE created_at >= ?" + (companyId != 0 ? " AND company_id = ?" : "") + " GROUP BY month", a))
            mm.put(String.valueOf(r.get("month")), ((Number) r.get("n")).longValue());
        Map<String, Map<String, Object>> mrow = new LinkedHashMap<>();
        for (Map<String, Object> r : monthly) mrow.put(String.valueOf(r.get("month")), r);
        TreeSet<String> monthsSet = new TreeSet<>(); monthsSet.addAll(fm.keySet()); monthsSet.addAll(mm.keySet()); monthsSet.addAll(mrow.keySet());
        List<Map<String, Object>> series = new ArrayList<>();
        for (String m : monthsSet) {
            Map<String, Object> r = mrow.getOrDefault(m, Map.of());
            Map<String, Object> it = new LinkedHashMap<>();
            it.put("month", m); it.put("notices", fm.getOrDefault(m, 0L)); it.put("matches", mm.getOrDefault(m, 0L));
            it.put("projects", r.getOrDefault("projects", 0)); it.put("submitted", r.getOrDefault("submitted", 0));
            it.put("won", r.getOrDefault("won", 0)); it.put("won_amount", r.getOrDefault("won_amount", 0));
            series.add(it);
        }
        out.put("series", series);
        Map<String, Object> decided = db.q1("SELECT SUM(CASE WHEN status='won' THEN 1 ELSE 0 END) AS won, SUM(CASE WHEN status IN ('won','lost') THEN 1 ELSE 0 END) AS decided FROM projects WHERE created_at >= ?" + pf, a);
        Object won = decided == null ? null : decided.get("won");
        Object dec = decided == null ? null : decided.get("decided");
        double wonN = won == null ? 0 : ((Number) won).doubleValue();
        double decN = dec == null ? 0 : ((Number) dec).doubleValue();
        out.put("win_rate", decN > 0 ? (Object) (wonN / decN) : null);
        out.put("won", won == null ? 0 : won);
        out.put("decided", dec == null ? 0 : dec);
        out.put("by_region", db.q("SELECT COALESCE(NULLIF(region,''),'未知') AS region, COUNT(*) AS n, SUM(CASE WHEN status='won' THEN 1 ELSE 0 END) AS won FROM projects WHERE created_at >= ?" + pf + " GROUP BY 1 ORDER BY n DESC LIMIT 10", a));
        out.put("competitors", db.q("SELECT winner, COUNT(*) AS n FROM projects WHERE winner != '' AND status = 'lost' AND created_at >= ?" + pf + " GROUP BY winner ORDER BY n DESC LIMIT 10", a));
        String aiSince = Time.daysAgo(30);
        out.put("ai_usage_30d", db.q1("SELECT COUNT(*) AS calls, COALESCE(SUM(prompt_tokens),0) AS pt, COALESCE(SUM(completion_tokens),0) AS ct FROM ai_usage WHERE created_at >= ?", aiSince));
        return out;
    }

    @GetMapping("/notifications")
    public Map<String, Object> notifications(@RequestParam(value = "unread", required = false, defaultValue = "0") int unread, HttpServletRequest req) {
        Map<String, Object> u = user(req);
        String sql = "SELECT * FROM notifications WHERE (user_id IS NULL OR user_id = ?)";
        if (unread != 0) sql += " AND read = 0";
        sql += " ORDER BY id DESC LIMIT 60";
        List<Map<String, Object>> rows = db.q(sql, u.get("id"));
        Object count = db.scalar("SELECT COUNT(*) FROM notifications WHERE (user_id IS NULL OR user_id = ?) AND read = 0", u.get("id"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", rows); out.put("unread", count);
        return out;
    }

    @PostMapping("/notifications/read")
    public Map<String, Object> markRead(@RequestBody(required = false) Map<String, Object> payload, HttpServletRequest req) {
        Map<String, Object> u = user(req);
        Object idsObj = payload == null ? null : payload.get("ids");
        if (idsObj instanceof List<?> list && !list.isEmpty()) {
            List<Long> ids = new ArrayList<>();
            for (Object o : list) if (o != null && String.valueOf(o).matches("\\d+")) ids.add(Long.parseLong(String.valueOf(o)));
            if (!ids.isEmpty()) {
                String ph = String.join(",", Collections.nCopies(ids.size(), "?"));
                db.ex("UPDATE notifications SET read = 1 WHERE id IN (" + ph + ")", ids.toArray());
            }
        } else {
            db.ex("UPDATE notifications SET read = 1 WHERE user_id IS NULL OR user_id = ?", u.get("id"));
        }
        return Map.of("ok", true);
    }

    @GetMapping("/jobs/{jid}")
    public Map<String, Object> job(@PathVariable long jid, HttpServletRequest req) {
        user(req);
        Map<String, Object> j = jobs.get(jid);
        if (j == null) throw ApiException.notFound("任务不存在");
        return j;
    }

    @GetMapping("/audit")
    public List<Map<String, Object>> audit(@RequestParam(value = "limit", required = false, defaultValue = "200") int limit, HttpServletRequest req) {
        security.require(req, "admin", "manager");
        return db.q("SELECT * FROM audit_logs ORDER BY id DESC LIMIT ?", Math.min(limit, 1000));
    }
}
