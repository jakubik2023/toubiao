package com.aitoubiao.controller;

import com.aitoubiao.common.ApiException;
import com.aitoubiao.common.Db;
import com.aitoubiao.common.Json;
import com.aitoubiao.common.Payload;
import com.aitoubiao.common.Time;
import com.aitoubiao.config.AppProperties;
import com.aitoubiao.service.ComplianceService;
import com.aitoubiao.service.CrawlerService;
import com.aitoubiao.service.DocParseService;
import com.aitoubiao.service.ExporterService;
import com.aitoubiao.service.JobsService;
import com.aitoubiao.service.LlmService;
import com.aitoubiao.service.NotifyService;
import com.aitoubiao.service.SecurityService;
import com.aitoubiao.service.StorageService;
import com.aitoubiao.service.TenderAnalysisService;
import com.aitoubiao.service.TextUtil;
import com.aitoubiao.service.WriterService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;

/** 投标项目控制器：对应 app/routers/projects.py 的全部 34 个端点。 */
@RestController
@RequestMapping("/api")
public class ProjectsController {
    private static final Map<String, String> STATUSES = new LinkedHashMap<>();
    static {
        STATUSES.put("evaluating", "待评估");
        STATUSES.put("preparing", "准备中");
        STATUSES.put("reviewing", "审核中");
        STATUSES.put("ready", "待投递");
        STATUSES.put("submitted", "已投递");
        STATUSES.put("opened", "已开标");
        STATUSES.put("won", "已中标");
        STATUSES.put("lost", "未中标");
        STATUSES.put("abandoned", "已放弃");
    }
    private static final List<String> PROJECT_FIELDS = List.of(
            "name", "project_no", "purchaser", "agency", "region", "category", "budget", "owner_id", "signup_deadline", "clarify_deadline",
            "deadline", "open_time", "bond_amount", "bond_deadline", "bond_status", "bond_paid_at", "bond_refunded_at", "platform_name",
            "platform_account_id", "ca_holder", "submit_method", "note");
    private static final Set<String> BOND_KEYS = Set.of("bond_status", "bond_paid_at", "bond_refunded_at");
    private static final Set<String> SECTION_KINDS = Set.of("text", "tech", "form", "price", "qualification", "performance", "personnel", "deviation");
    private static final Set<String> REF_KINDS = Set.of("qualification", "performance", "personnel");
    private static final Pattern NOTICE_NAME_SUFFIX = Pattern.compile("(的)?(公开招标|竞争性磋商|竞争性谈判|询价|单一来源|招标|采购)?公告.*$");
    private static final Pattern ARCHIVE_NAME = Pattern.compile("\\.(pdf|docx)$", Pattern.CASE_INSENSITIVE);
    private static final String DOCX_MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";

    private final Db db;
    private final SecurityService security;
    private final JobsService jobs;
    private final WriterService writer;
    private final TenderAnalysisService tenderAnalysis;
    private final DocParseService docParse;
    private final StorageService storage;
    private final ComplianceService compliance;
    private final ExporterService exporter;
    private final NotifyService notify;
    private final CrawlerService crawler;
    private final LlmService llm;
    private final AppProperties props;

    public ProjectsController(Db db, SecurityService security, JobsService jobs, WriterService writer,
                              TenderAnalysisService tenderAnalysis, DocParseService docParse, StorageService storage,
                              ComplianceService compliance, ExporterService exporter, NotifyService notify,
                              CrawlerService crawler, LlmService llm, AppProperties props) {
        this.db = db; this.security = security; this.jobs = jobs; this.writer = writer;
        this.tenderAnalysis = tenderAnalysis; this.docParse = docParse; this.storage = storage;
        this.compliance = compliance; this.exporter = exporter; this.notify = notify;
        this.crawler = crawler; this.llm = llm; this.props = props;
    }

    private Map<String, Object> user(HttpServletRequest req) { return security.currentUser(req); }
    private static Map<String, Object> body(Map<String, Object> payload) { return payload == null ? new LinkedHashMap<>() : payload; }
    private static long uid(Map<String, Object> u) { return u.get("id") instanceof Number n ? n.longValue() : 0L; }

    private static String str(Object v) { return v == null ? "" : String.valueOf(v); }

    /** Python 真值判断：None/False/0/空串/空容器 为假，其余为真。 */
    private static boolean truthy(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        if (v instanceof Number n) return n.doubleValue() != 0;
        if (v instanceof CharSequence s) return s.length() > 0;
        if (v instanceof Collection<?> c) return !c.isEmpty();
        if (v instanceof Map<?, ?> m) return !m.isEmpty();
        return true;
    }

    private static String pyStr(Object v) {
        if (v == null) return "None";
        if (v instanceof Boolean b) return b ? "True" : "False";
        return String.valueOf(v);
    }

    private static String cut(String s, int n) {
        if (s == null) return "";
        return s.length() > n ? s.substring(0, n) : s;
    }

    private static long toLong(Object v) {
        if (v == null) return 0L;
        if (v instanceof Number n) return n.longValue();
        if (v instanceof Boolean b) return b ? 1L : 0L;
        String s = String.valueOf(v).strip();
        if (s.isEmpty()) return 0L;
        return Long.parseLong(s);
    }

    private static int pyInt(Object v) {
        if (v == null) return 0;
        if (v instanceof Boolean b) return b ? 1 : 0;
        if (v instanceof Number n) return n.intValue();
        String s = String.valueOf(v).strip();
        if (s.isEmpty()) throw new NumberFormatException("empty");
        return (int) Double.parseDouble(s);
    }

    /** 对应 app/routers/__init__.py 的 num_or_none。 */
    private static Double numOrNone(Object v) {
        if (v == null) return null;
        if (v instanceof String s && (s.isEmpty() || s.equals("null"))) return null;
        try {
            if (v instanceof Boolean b) return b ? 1.0 : 0.0;
            if (v instanceof Number n) return n.doubleValue();
            return Double.parseDouble(String.valueOf(v).strip());
        } catch (Exception e) {
            throw ApiException.bad("数字格式不正确：" + pyStr(v));
        }
    }

    /** 对应 db.jload(text, default)：空文本或解析失败返回 default；有效 JSON null 返回 null。 */
    private static Object jload(Object raw, Object fallback) {
        if (raw == null) return fallback;
        String s = String.valueOf(raw);
        if (s.isEmpty()) return fallback;
        return Json.parse(s, fallback);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object v) {
        if (v instanceof Map<?, ?> m) return (Map<String, Object>) m;
        return null;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> asMapList(Object v) {
        if (v instanceof List<?> l) return (List<Map<String, Object>>) l;
        return new ArrayList<>();
    }

    // ------------------------------------------------------------ 通用

    private void event(long pid, Map<String, Object> user, String action, String comment) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("project_id", pid);
        row.put("user_id", user == null ? null : uid(user));
        row.put("action", action);
        row.put("comment", cut(comment == null ? "" : comment, 500));
        row.put("created_at", Time.nowStr());
        db.insert("project_events", row);
    }

