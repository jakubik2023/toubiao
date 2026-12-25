package com.aitoubiao.service;

import com.aitoubiao.common.ApiException;
import com.aitoubiao.common.Db;
import com.aitoubiao.common.Json;
import com.aitoubiao.common.Time;
import com.aitoubiao.config.AppProperties;
import com.aitoubiao.crawler.CcgpParser;
import com.aitoubiao.crawler.CrawlerValues;
import com.aitoubiao.crawler.Fetcher;
import com.aitoubiao.crawler.GenericParser;
import com.aitoubiao.crawler.GgzyParser;
import com.aitoubiao.crawler.NoticeExtract;
import com.aitoubiao.crawler.Urls;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/** 采集调度：跑来源 → 入库去重 → 按需抓详情 → 匹配 → 结果关联 → 推送（移植自 app/crawler/runner.py）。 */
@Service
public class CrawlerService {
    private final Db db;
    private final SettingsService settings;
    private final LlmService llm;
    private final MatchingService matching;
    private final NotifyService notify;
    private final AppProperties props;
    private final ReentrantLock runLock = new ReentrantLock();

    public static final Map<String, String> SOURCE_TYPES = new LinkedHashMap<>();
    static {
        SOURCE_TYPES.put("ccgp_list", "中国政府采购网·栏目列表");
        SOURCE_TYPES.put("ccgp_search", "中国政府采购网·关键词搜索（低频）");
        SOURCE_TYPES.put("ggzy", "全国公共资源交易平台（实验性）");
        SOURCE_TYPES.put("custom_list", "自定义列表页（省市交易中心/企业采购平台）");
    }

    /** ccgp 栏目常量（等价于 Python routers 里用到的 ccgp.CHANNELS）。 */
    public static final Map<String, Map<String, Object>> CHANNELS = CcgpParser.CHANNELS;

    public CrawlerService(Db db, SettingsService settings, LlmService llm, MatchingService matching,
                          NotifyService notify, AppProperties props) {
        this.db = db;
        this.settings = settings;
        this.llm = llm;
        this.matching = matching;
        this.notify = notify;
        this.props = props;
    }

    private Path filesDir() { return Path.of(props.getDataDir()).resolve("files"); }
    private Path snapshotDir() { return Path.of(props.getDataDir()).resolve("snapshots"); }

    private static String cut(String s, int n) {
        if (s == null) return "";
        return s.length() > n ? s.substring(0, n) : s;
    }

    private static boolean pyTruthy(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        if (v instanceof Number n) return n.doubleValue() != 0;
        if (v instanceof String s) return !s.isEmpty();
        return true;
    }

    private static long asLong(Object v) {
        Long l = CrawlerValues.longOrNull(v);
        return l == null ? 0L : l;
    }

    private static List<String> lastN(List<String> logs, int n) {
        if (logs.size() <= n) return new ArrayList<>(logs);
        return new ArrayList<>(logs.subList(logs.size() - n, logs.size()));
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest(bytes)) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- 默认来源

    public void ensureDefaultSources() {
        if (db.count("SELECT COUNT(*) FROM sources") > 0) return;
        String t = Time.nowStr();
        {
            Map<String, Object> cfg = new LinkedHashMap<>();
            cfg.put("channels", CcgpParser.DEFAULT_CHANNELS);
            cfg.put("max_pages", 25);
            cfg.put("lookback_days", 3);
            cfg.put("interval", 4);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", "中国政府采购网");
            row.put("type", "ccgp_list");
            row.put("config_json", Json.encode(cfg));
            row.put("enabled", 1);
            row.put("description", "按栏目增量采集中央/地方公告（招标、磋商、更正、中标、成交）。2026-10 实测可用。");
            row.put("created_at", t);
            db.insert("sources", row);
        }
        {
            Map<String, Object> cfg = new LinkedHashMap<>();
            cfg.put("days", 2);
            cfg.put("pages", 1);
            cfg.put("interval", 40);
            cfg.put("max_keywords", 6);
            cfg.put("bid_type", "1");
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", "中国政府采购网·关键词搜索");
            row.put("type", "ccgp_search");
            row.put("config_json", Json.encode(cfg));
            row.put("enabled", 0);
            row.put("description", "用订阅关键词在全站搜索，补充栏目采集遗漏。该站搜索限频很严，默认关闭；开启后每个关键词间隔 40 秒。");
            row.put("created_at", t);
            db.insert("sources", row);
        }
        {
            Map<String, Object> cfg = new LinkedHashMap<>();
            cfg.put("classify", List.of("02", "01"));
            cfg.put("max_pages", 2);
            cfg.put("interval", 30);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", "全国公共资源交易平台");
            row.put("type", "ggzy");
            row.put("config_json", Json.encode(cfg));
            row.put("enabled", 0);
            row.put("description", "实验性：接口已核实，但该站限频严格且可能要求验证码；遇到验证码会自动暂停，不会绕过。");
            row.put("created_at", t);
            db.insert("sources", row);
        }
    }

