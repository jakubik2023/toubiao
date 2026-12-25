package com.aitoubiao.controller;

import com.aitoubiao.common.ApiException;
import com.aitoubiao.common.Db;
import com.aitoubiao.common.Json;
import com.aitoubiao.common.Payload;
import com.aitoubiao.common.Time;
import com.aitoubiao.crawler.Fetcher;
import com.aitoubiao.service.CrawlerService;
import com.aitoubiao.service.ExtractService;
import com.aitoubiao.service.JobsService;
import com.aitoubiao.service.LlmService;
import com.aitoubiao.service.MatchingService;
import com.aitoubiao.service.NotifyService;
import com.aitoubiao.service.SecurityService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.*;

/** 标讯中心：列表/详情/AI 解读/导入、匹配结果处理、采集来源（移植自 app/routers/notices.py）。 */
@RestController
@RequestMapping("/api")
public class NoticesController {
    private static final List<String> SOURCE_FIELDS = List.of("name", "description", "enabled");
    private final Db db;
    private final SecurityService security;
    private final CrawlerService crawler;
    private final MatchingService matching;
    private final LlmService llm;
    private final NotifyService notify;
    private final JobsService jobs;

    public NoticesController(Db db, SecurityService security, CrawlerService crawler, MatchingService matching,
                             LlmService llm, NotifyService notify, JobsService jobs) {
        this.db = db; this.security = security; this.crawler = crawler; this.matching = matching;
        this.llm = llm; this.notify = notify; this.jobs = jobs;
    }

    private Map<String, Object> user(HttpServletRequest req) { return security.currentUser(req); }

    private static Map<String, Object> obj(Object v) {
        if (v instanceof Map<?, ?> m) {
            @SuppressWarnings("unchecked") Map<String, Object> out = (Map<String, Object>) m;
            return out;
        }
        return new LinkedHashMap<>();
    }

    private static Object jload(Object raw, Object fallback) {
        if (raw == null) return fallback;
        Object parsed = Json.parse(String.valueOf(raw), fallback);
        return parsed == null ? fallback : parsed;
    }

    private Map<String, Object> matchOut(Map<String, Object> m) {
        if (m == null) return null;
        Map<String, Object> out = new LinkedHashMap<>(m);
        out.put("reasons", jload(out.get("reasons_json"), new ArrayList<>()));
        out.put("missing", jload(out.get("missing_json"), new ArrayList<>()));
        out.remove("reasons_json");
        out.remove("missing_json");
        return out;
    }

    // ------------------------------------------------------------ 标讯

