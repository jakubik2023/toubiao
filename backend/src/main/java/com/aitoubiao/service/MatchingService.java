package com.aitoubiao.service;

import com.aitoubiao.common.Db;
import com.aitoubiao.common.Json;
import com.aitoubiao.common.Time;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 标讯匹配：订阅画像过滤 → 打分 → 资格比对（规则初判 + AI 复核）→ 推荐理由。
 * 对应 Python 项目 app/matching.py。
 */
@Service
public class MatchingService {
    public static final List<String> LEVELS = List.of("能投", "差一项", "不能投", "待评估");
    public static final Map<String, Integer> LEVEL_ORDER;
    static {
        Map<String, Integer> m = new HashMap<>();
        m.put("特", 0);
        m.put("甲", 1); m.put("一", 1); m.put("壹", 1);
        m.put("乙", 2); m.put("二", 2); m.put("贰", 2);
        m.put("丙", 3); m.put("三", 3); m.put("叁", 3);
        m.put("丁", 4); m.put("四", 4);
        LEVEL_ORDER = Collections.unmodifiableMap(m);
    }

    public static final Pattern GENERIC_CLAUSE = Pattern.compile(
            "第二十二条|政府采购政策|特定资格要求[:：]?\\s*(无|不设|/)|失信被执行人|重大税收违法|政府采购严重违法|信用中国|"
                    + "具有独立承担民事责任|良好的商业信誉|健全的财务会计制度|依法缴纳税收|社会保障资金|必需的设备和专业技术能力|"
                    + "参加政府采购活动前三年内|法律、行政法规规定的其他条件|单位负责人为同一人|存在直接控股|中小企业",
            Pattern.UNICODE_CHARACTER_CLASS);
    public static final Pattern REQ_HINT = Pattern.compile(
            "资质|证书|许可证|许可|认证|等级|注册|执业|建造师|工程师|业绩|注册资本|ISO|CMMI|ITSS|CCRC|安全生产|备案|级");
    public static final Pattern TERM_RE = Pattern.compile(
            "([一-龥A-Za-z0-9（）()·]{2,30}?(?:资质|许可证|证书|认证证书|认证|备案证明|等级证书))");
    public static final Pattern LEVEL_RE = Pattern.compile("([特甲乙丙丁一二三四壹贰叁])级");