    // ---------------------------------------------------------------- 入库

    private Set<String> knownUrls(int days) {
        String since = Time.now().minusDays(days).format(Time.DAY);
        Set<String> out = new HashSet<>();
        for (Map<String, Object> r : db.q("SELECT url FROM notices WHERE created_at >= ?", since)) {
            out.add(CrawlerValues.str(r.get("url")));
        }
        return out;
    }

    /** 同一项目在不同网站/栏目转载：标题 SimHash 接近且采购人一致（或采购人未知）。 */
    public Long findDuplicate(String title, String purchaser, Long excludeId) {
        long h = TextUtil.simhash64(title == null ? "" : title);
        if (h == 0) return null;
        String since = Time.now().minusDays(20).format(Time.DAY);
        boolean hasPurchaser = purchaser != null && !purchaser.isEmpty();
        String sql = "SELECT id, title, simhash, purchaser, notice_type FROM notices "
                + "WHERE created_at >= ? AND dup_of IS NULL AND simhash != '' "
                + (hasPurchaser ? "AND purchaser = ? " : "")
                + "ORDER BY id DESC LIMIT 3000";
        List<Map<String, Object>> rows = hasPurchaser ? db.q(sql, since, purchaser) : db.q(sql, since);
        for (Map<String, Object> r : rows) {
            Long id = CrawlerValues.longOrNull(r.get("id"));
            if (excludeId != null && excludeId.equals(id)) continue;
            String rTitle = CrawlerValues.str(r.get("title"));
            if (rTitle.equals(title == null ? "" : title)) return id;
            try {
                long rh = Long.parseUnsignedLong(CrawlerValues.str(r.get("simhash")));
                if (TextUtil.hamming(rh, h) <= 3) return id;
            } catch (Exception ignored) {}
        }
        return null;
    }

    /** 新公告入库，已存在返回 null。 */
    public Long storeItem(Map<String, Object> item, Map<String, Object> source) {
        if (item == null) item = Map.of();
        String url = CrawlerValues.str(item.get("url"));
        if (db.q1("SELECT id FROM notices WHERE url = ?", url) != null) return null;
        String t = Time.nowStr();
        String title = CrawlerValues.firstNonEmpty(CrawlerValues.str(item.get("title")), "(无标题)");
        String purchaser = CrawlerValues.str(item.get("purchaser"));
        Long dup = findDuplicate(title, purchaser, null);
        String baseSource;
        if (source != null) baseSource = CrawlerValues.str(source.get("name"));
        else baseSource = item.containsKey("source_name") ? CrawlerValues.str(item.get("source_name")) : "人工导入";
        String platform = CrawlerValues.str(item.get("platform"));
        String sourceName = baseSource + (platform.isEmpty() ? "" : "·" + platform);
        String noticeType = CrawlerValues.str(item.get("notice_type"));
        if (noticeType.isEmpty()) noticeType = NoticeExtract.classifyNotice(title, CrawlerValues.str(item.get("type_label")));

        Long sourceId = source == null ? null : CrawlerValues.longOrNull(source.get("id"));
        String sql = "INSERT INTO notices (source_id, source_name, url, title, notice_type, type_label, publish_time, region, "
                + "purchaser, agency, category, content_text, simhash, dup_of, created_at, updated_at) "
                + "VALUES (CAST(? AS BIGINT), ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS BIGINT), ?, ?) "
                + "ON CONFLICT (url) DO NOTHING RETURNING id";
        Object[] args = {
                sourceId, sourceName, url, title, noticeType,
                CrawlerValues.str(item.get("type_label")),
                CrawlerValues.str(item.get("publish_time")),
                CrawlerValues.str(item.get("region")),
                purchaser,
                CrawlerValues.str(item.get("agency")),
                CrawlerValues.str(item.get("category")),
                CrawlerValues.str(item.get("snippet")),
                Long.toUnsignedString(TextUtil.simhash64(title)),
                dup, t, t
        };
        List<Long> ids = db.jdbc().query(sql, (rs, n) -> rs.getLong(1), args);
        if (ids.isEmpty()) return null;
        long nid = ids.get(0);
        return nid == 0 ? null : nid;
    }