    @GetMapping("/notices")
    public Map<String, Object> listNotices(@RequestParam(value = "company_id", defaultValue = "0") long companyId,
                                           @RequestParam(value = "only_matched", defaultValue = "1") int onlyMatched,
                                           @RequestParam(value = "level", defaultValue = "") String level,
                                           @RequestParam(value = "status", defaultValue = "") String status,
                                           @RequestParam(value = "notice_type", defaultValue = "") String noticeType,
                                           @RequestParam(value = "region", defaultValue = "") String region,
                                           @RequestParam(value = "q", defaultValue = "") String q,
                                           @RequestParam(value = "date_from", defaultValue = "") String dateFrom,
                                           @RequestParam(value = "date_to", defaultValue = "") String dateTo,
                                           @RequestParam(value = "hide_expired", defaultValue = "0") int hideExpired,
                                           @RequestParam(value = "sort", defaultValue = "score") String sort,
                                           @RequestParam(value = "page", defaultValue = "1") int page,
                                           @RequestParam(value = "size", defaultValue = "30") int size,
                                           HttpServletRequest req) {
        user(req);
        size = Math.max(5, Math.min(100, size));
        if (page < 1) page = 1;
        List<String> where = new ArrayList<>();
        where.add("n.dup_of IS NULL");
        List<Object> params = new ArrayList<>();
        String join = "";
        if (companyId != 0 || onlyMatched != 0) {
            join = "JOIN matches m ON m.notice_id = n.id JOIN companies c ON c.id = m.company_id";
            if (companyId != 0) { where.add("m.company_id = ?"); params.add(companyId); }
            if (!level.isEmpty()) { where.add("m.level = ?"); params.add(level); }
            if (!status.isEmpty()) { where.add("m.status = ?"); params.add(status); }
            else where.add("m.status != 'ignored'");
        }
        if (!noticeType.isEmpty()) { where.add("n.notice_type = ?"); params.add(noticeType); }
        if (!region.isEmpty()) {
            where.add("(n.region LIKE ? OR n.purchaser LIKE ?)");
            params.add("%" + region + "%"); params.add("%" + region + "%");
        }
        if (!q.isEmpty()) {
            where.add("(n.title LIKE ? OR n.purchaser LIKE ? OR n.project_no LIKE ?)");
            params.add("%" + q + "%"); params.add("%" + q + "%"); params.add("%" + q + "%");
        }
        if (!dateFrom.isEmpty()) { where.add("n.publish_time >= ?"); params.add(dateFrom); }
        if (!dateTo.isEmpty()) { where.add("n.publish_time <= ?"); params.add(dateTo + " 23:59"); }
        if (hideExpired != 0) {
            where.add("(n.deadline = '' OR n.deadline >= ?)");
            params.add(Time.nowStr().substring(0, Math.min(16, Time.nowStr().length())));
        }
        String order;
        if ("score".equals(sort)) order = !join.isEmpty() ? "m.score DESC, n.publish_time DESC" : "n.publish_time DESC";
        else if ("publish".equals(sort)) order = "n.publish_time DESC";
        else if ("deadline".equals(sort)) order = "CASE WHEN n.deadline = '' THEN 1 ELSE 0 END, n.deadline ASC";
        else if ("budget".equals(sort)) order = "n.budget IS NULL, n.budget DESC";
        else order = "n.publish_time DESC";
        String cols = "n.id, n.title, n.notice_type, n.type_label, n.publish_time, n.region, n.purchaser, n.budget, n.deadline, "
                + "n.source_name, n.detail_fetched, n.category, n.url";
        if (!join.isEmpty()) {
            cols += ", m.id AS m_id, m.company_id AS m_company_id, c.name AS m_company_name, c.short_name AS m_company_short, "
                    + "m.score AS m_score, m.level AS m_level, m.level_by AS m_level_by, m.reasons_json AS m_reasons_json, "
                    + "m.missing_json AS m_missing_json, m.status AS m_status, m.keyword_hits AS m_keyword_hits";
        }
        String base = "FROM notices n " + join + " WHERE " + String.join(" AND ", where);
        long total = db.count("SELECT COUNT(*) " + base, params.toArray());
        List<Object> qp = new ArrayList<>(params);
        qp.add(size); qp.add((long) (page - 1) * size);
        List<Map<String, Object>> rows = db.q("SELECT " + cols + " " + base + " ORDER BY " + order + " LIMIT ? OFFSET ?", qp.toArray());
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> it = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : r.entrySet()) {
                if (!e.getKey().startsWith("m_")) it.put(e.getKey(), e.getValue());
            }
            String nt = r.get("notice_type") == null ? "" : String.valueOf(r.get("notice_type"));
            it.put("type_name", ExtractService.TYPE_LABELS.getOrDefault(nt, nt));
            if (!join.isEmpty()) {
                Map<String, Object> mm = new LinkedHashMap<>();
                mm.put("id", r.get("m_id"));
                mm.put("company_id", r.get("m_company_id"));
                Object shortName = r.get("m_company_short");
                mm.put("company_name", shortName != null && !String.valueOf(shortName).isEmpty() ? shortName : r.get("m_company_name"));
                mm.put("score", r.get("m_score"));
                mm.put("level", r.get("m_level"));
                mm.put("level_by", r.get("m_level_by"));
                mm.put("reasons", jload(r.get("m_reasons_json"), new ArrayList<>()));
                mm.put("missing", jload(r.get("m_missing_json"), new ArrayList<>()));
                mm.put("status", r.get("m_status"));
                mm.put("keyword_hits", r.get("m_keyword_hits"));
                it.put("match", mm);
            }
            items.add(it);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total); out.put("page", page); out.put("size", size); out.put("items", items);
        return out;
    }

    private Map<String, Object> noticeDetail(long nid, Map<String, Object> u) {
        Map<String, Object> n = Payload.must(db.get("notices", nid), "标讯");
        n.put("attachments", jload(n.remove("attachments_json"), new ArrayList<>()));
        n.put("winners", jload(n.remove("winners_json"), new ArrayList<>()));
        n.put("ai_summary", jload(n.remove("ai_summary_json"), null));
        String nt = n.get("notice_type") == null ? "" : String.valueOf(n.get("notice_type"));
        n.put("type_name", ExtractService.TYPE_LABELS.getOrDefault(nt, nt));
        List<Map<String, Object>> matches = new ArrayList<>();
        for (Map<String, Object> m : db.q("SELECT m.*, c.name AS company_name, c.short_name AS company_short FROM matches m "
                + "JOIN companies c ON c.id = m.company_id WHERE m.notice_id = ? ORDER BY m.score DESC", nid)) {
            matches.add(matchOut(m));
        }
        n.put("matches", matches);
        Object dupOf = n.get("dup_of");
        long dupVal = dupOf instanceof Number num ? num.longValue() : -1L;
        n.put("duplicates", db.q("SELECT id, title, source_name, url, publish_time FROM notices WHERE dup_of = ? OR id = ?", dupVal, nid));
        n.put("projects", db.q("SELECT id, name, company_id, status FROM projects WHERE notice_id = ?", nid));
        List<Map<String, Object>> history = new ArrayList<>();
        Object purchaser = n.get("purchaser");
        if (purchaser != null && !String.valueOf(purchaser).isEmpty()) {
            for (Map<String, Object> h : db.q("SELECT id, title, publish_time, winners_json, award_amount FROM notices "
                    + "WHERE purchaser = ? AND notice_type = 'award' AND id != ? ORDER BY publish_time DESC LIMIT 10", purchaser, nid)) {
                h.put("winners", jload(h.remove("winners_json"), new ArrayList<>()));
                history.add(h);
            }
        }
        n.put("purchaser_history", history);
        return n;
    }

    @GetMapping("/notices/{nid}")
    public Map<String, Object> getNotice(@PathVariable long nid, HttpServletRequest req) {
        return noticeDetail(nid, user(req));
    }

    @PostMapping("/notices/{nid}/fetch_detail")
    public Map<String, Object> refetchDetail(@PathVariable long nid, HttpServletRequest req) {
        Map<String, Object> u = user(req);
        Payload.must(db.get("notices", nid), "标讯");
        try {
            crawler.fetchDetail(nid);
        } catch (Fetcher.StopCrawl | Fetcher.RobotsDisallowed e) {
            throw ApiException.tooMany(e.getMessage());
        } catch (Exception e) {
            throw new ApiException(502, "抓取失败：" + e.getClass().getSimpleName() + " " + e.getMessage());
        }
        matching.matchNotice(nid);
        crawler.linkResults(nid);
        return noticeDetail(nid, u);
    }

    @PostMapping("/notices/{nid}/ai_summary")
    public Object aiSummary(@PathVariable long nid, HttpServletRequest req) {
        user(req);
        Map<String, Object> n = Payload.must(db.get("notices", nid), "标讯");
        if (!llm.enabled()) throw ApiException.bad("尚未配置 AI 模型，请到「系统设置 → AI 模型」配置后再用");
        boolean fetched = n.get("detail_fetched") instanceof Number num && num.intValue() != 0;
        String url = n.get("url") == null ? "" : String.valueOf(n.get("url"));
        if (!fetched && !url.startsWith("manual://")) {
            try { n = crawler.fetchDetail(nid); } catch (Exception ignored) { }
        }
        String title = n.get("title") == null ? "" : String.valueOf(n.get("title"));
        String content = n.get("content_text") == null ? "" : String.valueOf(n.get("content_text"));
        if (content.length() > 12000) content = content.substring(0, 12000);
        String prompt = "请用大白话把这条招标公告讲清楚，给投标企业的老板看。只依据公告原文，不要编造。输出 JSON：\n"
                + "{\"one_line\":\"一句话说清楚买什么、多少钱、什么时候截止\","
                + "\"requirements\":[\"资格要求要点（证书、业绩、人员、财务等，逐条）\"],"
                + "\"scoring\":\"评分方式（综合评分/最低价等）及要点，公告没写就写「见招标文件」\","
                + "\"key_dates\":[\"报名/获取文件截止\",\"投标截止\",\"开标\"],"
                + "\"risks\":[\"容易踩坑或需要特别注意的地方\"],"
                + "\"suggestion\":\"值不值得投的初步建议和理由\"}\n\n"
                + "【公告标题】" + title + "\n【公告正文】\n" + content;
        Object data;
        try {
            data = llm.chatJson(prompt, "你是招投标顾问，说话简洁直接。", "notice_summary", 1500);
        } catch (Exception e) {
            throw new ApiException(502, "AI 解读失败：" + e.getMessage());
        }
        if (!(data instanceof Map<?, ?> summary) || !summaryHasContent(summary)) {
            throw new ApiException(502, "AI 解读失败：返回内容为空，请重试");
        }
        Map<String, Object> upd = new LinkedHashMap<>();
        upd.put("ai_summary_json", Json.encode(data));
        upd.put("updated_at", Time.nowStr());
        db.update("notices", nid, upd);
        return data;
    }

    private static boolean summaryHasContent(Map<?, ?> summary) {
        for (String k : List.of("one_line", "scoring", "suggestion")) {
            Object v = summary.get(k);
            if (v instanceof String s && !s.isBlank()) return true;
        }
        for (String k : List.of("requirements", "key_dates", "risks")) {
            Object v = summary.get(k);
            if (v instanceof Collection<?> c && !c.isEmpty()) return true;
        }
        return false;
    }

    @PostMapping("/notices/import")
    public Map<String, Object> importNotice(@RequestBody(required = false) Map<String, Object> payload, HttpServletRequest req) {
        Map<String, Object> u = user(req);
        if (payload == null) payload = Map.of();
        Object urlObj = payload.get("url");
        Object textObj = payload.get("text");
        String url = urlObj == null ? "" : String.valueOf(urlObj).strip();
        String text = textObj == null ? "" : String.valueOf(textObj);
        long nid;
        try {
            if (!url.isEmpty() && text.isBlank()) {
                nid = crawler.importUrl(url);
            } else {
                if (text.strip().isEmpty()) throw ApiException.bad("请粘贴公告链接或公告正文");
                String title = payload.get("title") == null ? "" : String.valueOf(payload.get("title"));
                nid = crawler.importText(title, text, url);
            }
        } catch (Fetcher.StopCrawl | Fetcher.RobotsDisallowed e) {
            throw ApiException.tooMany(e.getMessage());
        } catch (ApiException e) {
            throw e;
        } catch (IllegalArgumentException e) {
            throw ApiException.bad(e.getMessage());
        } catch (Exception e) {
            throw new ApiException(502, "导入失败：" + e.getClass().getSimpleName() + " " + e.getMessage() + "（可以改用「粘贴正文」导入）");
        }
        db.audit(u, "导入标讯", String.valueOf(nid));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", nid);
        return out;
    }

    @PostMapping("/notices/{nid}/rematch")
    public List<Map<String, Object>> rematchNotice(@PathVariable long nid, HttpServletRequest req) {
        user(req);
        Payload.must(db.get("notices", nid), "标讯");
        return matching.matchNotice(nid);
    }

    // ------------------------------------------------------------ 匹配结果

    @PostMapping("/matches/{mid}/status")
    public Map<String, Object> setMatchStatus(@PathVariable long mid, @RequestBody(required = false) Map<String, Object> payload, HttpServletRequest req) {
        Map<String, Object> u = user(req);
        Map<String, Object> m = Payload.must(db.get("matches", mid), "匹配记录");
        if (payload == null) payload = Map.of();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("updated_at", Time.nowStr());
        Object st = payload.get("status");
        if (st != null && !String.valueOf(st).isEmpty()) {
            String s = String.valueOf(st);
            if (!List.of("new", "fav", "ignored", "project").contains(s)) throw ApiException.bad("状态不正确");
            data.put("status", s);
        }
        if (payload.containsKey("assigned_to")) {
            Object at = payload.get("assigned_to");
            data.put("assigned_to", Payload.truthy(at) ? at : null);
            if (Payload.truthy(at)) {
                Map<String, Object> n = db.get("notices", ((Number) m.get("notice_id")).longValue());
                String who = u.get("display_name") != null && !String.valueOf(u.get("display_name")).isEmpty()
                        ? String.valueOf(u.get("display_name")) : String.valueOf(u.get("username"));
                if (n != null) {
                    notify.add(who + " 指派给你一条标讯", String.valueOf(n.get("title")), "assign",
                            "#/notices/" + n.get("id"), ((Number) at).longValue());
                }
            }
        }
        db.update("matches", mid, data);
        return matchOut(db.get("matches", mid));
    }

    @PostMapping("/matches/{mid}/ai_check")
    public Map<String, Object> aiCheckMatch(@PathVariable long mid, HttpServletRequest req) {
        user(req);
        Map<String, Object> m = Payload.must(db.get("matches", mid), "匹配记录");
        if (!llm.enabled()) throw ApiException.bad("尚未配置 AI 模型");
        Map<String, Object> n = db.get("notices", ((Number) m.get("notice_id")).longValue());
        if (n != null) {
            boolean fetched = n.get("detail_fetched") instanceof Number num && num.intValue() != 0;
            String url = n.get("url") == null ? "" : String.valueOf(n.get("url"));
            if (!fetched && !url.startsWith("manual://")) {
                try { crawler.fetchDetail(((Number) n.get("id")).longValue()); } catch (Exception ignored) { }
            }
        }
        try {
            return matchOut(matching.aiRecheckMatch(mid));
        } catch (Exception e) {
            throw new ApiException(502, "AI 资格复核失败：" + e.getMessage());
        }
    }

    // ------------------------------------------------------------ 采集来源

    @GetMapping("/sources")
    public Map<String, Object> listSources(HttpServletRequest req) {
        user(req);
        List<Map<String, Object>> rows = db.q("SELECT * FROM sources ORDER BY id");
        for (Map<String, Object> r : rows) {
            r.put("config", jload(r.remove("config_json"), new LinkedHashMap<>()));
            String typ = r.get("type") == null ? "" : String.valueOf(r.get("type"));
            r.put("type_name", CrawlerService.SOURCE_TYPES.getOrDefault(typ, typ));
            r.put("notice_count", db.count("SELECT COUNT(*) FROM notices WHERE source_id = ?", r.get("id")));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sources", rows);
        out.put("running", crawler.isRunning());
        out.put("ccgp_channels", CrawlerService.CHANNELS);
        out.put("types", CrawlerService.SOURCE_TYPES);
        return out;
    }

    @PostMapping("/sources")
    public Map<String, Object> createSource(@RequestBody(required = false) Map<String, Object> payload, HttpServletRequest req) {
        Map<String, Object> u = security.require(req, "admin");
        if (payload == null) payload = Map.of();
        String typ = payload.get("type") == null || String.valueOf(payload.get("type")).isEmpty() ? "custom_list" : String.valueOf(payload.get("type"));
        if (!CrawlerService.SOURCE_TYPES.containsKey(typ)) throw ApiException.bad("来源类型不正确");
        Map<String, Object> data = Payload.pick(payload, SOURCE_FIELDS);
        if (data.get("name") == null || String.valueOf(data.get("name")).isBlank()) throw ApiException.bad("请填写来源名称");
        Object cfgObj = payload.get("config");
        Map<String, Object> cfg = obj(cfgObj);
        if ("custom_list".equals(typ)) {
            Object listUrl = cfg.get("list_url");
            String lu = listUrl == null ? "" : String.valueOf(listUrl);
            if (!(lu.startsWith("http://") || lu.startsWith("https://"))) throw ApiException.bad("请填写列表页地址（http/https）");
        }
        data.put("type", typ);
        data.put("config_json", Json.encode(cfg));
        data.put("enabled", Payload.flag(data.getOrDefault("enabled", 1)));
        data.put("created_at", Time.nowStr());
        long sid = db.insert("sources", data);
        db.audit(u, "新增采集来源", String.valueOf(data.get("name")));
        return db.get("sources", sid);
    }

    @PutMapping("/sources/{sid}")
    public Map<String, Object> updateSource(@PathVariable long sid, @RequestBody(required = false) Map<String, Object> payload, HttpServletRequest req) {
        security.require(req, "admin");
        Payload.must(db.get("sources", sid), "来源");
        if (payload == null) payload = Map.of();
        Map<String, Object> data = Payload.pick(payload, SOURCE_FIELDS);
        if (data.containsKey("enabled")) data.put("enabled", Payload.flag(data.get("enabled")));
        if (payload.containsKey("config")) data.put("config_json", Json.encode(payload.get("config") == null ? Map.of() : payload.get("config")));
        if (Payload.truthy(payload.get("resume"))) data.put("paused_until", null);
        db.update("sources", sid, data);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        return out;
    }

    @DeleteMapping("/sources/{sid}")
    public Map<String, Object> deleteSource(@PathVariable long sid, HttpServletRequest req) {
        security.require(req, "admin");
        db.ex("DELETE FROM sources WHERE id = ?", sid);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        return out;
    }

    @PostMapping("/sources/test")
    public Object testSource(@RequestBody(required = false) Map<String, Object> payload, HttpServletRequest req) {
        security.require(req, "admin");
        Object cfgObj = payload == null ? null : payload.get("config");
        Map<String, Object> cfg = obj(cfgObj);
        try {
            return crawler.testCustomSource(cfg);
        } catch (Fetcher.StopCrawl | Fetcher.RobotsDisallowed e) {
            throw ApiException.tooMany(e.getMessage());
        } catch (Exception e) {
            throw new ApiException(502, "测试失败：" + e.getClass().getSimpleName() + " " + e.getMessage());
        }
    }

    @PostMapping("/sources/{sid}/run")
    public Map<String, Object> runSource(@PathVariable long sid, HttpServletRequest req) {
        Map<String, Object> u = security.require(req, "admin", "manager", "sales");
        Payload.must(db.get("sources", sid), "来源");
        long uid = ((Number) u.get("id")).longValue();
        long jid = jobs.start("crawl", uid, 0, "采集中…", ctx -> crawler.runSource(sid, "manual", msg -> ctx.progress(0, msg)));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("job_id", jid);
        return out;
    }

    @PostMapping("/crawl/run_all")
    public Map<String, Object> runAll(HttpServletRequest req) {
        Map<String, Object> u = security.require(req, "admin", "manager", "sales");
        if (crawler.isRunning()) throw ApiException.bad("采集正在进行中，请稍后");
        long uid = ((Number) u.get("id")).longValue();
        long jid = jobs.start("crawl_all", uid, 0, "正在采集全部来源…", ctx -> crawler.runAll("manual"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("job_id", jid);
        return out;
    }

    @GetMapping("/crawl/runs")
    public List<Map<String, Object>> crawlRuns(@RequestParam(value = "source_id", defaultValue = "0") long sourceId,
                                               @RequestParam(value = "limit", defaultValue = "30") int limit, HttpServletRequest req) {
        user(req);
        if (sourceId != 0) {
            return db.q("SELECT r.*, s.name AS source_name FROM crawl_runs r LEFT JOIN sources s ON s.id = r.source_id "
                    + "WHERE r.source_id = ? ORDER BY r.id DESC LIMIT ?", sourceId, limit);
        }
        return db.q("SELECT r.*, s.name AS source_name FROM crawl_runs r LEFT JOIN sources s ON s.id = r.source_id "
                + "ORDER BY r.id DESC LIMIT ?", limit);
    }
}
