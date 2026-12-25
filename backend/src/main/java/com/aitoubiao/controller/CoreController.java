package com.aitoubiao.controller;

import com.aitoubiao.common.ApiException;
import com.aitoubiao.common.Db;
import com.aitoubiao.common.Json;
import com.aitoubiao.common.Payload;
import com.aitoubiao.common.Time;
import com.aitoubiao.config.AppProperties;
import com.aitoubiao.service.DocParseService;
import com.aitoubiao.service.MatchingService;
import com.aitoubiao.service.SecurityService;
import com.aitoubiao.service.SettingsService;
import com.aitoubiao.service.StorageService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api")
public class CoreController {
    private static final List<String> COMPANY_FIELDS = List.of("name", "short_name", "credit_code", "legal_person",
            "legal_person_title", "reg_capital", "founded_date", "address", "postcode", "phone", "fax", "email",
            "bank_name", "bank_account_note", "contact_person", "contact_phone", "business_scope", "intro", "is_sme",
            "annual_revenue_wan", "staff_count", "industries");
    private static final Map<String, String> LIB_CATEGORIES = new LinkedHashMap<>();
    static {
        LIB_CATEGORIES.put("basic", "基础资料");
        LIB_CATEGORIES.put("qualification", "资质证书");
        LIB_CATEGORIES.put("performance", "业绩案例");
        LIB_CATEGORIES.put("personnel", "人员证书");
        LIB_CATEGORIES.put("solution", "方案素材");
        LIB_CATEGORIES.put("history_bid", "历史标书");
    }
    private static final List<String> LIB_FIELDS = List.of("name", "number", "issuer", "level", "valid_from", "valid_to", "tags", "content");
    private static final List<String> SUB_FIELDS = List.of("name", "keywords_include", "keywords_exclude", "regions", "categories",
            "notice_types", "budget_min", "budget_max", "purchaser_keywords", "enabled");
    private static final List<String> ACC_FIELDS = List.of("platform_name", "url", "account_name", "registered", "ca_type", "ca_holder", "ca_expire", "note");
    private static final Pattern DATE_PREFIX = Pattern.compile("(\\d{4})[-/.年](\\d{1,2})[-/.月](\\d{1,2})");
    private static final Pattern PAGE_MARK = Pattern.compile("【第\\d+页】\\n?");
    private static final Pattern EXT = Pattern.compile("\\.\\w+$");

    private final Db db;
    private final SecurityService security;
    private final SettingsService settings;
    private final StorageService storage;
    private final DocParseService docParse;
    private final MatchingService matching;
    private final AppProperties props;

    public CoreController(Db db, SecurityService security, SettingsService settings, StorageService storage,
                          DocParseService docParse, MatchingService matching, AppProperties props) {
        this.db = db; this.security = security; this.settings = settings; this.storage = storage;
        this.docParse = docParse; this.matching = matching; this.props = props;
    }

    private Map<String, Object> user(HttpServletRequest req) {
        return security.currentUser(req);
    }

    private Map<String, Object> body(HttpServletRequest req) {
        @SuppressWarnings("unchecked")
        var m = (Map<String, Object>) req.getAttribute("jsonBody");
        return m == null ? new LinkedHashMap<>() : m;
    }

    // ------------------------------------------------------------ 主体

    @GetMapping("/companies")
    public List<Map<String, Object>> listCompanies(HttpServletRequest req) {
        user(req);
        return db.q("SELECT c.*, (SELECT COUNT(*) FROM library_items l WHERE l.company_id=c.id) AS library_count, " +
                "(SELECT COUNT(*) FROM subscriptions s WHERE s.company_id=c.id) AS subscription_count FROM companies c ORDER BY c.id");
    }

    @GetMapping("/companies/{cid}")
    public Map<String, Object> getCompany(@PathVariable long cid, HttpServletRequest req) {
        user(req);
        return Payload.must(db.get("companies", cid), "主体");
    }