    public void applyDetail(long noticeId, Map<String, Object> detail, String rawHtml) {
        Map<String, Object> n = db.get("notices", noticeId);
        if (n == null || detail == null) return;
        Map<String, Object> f = CrawlerValues.map(detail.get("fields"));
        if (f == null) f = Map.of();
        Map<String, Object> upd = new LinkedHashMap<>();
        String contentText = CrawlerValues.str(detail.get("content_text"));
        upd.put("content_text", contentText.isEmpty() ? n.get("content_text") : contentText);
        Object atts = detail.get("attachments");
        upd.put("attachments_json", Json.encode(atts == null ? List.of() : atts));
        Object wins = detail.get("winners");
        upd.put("winners_json", Json.encode(wins == null ? List.of() : wins));
        upd.put("detail_fetched", 1);
        upd.put("updated_at", Time.nowStr());
        String dTitle = CrawlerValues.str(detail.get("title"));
        String nTitle = CrawlerValues.str(n.get("title"));
        if (!dTitle.isEmpty() && (nTitle.isEmpty() || nTitle.endsWith("..."))) upd.put("title", dTitle);
        String dPub = CrawlerValues.str(detail.get("publish_time"));
        if (!dPub.isEmpty() && CrawlerValues.str(n.get("publish_time")).isEmpty()) upd.put("publish_time", dPub);
        String[] keys = {"project_no", "project_name", "budget", "deadline", "open_time", "doc_get_end", "bond_text",
                "joint_venture", "sme_only", "qualification_text", "award_amount", "category", "purchaser", "agency", "region"};
        for (String k : keys) {
            Object v = f.get(k);
            if (v == null) continue;
            if (v instanceof String s && s.isEmpty()) continue;
            boolean onlyIfEmpty = k.equals("purchaser") || k.equals("region") || k.equals("category");
            if (onlyIfEmpty && pyTruthy(n.get(k))) continue;
            upd.put(k, v);
        }
        if (rawHtml != null && !rawHtml.isEmpty()) {
            upd.put("snapshot_sha256", sha256Hex(rawHtml.getBytes(StandardCharsets.UTF_8)));
            try {
                Path dir = snapshotDir();
                Files.createDirectories(dir);
                Files.writeString(dir.resolve(noticeId + ".html"), rawHtml, StandardCharsets.UTF_8);
            } catch (Exception ignored) {}
        }
        db.update("notices", noticeId, upd);
    }

    public Map<String, Object> fetchDetail(long noticeId) {
        return fetchDetail(noticeId, null);
    }

    public Map<String, Object> fetchDetail(long noticeId, Fetcher fetcher) {
        Map<String, Object> n = db.get("notices", noticeId);
        if (n == null || CrawlerValues.str(n.get("url")).startsWith("manual://")) return n;
        boolean own = fetcher == null;
        Fetcher f = own ? new Fetcher(settings, 4.0, 25.0) : fetcher;
        try {
            String url = CrawlerValues.str(n.get("url"));
            String html = f.get(url);
            String host = Urls.host(url);
            Map<String, Object> detail = host.contains("ccgp.gov.cn")
                    ? CcgpParser.parseDetail(html, url) : GenericParser.parseDetail(html, url);
            applyDetail(noticeId, detail, html);
        } finally {
            if (own) f.close();
        }
        return db.get("notices", noticeId);
    }

    private boolean relatedToProject(Map<String, Object> item) {
        String nt = CrawlerValues.str(item.get("notice_type"));
        if (!(nt.equals("change") || nt.equals("award") || nt.equals("fail"))) return false;
        String pur = CrawlerValues.str(item.get("purchaser"));
        List<Map<String, Object>> rows = db.q("SELECT name, purchaser, project_no FROM projects WHERE status NOT IN ('abandoned')");
        String title = CrawlerValues.str(item.get("title"));
        Set<String> ta = new HashSet<>(TextUtil.tokenize(title));
        for (Map<String, Object> p : rows) {
            String pno = CrawlerValues.str(p.get("project_no"));
            if (!pno.isEmpty() && title.contains(pno)) return true;
            String ppur = CrawlerValues.str(p.get("purchaser"));
            if (!pur.isEmpty() && !ppur.isEmpty() && (pur.contains(ppur) || ppur.contains(pur))) {
                Set<String> tb = new HashSet<>(TextUtil.tokenize(CrawlerValues.str(p.get("name"))));
                if (!ta.isEmpty() && !tb.isEmpty()) {
                    Set<String> inter = new HashSet<>(ta);
                    inter.retainAll(tb);
                    if ((double) inter.size() / tb.size() >= 0.5) return true;
                }
            }
        }
        return false;
    }