    private Map<String, Object> projectOut(Map<String, Object> p) {
        if (p == null) return new LinkedHashMap<>();
        String status = str(p.get("status"));
        p.put("status_name", STATUSES.getOrDefault(status, status));
        Object rf = jload(p.get("receipt_file_ids"), new ArrayList<>());
        p.put("receipt_file_ids", truthy(rf) ? rf : new ArrayList<>());
        Map<String, Object> c = db.get("companies", toLong(p.get("company_id")));
        String companyName = "";
        if (c != null) {
            if (truthy(c.get("short_name"))) companyName = str(c.get("short_name"));
            else if (truthy(c.get("name"))) companyName = str(c.get("name"));
        }
        p.put("company_name", companyName);
        if (truthy(p.get("owner_id"))) {
            Map<String, Object> o = db.get("users", toLong(p.get("owner_id")));
            Object ownerName = "";
            if (o != null) {
                Object dn = o.get("display_name");
                if (truthy(dn)) ownerName = str(dn);
                else if (o.containsKey("username")) ownerName = o.get("username");
                else ownerName = "";
            }
            p.put("owner_name", ownerName);
        }
        return p;
    }

    private Map<String, Object> getProjectMap(long pid, Map<String, Object> user) {
        Map<String, Object> p = projectOut(Payload.must(db.get("projects", pid), "项目"));
        p.put("events", db.q("SELECT e.*, u.display_name AS user_name FROM project_events e LEFT JOIN users u ON u.id = e.user_id WHERE e.project_id = ? ORDER BY e.id DESC LIMIT 100", pid));
        p.put("notice", null);
        if (truthy(p.get("notice_id"))) {
            Map<String, Object> n = db.get("notices", toLong(p.get("notice_id")));
            if (n != null) {
                Map<String, Object> notice = new LinkedHashMap<>();
                notice.put("id", n.get("id"));
                notice.put("title", n.get("title"));
                notice.put("url", n.get("url"));
                notice.put("attachments", jload(n.get("attachments_json"), new ArrayList<>()));
                p.put("notice", notice);
            }
        }
        if (truthy(p.get("result_notice_id"))) {
            Map<String, Object> rn = db.get("notices", toLong(p.get("result_notice_id")));
            Map<String, Object> resultNotice = null;
            if (rn != null) {
                resultNotice = new LinkedHashMap<>();
                resultNotice.put("id", rn.get("id"));
                resultNotice.put("title", rn.get("title"));
                resultNotice.put("url", rn.get("url"));
                resultNotice.put("winners", jload(rn.get("winners_json"), new ArrayList<>()));
            }
            p.put("result_notice", resultNotice);
        }
        Map<String, Object> d = db.q1("SELECT id, status, updated_at FROM bid_docs WHERE project_id = ?", pid);
        p.put("doc", d);
        List<Map<String, Object>> same;
        if (truthy(p.get("notice_id"))) {
            same = db.q("SELECT p.id, p.name, c.name AS company_name FROM projects p JOIN companies c ON c.id = p.company_id WHERE p.notice_id = ? AND p.id != ? AND p.company_id != ?",
                    p.get("notice_id"), pid, p.get("company_id"));
        } else {
            same = new ArrayList<>();
        }
        p.put("same_notice_projects", same);
        return p;
    }

    // ------------------------------------------------------------ 项目