    private Map<String, Object> companyData(Map<String, Object> payload, boolean isUpdate) {
        Map<String, Object> data = Payload.pick(payload, COMPANY_FIELDS);
        if (data.containsKey("annual_revenue_wan")) data.put("annual_revenue_wan", Payload.numOrNone(data.get("annual_revenue_wan")));
        if (data.containsKey("staff_count")) {
            Object v = data.get("staff_count");
            String s = v == null ? "" : String.valueOf(v).strip();
            data.put("staff_count", s.matches("\\d+") ? Integer.parseInt(s) : null);
        }
        if (!isUpdate || payload.containsKey("is_sme")) {
            if (data.containsKey("is_sme")) {
                Object v = data.get("is_sme");
                data.put("is_sme", (v instanceof Boolean b ? b : (v instanceof Number n ? n.intValue() == 1 : ("1".equals(String.valueOf(v)) || "true".equalsIgnoreCase(String.valueOf(v))))) ? 1 : 0);
            }
        }
        return data;
    }

    @PostMapping("/companies")
    public Map<String, Object> createCompany(@RequestBody(required = false) Map<String, Object> payload, HttpServletRequest req) {
        Map<String, Object> u = security.require(req, "manager", "sales");
        if (payload == null) payload = Map.of();
        Map<String, Object> data = companyData(payload, false);
        String name = data.get("name") == null ? "" : String.valueOf(data.get("name"));
        if (name.isBlank()) throw ApiException.bad("请填写主体全称（与营业执照一致）");
        data.put("name", name);
        String now = Time.nowStr();
        data.put("created_at", now); data.put("updated_at", now);
        long id = db.insert("companies", data);
        db.audit(u, "新建主体", name);
        return db.get("companies", id);
    }

    @PutMapping("/companies/{cid}")
    public Map<String, Object> updateCompany(@PathVariable long cid, @RequestBody(required = false) Map<String, Object> payload, HttpServletRequest req) {
        Map<String, Object> u = security.require(req, "manager", "sales", "writer");
        Payload.must(db.get("companies", cid), "主体");
        if (payload == null) payload = Map.of();
        Map<String, Object> data = companyData(payload, true);
        data.put("updated_at", Time.nowStr());
        db.update("companies", cid, data);
        db.audit(u, "修改主体", String.valueOf(cid));
        return db.get("companies", cid);
    }

    @DeleteMapping("/companies/{cid}")
    public Map<String, Object> deleteCompany(@PathVariable long cid, HttpServletRequest req) {
        Map<String, Object> u = security.require(req, "admin");
        Payload.must(db.get("companies", cid), "主体");
        if (db.count("SELECT COUNT(*) FROM projects WHERE company_id = ?", cid) > 0) throw ApiException.bad("该主体下还有投标项目，不能删除");
        db.ex("DELETE FROM library_items WHERE company_id = ?", cid);
        db.ex("DELETE FROM subscriptions WHERE company_id = ?", cid);
        db.ex("DELETE FROM matches WHERE company_id = ?", cid);
        db.ex("DELETE FROM platform_accounts WHERE company_id = ?", cid);
        db.ex("DELETE FROM companies WHERE id = ?", cid);
        db.audit(u, "删除主体", String.valueOf(cid));
        return Map.of("ok", true);
    }

    // ------------------------------------------------------------ 文件

    private static String safeName(String filename) {
        String name = filename == null ? "" : filename.replace("\\", "/");
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        name = name.replaceAll("[\\\\/:*?\"<>|]", "_");
        if (name.length() > 120) name = name.substring(0, 120);
        return name.isBlank() ? "file" : name;
    }

    private static String guessMime(String filename) {
        String g = URLConnection.guessContentTypeFromName(filename);
        return g == null ? "application/octet-stream" : g;
    }