    /** 把中标/更正公告关联到投标项目，并给负责人发通知。 */
    public List<Long> linkResults(long noticeId) {
        Map<String, Object> n = db.get("notices", noticeId);
        List<Long> linked = new ArrayList<>();
        if (n == null) return linked;
        String type = CrawlerValues.str(n.get("notice_type"));
        if (!(type.equals("award") || type.equals("fail") || type.equals("change"))) return linked;
        List<Map<String, Object>> projects = db.q("SELECT * FROM projects WHERE status NOT IN ('abandoned')");
        String nTitle = CrawlerValues.str(n.get("title"));
        String nContent = CrawlerValues.str(n.get("content_text"));
        String contentHead = cut(nContent, 3000);
        String nPurchaser = CrawlerValues.str(n.get("purchaser"));
        String nProjectNo = CrawlerValues.str(n.get("project_no"));
        Set<String> nt = new HashSet<>(TextUtil.tokenize(nTitle));
        for (Map<String, Object> p : projects) {
            boolean hit = false;
            String pno = CrawlerValues.str(p.get("project_no"));
            if (!pno.isEmpty() && (pno.equals(nProjectNo) || nTitle.contains(pno) || contentHead.contains(pno))) {
                hit = true;
            } else {
                String ppur = CrawlerValues.str(p.get("purchaser"));
                if (!ppur.isEmpty() && !nPurchaser.isEmpty() && (ppur.contains(nPurchaser) || nPurchaser.contains(ppur))) {
                    Set<String> pt = new HashSet<>(TextUtil.tokenize(CrawlerValues.str(p.get("name"))));
                    if (!pt.isEmpty()) {
                        Set<String> inter = new HashSet<>(nt);
                        inter.retainAll(pt);
                        if ((double) inter.size() / pt.size() >= 0.6) hit = true;
                    }
                }
            }
            if (!hit) continue;
            long pid = asLong(p.get("id"));
            linked.add(pid);
            long companyId = asLong(p.get("company_id"));
            Map<String, Object> comp = db.get("companies", companyId) == null ? Map.of() : db.get("companies", companyId);
            Long ownerId = CrawlerValues.longOrNull(p.get("owner_id"));
            String pname = CrawlerValues.str(p.get("name"));
            if (type.equals("award")) {
                List<Map<String, Object>> winners = CrawlerValues.mapList(
                        Json.parse(CrawlerValues.str(n.get("winners_json")), null));
                StringBuilder namesBuilder = new StringBuilder();
                for (Map<String, Object> w : winners) {
                    if (namesBuilder.length() > 0) namesBuilder.append("、");
                    namesBuilder.append(CrawlerValues.str(w.get("name")));
                }
                String names = namesBuilder.length() > 0 ? namesBuilder.toString() : "（未识别出中标人，请打开公告查看）";
                String compName = CrawlerValues.str(comp.get("name"));
                boolean weWon = false;
                if (!compName.isEmpty()) {
                    for (Map<String, Object> w : winners) {
                        if (CrawlerValues.str(w.get("name")).contains(compName)) { weWon = true; break; }
                    }
                }
                if (!pyTruthy(p.get("result"))) {
                    Map<String, Object> upd = new LinkedHashMap<>();
                    upd.put("result_notice_id", noticeId);
                    upd.put("winner", cut(names, 200));
                    upd.put("updated_at", Time.nowStr());
                    if (!winners.isEmpty() && pyTruthy(winners.get(0).get("amount"))) {
                        upd.put("result_amount", winners.get(0).get("amount"));
                    } else if (pyTruthy(n.get("award_amount"))) {
                        upd.put("result_amount", n.get("award_amount"));
                    }
                    db.update("projects", pid, upd);
                }
                notify.add((weWon ? "🎉 疑似中标：" : "中标结果已发布：") + pname,
                        "中标人：" + names + "。请到项目里确认结果。", "result", "#/projects/" + pid, ownerId,
                        "result:" + pid + ":" + noticeId);
            } else {
                notify.add((type.equals("change") ? "更正公告：" : "废标/终止公告：") + pname,
                        nTitle, "change", "#/projects/" + pid, ownerId, "change:" + pid + ":" + noticeId);
            }
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("project_id", pid);
            event.put("action", "关联公告");
            event.put("comment", cut(nTitle, 200));
            event.put("created_at", Time.nowStr());
            db.insert("project_events", event);
        }
        return linked;
    }