    private static final Pattern SPECIFIC_NONE = Pattern.compile(
            "特定资格要求[:：]?\\s*(无|不设|/)", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern CLAUSE_SPLIT = Pattern.compile(
            "\\n|；|;|(?<=。)|(?=\\d+[\\.．、])", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern CAP_RE = Pattern.compile(
            "注册资本[^\\d]{0,10}(\\d+(?:\\.\\d+)?)\\s*(万|亿)?", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern TERM_CLEAN = Pattern.compile("[（）()·\\s]", Pattern.UNICODE_CHARACTER_CLASS);

    private static final Set<String> NOTICE_TYPES = Set.of("tender", "change", "intention", "award", "fail", "other");
    private static final List<String> TERM_STOP = List.of("证书", "资质", "认证", "许可证", "等级", "具有", "具备", "有效", "的", "级");
    private static final List<String> SCORE_REASON_PREFIXES = List.of("标题命中", "正文命中", "地区", "品目", "采购人", "预算");

    public static final String AI_SYSTEM =
            "你是招投标资格审查专家。根据招标公告的资格要求和投标企业资料库，判断这家企业能否投标。"
                    + "只能依据给出的资料判断，资料里没有的证书、业绩、人员一律视为没有，不要假设。";

    private final Db db;
    private final LlmService llm;

    public MatchingService(Db db, LlmService llm) {
        this.db = db;
        this.llm = llm;
    }

    /**
     * 订阅过滤结果：是否通过、分数、理由、命中关键词。
     * 对外暴露 public final 字段 ok / score / reasons / hits，同时提供 pass()/score()/reasons()/hits()/kw() 访问方法，
     * 兼容控制器字段访问（r.ok/r.score/r.reasons）与记录式访问两种写法。
     */
    public static class SubscriptionResult {
        public final boolean ok;
        public final double score;
        public final List<String> reasons;
        public final List<String> hits;

        public SubscriptionResult(boolean ok, double score, List<String> reasons, List<String> hits) {
            this.ok = ok;
            this.score = score;
            this.reasons = reasons;
            this.hits = hits;
        }

        public boolean pass() { return ok; }
        public boolean ok() { return ok; }
        public double score() { return score; }
        public List<String> reasons() { return reasons; }
        public List<String> hits() { return hits; }
        public List<String> kw() { return hits; }
    }

    /**
     * 兼容类型：等价于 SubscriptionResult，供控制器/服务以 SubCheckResult 名称及记录式访问（pass()/score()/reasons()/hits()）使用；
     * 同时也是 SubscriptionResult 的子类，两种类型名和字段/访问器写法均可编译。
     */
    public static final class SubCheckResult extends SubscriptionResult {
        public SubCheckResult(boolean ok, double score, List<String> reasons, List<String> hits) {
            super(ok, score, reasons, hits);
        }
    }

    /** 资格规则初判结果。 */
    public record QualResult(String level, List<String> reasons, List<String> missing) {}

    /** 资料库覆盖查找结果：状态 ok / expired / level / none 与命中项。 */
    public record CoverResult(String status, Map<String, Object> hit) {}

    // ---------------------------------------------------------------- 资料库摘要

    public Map<String, Object> librarySummary(long companyId) {
        Map<String, Object> compRow = db.get("companies", companyId);
        Map<String, Object> comp = compRow == null ? new LinkedHashMap<>() : compRow;
        List<Map<String, Object>> items = db.q(
                "SELECT id, category, name, number, issuer, level, valid_to, tags, data_json FROM library_items "
                        + "WHERE company_id = ? AND category IN ('qualification','personnel','performance','basic')",
                companyId);
        List<Map<String, Object>> quals = new ArrayList<>();
        List<Map<String, Object>> people = new ArrayList<>();
        List<Map<String, Object>> perfs = new ArrayList<>();
        List<Map<String, Object>> basics = new ArrayList<>();
        for (Map<String, Object> it : items) {
            Map<String, Object> data = Json.parseMap(strOrEmpty(it.get("data_json")));
            Object category = it.get("category");
            if ("qualification".equals(category)) {
                Map<String, Object> o = new LinkedHashMap<>();
                o.put("id", it.get("id"));
                o.put("name", it.get("name"));
                o.put("level", it.get("level"));
                o.put("number", it.get("number"));
                o.put("valid_to", it.get("valid_to"));
                quals.add(o);
            } else if ("personnel".equals(category)) {
                Map<String, Object> o = new LinkedHashMap<>();
                o.put("id", it.get("id"));
                o.put("name", it.get("name"));
                o.put("position", getOr(data, "position", ""));
                o.put("certs", getOr(data, "certs", ""));
                o.put("title", getOr(data, "title", ""));
                o.put("cert_valid_to", it.get("valid_to"));
                people.add(o);
            } else if ("performance".equals(category)) {
                Map<String, Object> o = new LinkedHashMap<>();
                o.put("id", it.get("id"));
                o.put("name", it.get("name"));
                o.put("client", getOr(data, "client", ""));
                o.put("amount_wan", data.get("amount_wan"));
                o.put("sign_date", getOr(data, "sign_date", ""));
                Object industry = getOr(data, "industry", "");
                if (!pyTruthy(industry)) industry = it.get("tags");
                o.put("industry", industry);
                perfs.add(o);
            } else {
                Map<String, Object> o = new LinkedHashMap<>();
                o.put("id", it.get("id"));
                o.put("name", it.get("name"));
                o.put("valid_to", it.get("valid_to"));
                basics.add(o);
            }
        }
        Map<String, Object> company = new LinkedHashMap<>();
        company.put("name", getOr(comp, "name", ""));
        company.put("reg_capital", getOr(comp, "reg_capital", ""));
        company.put("is_sme", pyTruthy(comp.get("is_sme")));
        company.put("annual_revenue_wan", comp.get("annual_revenue_wan"));
        company.put("staff_count", comp.get("staff_count"));
        company.put("industries", getOr(comp, "industries", ""));
        company.put("business_scope", cut(strOrEmpty(comp.get("business_scope")), 300));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("company", company);
        out.put("qualifications", quals);
        out.put("personnel", people);
        out.put("performance", perfs);
        out.put("basics", basics);
        return out;
    }

    // ---------------------------------------------------------------- 资格规则初判

    public static Set<String> termTokens(String term) {
        String t = TERM_CLEAN.matcher(term == null ? "" : term).replaceAll("");
        Set<String> toks = new HashSet<>(TextUtil.tokenize(t, true));
        toks.removeAll(TERM_STOP);
        return toks;
    }

    public static boolean levelOk(String required, String have) {
        Matcher r = LEVEL_RE.matcher(required == null ? "" : required);
        if (!r.find()) return true;
        Matcher h = LEVEL_RE.matcher(have == null ? "" : have);
        if (!h.find()) return false;
        return LEVEL_ORDER.getOrDefault(h.group(1), 9) <= LEVEL_ORDER.getOrDefault(r.group(1), 9);
    }

    /** 在资料库里找能覆盖该要求的证书/人员证书。状态：ok / expired / level / none。 */
    public CoverResult findCover(String term, Map<String, Object> lib, String deadline) {
        Set<String> want = termTokens(term);
        if (want.isEmpty()) return new CoverResult("none", null);
        List<Map<String, Object>> candidates = new ArrayList<>();
        List<Map<String, Object>> quals = listOfMaps(lib.get("qualifications"));
        List<Map<String, Object>> people = listOfMaps(lib.get("personnel"));
        for (Map<String, Object> q : quals) {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("__kind", "q");
            c.put("__item", q);
            candidates.add(c);
        }
        for (Map<String, Object> p : people) {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("__kind", "p");
            c.put("__item", p);
            candidates.add(c);
        }
        String bestKind = null;
        Map<String, Object> best = null;
        double bestRatio = 0.0;
        for (Map<String, Object> entry : candidates) {
            String kind = String.valueOf(entry.get("__kind"));
            @SuppressWarnings("unchecked")
            Map<String, Object> c = (Map<String, Object>) entry.get("__item");
            String name;
            if ("q".equals(kind)) {
                name = strOrEmpty(c.get("name"));
            } else {
                name = strOrEmpty(c.get("certs")) + " " + strOrEmpty(c.get("title"));
            }
            Set<String> have = termTokens(name + " " + strOrEmpty(c.get("level")));
            if (have.isEmpty()) continue;
            int inter = 0;
            for (String w : want) if (have.contains(w)) inter++;
            double ratio = (double) inter / want.size();
            if (name.contains(term.replace("证书", "")) || term.contains(name.replace("证书", ""))) {
                ratio = Math.max(ratio, 0.9);
            }
            if (ratio > bestRatio) {
                best = c;
                bestKind = kind;
                bestRatio = ratio;
            }
        }
        if (best == null || bestRatio < 0.5) return new CoverResult("none", null);
        String levelSrc = "q".equals(bestKind)
                ? strOrEmpty(best.get("level")) + strOrEmpty(best.get("name"))
                : strOrEmpty(best.get("certs"));
        if (!levelOk(term, levelSrc)) return new CoverResult("level", best);
        Object vtObj = "q".equals(bestKind) ? best.get("valid_to") : best.get("cert_valid_to");
        String vt = vtObj == null ? "" : String.valueOf(vtObj);
        String dl = deadline == null ? "" : deadline;
        if (!vt.isEmpty() && !dl.isEmpty() && cut(vt, 10).compareTo(cut(dl, 10)) < 0) {
            return new CoverResult("expired", best);
        }
        return new CoverResult("ok", best);
    }

    public QualResult ruleQualification(Map<String, Object> notice, Map<String, Object> lib) {
        List<String> reasons = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        Map<String, Object> comp = asMap(lib.get("company"));
        String text = strOrEmpty(notice.get("qualification_text"));
        String deadline = strOrEmpty(notice.get("deadline"));

        if (pyTruthy(notice.get("sme_only")) && !pyTruthy(comp.get("is_sme"))) {
            return new QualResult("不能投",
                    new ArrayList<>(List.of("本项目专门面向中小企业，本主体未标记为中小企业")),
                    new ArrayList<>(List.of("中小企业身份")));
        }

        if (text.isEmpty()) {
            if (pyTruthy(notice.get("detail_fetched"))) {
                return new QualResult("待评估",
                        new ArrayList<>(List.of("公告正文里没有找到资格要求段落，需查看招标文件")),
                        new ArrayList<>());
            }
            return new QualResult("待评估",
                    new ArrayList<>(List.of("尚未抓取公告详情，资格要求待确认")),
                    new ArrayList<>());
        }

        List<String> clauses = new ArrayList<>();
        for (String c : CLAUSE_SPLIT.split(text, -1)) {
            if (!c.isEmpty() && cpLen(c.strip()) > 3) clauses.add(c.strip());
        }
        List<String> specific = new ArrayList<>();
        for (String c : clauses) {
            if (REQ_HINT.matcher(c).find() && !GENERIC_CLAUSE.matcher(c).find()) specific.add(c);
        }
        if (SPECIFIC_NONE.matcher(text).find() && specific.isEmpty()) {
            return new QualResult("能投",
                    new ArrayList<>(List.of("无特定资格要求，满足《政府采购法》第二十二条通用条件即可")),
                    new ArrayList<>());
        }
        if (specific.isEmpty()) {
            return new QualResult("能投",
                    new ArrayList<>(List.of("只有通用资格条件，未发现资质证书类硬性要求")),
                    new ArrayList<>());
        }

        List<String> unknown = new ArrayList<>();
        List<Map<String, Object>> performance = listOfMaps(lib.get("performance"));
        int clauseLimit = Math.min(12, specific.size());
        for (int ci = 0; ci < clauseLimit; ci++) {
            String clause = specific.get(ci);
            List<String> terms = new ArrayList<>();
            Matcher tm = TERM_RE.matcher(clause);
            while (tm.find()) {
                String t = tm.group(1);
                if (cpLen(t) >= 4) terms.add(t);
            }
            boolean hasCap = false;
            Matcher cm = CAP_RE.matcher(clause);
            if (cm.find()) {
                hasCap = true;
                double need = Double.parseDouble(cm.group(1)) * ("亿".equals(cm.group(2)) ? 10000.0 : 1.0);
                String regCap = pyTruthy(comp.get("reg_capital")) ? pyStr(comp.get("reg_capital")) : "";
                Double have = TextUtil.parseAmountCn(regCap, "万元");
                Double haveWan = (have != null && have != 0.0) ? have / 10000.0 : null;
                if (haveWan == null) {
                    unknown.add("注册资本（资料库未填写）");
                } else if (haveWan + 1e-6 < need) {
                    missing.add("注册资本≥" + fmtG(need) + "万元（现有 " + fmtG(haveWan) + " 万元）");
                } else {
                    reasons.add("注册资本满足≥" + fmtG(need) + "万元");
                }
            }
            if (clause.contains("业绩") && terms.isEmpty()) {
                if (!performance.isEmpty()) {
                    reasons.add("资料库有 " + performance.size() + " 条业绩，需人工确认是否满足：" + cut(clause, 40));
                } else {
                    missing.add("业绩要求：" + cut(clause, 40));
                }
                continue;
            }
            if (terms.isEmpty() && !hasCap) {
                unknown.add(cut(clause, 60));
                continue;
            }
            int termLimit = Math.min(4, terms.size());
            for (int ti = 0; ti < termLimit; ti++) {
                String term = terms.get(ti);
                CoverResult cov = findCover(term, lib, deadline);
                Map<String, Object> hit = cov.hit();
                String label = pyStripChars(term, "具有具备持有提供有效的");
                if ("ok".equals(cov.status())) {
                    reasons.add("具备「" + strOrEmpty(hit.get("name")) + "」，满足「" + label + "」");
                } else if ("expired".equals(cov.status())) {
                    missing.add(label + "（资料库中「" + strOrEmpty(hit.get("name")) + "」在截止日前已过期）");
                } else if ("level".equals(cov.status())) {
                    missing.add(label + "（现有「" + strOrEmpty(hit.get("name")) + strOrEmpty(hit.get("level")) + "」等级不够）");
                } else {
                    missing.add(label);
                }
            }
        }

        missing = new ArrayList<>(new LinkedHashSet<>(missing));
        if (!unknown.isEmpty()) {
            List<String> first = unknown.subList(0, Math.min(3, unknown.size()));
            reasons.add("需人工确认：" + String.join("；", first));
        }
        if (missing.isEmpty()) {
            return new QualResult(unknown.isEmpty() ? "能投" : "待评估", reasons, new ArrayList<>());
        }
        if (missing.size() == 1) return new QualResult("差一项", reasons, new ArrayList<>(missing));
        return new QualResult("不能投", reasons, new ArrayList<>(missing));
    }

    // ---------------------------------------------------------------- AI 资格复核

    public Map<String, Object> aiQualification(Map<String, Object> notice, Map<String, Object> lib) {
        String req = strOrEmpty(notice.get("qualification_text"));
        String content = cut(strOrEmpty(notice.get("content_text")), 6000);
        String deadline = pyTruthy(notice.get("deadline")) ? pyStr(notice.get("deadline")) : "未知";
        String prompt = "【招标公告标题】" + strOrEmpty(notice.get("title")) + "\n"
                + "【投标截止】" + deadline + "\n"
                + "【资格要求原文】\n" + (req.isEmpty() ? "（未单独提取，见公告正文）" : req) + "\n\n"
                + "【公告正文节选】\n" + content + "\n\n"
                + "【投标企业资料库】\n" + Json.encode(lib) + "\n\n"
                + "请输出 JSON：{\"level\": \"能投|差一项|不能投|信息不足\", "
                + "\"met\": [\"已满足的要求及对应资料\"], \"missing\": [\"缺少或不满足的要求\"], "
                + "\"uncertain\": [\"需要看招标文件或人工确认的点\"], \"summary\": \"一句话结论\"}。"
                + "判断标准：所有硬性资格要求都满足→能投；只缺一项→差一项；缺两项及以上或有无法弥补的硬伤→不能投；"
                + "公告信息不足以判断→信息不足。证书有效期早于投标截止日视为不满足。";
        Object raw = llm.chatJson(prompt, AI_SYSTEM, "qualification", 1500);
        Map<String, Object> data = raw instanceof Map<?, ?> m ? castMap(m) : new LinkedHashMap<>();
        String level = pyTruthy(data.get("level")) ? pyStr(data.get("level")) : "待评估";
        if ("信息不足".equals(level)) level = "待评估";
        if (!LEVELS.contains(level)) level = "待评估";

        List<String> reasons = new ArrayList<>();
        List<String> met = strList(data.get("met"));
        for (int i = 0; i < Math.min(8, met.size()); i++) reasons.add(met.get(i));
        if (pyTruthy(data.get("uncertain"))) {
            List<String> unc = strList(data.get("uncertain"));
            reasons.add("需确认：" + String.join("；", unc));
        }
        if (pyTruthy(data.get("summary"))) reasons.add(pyStr(data.get("summary")));
        List<String> missing = new ArrayList<>();
        List<String> ms = strList(data.get("missing"));
        for (int i = 0; i < Math.min(8, ms.size()); i++) missing.add(ms.get(i));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("level", level);
        out.put("reasons", reasons);
        out.put("missing", missing);
        return out;
    }

    // ---------------------------------------------------------------- 订阅过滤与打分

    private static boolean containsAnyHit(String text, List<String> words) {
        String tl = (text == null ? "" : text).toLowerCase(Locale.ROOT);
        for (String w : words) {
            if (tl.contains(w.toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    private static List<String> containsAny(String text, List<String> words) {
        String tl = (text == null ? "" : text).toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String w : words) {
            if (tl.contains(w.toLowerCase(Locale.ROOT))) out.add(w);
        }
        return out;
    }

    public SubCheckResult subscriptionCheck(Map<String, Object> notice, Map<String, Object> sub) {
        return subscriptionCheck(notice, sub, false);
    }

    /** 返回 (是否通过, 分数, 理由, 命中关键词)。titleOnly=true 用于列表阶段预筛（还没有正文）。 */
    public SubCheckResult subscriptionCheck(Map<String, Object> notice, Map<String, Object> sub, boolean titleOnly) {
        SubCheckResult fail = new SubCheckResult(false, 0, List.of(), List.of());
        String title = pyTruthy(notice.get("title")) ? pyStr(notice.get("title")) : "";
        String body = titleOnly ? "" : (pyTruthy(notice.get("content_text")) ? pyStr(notice.get("content_text")) : "");

        String typesRaw = pyTruthy(sub.get("notice_types")) ? pyStr(sub.get("notice_types")) : "tender";
        List<String> types = TextUtil.splitKeywords(typesRaw);
        if (!types.isEmpty()) {
            Object nt = notice.get("notice_type");
            if (!(nt instanceof String s) || !types.contains(s)) return fail;
        }
        List<String> exc = TextUtil.splitKeywords(strOrNull(sub.get("keywords_exclude")));
        if (!exc.isEmpty() && containsAnyHit(title, exc)) return fail;
        List<String> inc = TextUtil.splitKeywords(strOrNull(sub.get("keywords_include")));
        List<String> titleHits = inc.isEmpty() ? new ArrayList<>() : containsAny(title, inc);
        List<String> bodyHits = new ArrayList<>();
        if (!inc.isEmpty()) {
            Set<String> titleSet = new HashSet<>(titleHits);
            for (String w : containsAny(body, inc)) {
                if (!titleSet.contains(w)) bodyHits.add(w);
            }
        }
        if (!inc.isEmpty() && titleHits.isEmpty() && bodyHits.isEmpty()) return fail;

        List<String> regions = TextUtil.splitKeywords(strOrNull(sub.get("regions")));
        String regionText = (pyTruthy(notice.get("region")) ? pyStr(notice.get("region")) : "") + " "
                + (pyTruthy(notice.get("purchaser")) ? pyStr(notice.get("purchaser")) : "") + " " + title;
        List<String> regionHit = regions.isEmpty() ? new ArrayList<>() : containsAny(regionText, regions);
        if (!regions.isEmpty() && regionHit.isEmpty()) {
            if (!titleOnly || pyTruthy(notice.get("region"))) return fail;
        }
        List<String> cats = TextUtil.splitKeywords(strOrNull(sub.get("categories")));
        String categoryText = (pyTruthy(notice.get("category")) ? pyStr(notice.get("category")) : "") + " " + title;
        List<String> catHit = cats.isEmpty() ? new ArrayList<>() : containsAny(categoryText, cats);
        if (!cats.isEmpty() && catHit.isEmpty() && !titleOnly && pyTruthy(notice.get("category"))) return fail;
        List<String> pk = TextUtil.splitKeywords(strOrNull(sub.get("purchaser_keywords")));
        List<String> pkHit = pk.isEmpty() ? new ArrayList<>()
                : containsAny(pyTruthy(notice.get("purchaser")) ? pyStr(notice.get("purchaser")) : "", pk);
        if (!pk.isEmpty() && pkHit.isEmpty() && !titleOnly) return fail;

        Double budget = toDoubleOrNull(notice.get("budget"));
        Double bmin = toDoubleOrNull(sub.get("budget_min"));
        Double bmax = toDoubleOrNull(sub.get("budget_max"));
        if (budget != null && !titleOnly) {
            if (bmin != null && budget < bmin * 1e4) return fail;
            if (bmax != null && budget > bmax * 1e4) return fail;
        }

        double score = 20.0;
        List<String> reasons = new ArrayList<>();
        if (!titleHits.isEmpty()) {
            score += 30 + Math.min(20, 10 * (titleHits.size() - 1));
            reasons.add("标题命中关键词：" + String.join("、", titleHits));
        }
        if (!bodyHits.isEmpty()) {
            score += Math.min(15, 5 * bodyHits.size());
            reasons.add("正文命中关键词：" + String.join("、", bodyHits.subList(0, Math.min(5, bodyHits.size()))));
        }
        if (inc.isEmpty()) score += 10;
        if (!regionHit.isEmpty()) {
            score += 10;
            reasons.add("地区符合：" + String.join("、", regionHit));
        }
        if (!catHit.isEmpty()) {
            score += 10;
            reasons.add("品目符合：" + String.join("、", catHit));
        }
        if (!pkHit.isEmpty()) {
            score += 5;
            reasons.add("采购人符合：" + String.join("、", pkHit));
        }
        if (budget != null && (bmin != null || bmax != null)) {
            score += 5;
            reasons.add("预算在设定区间内");
        }
        List<String> hits = new ArrayList<>(titleHits);
        hits.addAll(bodyHits);
        return new SubCheckResult(true, score, reasons, hits);
    }

    public boolean deadlinePassed(Map<String, Object> notice) {
        Object dlObj = notice.get("deadline");
        LocalDateTime dl = TextUtil.toDt(dlObj == null ? null : String.valueOf(dlObj));
        if (dl == null) return false;
        return dl.isBefore(Time.now());
    }

    private List<Set<String>> ignoredTitles(long companyId) {
        List<Map<String, Object>> rows = db.q(
                "SELECT n.title FROM matches m JOIN notices n ON n.id = m.notice_id "
                        + "WHERE m.company_id = ? AND m.status = 'ignored' ORDER BY m.updated_at DESC LIMIT 200",
                companyId);
        List<Set<String>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            out.add(new HashSet<>(TextUtil.tokenize(strOrEmpty(r.get("title")))));
        }
        return out;
    }

    public List<Map<String, Object>> matchNotice(long noticeId) {
        return matchNotice(noticeId, null, false);
    }

    public List<Map<String, Object>> matchNotice(long noticeId, List<Map<String, Object>> companies) {
        return matchNotice(noticeId, companies, false);
    }

    public List<Map<String, Object>> matchNotice(long noticeId, List<Map<String, Object>> companies, boolean useAi) {
        Map<String, Object> notice = db.get("notices", noticeId);
        if (notice == null || pyTruthy(notice.get("dup_of"))) return new ArrayList<>();
        Object noticeTypeObj = notice.get("notice_type");
        if (!(noticeTypeObj instanceof String noticeType) || !NOTICE_TYPES.contains(noticeType)) {
            return new ArrayList<>();
        }
        List<Map<String, Object>> comps = companies != null ? companies : db.q("SELECT * FROM companies");
        List<Map<String, Object>> results = new ArrayList<>();
        for (Map<String, Object> comp : comps) {
            long compId = asLong(comp.get("id"));
            List<Map<String, Object>> subs = db.q(
                    "SELECT * FROM subscriptions WHERE company_id = ? AND enabled = 1", compId);
            Map<String, Object> bestSub = null;
            double bestScore = 0.0;
            List<String> bestReasons = null;
            List<String> bestHits = null;
            for (Map<String, Object> sub : subs) {
                SubscriptionResult cr = subscriptionCheck(notice, sub);
                if (cr.pass() && (bestSub == null || cr.score() > bestScore)) {
                    bestSub = sub;
                    bestScore = cr.score();
                    bestReasons = cr.reasons();
                    bestHits = cr.hits();
                }
            }
            if (bestSub == null) continue;
            Map<String, Object> sub = bestSub;
            double score = bestScore;
            List<String> reasons = new ArrayList<>(bestReasons);
            List<String> hits = bestHits;
            Map<String, Object> lib = librarySummary(compId);
            QualResult qr = ruleQualification(notice, lib);
            String level = qr.level();
            List<String> qReasons = new ArrayList<>(qr.reasons());
            List<String> missing = new ArrayList<>(qr.missing());
            String levelBy = "rule";
            if (useAi && llm.enabled() && "tender".equals(noticeType)) {
                try {
                    Map<String, Object> ai = aiQualification(notice, lib);
                    level = pyStr(ai.get("level"));
                    qReasons = strList(ai.get("reasons"));
                    missing = strList(ai.get("missing"));
                    levelBy = "ai";
                } catch (Exception e) {
                    qReasons = new ArrayList<>(qReasons);
                    qReasons.add("AI 复核失败：" + (e.getMessage() == null ? "" : e.getMessage()));
                }
            }
            if (!"tender".equals(noticeType)) level = "待评估";
            if (deadlinePassed(notice) && "tender".equals(noticeType)) {
                score -= 50;
                reasons.add("投标已截止");
            }
            score += levelDelta(level);
            Set<String> tset = new HashSet<>(TextUtil.tokenize(strOrEmpty(notice.get("title"))));
            for (Set<String> ig : ignoredTitles(compId)) {
                if (tset.isEmpty()) continue;
                int inter = 0;
                for (String t : tset) if (ig.contains(t)) inter++;
                int union = tset.size() + ig.size() - inter;
                double ratio = (double) inter / Math.max(union, 1);
                if (ratio >= 0.5) {
                    score -= 15;
                    reasons.add("与你忽略过的标讯相似");
                    break;
                }
            }
            score = Math.max(0.0, Math.min(100.0, score));

            Map<String, Object> existing = db.q1(
                    "SELECT * FROM matches WHERE notice_id = ? AND company_id = ?", noticeId, compId);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("subscription_id", sub.get("id"));
            row.put("score", round(score, 1));
            row.put("level", level);
            row.put("level_by", levelBy);
            List<Object> allReasons = new ArrayList<>();
            allReasons.addAll(reasons);
            allReasons.addAll(qReasons);
            row.put("reasons_json", Json.encode(allReasons));
            row.put("missing_json", Json.encode(missing));
            row.put("keyword_hits", String.join("、", hits));
            row.put("updated_at", Time.nowStr());
            long mid;
            if (existing != null) {
                if ("ai".equals(String.valueOf(existing.get("level_by"))) && "rule".equals(levelBy)) {
                    row.remove("level");
                    row.remove("level_by");
                    row.remove("missing_json");
                    List<Object> oldReasons = parseJsonList(existing.get("reasons_json"));
                    List<Object> merged = new ArrayList<>(reasons);
                    int from = Math.max(0, oldReasons.size() - 6);
                    merged.addAll(oldReasons.subList(from, oldReasons.size()));
                    row.put("reasons_json", Json.encode(merged));
                }
                long existingId = asLong(existing.get("id"));
                db.update("matches", existingId, row);
                mid = existingId;
            } else {
                row.put("notice_id", noticeId);
                row.put("company_id", compId);
                row.put("status", "new");
                row.put("created_at", Time.nowStr());
                mid = db.insert("matches", row);
            }
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("match_id", mid);
            res.put("company_id", compId);
            res.put("score", score);
            res.put("level", row.containsKey("level") ? row.get("level") : (existing != null ? existing.get("level") : null));
            results.add(res);
        }
        return results;
    }

    public Map<String, Object> aiRecheckMatch(long matchId) {
        Map<String, Object> m = db.get("matches", matchId);
        if (m == null) throw new IllegalArgumentException("匹配记录不存在");
        Map<String, Object> notice = db.get("notices", asLong(m.get("notice_id")));
        if (notice == null) throw new IllegalArgumentException("标讯不存在");
        Map<String, Object> lib = librarySummary(asLong(m.get("company_id")));
        Map<String, Object> ai = aiQualification(notice, lib);
        List<String> oldReasons = new ArrayList<>();
        Object parsed = Json.parse(strOrNull(m.get("reasons_json")), List.of());
        if (parsed instanceof List<?> list) {
            for (Object r : list) {
                if (!(r instanceof String rs)) continue;
                for (String p : SCORE_REASON_PREFIXES) {
                    if (rs.startsWith(p)) {
                        oldReasons.add(rs);
                        break;
                    }
                }
            }
        }
        double score = toDouble(m.get("score"));
        score = Math.max(0.0, Math.min(100.0,
                score - levelDelta(strOrEmpty(m.get("level"))) + levelDelta(pyStr(ai.get("level")))));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("level", ai.get("level"));
        data.put("level_by", "ai");
        List<Object> mergedReasons = new ArrayList<>(oldReasons);
        mergedReasons.addAll(strList(ai.get("reasons")));
        data.put("reasons_json", Json.encode(mergedReasons));
        data.put("missing_json", Json.encode(strList(ai.get("missing"))));
        data.put("score", round(score, 1));
        data.put("updated_at", Time.nowStr());
        db.update("matches", matchId, data);
        return db.get("matches", matchId);
    }

    /** 列表阶段：标题是否可能命中某个订阅（决定要不要抓详情）。 */
    public boolean prefilterTitle(Map<String, Object> item, List<Map<String, Object>> subs) {
        if (subs == null) return false;
        for (Map<String, Object> sub : subs) {
            SubscriptionResult r = subscriptionCheck(item, sub, true);
            if (r.pass()) return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- internal helpers

    private static int levelDelta(String level) {
        if (level == null) return 0;
        return switch (level) {
            case "能投" -> 15;
            case "差一项" -> 0;
            case "不能投" -> -40;
            case "待评估" -> 5;
            default -> 0;
        };
    }

    private static double round(double v, int digits) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return v;
        return new BigDecimal(v).setScale(digits, RoundingMode.HALF_EVEN).doubleValue();
    }

    /** 对应 Python f"{value:g}"（默认 6 位有效数字）。 */
    private static String fmtG(double v) {
        if (v == 0.0) return "0";
        if (Double.isNaN(v)) return "nan";
        if (Double.isInfinite(v)) return v > 0 ? "inf" : "-inf";
        BigDecimal bd = new BigDecimal(v).round(new MathContext(6, RoundingMode.HALF_EVEN)).stripTrailingZeros();
        int exp = bd.precision() - bd.scale() - 1;
        if (exp < -4 || exp >= 6) {
            BigDecimal mant = bd.movePointLeft(exp);
            return mant.toPlainString() + String.format(Locale.US, "e%+03d", exp);
        }
        return bd.toPlainString();
    }

    private static int cpLen(String s) {
        if (s == null) return 0;
        return s.codePointCount(0, s.length());
    }

    private static String cut(String s, int n) {
        if (s == null) return "";
        if (n <= 0) return "";
        int len = cpLen(s);
        if (len <= n) return s;
        return s.substring(0, s.offsetByCodePoints(0, n));
    }

    private static String pyStripChars(String s, String chars) {
        if (s == null) return "";
        int start = 0;
        int end = s.length();
        while (start < end && chars.indexOf(s.charAt(start)) >= 0) start++;
        while (end > start && chars.indexOf(s.charAt(end - 1)) >= 0) end--;
        return s.substring(start, end);
    }

    private static Object getOr(Map<String, Object> m, String key, Object def) {
        if (m == null) return def;
        return m.containsKey(key) ? m.get(key) : def;
    }

    private static String strOrNull(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static String strOrEmpty(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    private static String pyStr(Object v) {
        if (v == null) return "None";
        if (v instanceof Boolean b) return b ? "True" : "False";
        return String.valueOf(v);
    }

    private static boolean pyTruthy(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        if (v instanceof Number n) return n.doubleValue() != 0;
        if (v instanceof String s) return !s.isEmpty();
        if (v instanceof Collection<?> c) return !c.isEmpty();
        if (v instanceof Map<?, ?> m) return !m.isEmpty();
        return true;
    }

    private static double toDouble(Object v) {
        Double d = toDoubleOrNull(v);
        return d == null ? 0.0 : d;
    }

    private static Double toDoubleOrNull(Object v) {
        if (v == null) return null;
        if (v instanceof Number n) return n.doubleValue();
        String s = String.valueOf(v).strip();
        if (s.isEmpty()) return null;
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static long asLong(Object v) {
        if (v instanceof Number n) return n.longValue();
        if (v == null) return 0L;
        try {
            return Long.parseLong(String.valueOf(v).strip());
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private static List<String> strList(Object v) {
        List<String> out = new ArrayList<>();
        if (v instanceof List<?> list) {
            for (Object x : list) out.add(pyStr(x));
        }
        return out;
    }

    private static List<Object> parseJsonList(Object text) {
        Object o = Json.parse(text == null ? null : String.valueOf(text), List.of());
        if (o instanceof List<?> l) return new ArrayList<>(l);
        return new ArrayList<>();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Map<?, ?> m) {
        return m == null ? new LinkedHashMap<>() : new LinkedHashMap<>((Map<String, Object>) m);
    }

    private static Map<String, Object> asMap(Object v) {
        if (v instanceof Map<?, ?> m) return castMap(m);
        return new LinkedHashMap<>();
    }

    private static List<Map<String, Object>> listOfMaps(Object v) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (v instanceof List<?> l) {
            for (Object x : l) {
                if (x instanceof Map<?, ?> m) out.add(castMap(m));
            }
        }
        return out;
    }
}