    @PostMapping("/files")
    public Map<String, Object> uploadFile(@RequestParam("file") MultipartFile file,
                                          @RequestParam(value = "kind", required = false, defaultValue = "") String kind,
                                          HttpServletRequest req) throws IOException {
        Map<String, Object> u = user(req);
        String filename = safeName(file.getOriginalFilename());
        long max = (long) props.getMaxUploadMb() * 1024 * 1024;
        if (file.getSize() > max) throw ApiException.bad("文件超过 " + props.getMaxUploadMb() + "MB");
        String month = Time.now().format(DateTimeFormatter.ofPattern("yyyyMM"));
        String key = "files/" + month + "/" + UUID.randomUUID().toString().replace("-", "").substring(0, 10) + "_" + filename;
        String mime = file.getContentType();
        if (mime == null || mime.isBlank()) mime = guessMime(filename);
        String sha;
        try (InputStream in = file.getInputStream()) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1024 * 1024];
            int n;
            java.io.ByteArrayOutputStream copy = new java.io.ByteArrayOutputStream();
            while ((n = in.read(buf)) > 0) { md.update(buf, 0, n); copy.write(buf, 0, n); }
            byte[] data = copy.toByteArray();
            sha = HexFormat.of().formatHex(md.digest());
            try (InputStream src = new java.io.ByteArrayInputStream(data)) { storage.put(key, src, data.length, mime); }
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("保存文件失败：" + e.getMessage(), e);
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("filename", filename); row.put("stored_path", key); row.put("mime", mime); row.put("size", file.getSize());
        row.put("sha256", sha); row.put("kind", kind); row.put("uploaded_by", u.get("id")); row.put("created_at", Time.nowStr());
        long id = db.insert("files", row);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id); out.put("filename", filename); out.put("size", file.getSize()); out.put("mime", mime); out.put("created_at", row.get("created_at"));
        return out;
    }

    private InputStream openStored(String storedPath) {
        if (storedPath == null || storedPath.isBlank()) return null;
        Path p = null;
        try { p = Path.of(storedPath); } catch (Exception ignored) { }
        if (p != null && p.isAbsolute() && Files.exists(p)) {
            try { return Files.newInputStream(p); } catch (IOException ignored) { }
        }
        return storage.get(storedPath);
    }

    @GetMapping("/files/{fid}")
    public ResponseEntity<byte[]> downloadFile(@PathVariable long fid, @RequestParam(value = "inline", required = false, defaultValue = "0") String inline, HttpServletRequest req) {
        user(req);
        Map<String, Object> f = Payload.must(db.get("files", fid), "文件");
        String filename = String.valueOf(f.getOrDefault("filename", "file"));
        try (InputStream in = openStored(String.valueOf(f.get("stored_path")))) {
            if (in == null) throw new ApiException(404, "文件已丢失");
            byte[] data = in.readAllBytes();
            String mime = f.get("mime") == null || String.valueOf(f.get("mime")).isBlank() ? guessMime(filename) : String.valueOf(f.get("mime"));
            boolean isInline = "1".equals(inline) || "true".equalsIgnoreCase(inline);
            ContentDisposition cd = (isInline ? ContentDisposition.inline() : ContentDisposition.attachment()).filename(filename, StandardCharsets.UTF_8).build();
            return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, cd.toString())
                    .contentType(MediaType.parseMediaType(mime)).contentLength(data.length).body(data);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("读取文件失败：" + e.getMessage(), e);
        }
    }

    @PostMapping("/files/meta")
    public List<Map<String, Object>> fileMeta(@RequestBody(required = false) Map<String, Object> payload, HttpServletRequest req) {
        user(req);
        List<Long> ids = new ArrayList<>();
        if (payload != null && payload.get("ids") instanceof List<?> list) {
            for (Object o : list) {
                if (ids.size() >= 200) break;
                if (o instanceof Number n) {
                    double d = n.doubleValue(); if (d == Math.floor(d) && !Double.isInfinite(d)) ids.add((long) d);
                } else if (o != null && String.valueOf(o).matches("\\d+")) {
                    ids.add(Long.parseLong(String.valueOf(o)));
                }
            }
        }
        if (ids.isEmpty()) return List.of();
        String ph = String.join(",", Collections.nCopies(ids.size(), "?"));
        List<Map<String, Object>> rows = db.q("SELECT id, filename, size, mime, created_at FROM files WHERE id IN (" + ph + ")", ids.toArray());
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> f : rows) out.add(filePublic(f));
        return out;
    }

    private Map<String, Object> filePublic(Map<String, Object> f) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", f.get("id")); out.put("filename", f.get("filename")); out.put("size", f.get("size"));
        out.put("mime", f.get("mime")); out.put("created_at", f.get("created_at"));
        return out;
    }

    // ------------------------------------------------------------ 资料库

    @SuppressWarnings("unchecked")
    private Map<String, Object> libOut(Map<String, Object> raw, boolean keepContent) {
        Map<String, Object> r = new LinkedHashMap<>(raw);
        r.put("data", Json.parseMap(String.valueOf(r.remove("data_json"))));
        Object fids = Json.parse(String.valueOf(r.get("file_ids")), List.of());
        r.put("file_ids", fids == null ? List.of() : fids);
        String cat = String.valueOf(r.getOrDefault("category", ""));
        r.put("category_name", LIB_CATEGORIES.getOrDefault(cat, cat));
        String vt = r.get("valid_to") == null ? "" : String.valueOf(r.get("valid_to"));
        String state = "";
        if (!vt.isBlank()) {
            try {
                LocalDate d = LocalDate.parse(vt.substring(0, Math.min(10, vt.length())));
                LocalDate today = LocalDate.parse(Time.today());
                if (d.isBefore(today)) state = "expired";
                else if (!d.isAfter(today.plusDays(settings.getInt("expire_warn_days")))) state = "soon";
            } catch (Exception ignored) { }
        }
        r.put("expire_state", state);
        if (!keepContent && (cat.equals("solution") || cat.equals("history_bid"))) {
            String content = r.get("content") == null ? "" : String.valueOf(r.get("content"));
            r.put("content_preview", content.substring(0, Math.min(200, content.length())));
            r.put("content_chars", content.length());
            r.remove("content");
        }
        return r;
    }

    @GetMapping("/library")
    public List<Map<String, Object>> listLibrary(@RequestParam long company_id,
                                                 @RequestParam(value = "category", required = false, defaultValue = "") String category,
                                                 @RequestParam(value = "q", required = false, defaultValue = "") String q, HttpServletRequest req) {
        user(req);
        String sql = "SELECT * FROM library_items WHERE company_id = ?";
        List<Object> params = new ArrayList<>(); params.add(company_id);
        if (!category.isBlank()) { sql += " AND category = ?"; params.add(category); }
        if (!q.isBlank()) {
            sql += " AND (name LIKE ? OR tags LIKE ? OR number LIKE ? OR content LIKE ?)";
            for (int i = 0; i < 4; i++) params.add("%" + q + "%");
        }
        sql += " ORDER BY category, id DESC";
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : db.q(sql, params.toArray())) out.add(libOut(r, false));
        return out;
    }

    @GetMapping("/library/expiring")
    public List<Map<String, Object>> expiring(@RequestParam(value = "days", required = false, defaultValue = "60") int days, HttpServletRequest req) {
        user(req);
        String limit = Time.plusDays(days);
        List<Map<String, Object>> rows = db.q("SELECT l.*, c.name AS company_name FROM library_items l JOIN companies c ON c.id = l.company_id " +
                "WHERE l.valid_to != '' AND l.valid_to <= ? ORDER BY l.valid_to", limit);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) out.add(libOut(r, false));
        return out;
    }

    @GetMapping("/library/{iid}")
    public Map<String, Object> getLibrary(@PathVariable long iid, HttpServletRequest req) {
        user(req);
        return libOut(Payload.must(db.get("library_items", iid), "资料"), true);
    }

    private Map<String, Object> libData(Map<String, Object> payload) {
        Map<String, Object> data = Payload.pick(payload, LIB_FIELDS);
        if (payload.get("data") instanceof Map<?, ?> m) data.put("data_json", Json.encode(m));
        if (payload.containsKey("file_ids")) {
            List<Integer> ids = new ArrayList<>();
            if (payload.get("file_ids") instanceof List<?> list) {
                for (Object o : list) { if (o != null && String.valueOf(o).matches("\\d+")) ids.add(Integer.parseInt(String.valueOf(o))); }
            }
            data.put("file_ids", Json.encode(ids));
        }
        for (String k : new String[]{"valid_from", "valid_to"}) {
            Object v = data.get(k);
            if (v != null && !String.valueOf(v).isBlank()) {
                String s = String.valueOf(v);
                Matcher m = DATE_PREFIX.matcher(s);
                if (m.find()) data.put(k, String.format("%04d-%02d-%02d", Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3))));
                else if (s.equals("长期") || s.equals("永久")) data.put(k, "");
            }
        }
        return data;
    }

    @PostMapping("/library")
    public Map<String, Object> createLibrary(@RequestBody(required = false) Map<String, Object> payload, HttpServletRequest req) {
        Map<String, Object> u = security.require(req, "manager", "sales", "writer");
        if (payload == null) payload = Map.of();
        long cid = payload.get("company_id") == null ? 0 : Long.parseLong(String.valueOf(payload.get("company_id")));
        Payload.must(db.get("companies", cid), "主体");
        String cat = payload.get("category") == null ? "" : String.valueOf(payload.get("category"));
        if (!LIB_CATEGORIES.containsKey(cat)) throw ApiException.bad("资料类别不正确");
        Map<String, Object> data = libData(payload);
        String name = data.get("name") == null ? "" : String.valueOf(data.get("name"));
        if (name.isBlank()) throw ApiException.bad("请填写名称");
        data.put("name", name);
        String now = Time.nowStr();
        data.put("company_id", cid); data.put("category", cat); data.put("created_by", u.get("id")); data.put("created_at", now); data.put("updated_at", now);
        data.putIfAbsent("data_json", "{}"); data.putIfAbsent("file_ids", "[]");
        long id = db.insert("library_items", data);
        db.audit(u, "新增资料", LIB_CATEGORIES.get(cat) + "：" + name);
        return libOut(db.get("library_items", id), false);
    }

    @PutMapping("/library/{iid}")
    public Map<String, Object> updateLibrary(@PathVariable long iid, @RequestBody(required = false) Map<String, Object> payload, HttpServletRequest req) {
        security.require(req, "manager", "sales", "writer");
        Payload.must(db.get("library_items", iid), "资料");
        Map<String, Object> data = libData(payload == null ? Map.of() : payload);
        data.put("updated_at", Time.nowStr());
        db.update("library_items", iid, data);
        return libOut(db.get("library_items", iid), false);
    }

    @DeleteMapping("/library/{iid}")
    public Map<String, Object> deleteLibrary(@PathVariable long iid, HttpServletRequest req) {
        Map<String, Object> u = security.require(req, "manager", "sales", "writer");
        Map<String, Object> r = Payload.must(db.get("library_items", iid), "资料");
        db.ex("DELETE FROM library_items WHERE id = ?", iid);
        db.audit(u, "删除资料", String.valueOf(r.get("name")));
        return Map.of("ok", true);
    }

    @PostMapping("/library/import_file")
    public Map<String, Object> importLibraryFile(@RequestBody(required = false) Map<String, Object> payload, HttpServletRequest req) {
        Map<String, Object> u = security.require(req, "manager", "sales", "writer");
        if (payload == null) payload = Map.of();
        long cid = payload.get("company_id") == null ? 0 : Long.parseLong(String.valueOf(payload.get("company_id")));
        Payload.must(db.get("companies", cid), "主体");
        long fid = payload.get("file_id") == null ? 0 : Long.parseLong(String.valueOf(payload.get("file_id")));
        Map<String, Object> f = Payload.must(db.get("files", fid), "文件");
        String cat = payload.get("category") == null || String.valueOf(payload.get("category")).isBlank() ? "solution" : String.valueOf(payload.get("category"));
        if (!cat.equals("solution") && !cat.equals("history_bid")) throw ApiException.bad("只有方案素材和历史标书可以导入文件内容");
        String filename = String.valueOf(f.get("filename"));
        DocParseService.Result res;
        Path tmp = null;
        try {
            String stored = String.valueOf(f.get("stored_path"));
            Path p = null;
            try { p = Path.of(stored); } catch (Exception ignored) { }
            String parsePath;
            if (p != null && p.isAbsolute() && Files.exists(p)) parsePath = p.toString();
            else { tmp = storage.toLocalFile(stored, filename); parsePath = tmp.toString(); }
            res = docParse.extract(parsePath, filename);
        } catch (DocParseService.UnsupportedFile e) {
            throw ApiException.bad(e.getMessage());
        } finally {
            if (tmp != null) try { Files.deleteIfExists(tmp); } catch (IOException ignored) { }
        }
        String text = PAGE_MARK.matcher(res.text).replaceAll("");
        String now = Time.nowStr();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("company_id", cid); row.put("category", cat);
        String name = payload.get("name") == null ? "" : String.valueOf(payload.get("name"));
        row.put("name", name.isBlank() ? EXT.matcher(filename).replaceFirst("") : name);
        row.put("tags", payload.get("tags") == null ? "" : String.valueOf(payload.get("tags")));
        row.put("content", text);
        Map<String, Object> data = new LinkedHashMap<>(); data.put("result", payload.get("result") == null ? "" : payload.get("result"));
        row.put("data_json", Json.encode(data)); row.put("file_ids", Json.encode(List.of(f.get("id"))));
        row.put("created_by", u.get("id")); row.put("created_at", now); row.put("updated_at", now);
        long iid = db.insert("library_items", row);
        Map<String, Object> out = libOut(db.get("library_items", iid), false);
        out.put("warning", res.warning == null ? "" : res.warning);
        return out;
    }

    // ------------------------------------------------------------ 订阅

    private Map<String, Object> subData(Map<String, Object> payload) {
        Map<String, Object> data = Payload.pick(payload, SUB_FIELDS);
        for (String k : new String[]{"budget_min", "budget_max"}) if (data.containsKey(k)) data.put(k, Payload.numOrNone(data.get(k)));
        if (data.containsKey("enabled")) {
            Object v = data.get("enabled");
            boolean on = v instanceof Boolean b ? b : (v instanceof Number n ? n.doubleValue() == 1 : ("1".equals(String.valueOf(v)) || "true".equalsIgnoreCase(String.valueOf(v))));
            data.put("enabled", on ? 1 : 0);
        }
        return data;
    }

    @GetMapping("/subscriptions")
    public List<Map<String, Object>> listSubs(@RequestParam(value = "company_id", required = false, defaultValue = "0") long companyId, HttpServletRequest req) {
        user(req);
        if (companyId != 0) return db.q("SELECT * FROM subscriptions WHERE company_id = ? ORDER BY id", companyId);
        return db.q("SELECT s.*, c.name AS company_name FROM subscriptions s JOIN companies c ON c.id = s.company_id ORDER BY s.company_id, s.id");
    }

    @PostMapping("/subscriptions")
    public Map<String, Object> createSub(@RequestBody(required = false) Map<String, Object> payload, HttpServletRequest req) {
        security.require(req, "manager", "sales");
        if (payload == null) payload = Map.of();
        long cid = payload.get("company_id") == null ? 0 : Long.parseLong(String.valueOf(payload.get("company_id")));
        Payload.must(db.get("companies", cid), "主体");
        Map<String, Object> data = subData(payload);
        if (data.get("name") == null || String.valueOf(data.get("name")).isBlank()) data.put("name", "订阅" + Time.now().format(DateTimeFormatter.ofPattern("MMddHHmm")));
        data.putIfAbsent("notice_types", "tender");
        String now = Time.nowStr(); data.put("company_id", cid); data.put("created_at", now); data.put("updated_at", now);
        long id = db.insert("subscriptions", data);
        return db.get("subscriptions", id);
    }

    @PutMapping("/subscriptions/{sid}")
    public Map<String, Object> updateSub(@PathVariable long sid, @RequestBody(required = false) Map<String, Object> payload, HttpServletRequest req) {
        security.require(req, "manager", "sales");
        Payload.must(db.get("subscriptions", sid), "订阅");
        Map<String, Object> data = subData(payload == null ? Map.of() : payload);
        data.put("updated_at", Time.nowStr());
        db.update("subscriptions", sid, data);
        return db.get("subscriptions", sid);
    }

    @DeleteMapping("/subscriptions/{sid}")
    public Map<String, Object> deleteSub(@PathVariable long sid, HttpServletRequest req) {
        security.require(req, "manager", "sales");
        db.ex("DELETE FROM subscriptions WHERE id = ?", sid);
        return Map.of("ok", true);
    }

    @PostMapping("/subscriptions/{sid}/preview")
    public Map<String, Object> previewSub(@PathVariable long sid, HttpServletRequest req) {
        user(req);
        Map<String, Object> sub = Payload.must(db.get("subscriptions", sid), "订阅");
        String since = Time.daysAgo(30);
        List<Map<String, Object>> rows = db.q("SELECT * FROM notices WHERE created_at >= ? AND dup_of IS NULL ORDER BY publish_time DESC LIMIT 5000", since);
        List<Map<String, Object>> hits = new ArrayList<>();
        for (Map<String, Object> n : rows) {
            MatchingService.SubCheckResult r = matching.subscriptionCheck(n, sub);
            if (r.pass()) {
                Map<String, Object> hit = new LinkedHashMap<>();
                hit.put("id", n.get("id")); hit.put("title", n.get("title")); hit.put("publish_time", n.get("publish_time"));
                hit.put("score", r.score()); hit.put("reasons", r.reasons());
                hits.add(hit);
            }
        }
        hits.sort((a, b) -> Double.compare(((Number) b.get("score")).doubleValue(), ((Number) a.get("score")).doubleValue()));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total_scanned", rows.size()); out.put("count", hits.size()); out.put("items", hits.subList(0, Math.min(30, hits.size())));
        return out;
    }

    @PostMapping("/subscriptions/rematch")
    public Map<String, Object> rematch(@RequestBody(required = false) Map<String, Object> payload, HttpServletRequest req) {
        security.require(req, "manager", "sales");
        int days = payload == null || payload.get("days") == null || String.valueOf(payload.get("days")).isBlank() ? 7 : Integer.parseInt(String.valueOf(payload.get("days")));
        String since = Time.daysAgo(days);
        List<Map<String, Object>> rows = db.q("SELECT id FROM notices WHERE created_at >= ? AND dup_of IS NULL", since);
        List<Map<String, Object>> companies = db.q("SELECT * FROM companies");
        long matched = 0;
        for (Map<String, Object> r : rows) matched += matching.matchNotice(((Number) r.get("id")).longValue(), companies).size();
        Map<String, Object> out = new LinkedHashMap<>(); out.put("scanned", rows.size()); out.put("matched", matched);
        return out;
    }

    // ------------------------------------------------------------ 平台账号 / CA 台账

    @GetMapping("/platform_accounts")
    public List<Map<String, Object>> listAccounts(@RequestParam(value = "company_id", required = false, defaultValue = "0") long companyId, HttpServletRequest req) {
        user(req);
        String sql = "SELECT p.*, c.name AS company_name FROM platform_accounts p JOIN companies c ON c.id = p.company_id";
        if (companyId != 0) return db.q(sql + " WHERE p.company_id = ? ORDER BY p.id", companyId);
        return db.q(sql + " ORDER BY p.company_id, p.id");
    }

    @PostMapping("/platform_accounts")
    public Map<String, Object> createAccount(@RequestBody(required = false) Map<String, Object> payload, HttpServletRequest req) {
        security.require(req, "manager", "sales");
        if (payload == null) payload = Map.of();
        if (payload.containsKey("password") || payload.containsKey("pwd") || payload.containsKey("pin"))
            throw ApiException.bad("系统不保存任何平台密码或 CA 口令，请勿填写");
        long cid = payload.get("company_id") == null ? 0 : Long.parseLong(String.valueOf(payload.get("company_id")));
        Payload.must(db.get("companies", cid), "主体");
        Map<String, Object> data = Payload.pick(payload, ACC_FIELDS);
        if (data.get("platform_name") == null || String.valueOf(data.get("platform_name")).isBlank()) throw ApiException.bad("请填写平台名称");
        String now = Time.nowStr(); data.put("company_id", cid); data.put("created_at", now); data.put("updated_at", now);
        long id = db.insert("platform_accounts", data);
        return db.get("platform_accounts", id);
    }

    @PutMapping("/platform_accounts/{aid}")
    public Map<String, Object> updateAccount(@PathVariable long aid, @RequestBody(required = false) Map<String, Object> payload, HttpServletRequest req) {
        security.require(req, "manager", "sales");
        Payload.must(db.get("platform_accounts", aid), "平台账号");
        Map<String, Object> data = Payload.pick(payload == null ? Map.of() : payload, ACC_FIELDS);
        data.put("updated_at", Time.nowStr());
        db.update("platform_accounts", aid, data);
        return db.get("platform_accounts", aid);
    }

    @DeleteMapping("/platform_accounts/{aid}")
    public Map<String, Object> deleteAccount(@PathVariable long aid, HttpServletRequest req) {
        security.require(req, "manager", "sales");
        db.ex("DELETE FROM platform_accounts WHERE id = ?", aid);
        return Map.of("ok", true);
    }
}