    // ---------------------------------------------------------------- 跑一个来源

    public Map<String, Object> runSource(long sourceId, String trigger) {
        return runSource(sourceId, trigger, null);
    }

    public Map<String, Object> runSource(long sourceId, String trigger, Consumer<String> logCb) {
        Map<String, Object> src = db.get("sources", sourceId);
        if (src == null) throw ApiException.bad("来源不存在");
        if ("schedule".equals(trigger)) {
            if (!CrawlerValues.truthy(src.get("enabled"))) {
                Map<String, Object> skip = new LinkedHashMap<>();
                skip.put("skipped", "未启用");
                return skip;
            }
            String pausedUntil = CrawlerValues.str(src.get("paused_until"));
            if (!pausedUntil.isEmpty() && pausedUntil.compareTo(Time.nowStr()) > 0) {
                Map<String, Object> skip = new LinkedHashMap<>();
                skip.put("skipped", "暂停至 " + pausedUntil);
                return skip;
            }
        }
        Map<String, Object> cfg = Json.parseMap(CrawlerValues.str(src.get("config_json")));
        Map<String, Object> runRow = new LinkedHashMap<>();
        runRow.put("source_id", sourceId);
        runRow.put("started_at", Time.nowStr());
        runRow.put("status", "running");
        long runId = db.insert("crawl_runs", runRow);
        List<String> logs = new ArrayList<>();
        Consumer<String> log = msg -> {
            logs.add(msg);
            if (logCb != null) logCb.accept(msg);
        };

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("list", 0);
        stats.put("new", 0);
        stats.put("detail", 0);
        stats.put("matched", 0);
        stats.put("status", "ok");

        Map<String, Object> allSettings = settings.all();
        String policy = CrawlerValues.firstNonEmpty(CrawlerValues.str(allSettings.get("crawl_detail_policy")), "matched");
        int maxDetails = CrawlerValues.intOr(cfg.get("max_details"), 300);
        if (maxDetails <= 0) maxDetails = 300;
        List<Map<String, Object>> subs = db.q("SELECT * FROM subscriptions WHERE enabled = 1");
        Set<String> known = knownUrls(30);
        double interval = CrawlerValues.doubleOr(cfg.get("interval"), 4.0);
        if (interval <= 0) interval = 4.0;
        Fetcher fetcher = new Fetcher(settings, interval, 25.0);
        String srcType = CrawlerValues.str(src.get("type"));
        try {
            List<Map<String, Object>> items;
            if (srcType.equals("ccgp_list")) {
                items = CcgpParser.collectList(cfg, fetcher, known::contains, log);
            } else if (srcType.equals("ccgp_search")) {
                List<String> kws = new ArrayList<>();
                for (Map<String, Object> s : subs) {
                    for (String k : TextUtil.splitKeywords(CrawlerValues.str(s.get("keywords_include")))) {
                        if (!kws.contains(k)) kws.add(k);
                    }
                }
                if (kws.isEmpty()) {
                    log.accept("没有设置订阅关键词，跳过搜索");
                    items = new ArrayList<>();
                } else {
                    items = CcgpParser.collectSearch(cfg, fetcher, kws, log);
                }
            } else if (srcType.equals("ggzy")) {
                items = GgzyParser.collect(cfg, fetcher, known::contains, log);
            } else if (srcType.equals("custom_list")) {
                items = collectCustom(cfg, fetcher, log);
            } else {
                throw ApiException.bad("未知来源类型：" + srcType);
            }

            List<long[]> newIds = new ArrayList<>();
            List<Map<String, Object>> newItems = new ArrayList<>();
            for (Map<String, Object> item : items) {
                stats.put("list", ((Number) stats.get("list")).intValue() + 1);
                String url = CrawlerValues.str(item.get("url"));
                if (known.contains(url)) continue;
                Long nid = storeItem(item, src);
                known.add(url);
                if (nid == null) continue;
                stats.put("new", ((Number) stats.get("new")).intValue() + 1);
                newIds.add(new long[]{nid});
                newItems.add(item);
            }

            for (int i = 0; i < newIds.size(); i++) {
                long nid = newIds.get(i)[0];
                Map<String, Object> item = newItems.get(i);
                if (((Number) stats.get("detail")).intValue() >= maxDetails) {
                    log.accept("达到单次详情上限 " + maxDetails + "，其余留待下次");
                    break;
                }
                boolean want = policy.equals("all")
                        || (policy.equals("matched") && (matching.prefilterTitle(item, subs) || relatedToProject(item)));
                if (!want) continue;
                try {
                    fetchDetail(nid, fetcher);
                    stats.put("detail", ((Number) stats.get("detail")).intValue() + 1);
                } catch (Fetcher.StopCrawl | Fetcher.RobotsDisallowed e) {
                    throw e;
                } catch (Exception e) {
                    log.accept("详情抓取失败：" + cut(CrawlerValues.str(item.get("title")), 30) + " "
                            + e.getClass().getSimpleName() + " " + e.getMessage());
                }
            }

            List<Map<String, Object>> companies = db.q("SELECT * FROM companies");
            for (int i = 0; i < newIds.size(); i++) {
                long nid = newIds.get(i)[0];
                List<Map<String, Object>> res = matching.matchNotice(nid, companies, false);
                int matched = ((Number) stats.get("matched")).intValue();
                if (res != null) matched += res.size();
                stats.put("matched", matched);
                linkResults(nid);
            }
        } catch (Fetcher.StopCrawl e) {
            stats.put("status", "blocked");
            log.accept(e.getMessage());
            int pauseHours = CrawlerValues.intOr(cfg.get("pause_hours"), 6);
            if (pauseHours == 0) pauseHours = 6;
            String until = Time.now().plusHours(pauseHours).format(Time.FULL);
            Map<String, Object> upd = new LinkedHashMap<>();
            upd.put("paused_until", until);
            db.update("sources", sourceId, upd);
            notify.add("采集来源「" + CrawlerValues.str(src.get("name")) + "」被限频/要求验证，已暂停到 " + cut(until, 16),
                    e.getMessage(), "warning", "#/sources", null,
                    "blocked:" + sourceId + ":" + cut(until, 13));
        } catch (Fetcher.RobotsDisallowed e) {
            stats.put("status", "robots");
            log.accept(e.getMessage());
        } catch (Exception e) {
            stats.put("status", "error");
            log.accept("采集出错：" + e.getClass().getSimpleName() + " " + e.getMessage());
        } finally {
            fetcher.close();
        }
        String msg = "列表 " + stats.get("list") + " 条，新增 " + stats.get("new") + " 条，抓详情 "
                + stats.get("detail") + " 条，匹配 " + stats.get("matched") + " 条";
        Map<String, Object> runUpd = new LinkedHashMap<>();
        runUpd.put("finished_at", Time.nowStr());
        runUpd.put("status", stats.get("status"));
        runUpd.put("list_count", stats.get("list"));
        runUpd.put("new_count", stats.get("new"));
        runUpd.put("detail_count", stats.get("detail"));
        runUpd.put("request_count", fetcher.requestCount());
        runUpd.put("message", cut(msg + "\n" + String.join("\n", lastN(logs, 40)), 6000));
        db.update("crawl_runs", runId, runUpd);
        String lastMsg;
        if ("ok".equals(stats.get("status"))) lastMsg = msg;
        else lastMsg = logs.isEmpty() ? msg : logs.get(logs.size() - 1);
        Map<String, Object> srcUpd = new LinkedHashMap<>();
        srcUpd.put("last_run_at", Time.nowStr());
        srcUpd.put("last_status", stats.get("status"));
        srcUpd.put("last_message", lastMsg);
        db.update("sources", sourceId, srcUpd);
        stats.put("message", msg);
        stats.put("logs", lastN(logs, 40));
        return stats;
    }