    @GetMapping("/projects")
    public Map<String, Object> listProjects(@RequestParam(value = "status", required = false, defaultValue = "") String status,
                                            @RequestParam(value = "company_id", required = false, defaultValue = "0") long companyId,
                                            @RequestParam(value = "q", required = false, defaultValue = "") String q,
                                            HttpServletRequest req) {
        user(req);
        String sql = "SELECT * FROM projects WHERE 1=1";
        List<Object> params = new ArrayList<>();
        if (!status.isEmpty()) {
            String[] parts = status.split(",", -1);
            sql += " AND status IN (" + String.join(",", Collections.nCopies(parts.length, "?")) + ")";
            params.addAll(Arrays.asList(parts));
        }
        if (companyId != 0) {
            sql += " AND company_id = ?";
            params.add(companyId);
        }
        if (!q.isEmpty()) {
            sql += " AND (name LIKE ? OR project_no LIKE ? OR purchaser LIKE ?)";
            params.add("%" + q + "%"); params.add("%" + q + "%"); params.add("%" + q + "%");
        }
        sql += " ORDER BY CASE WHEN deadline = '' THEN 1 ELSE 0 END, deadline ASC, id DESC";
        List<Map<String, Object>> rows = db.q(sql, params.toArray());
        for (Map<String, Object> r : rows) {
            projectOut(r);
            Map<String, Object> d = db.q1("SELECT id, status FROM bid_docs WHERE project_id = ?", r.get("id"));
            r.put("doc_status", d != null ? d.get("status") : "");
            r.put("doc_id", d != null ? d.get("id") : null);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", rows);
        out.put("statuses", STATUSES);
        return out;
    }

    @PostMapping("/projects")
    public Map<String, Object> createProject(@RequestBody(required = false) Map<String, Object> rawPayload, HttpServletRequest req) {
        Map<String, Object> u = security.require(req, "manager", "sales", "writer");
        Map<String, Object> payload = body(rawPayload);
        long cid = toLong(payload.get("company_id"));
        Payload.must(db.get("companies", cid), "投标主体");
        Map<String, Object> data = Payload.pick(payload, PROJECT_FIELDS);
        Object nidObj = payload.get("notice_id");
        Map<String, Object> n = null;
        if (truthy(nidObj)) {
            n = Payload.must(db.get("notices", toLong(nidObj)), "标讯");
            Map<String, Object> exist = db.q1("SELECT id FROM projects WHERE notice_id = ? AND company_id = ?", n.get("id"), cid);
            if (exist != null) return projectOut(db.get("projects", toLong(exist.get("id"))));
            if (!truthy(data.get("name"))) {
                String title = str(n.get("title"));
                String derived = NOTICE_NAME_SUFFIX.matcher(title).replaceAll("");
                String name;
                if (truthy(n.get("project_name"))) name = str(n.get("project_name"));
                else if (truthy(derived)) name = derived;
                else name = title;
                data.put("name", name);
            }
            List<String[]> copyPairs = new ArrayList<>();
            copyPairs.add(new String[]{"project_no", "project_no"});
            copyPairs.add(new String[]{"purchaser", "purchaser"});
            copyPairs.add(new String[]{"agency", "agency"});
            copyPairs.add(new String[]{"region", "region"});
            copyPairs.add(new String[]{"category", "category"});
            copyPairs.add(new String[]{"budget", "budget"});
            copyPairs.add(new String[]{"deadline", "deadline"});
            copyPairs.add(new String[]{"open_time", "open_time"});
            copyPairs.add(new String[]{"doc_get_end", "signup_deadline"});
            for (String[] pair : copyPairs) {
                Object nv = n.get(pair[0]);
                if (nv != null && !"".equals(nv) && !truthy(data.get(pair[1]))) data.put(pair[1], nv);
            }
            if (truthy(n.get("bond_text")) && !truthy(data.get("bond_amount"))) {
                data.put("bond_amount", TextUtil.parseAmountCn(str(n.get("bond_text"))));
            }
        }
        if (!truthy(data.get("name"))) throw ApiException.bad("请填写项目名称");
        for (String k : new String[]{"budget", "bond_amount"}) {
            if (data.containsKey(k)) data.put(k, numOrNone(data.get(k)));
        }
        Object stVal = payload.get("status");
        String status = truthy(stVal) ? String.valueOf(stVal) : "preparing";
        Object ownerVal = data.get("owner_id");
        data.put("company_id", cid);
        data.put("notice_id", n != null ? n.get("id") : null);
        data.put("status", status);
        data.put("owner_id", truthy(ownerVal) ? ownerVal : u.get("id"));
        data.put("created_by", u.get("id"));
        data.put("created_at", Time.nowStr());
        data.put("updated_at", Time.nowStr());
        long pid = db.insert("projects", data);
        event(pid, u, "立项", str(data.get("name")));
        if (n != null) {
            db.ex("UPDATE matches SET status = 'project', updated_at = ? WHERE notice_id = ? AND company_id = ?", Time.nowStr(), n.get("id"), cid);
            List<Map<String, Object>> others = db.q("SELECT p.id, c.name FROM projects p JOIN companies c ON c.id = p.company_id WHERE p.notice_id = ? AND p.company_id != ?", n.get("id"), cid);
            if (!others.isEmpty()) {
                List<String> names = new ArrayList<>();
                for (Map<String, Object> o : others) names.add(str(o.get("name")));
                notify.add("串标风险提示：同一项目有多个主体立项",
                        String.join("、", names) + " 也在投这个项目。存在控股/管理关系或负责人为同一人的单位不得参加同一标段投标，请负责人确认。",
                        "warning", "#/projects/" + pid, null, "multi:" + n.get("id") + ":" + cid);
            }
        }
        db.audit(u, "立项", str(data.get("name")));
        return projectOut(db.get("projects", pid));
    }

    @GetMapping("/projects/{pid}")
    public Map<String, Object> getProject(@PathVariable long pid, HttpServletRequest req) {
        return getProjectMap(pid, user(req));
    }

    @PutMapping("/projects/{pid}")
    public Map<String, Object> updateProject(@PathVariable long pid, @RequestBody(required = false) Map<String, Object> rawPayload, HttpServletRequest req) {
        Map<String, Object> u = user(req);
        Map<String, Object> p = Payload.must(db.get("projects", pid), "项目");
        Map<String, Object> payload = body(rawPayload);
        Map<String, Object> data = Payload.pick(payload, PROJECT_FIELDS);
        boolean touchesBond = false;
        for (String k : data.keySet()) if (BOND_KEYS.contains(k)) { touchesBond = true; break; }
        String role = u.get("role") == null ? "" : String.valueOf(u.get("role"));
        if (touchesBond && !(role.equals("admin") || role.equals("manager") || role.equals("finance") || role.equals("sales"))) {
            throw new ApiException(403, "保证金状态由财务/商务/负责人维护");
        }
        for (String k : new String[]{"budget", "bond_amount"}) {
            if (data.containsKey(k)) data.put(k, numOrNone(data.get(k)));
        }
        data.put("updated_at", Time.nowStr());
        db.update("projects", pid, data);
        List<String> changed = new ArrayList<>();
        for (String k : data.keySet()) {
            if (k.equals("updated_at")) continue;
            if (!pyStr(data.get(k)).equals(pyStr(p.get(k)))) changed.add(k);
        }
        if (!changed.isEmpty()) event(pid, u, "修改项目信息", cut(String.join("、", changed), 200));
        return getProjectMap(pid, u);
    }

    @PostMapping("/projects/{pid}/status")
    public Map<String, Object> setStatus(@PathVariable long pid, @RequestBody(required = false) Map<String, Object> rawPayload, HttpServletRequest req) {
        Map<String, Object> u = user(req);
        Payload.must(db.get("projects", pid), "项目");
        Map<String, Object> payload = body(rawPayload);
        Object stObj = payload.get("status");
        String st = stObj instanceof String ? (String) stObj : null;
        if (st == null || !STATUSES.containsKey(st)) throw ApiException.bad("状态不正确");
        Map<String, Object> upd = new LinkedHashMap<>();
        upd.put("status", st); upd.put("updated_at", Time.nowStr());
        db.update("projects", pid, upd);
        Object cmt = payload.get("comment");
        event(pid, u, "状态变更为「" + STATUSES.get(st) + "」", truthy(cmt) ? String.valueOf(cmt) : "");
        return getProjectMap(pid, u);
    }

    @DeleteMapping("/projects/{pid}")
    public Map<String, Object> deleteProject(@PathVariable long pid, HttpServletRequest req) {
        Map<String, Object> u = security.require(req, "admin", "manager");
        Map<String, Object> p = Payload.must(db.get("projects", pid), "项目");
        for (Map<String, Object> d : db.q("SELECT id FROM bid_docs WHERE project_id = ?", pid)) {
            long did = toLong(d.get("id"));
            for (Map<String, Object> s : db.q("SELECT id FROM bid_sections WHERE doc_id = ?", did)) {
                db.ex("DELETE FROM section_versions WHERE section_id = ?", s.get("id"));
            }
            db.ex("DELETE FROM bid_sections WHERE doc_id = ?", did);
            db.ex("DELETE FROM checks WHERE doc_id = ?", did);
        }
        db.ex("DELETE FROM bid_docs WHERE project_id = ?", pid);
        db.ex("DELETE FROM tender_docs WHERE project_id = ?", pid);
        db.ex("DELETE FROM project_events WHERE project_id = ?", pid);
        db.ex("DELETE FROM projects WHERE id = ?", pid);
        if (truthy(p.get("notice_id"))) {
            db.ex("UPDATE matches SET status = 'fav' WHERE notice_id = ? AND company_id = ?", p.get("notice_id"), p.get("company_id"));
        }
        db.audit(u, "删除项目", str(p.get("name")));
        Map<String, Object> out = new LinkedHashMap<>(); out.put("ok", true);
        return out;
    }

    @PostMapping("/projects/{pid}/review")
    public Map<String, Object> review(@PathVariable long pid, @RequestBody(required = false) Map<String, Object> rawPayload, HttpServletRequest req) {
        Map<String, Object> u = user(req);
        Map<String, Object> payload = body(rawPayload);
        Map<String, Object> p = Payload.must(db.get("projects", pid), "项目");
        Object actionObj = payload.get("action");
        String action = actionObj == null ? null : String.valueOf(actionObj);
        Object cmtObj = payload.get("comment");
        String comment = truthy(cmtObj) ? String.valueOf(cmtObj) : "";
        Map<String, Object> d = db.q1("SELECT * FROM bid_docs WHERE project_id = ?", pid);
        if ("submit".equals(action)) {
            if (d == null) throw ApiException.bad("还没有标书，不能提交审核");
            Map<String, Object> last = db.q1("SELECT result_json FROM checks WHERE doc_id = ? ORDER BY id DESC LIMIT 1", d.get("id"));
            if (last == null) throw ApiException.bad("请先运行一次「合规体检」再提交审核");
            Map<String, Object> updDoc = new LinkedHashMap<>();
            updDoc.put("status", "reviewing"); updDoc.put("updated_at", Time.nowStr());
            db.update("bid_docs", toLong(d.get("id")), updDoc);
            Map<String, Object> updProj = new LinkedHashMap<>();
            updProj.put("status", "reviewing"); updProj.put("updated_at", Time.nowStr());
            db.update("projects", pid, updProj);
            event(pid, u, "提交审核", comment);
            for (Map<String, Object> r : db.q("SELECT id FROM users WHERE role IN ('reviewer','manager') AND active = 1")) {
                notify.add("待审核标书：" + str(p.get("name")), comment, "review", "#/projects/" + pid, toLong(r.get("id")), null);
            }
        } else if ("approve".equals(action) || "reject".equals(action)) {
            String role = u.get("role") == null ? "" : String.valueOf(u.get("role"));
            if (!(role.equals("admin") || role.equals("manager") || role.equals("reviewer"))) {
                throw new ApiException(403, "只有审核人或负责人可以审核");
            }
            if (d == null) throw ApiException.bad("没有标书");
            if ("approve".equals(action)) {
                Map<String, Object> last = db.q1("SELECT result_json FROM checks WHERE doc_id = ? ORDER BY id DESC LIMIT 1", d.get("id"));
                Object resObj = last == null ? new LinkedHashMap<>() : jload(last.get("result_json"), new LinkedHashMap<>());
                Map<String, Object> res = asMap(resObj);
                if (res == null) res = new LinkedHashMap<>();
                Object summaryObj = res.get("summary");
                Map<String, Object> summary = asMap(summaryObj);
                Object errVal = summary == null ? null : summary.get("error");
                if (truthy(errVal)) {
                    if (!truthy(payload.get("force"))) {
                        throw ApiException.bad("最近一次合规体检还有 " + pyStr(errVal) + " 项必须修改，修改后重新体检再审核通过");
                    }
                }
                Map<String, Object> updDoc = new LinkedHashMap<>();
                updDoc.put("status", "approved"); updDoc.put("updated_at", Time.nowStr());
                db.update("bid_docs", toLong(d.get("id")), updDoc);
                db.ex("UPDATE bid_sections SET reviewed = 1 WHERE doc_id = ?", d.get("id"));
                Map<String, Object> updProj = new LinkedHashMap<>();
                updProj.put("status", "ready"); updProj.put("updated_at", Time.nowStr());
                db.update("projects", pid, updProj);
                event(pid, u, "审核通过", comment);
            } else {
                Map<String, Object> updDoc = new LinkedHashMap<>();
                updDoc.put("status", "draft"); updDoc.put("updated_at", Time.nowStr());
                db.update("bid_docs", toLong(d.get("id")), updDoc);
                Map<String, Object> updProj = new LinkedHashMap<>();
                updProj.put("status", "preparing"); updProj.put("updated_at", Time.nowStr());
                db.update("projects", pid, updProj);
                event(pid, u, "审核退回", comment);
            }
            if (truthy(p.get("owner_id"))) {
                notify.add(("approve".equals(action) ? "标书审核通过：" : "标书被退回：") + str(p.get("name")),
                        comment, "review", "#/projects/" + pid, toLong(p.get("owner_id")), null);
            }
        } else {
            throw ApiException.bad("操作不正确");
        }
        return getProjectMap(pid, u);
    }

    @PostMapping("/projects/{pid}/submission")
    public Map<String, Object> recordSubmission(@PathVariable long pid, @RequestBody(required = false) Map<String, Object> rawPayload, HttpServletRequest req) {
        Map<String, Object> u = user(req);
        Payload.must(db.get("projects", pid), "项目");
        Map<String, Object> payload = body(rawPayload);
        Map<String, Object> data = Payload.pick(payload, List.of("submitted_at", "platform_name", "platform_account_id", "ca_holder", "submit_method"));
        List<Long> receiptIds = new ArrayList<>();
        Object rfObj = payload.get("receipt_file_ids");
        if (rfObj instanceof List<?> list) {
            for (Object i : list) {
                String s = pyStr(i);
                if (!s.isEmpty() && s.chars().allMatch(ch -> ch >= '0' && ch <= '9')) receiptIds.add(Long.parseLong(s));
            }
        }
        data.put("receipt_file_ids", Json.encode(receiptIds));
        if (!truthy(data.get("submitted_at"))) data.put("submitted_at", Time.nowStr().substring(0, 16));
        data.put("status", "submitted");
        data.put("updated_at", Time.nowStr());
        db.update("projects", pid, data);
        Object plat = data.containsKey("platform_name") ? data.get("platform_name") : "";
        Object method = data.containsKey("submit_method") ? data.get("submit_method") : "";
        event(pid, u, "登记已投递", pyStr(plat) + " " + pyStr(method));
        return getProjectMap(pid, u);
    }

    @PostMapping("/projects/{pid}/result")
    public Map<String, Object> recordResult(@PathVariable long pid, @RequestBody(required = false) Map<String, Object> rawPayload, HttpServletRequest req) {
        Map<String, Object> u = user(req);
        Payload.must(db.get("projects", pid), "项目");
        Map<String, Object> payload = body(rawPayload);
        Object resVal = payload.get("result");
        String res = resVal instanceof String ? (String) resVal : null;
        if (res == null || !(res.equals("won") || res.equals("lost") || res.equals("failed") || res.equals("abandoned"))) {
            throw ApiException.bad("结果不正确");
        }
        Map<String, Object> data = Payload.pick(payload, List.of("winner", "result_note"));
        data.put("result", res);
        data.put("result_amount", numOrNone(payload.get("result_amount")));
        data.put("our_score", numOrNone(payload.get("our_score")));
        String status;
        if (res.equals("won")) status = "won";
        else if (res.equals("lost") || res.equals("failed")) status = "lost";
        else status = "abandoned";
        data.put("status", status);
        data.put("updated_at", Time.nowStr());
        db.update("projects", pid, data);
        String label;
        if (res.equals("won")) label = "中标";
        else if (res.equals("lost")) label = "未中标";
        else if (res.equals("failed")) label = "流标/废标";
        else label = "放弃";
        event(pid, u, "登记结果：" + label, truthy(data.get("result_note")) ? String.valueOf(data.get("result_note")) : "");
        boolean archive = !payload.containsKey("archive") || truthy(payload.get("archive"));
        if (archive) {
            Map<String, Object> d = db.q1("SELECT id FROM bid_docs WHERE project_id = ?", pid);
            if (d != null) {
                Map<String, Object> p = db.get("projects", pid);
                List<String> parts = new ArrayList<>();
                for (Map<String, Object> s : db.q("SELECT * FROM bid_sections WHERE doc_id = ? AND kind = 'tech' ORDER BY order_no", d.get("id"))) {
                    parts.add("# " + str(s.get("title")) + "\n" + str(s.get("content")));
                }
                String full = String.join("\n\n", parts);
                if (!full.strip().isEmpty()) {
                    Map<String, Object> lib = new LinkedHashMap<>();
                    lib.put("company_id", p.get("company_id"));
                    lib.put("category", "history_bid");
                    lib.put("name", str(p.get("name")) + (res.equals("won") ? "（中标）" : "（未中标）"));
                    lib.put("tags", truthy(p.get("category")) ? p.get("category") : "");
                    lib.put("content", full);
                    Map<String, Object> dj = new LinkedHashMap<>();
                    dj.put("result", res);
                    dj.put("project_id", pid);
                    dj.put("score", data.get("our_score"));
                    lib.put("data_json", Json.encode(dj));
                    lib.put("file_ids", "[]");
                    lib.put("created_by", u.get("id"));
                    lib.put("created_at", Time.nowStr());
                    lib.put("updated_at", Time.nowStr());
                    db.insert("library_items", lib);
                }
            }
        }
        return getProjectMap(pid, u);
    }

    @PostMapping("/projects/{pid}/download_attachments")
    public Map<String, Object> projectDownloadAttachments(@PathVariable long pid, HttpServletRequest req) {
        Map<String, Object> u = user(req);
        Map<String, Object> p = Payload.must(db.get("projects", pid), "项目");
        if (!truthy(p.get("notice_id"))) throw ApiException.bad("该项目没有关联公告");
        final long noticeId = toLong(p.get("notice_id"));
        final long userId = uid(u);
        long jid = jobs.start("attachments", userId, 0, "", ctx -> {
            ctx.progress(0, null, "正在下载公告附件…");
            List<Map<String, Object>> res = crawler.downloadAttachments(noticeId, userId);
            List<Long> parsed = new ArrayList<>();
            for (Map<String, Object> r : res) {
                Object fidObj = r.get("file_id");
                String name = str(r.get("name"));
                if (truthy(fidObj) && ARCHIVE_NAME.matcher(name).find()) {
                    try {
                        Map<String, Object> td = addTenderDoc(pid, toLong(fidObj));
                        parsed.add(toLong(td.get("id")));
                    } catch (Exception e) {
                        r.put("error", "解析失败：" + (e.getMessage() == null ? "" : e.getMessage()));
                    }
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("files", res);
            out.put("tender_doc_ids", parsed);
            return out;
        });
        Map<String, Object> out = new LinkedHashMap<>(); out.put("job_id", jid);
        return out;
    }

    // ------------------------------------------------------------ 招标文件

    private Path resolveStored(String stored, String filename) {
        if (!stored.isEmpty()) {
            try {
                Path p = Path.of(stored);
                if (p.isAbsolute() && Files.exists(p)) return p;
            } catch (Exception ignored) { }
        }
        return storage.toLocalFile(stored, filename);
    }

    private Map<String, Object> addTenderDoc(long pid, long fileId) {
        Map<String, Object> f = Payload.must(db.get("files", fileId), "文件");
        String filename = str(f.get("filename"));
        Path parsePath = resolveStored(str(f.get("stored_path")), filename);
        DocParseService.Result res = docParse.extract(parsePath.toString(), filename);
        Path tdir = Path.of(props.getDataDir()).resolve("files").resolve("text");
        String t = Time.nowStr();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("project_id", pid);
        row.put("file_id", fileId);
        row.put("filename", f.get("filename"));
        String text = res.text == null ? "" : res.text;
        row.put("text_chars", text.codePointCount(0, text.length()));
        row.put("pages", res.pages);
        row.put("warning", res.warning);
        row.put("created_at", t);
        row.put("updated_at", t);
        long tid = db.insert("tender_docs", row);
        try {
            Files.createDirectories(tdir);
            Path tpath = tdir.resolve("tender_" + tid + ".txt");
            Files.writeString(tpath, text, StandardCharsets.UTF_8);
            Path tpathJson = tdir.resolve("tender_" + tid + ".tables.json");
            Files.writeString(tpathJson, Json.encode(res.tables == null ? new ArrayList<>() : res.tables), StandardCharsets.UTF_8);
            Map<String, Object> analysis = tenderAnalysis.ruleAnalyze(text, res.tables);
            Map<String, Object> upd = new LinkedHashMap<>();
            upd.put("text_path", tpath.toString());
            upd.put("analysis_json", Json.encode(analysis));
            upd.put("analysis_by", "rule");
            db.update("tender_docs", tid, upd);
            applyKeyInfo(pid, analysis);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return tdOut(db.get("tender_docs", tid));
    }

    private void applyKeyInfo(long pid, Map<String, Object> analysis) {
        Map<String, Object> p = db.get("projects", pid);
        if (p == null) return;
        Map<String, Object> ki = analysis != null && analysis.get("key_info") instanceof Map<?, ?> m ? asMap(m) : new LinkedHashMap<>();
        Map<String, Object> upd = new LinkedHashMap<>();
        String[][] pairs = {{"deadline", "deadline"}, {"open_time", "open_time"}, {"clarify_deadline", "clarify_deadline"}, {"bond_deadline", "bond_deadline"}};
        for (String[] pair : pairs) {
            if (truthy(ki.get(pair[0])) && !truthy(p.get(pair[1]))) upd.put(pair[1], ki.get(pair[0]));
        }
        if (truthy(ki.get("bond_amount")) && !truthy(p.get("bond_amount"))) {
            try {
                upd.put("bond_amount", Double.parseDouble(String.valueOf(ki.get("bond_amount")).strip()));
            } catch (Exception ignored) { }
        }
        if (truthy(ki.get("platform")) && !truthy(p.get("platform_name"))) {
            String plat = str(ki.get("platform"));
            upd.put("platform_name", plat.length() > 100 ? plat.substring(0, 100) : plat);
        }
        if (!upd.isEmpty()) {
            upd.put("updated_at", Time.nowStr());
            db.update("projects", pid, upd);
        }
    }

    private Map<String, Object> tdOut(Map<String, Object> td) {
        if (td == null) return new LinkedHashMap<>();
        Object raw = td.remove("analysis_json");
        Object analysis = jload(raw, new LinkedHashMap<>());
        if (!truthy(analysis)) analysis = new LinkedHashMap<>();
        td.put("analysis", analysis);
        td.remove("text_path");
        return td;
    }

    @GetMapping("/projects/{pid}/tender_docs")
    public List<Map<String, Object>> listTenderDocs(@PathVariable long pid, HttpServletRequest req) {
        user(req);
        List<Map<String, Object>> rows = db.q("SELECT * FROM tender_docs WHERE project_id = ? ORDER BY id DESC", pid);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) out.add(tdOut(r));
        return out;
    }

    @PostMapping("/projects/{pid}/tender_docs")
    public Map<String, Object> addTenderDocEndpoint(@PathVariable long pid, @RequestBody(required = false) Map<String, Object> rawPayload, HttpServletRequest req) {
        Map<String, Object> u = user(req);
        Payload.must(db.get("projects", pid), "项目");
        Map<String, Object> payload = body(rawPayload);
        Map<String, Object> td;
        try {
            td = addTenderDoc(pid, toLong(payload.get("file_id")));
        } catch (DocParseService.UnsupportedFile e) {
            throw new ApiException(400, e.getMessage());
        }
        event(pid, u, "上传招标文件", str(td.get("filename")));
        return td;
    }

    @PostMapping("/tender_docs/{tid}/analyze")
    public Map<String, Object> analyzeTenderDoc(@PathVariable long tid, @RequestBody(required = false) Map<String, Object> rawPayload, HttpServletRequest req) {
        Map<String, Object> u = user(req);
        Map<String, Object> payload = body(rawPayload);
        Map<String, Object> td = Payload.must(db.get("tender_docs", tid), "招标文件");
        String textPath = str(td.get("text_path"));
        String text = "";
        if (!textPath.isEmpty()) {
            try {
                Path tp = Path.of(textPath);
                if (Files.exists(tp)) text = Files.readString(tp, StandardCharsets.UTF_8);
            } catch (Exception ignored) { }
        }
        List<?> tables = new ArrayList<>();
        if (!textPath.isEmpty()) {
            String tablesPath = textPath.replace(".txt", ".tables.json");
            try {
                Path tp = Path.of(tablesPath);
                if (Files.exists(tp)) {
                    Object parsed = jload(Files.readString(tp, StandardCharsets.UTF_8), new ArrayList<>());
                    if (parsed instanceof List<?> l) tables = l;
                }
            } catch (Exception ignored) { }
        }
        boolean useAi = truthy(payload.get("ai"));
        if (useAi && !llm.enabled()) throw ApiException.bad("尚未配置 AI 模型，可以先用规则解析结果");
        if (!useAi) {
            Map<String, Object> analysis = tenderAnalysis.ruleAnalyze(text, tables);
            Map<String, Object> upd = new LinkedHashMap<>();
            upd.put("analysis_json", Json.encode(analysis));
            upd.put("analysis_by", "rule");
            upd.put("updated_at", Time.nowStr());
            db.update("tender_docs", tid, upd);
            applyKeyInfo(toLong(td.get("project_id")), analysis);
            return tdOut(db.get("tender_docs", tid));
        }
        final String finalText = text;
        final List<?> finalTables = tables;
        final long projectId = toLong(td.get("project_id"));
        final long userId = uid(u);
        long jid = jobs.start("tender_ai", userId, 5, "", ctx -> {
            ctx.progress(0, 5, "AI 正在分专项解析（资格、评分、废标、格式、时间）…");
            Map<String, Object> analysis = tenderAnalysis.analyze(finalText, finalTables, true);
            Map<String, Object> upd = new LinkedHashMap<>();
            upd.put("analysis_json", Json.encode(analysis));
            upd.put("analysis_by", analysis.containsKey("by") ? analysis.get("by") : "ai");
            upd.put("updated_at", Time.nowStr());
            db.update("tender_docs", tid, upd);
            applyKeyInfo(projectId, analysis);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("tender_doc_id", tid);
            out.put("warnings", analysis.containsKey("warnings") ? analysis.get("warnings") : new ArrayList<>());
            return out;
        });
        event(projectId, u, "AI 解析招标文件", str(td.get("filename")));
        Map<String, Object> out = new LinkedHashMap<>(); out.put("job_id", jid);
        return out;
    }

    @PutMapping("/tender_docs/{tid}/analysis")
    public Map<String, Object> saveAnalysis(@PathVariable long tid, @RequestBody(required = false) Map<String, Object> rawPayload, HttpServletRequest req) {
        Map<String, Object> u = user(req);
        Map<String, Object> payload = body(rawPayload);
        Payload.must(db.get("tender_docs", tid), "招标文件");
        Object analysisObj = payload.get("analysis");
        if (!(analysisObj instanceof Map<?, ?>)) throw ApiException.bad("解析结果格式不正确");
        Map<String, Object> analysis = new LinkedHashMap<>(asMap(analysisObj));
        Object dn = u.get("display_name");
        analysis.put("edited_by", truthy(dn) ? dn : u.get("username"));
        Map<String, Object> upd = new LinkedHashMap<>();
        upd.put("analysis_json", Json.encode(analysis));
        upd.put("updated_at", Time.nowStr());
        db.update("tender_docs", tid, upd);
        return tdOut(db.get("tender_docs", tid));
    }

    @DeleteMapping("/tender_docs/{tid}")
    public Map<String, Object> deleteTenderDoc(@PathVariable long tid, HttpServletRequest req) {
        user(req);
        db.ex("DELETE FROM tender_docs WHERE id = ?", tid);
        Map<String, Object> out = new LinkedHashMap<>(); out.put("ok", true);
        return out;
    }

    private Map<String, Object> checklistData(long pid, Map<String, Object> user) {
        Map<String, Object> p = Payload.must(db.get("projects", pid), "项目");
        Map<String, Object> td = db.q1("SELECT analysis_json FROM tender_docs WHERE project_id = ? ORDER BY id DESC LIMIT 1", pid);
        Object parsed = td == null ? new LinkedHashMap<>() : jload(td.get("analysis_json"), new LinkedHashMap<>());
        Map<String, Object> analysis = asMap(parsed);
        if (analysis == null) analysis = new LinkedHashMap<>();
        if (!truthy(analysis) && truthy(p.get("notice_id"))) {
            Map<String, Object> n = db.get("notices", toLong(p.get("notice_id")));
            List<Map<String, Object>> quals = new ArrayList<>();
            if (n != null) {
                String qt = str(n.get("qualification_text"));
                if (!qt.isEmpty()) {
                    for (String ln : qt.split("\n", -1)) {
                        if (ln.codePointCount(0, ln.length()) > 5) {
                            Map<String, Object> q = new LinkedHashMap<>();
                            q.put("text", ln);
                            q.put("type", tenderAnalysis.qualType(ln));
                            quals.add(q);
                        }
                    }
                }
            }
            analysis = new LinkedHashMap<>();
            analysis.put("qualifications", quals);
        }
        String deadline = truthy(p.get("deadline")) ? str(p.get("deadline")) : "";
        List<Map<String, Object>> items = tenderAnalysis.buildChecklist(analysis, toLong(p.get("company_id")), deadline);
        Map<String, Object> keyInfo = analysis.get("key_info") instanceof Map<?, ?> km ? asMap(km) : new LinkedHashMap<>();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("key_info", keyInfo);
        return out;
    }

    @GetMapping("/projects/{pid}/checklist")
    public Map<String, Object> checklist(@PathVariable long pid, HttpServletRequest req) {
        return checklistData(pid, user(req));
    }

    @GetMapping("/projects/{pid}/checklist/export")
    public ResponseEntity<byte[]> exportChecklist(@PathVariable long pid, HttpServletRequest req) {
        user(req);
        Map<String, Object> data = checklistData(pid, user(req));
        List<Map<String, Object>> items = asMapList(data.get("items"));
        Map<String, Object> keyInfo = asMap(data.get("key_info"));
        if (keyInfo == null) keyInfo = new LinkedHashMap<>();
        Path path = exporter.exportChecklist(pid, items, keyInfo);
        return docxFile(path);
    }

    // ------------------------------------------------------------ 标书

    @GetMapping("/projects/{pid}/bid_doc")
    public Map<String, Object> getBidDoc(@PathVariable long pid, HttpServletRequest req) {
        user(req);
        Map<String, Object> d = db.q1("SELECT id FROM bid_docs WHERE project_id = ?", pid);
        if (d == null) return null;
        return writer.docFull(toLong(d.get("id")));
    }

    @PostMapping("/projects/{pid}/bid_doc")
    public Map<String, Object> createBidDoc(@PathVariable long pid, HttpServletRequest req) {
        Map<String, Object> u = security.require(req, "manager", "sales", "writer");
        Payload.must(db.get("projects", pid), "项目");
        long did = writer.createBidDoc(pid, uid(u));
        event(pid, u, "创建标书", "按招标文件目录生成框架");
        return writer.docFull(did);
    }

    @PostMapping("/projects/{pid}/bid_doc/rebuild")
    public Map<String, Object> rebuildBidDoc(@PathVariable long pid, HttpServletRequest req) {
        Map<String, Object> u = security.require(req, "manager", "writer");
        long userId = uid(u);
        Map<String, Object> d = db.q1("SELECT id FROM bid_docs WHERE project_id = ?", pid);
        if (d != null) {
            long did = toLong(d.get("id"));
            for (Map<String, Object> s : db.q("SELECT * FROM bid_sections WHERE doc_id = ?", did)) {
                String content = str(s.get("content"));
                if (!content.strip().isEmpty()) {
                    Map<String, Object> ver = new LinkedHashMap<>();
                    ver.put("section_id", s.get("id"));
                    ver.put("content", s.get("content"));
                    ver.put("note", "重建目录前备份：" + str(s.get("title")));
                    ver.put("user_id", userId);
                    ver.put("created_at", Time.nowStr());
                    db.insert("section_versions", ver);
                }
            }
            db.ex("DELETE FROM bid_sections WHERE doc_id = ?", did);
            db.ex("DELETE FROM bid_docs WHERE id = ?", did);
        }
        long did2 = writer.createBidDoc(pid, userId);
        event(pid, u, "重建标书目录", "");
        return writer.docFull(did2);
    }

    @PutMapping("/bid_docs/{did}")
    public Map<String, Object> updateDoc(@PathVariable long did, @RequestBody(required = false) Map<String, Object> rawPayload, HttpServletRequest req) {
        Map<String, Object> u = user(req);
        Payload.must(db.get("bid_docs", did), "标书");
        Map<String, Object> payload = body(rawPayload);
        Map<String, Object> data = Payload.pick(payload, List.of("title"));
        data.put("updated_at", Time.nowStr());
        db.update("bid_docs", did, data);
        return writer.docFull(did);
    }

    @PutMapping("/bid_docs/{did}/price")
    public Map<String, Object> updatePrice(@PathVariable long did, @RequestBody(required = false) Map<String, Object> rawPayload, HttpServletRequest req) {
        Map<String, Object> u = security.require(req, "manager", "sales", "writer", "finance");
        Payload.must(db.get("bid_docs", did), "标书");
        return writer.updatePrice(did, body(rawPayload), uid(u));
    }

    @PostMapping("/bid_docs/{did}/sections")
    public Map<String, Object> addSection(@PathVariable long did, @RequestBody(required = false) Map<String, Object> rawPayload, HttpServletRequest req) {
        Map<String, Object> u = user(req);
        Map<String, Object> payload = body(rawPayload);
        Payload.must(db.get("bid_docs", did), "标书");
        Object afterObj = payload.get("after_id");
        double order;
        if (truthy(afterObj)) {
            Map<String, Object> a = db.get("bid_sections", toLong(afterObj));
            Map<String, Object> nxt = db.q1("SELECT order_no FROM bid_sections WHERE doc_id = ? AND order_no > ? ORDER BY order_no LIMIT 1", did, a.get("order_no"));
            double aOrder = ((Number) a.get("order_no")).doubleValue();
            order = nxt != null ? (aOrder + ((Number) nxt.get("order_no")).doubleValue()) / 2.0 : aOrder + 1.0;
        } else {
            Object mx = db.scalar("SELECT MAX(order_no) FROM bid_sections WHERE doc_id = ?", did);
            order = (mx == null ? 0.0 : ((Number) mx).doubleValue()) + 1.0;
        }
        Object kindObj = payload.get("kind");
        String kind = truthy(kindObj) ? String.valueOf(kindObj) : "text";
        if (!SECTION_KINDS.contains(kind)) throw ApiException.bad("章节类型不正确");
        Object levelObj = payload.get("level");
        Object effLevel = truthy(levelObj) ? levelObj : Integer.valueOf(1);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("doc_id", did);
        row.put("order_no", order);
        row.put("level", pyInt(effLevel));
        row.put("title", truthy(payload.get("title")) ? String.valueOf(payload.get("title")) : "新章节");
        row.put("kind", kind);
        row.put("form_key", truthy(payload.get("form_key")) ? String.valueOf(payload.get("form_key")) : "");
        row.put("requirement", truthy(payload.get("requirement")) ? String.valueOf(payload.get("requirement")) : "");
        row.put("content", truthy(payload.get("content")) ? String.valueOf(payload.get("content")) : "");
        row.put("updated_by", u.get("id"));
        row.put("updated_at", Time.nowStr());
        long sid = db.insert("bid_sections", row);
        return db.get("bid_sections", sid);
    }

    private static String refsJson(Object refsObj) {
        List<Map<String, Object>> refs = new ArrayList<>();
        if (refsObj instanceof List<?> list) {
            for (Object i : list) {
                String s = pyStr(i);
                if (!s.isEmpty() && s.chars().allMatch(ch -> ch >= '0' && ch <= '9')) {
                    Map<String, Object> ref = new LinkedHashMap<>();
                    ref.put("type", "library");
                    ref.put("item_id", Long.parseLong(s));
                    refs.add(ref);
                }
            }
        }
        return Json.encode(refs);
    }

    @PutMapping("/sections/{sid}")
    public Map<String, Object> updateSection(@PathVariable long sid, @RequestBody(required = false) Map<String, Object> rawPayload, HttpServletRequest req) {
        Map<String, Object> u = user(req);
        Map<String, Object> payload = body(rawPayload);
        Map<String, Object> s = Payload.must(db.get("bid_sections", sid), "章节");
        Map<String, Object> doc = db.get("bid_docs", toLong(s.get("doc_id")));
        if (doc != null && "approved".equals(doc.get("status")) && payload.containsKey("content") && !truthy(payload.get("force"))) {
            throw ApiException.bad("标书已审核通过，修改内容需先退回（或勾选强制修改）");
        }
        Map<String, Object> data = Payload.pick(payload, List.of("title", "level", "requirement", "kind", "form_key"));
        if (payload.containsKey("reviewed")) data.put("reviewed", truthy(payload.get("reviewed")) ? 1 : 0);
        if (payload.containsKey("refs")) data.put("refs_json", refsJson(payload.get("refs")));
        if (!data.isEmpty()) {
            data.put("updated_at", Time.nowStr());
            db.update("bid_sections", sid, data);
        }
        if (payload.containsKey("content")) {
            Object cObj = payload.get("content");
            String content = truthy(cObj) ? String.valueOf(cObj) : "";
            Object noteObj = payload.get("note");
            String note = truthy(noteObj) ? String.valueOf(noteObj) : "手动编辑";
            writer.saveSection(sid, content, uid(u), note, null, null);
        }
        if (payload.containsKey("refs") && REF_KINDS.contains(str(s.get("kind")))) {
            writer.generateSection(sid, uid(u), false, "");
        }
        Map<String, Object> out = db.get("bid_sections", sid);
        Object refsRaw = out.remove("refs_json");
        out.put("refs", jload(refsRaw, new ArrayList<>()));
        return out;
    }

    @DeleteMapping("/sections/{sid}")
    public Map<String, Object> deleteSection(@PathVariable long sid, HttpServletRequest req) {
        Map<String, Object> u = user(req);
        Map<String, Object> s = Payload.must(db.get("bid_sections", sid), "章节");
        String content = str(s.get("content"));
        if (!content.strip().isEmpty()) {
            Map<String, Object> ver = new LinkedHashMap<>();
            ver.put("section_id", sid);
            ver.put("content", s.get("content"));
            ver.put("note", "删除前备份：" + str(s.get("title")));
            ver.put("user_id", u.get("id"));
            ver.put("created_at", Time.nowStr());
            db.insert("section_versions", ver);
        }
        db.ex("DELETE FROM bid_sections WHERE id = ?", sid);
        Map<String, Object> out = new LinkedHashMap<>(); out.put("ok", true);
        return out;
    }

    @PostMapping("/sections/{sid}/move")
    public Map<String, Object> moveSection(@PathVariable long sid, @RequestBody(required = false) Map<String, Object> rawPayload, HttpServletRequest req) {
        user(req);
        Map<String, Object> payload = body(rawPayload);
        Map<String, Object> s = Payload.must(db.get("bid_sections", sid), "章节");
        boolean up = "up".equals(payload.get("direction"));
        Map<String, Object> other = db.q1(
                "SELECT * FROM bid_sections WHERE doc_id = ? AND order_no " + (up ? "<" : ">") + " ? ORDER BY order_no " + (up ? "DESC" : "ASC") + " LIMIT 1",
                s.get("doc_id"), s.get("order_no"));
        if (other != null) {
            Map<String, Object> upd1 = new LinkedHashMap<>(); upd1.put("order_no", other.get("order_no"));
            db.update("bid_sections", sid, upd1);
            Map<String, Object> upd2 = new LinkedHashMap<>(); upd2.put("order_no", s.get("order_no"));
            db.update("bid_sections", toLong(other.get("id")), upd2);
        }
        Map<String, Object> out = new LinkedHashMap<>(); out.put("ok", true);
        return out;
    }

    @PostMapping("/sections/{sid}/generate")
    public Map<String, Object> generate(@PathVariable long sid, @RequestBody(required = false) Map<String, Object> rawPayload, HttpServletRequest req) {
        Map<String, Object> u = user(req);
        Map<String, Object> payload = body(rawPayload);
        Map<String, Object> s = Payload.must(db.get("bid_sections", sid), "章节");
        Object aiObj = payload.containsKey("ai") ? payload.get("ai") : Boolean.TRUE;
        boolean useAi = truthy(aiObj) && "tech".equals(str(s.get("kind")));
        if (useAi && !llm.enabled()) useAi = false;
        final long userId = uid(u);
        if (!useAi) {
            Map<String, Object> out = writer.generateSection(sid, userId, false, "");
            Object refsRaw = out.remove("refs_json");
            out.put("refs", jload(refsRaw, new ArrayList<>()));
            return out;
        }
        final String extra = truthy(payload.get("extra")) ? String.valueOf(payload.get("extra")) : "";
        final String title = str(s.get("title"));
        long jid = jobs.start("write_section", userId, 1, "", ctx -> {
            ctx.progress(0, 1, "AI 正在起草「" + title + "」…");
            writer.generateSection(sid, userId, true, extra);
            Map<String, Object> out = new LinkedHashMap<>(); out.put("section_id", sid);
            return out;
        });
        Map<String, Object> out = new LinkedHashMap<>(); out.put("job_id", jid);
        return out;
    }

    @PostMapping("/sections/{sid}/rewrite")
    public Map<String, Object> rewrite(@PathVariable long sid, @RequestBody(required = false) Map<String, Object> rawPayload, HttpServletRequest req) {
        Map<String, Object> u = user(req);
        Map<String, Object> payload = body(rawPayload);
        Payload.must(db.get("bid_sections", sid), "章节");
        if (!llm.enabled()) throw ApiException.bad("尚未配置 AI 模型");
        Object instrObj = payload.get("instruction");
        final String instr = truthy(instrObj) ? String.valueOf(instrObj) : "polish";
        final long userId = uid(u);
        long jid = jobs.start("rewrite", userId, 1, "", ctx -> {
            ctx.progress(0, 1, "AI 改写中…");
            writer.rewriteSection(sid, instr, userId);
            Map<String, Object> out = new LinkedHashMap<>(); out.put("section_id", sid);
            return out;
        });
        Map<String, Object> out = new LinkedHashMap<>(); out.put("job_id", jid);
        return out;
    }

    @GetMapping("/sections/{sid}/versions")
    public List<Map<String, Object>> versions(@PathVariable long sid, HttpServletRequest req) {
        user(req);
        return db.q("SELECT v.id, v.note, v.created_at, u.display_name AS user_name, length(v.content) AS chars, substr(v.content, 1, 300) AS preview "
                + "FROM section_versions v LEFT JOIN users u ON u.id = v.user_id WHERE v.section_id = ? ORDER BY v.id DESC LIMIT 50", sid);
    }

    @PostMapping("/sections/{sid}/restore")
    public Map<String, Object> restore(@PathVariable long sid, @RequestBody(required = false) Map<String, Object> rawPayload, HttpServletRequest req) {
        Map<String, Object> u = user(req);
        Map<String, Object> payload = body(rawPayload);
        Map<String, Object> v = Payload.must(db.get("section_versions", toLong(payload.get("version_id"))), "版本");
        if (toLong(v.get("section_id")) != sid) throw ApiException.bad("版本不属于该章节");
        String content = v.get("content") == null ? "" : String.valueOf(v.get("content"));
        writer.saveSection(sid, content, uid(u), "恢复到 " + pyStr(v.get("created_at")), null, null);
        Map<String, Object> out = new LinkedHashMap<>(); out.put("ok", true);
        return out;
    }

    @PostMapping("/bid_docs/{did}/generate_all")
    public Map<String, Object> generateAll(@PathVariable long did, @RequestBody(required = false) Map<String, Object> rawPayload, HttpServletRequest req) {
        Map<String, Object> u = user(req);
        Map<String, Object> payload = body(rawPayload);
        Payload.must(db.get("bid_docs", did), "标书");
        boolean overwrite = truthy(payload.get("overwrite"));
        Object aiObj = payload.containsKey("ai") ? payload.get("ai") : Boolean.TRUE;
        final boolean useAi = llm.enabled() && truthy(aiObj);
        List<Map<String, Object>> secs = db.q("SELECT * FROM bid_sections WHERE doc_id = ? ORDER BY order_no", did);
        List<Map<String, Object>> targets = new ArrayList<>();
        for (Map<String, Object> s : secs) {
            String kind = str(s.get("kind"));
            if ("text".equals(kind)) continue;
            String content = str(s.get("content"));
            boolean empty = content.strip().isEmpty();
            boolean placeholder = "tech".equals(kind) && !truthy(s.get("ai_generated")) && content.contains("【待补充：结合本项目");
            if (overwrite || empty || placeholder) targets.add(s);
        }
        final List<Map<String, Object>> targetList = targets;
        final long userId = uid(u);
        long jid = jobs.start("generate_all", userId, targetList.size(), "", ctx -> {
            int done = 0;
            List<String> errors = new ArrayList<>();
            for (Map<String, Object> s : targetList) {
                ctx.progress(done, targetList.size(), "正在生成「" + str(s.get("title")) + "」…");
                try {
                    writer.generateSection(toLong(s.get("id")), userId, useAi, "");
                } catch (Exception e) {
                    errors.add(str(s.get("title")) + "：" + (e.getMessage() == null ? "" : e.getMessage()));
                }
                done++;
            }
            ctx.progress(done, targetList.size(), "完成");
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("generated", done - errors.size());
            res.put("errors", errors);
            return res;
        });
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("job_id", jid);
        out.put("count", targets.size());
        return out;
    }

    @PostMapping("/bid_docs/{did}/check")
    public Map<String, Object> check(@PathVariable long did, @RequestBody(required = false) Map<String, Object> rawPayload, HttpServletRequest req) {
        Map<String, Object> u = user(req);
        Map<String, Object> payload = body(rawPayload);
        Payload.must(db.get("bid_docs", did), "标书");
        final long userId = uid(u);
        if (truthy(payload.get("ai")) && llm.enabled()) {
            long jid = jobs.start("check", userId, 1, "", ctx -> {
                ctx.progress(0, 1, "正在体检（含 AI 逐条核对★条款）…");
                return compliance.runCheck(did, true, userId);
            });
            Map<String, Object> out = new LinkedHashMap<>(); out.put("job_id", jid);
            return out;
        }
        return compliance.runCheck(did, false, userId);
    }

    @GetMapping("/bid_docs/{did}/checks")
    public List<Map<String, Object>> checkHistory(@PathVariable long did, HttpServletRequest req) {
        user(req);
        List<Map<String, Object>> rows = db.q("SELECT id, summary, created_at, result_json FROM checks WHERE doc_id = ? ORDER BY id DESC LIMIT 10", did);
        for (Map<String, Object> r : rows) {
            Object raw = r.remove("result_json");
            r.put("result", jload(raw, new LinkedHashMap<>()));
        }
        return rows;
    }

    @GetMapping("/bid_docs/{did}/export")
    public ResponseEntity<byte[]> export(@PathVariable long did, HttpServletRequest req) {
        Map<String, Object> u = user(req);
        Map<String, Object> d = Payload.must(db.get("bid_docs", did), "标书");
        Path path = exporter.exportBidDoc(did, false);
        event(toLong(d.get("project_id")), u, "导出 Word 投标文件", path.getFileName().toString());
        return docxFile(path);
    }

    private ResponseEntity<byte[]> docxFile(Path path) {
        try {
            byte[] data = Files.readAllBytes(path);
            String filename = path.getFileName().toString();
            ContentDisposition cd = ContentDisposition.attachment().filename(filename, StandardCharsets.UTF_8).build();
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION, cd.toString())
                    .contentType(MediaType.parseMediaType(DOCX_MIME))
                    .contentLength(data.length)
                    .body(data);
        } catch (IOException e) {
            throw new IllegalStateException("读取文件失败：" + e.getMessage(), e);
        }
    }
}