    private List<Map<String, Object>> collectCustom(Map<String, Object> cfg, Fetcher fetcher, Consumer<String> log) {
        String urlTpl = CrawlerValues.str(cfg.get("list_url"));
        if (urlTpl.isEmpty()) throw ApiException.bad("自定义来源缺少列表页地址");
        int pages = CrawlerValues.intOr(cfg.get("pages"), 1);
        if (pages <= 0) pages = 1;
        double interval = CrawlerValues.doubleOr(cfg.get("interval"), 5.0);
        if (interval <= 0) interval = 5.0;
        List<Map<String, Object>> out = new ArrayList<>();
        for (int p = 1; p <= pages; p++) {
            String url = urlTpl.contains("{page}") ? urlTpl.replace("{page}", String.valueOf(p)) : urlTpl;
            String html = fetcher.get(url, interval);
            List<Map<String, Object>> items = GenericParser.parseList(html, url, cfg);
            log.accept("[" + url + "] 解析到 " + items.size() + " 条");
            out.addAll(items);
            if (!urlTpl.contains("{page}")) break;
        }
        return out;
    }

    public Map<String, Object> testCustomSource(Map<String, Object> cfg) {
        if (cfg == null) cfg = Map.of();
        List<Map<String, Object>> items;
        Map<String, Object> detail = null;
        try (Fetcher f = new Fetcher(settings, 3.0, 25.0)) {
            String url = CrawlerValues.str(cfg.get("list_url")).replace("{page}", "1");
            String html = f.get(url);
            items = GenericParser.parseList(html, url, cfg);
            if (!items.isEmpty()) {
                String firstUrl = CrawlerValues.str(items.get(0).get("url"));
                String dhtml = f.get(firstUrl);
                Map<String, Object> d = GenericParser.parseDetail(dhtml, firstUrl);
                List<Map<String, Object>> attachments = CrawlerValues.mapList(d.get("attachments"));
                detail = new LinkedHashMap<>();
                detail.put("title", d.get("title"));
                detail.put("publish_time", d.get("publish_time"));
                detail.put("fields", d.get("fields"));
                detail.put("text_preview", cut(CrawlerValues.str(d.get("content_text")), 800));
                detail.put("attachments", attachments.size() > 5 ? new ArrayList<>(attachments.subList(0, 5)) : attachments);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("count", items.size());
        out.put("items", items.size() > 15 ? new ArrayList<>(items.subList(0, 15)) : items);
        out.put("first_detail", detail);
        return out;
    }

    // ---------------------------------------------------------------- 全量运行

    public List<Map<String, Object>> runAll() {
        return runAll("schedule");
    }

    public List<Map<String, Object>> runAll(String trigger) {
        if (!runLock.tryLock()) {
            List<Map<String, Object>> out = new ArrayList<>();
            Map<String, Object> skip = new LinkedHashMap<>();
            skip.put("skipped", "上一轮采集还在进行");
            out.add(skip);
            return out;
        }
        try {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Map<String, Object> s : db.q("SELECT id, name FROM sources WHERE enabled = 1 ORDER BY id")) {
                Map<String, Object> r = runSource(asLong(s.get("id")), trigger, null);
                r.put("source", s.get("name"));
                out.add(r);
            }
            autoAiCheck();
            notify.pushNewMatches(60);
            return out;
        } finally {
            runLock.unlock();
        }
    }

    public boolean isRunning() {
        return runLock.isLocked();
    }

    public int autoAiCheck() {
        if (!llm.enabled()) return 0;
        int n = settings.getInt("ai_auto_check_top_n");
        if (n <= 0) return 0;
        String since = Time.now().minusDays(1).format(Time.DAY);
        List<Map<String, Object>> rows = db.q(
                "SELECT m.id FROM matches m JOIN notices n ON n.id = m.notice_id "
                        + "WHERE m.level_by = 'rule' AND m.status IN ('new','fav') AND n.notice_type = 'tender' AND n.detail_fetched = 1 "
                        + "AND m.created_at >= ? ORDER BY m.score DESC LIMIT ?",
                since, n);
        int done = 0;
        for (Map<String, Object> r : rows) {
            try {
                matching.aiRecheckMatch(asLong(r.get("id")));
                done++;
            } catch (Exception e) {
                break;
            }
        }
        return done;
    }

    // ---------------------------------------------------------------- 手动导入

    public long importUrl(String url) {
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) {
            throw ApiException.bad("请输入以 http:// 或 https:// 开头的公告链接");
        }
        Map<String, Object> existing = db.q1("SELECT id FROM notices WHERE url = ?", url);
        if (existing != null) return asLong(existing.get("id"));
        String html;
        try (Fetcher f = new Fetcher(settings, 2.0, 25.0)) {
            html = f.get(url);
        }
        String host = Urls.host(url);
        Map<String, Object> detail = host.contains("ccgp.gov.cn")
                ? CcgpParser.parseDetail(html, url) : GenericParser.parseDetail(html, url);
        String title = CrawlerValues.firstNonEmpty(CrawlerValues.str(detail.get("title")), url);
        Map<String, Object> fields = CrawlerValues.map(detail.get("fields"));
        if (fields == null) fields = Map.of();
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("url", url);
        item.put("title", title);
        item.put("publish_time", CrawlerValues.str(detail.get("publish_time")));
        item.put("region", CrawlerValues.str(fields.get("region")));
        item.put("purchaser", CrawlerValues.str(fields.get("purchaser")));
        item.put("notice_type", NoticeExtract.classifyNotice(title));
        item.put("source_name", "人工导入");
        Long nid = storeItem(item, null);
        if (nid != null) {
            applyDetail(nid, detail, html);
            matching.matchNotice(nid);
            linkResults(nid);
            return nid;
        }
        Map<String, Object> row = db.q1("SELECT id FROM notices WHERE url = ?", url);
        return row == null ? 0L : asLong(row.get("id"));
    }

    public long importText(String title, String text, String url) {
        String t = title == null ? "" : title.strip();
        String body = text == null ? "" : text;
        if (t.isEmpty()) {
            String stripped = body.strip();
            String first = stripped.split("\n", -1)[0];
            t = cut(first, 80);
        }
        String u = url == null ? "" : url.strip();
        if (u.isEmpty()) u = "manual://" + UUID.randomUUID().toString().replace("-", "");
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("url", u);
        item.put("title", t);
        item.put("notice_type", NoticeExtract.classifyNotice(t));
        item.put("source_name", "人工导入");
        Long nid = storeItem(item, null);
        if (nid == null) {
            Map<String, Object> existing = db.q1("SELECT id FROM notices WHERE url = ?", u);
            nid = existing == null ? 0L : asLong(existing.get("id"));
        }
        Map<String, Object> fields = NoticeExtract.extractFields(body, null);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("content_text", body);
        detail.put("fields", fields);
        detail.put("attachments", new ArrayList<>());
        detail.put("winners", NoticeExtract.extractWinners(body, null));
        applyDetail(nid, detail, "");
        matching.matchNotice(nid);
        linkResults(nid);
        return nid;
    }

    // ---------------------------------------------------------------- 附件下载到项目

    public List<Map<String, Object>> downloadAttachments(long noticeId, Long userId) {
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, Object> n = db.get("notices", noticeId);
        if (n == null) return out;
        List<Map<String, Object>> atts = CrawlerValues.mapList(
                Json.parse(CrawlerValues.str(n.get("attachments_json")), null));
        if (atts.isEmpty()) return out;
        DateTimeFormatter monthFmt = DateTimeFormatter.ofPattern("yyyyMM");
        String forbidden = "\\/:*?\"<>|";
        try (Fetcher f = new Fetcher(settings, 4.0, 25.0)) {
            int limit = Math.min(8, atts.size());
            for (int i = 0; i < limit; i++) {
                Map<String, Object> a = atts.get(i);
                String name = CrawlerValues.firstNonEmpty(CrawlerValues.str(a.get("name")), "附件");
                StringBuilder safeBuilder = new StringBuilder();
                for (int ci = 0; ci < name.length() && safeBuilder.length() < 80; ci++) {
                    char ch = name.charAt(ci);
                    if (forbidden.indexOf(ch) < 0) safeBuilder.append(ch);
                }
                String safe = safeBuilder.length() == 0 ? "附件" : safeBuilder.toString();
                Path dest = filesDir().resolve(Time.now().format(monthFmt))
                        .resolve(UUID.randomUUID().toString().replace("-", "").substring(0, 8) + "_" + safe);
                Map<String, Object> info;
                try {
                    info = f.download(CrawlerValues.str(a.get("url")), dest, 60, null);
                } catch (Exception e) {
                    Map<String, Object> err = new LinkedHashMap<>();
                    err.put("name", name);
                    err.put("error", e.getClass().getSimpleName() + ": " + e.getMessage());
                    out.add(err);
                    continue;
                }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("filename", safe);
                row.put("stored_path", dest.toString());
                row.put("mime", info.get("content_type"));
                row.put("size", info.get("size"));
                row.put("sha256", info.get("sha256"));
                row.put("kind", "notice_attachment");
                row.put("uploaded_by", userId);
                row.put("created_at", Time.nowStr());
                long fid = db.insert("files", row);
                Map<String, Object> ok = new LinkedHashMap<>();
                ok.put("name", safe);
                ok.put("file_id", fid);
                ok.put("size", info.get("size"));
                out.add(ok);
            }
        }
        return out;
    }
}
