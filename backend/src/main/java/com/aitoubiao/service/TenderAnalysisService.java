package com.aitoubiao.service;

import com.aitoubiao.common.Db;
import com.aitoubiao.common.Json;
import com.aitoubiao.common.Payload;
import com.huaban.analysis.jieba.JiebaSegmenter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 招标文件解析：资格要求、评分标准、废标/否决条款、★实质性条款、文件组成与格式、关键时间，
 * 以及「投标准备清单」（每一项要什么材料、资料库里有没有）。
 *
 * 两条路径：
 * - 规则解析：不依赖 AI，基于章节/关键词/表格规则，速度快、结果偏粗；
 * - AI 解析：按「资格、评分、废标、格式、时间」分专项抽取，每个专项只喂相关的关键词窗口，
 *   结果更全、更准，并给出可向招标人澄清的问题。
 */
@Service
public class TenderAnalysisService {

    private static final int U = Pattern.UNICODE_CHARACTER_CLASS;

    private static final Pattern PAGE_RE = Pattern.compile("【第(\\d+)页】", U);
    private static final Pattern HEAD_MARK = Pattern.compile("^(#+)\\s", U);
    private static final Pattern HEAD_CHAPTER = Pattern.compile(
            "^第[一二三四五六七八九十百\\d]+[章部篇]|^第[一二三四五六七八九十百\\d]+部分", U);
    private static final Pattern HEAD_SECTION = Pattern.compile("^第[一二三四五六七八九十百\\d]+节", U);
    private static final Pattern HEAD_CN_NUM = Pattern.compile("^[一二三四五六七八九十百]+、", U);
    private static final Pattern HEAD_PAREN = Pattern.compile("^[（(][一二三四五六七八九十百]+[)）]", U);
    private static final Pattern DIR_LINE = Pattern.compile("[.…·]{3,}\\s*\\d+$", U);

    private static final Pattern Q_START = Pattern.compile(
            "(?:投标人|供应商|申请人|响应人)?资格(?:要求|条件|审查标准)|合格(?:投标人|供应商)", U);
    private static final Pattern Q_MARKER = Pattern.compile(
            "^[\\(（]?\\d+[\\)）\\.．、]|^[①②③④⑤⑥⑦⑧⑨⑩]|^[（(][一二三四五六七八九十]+[）)]", U);
    private static final Pattern REQ_HINT = Pattern.compile(
            "资质|证书|许可证|许可|认证|等级|注册|执业|建造师|工程师|业绩|注册资本|ISO|CMMI|ITSS|CCRC|安全生产|备案|级", U);

    private static final Pattern SCORE_HEADER = Pattern.compile("分值|评分|得分|权重|评审因素|评分标准", U);
    private static final Pattern WEIGHT_HEADER = Pattern.compile("分值|权重|满分|分数", U);
    private static final Pattern ITEM_HEADER = Pattern.compile("评审因素|评分项|评审项|评分因素|项目|内容", U);
    private static final Pattern CRIT_HEADER = Pattern.compile("标准|细则|评分办法|评审标准|说明", U);
    private static final Pattern NUM_RE = Pattern.compile("(\\d+(?:\\.\\d+)?)", U);
    private static final Pattern SCORE_LINE = Pattern.compile(
            "^(?:[\\(（]?\\d+[\\)）\\.．、]\\s*)?([一-龥A-Za-z、及与和（）()]{2,30}?)[（(]\\s*(\\d+(?:\\.\\d+)?)\\s*分\\s*[）)]", U);
    private static final Pattern TOTAL_RE = Pattern.compile("总分|满分|合计", U);

    private static final Pattern REJECT_RE = Pattern.compile(
            "否决|无效投标|投标无效|作无效处理|按无效|废标|不予受理|拒绝|重大偏差|不得进入|视为无效|无效响应|响应无效", U);

    private static final Pattern TOC_START = Pattern.compile(
            "投标文件(?:的)?(?:组成|格式|构成|内容)|响应文件(?:的)?(?:组成|格式|构成)|投标文件应包括", U);
    private static final Pattern TOC_DOTS = Pattern.compile("[.…·]{3,}\\s*\\d+$", U);
    private static final Pattern TOC_LINE = Pattern.compile(
            "^(?:[（(]?[一二三四五六七八九十\\d]+[）)\\.．、]|第[一二三四五六七八九十]+[部分章])\\s*(.{2,40})$", U);
    private static final Pattern TOC_SKIP = Pattern.compile(
            "截止时间|开标时间|开标地点|递交地点|时间[:：]|地点[:：]", U);

    private static final List<String> FORMS = List.of(
            "投标函", "法定代表人身份证明", "授权委托书", "开标一览表", "报价一览表", "分项报价表", "技术偏离表",
            "商务偏离表", "资格证明文件", "中小企业声明函", "承诺函", "响应函", "报价表", "偏离表", "服务方案", "技术方案");

    private static final Pattern FORMAT_RULE = Pattern.compile(
            "正本|副本|份数|装订|胶装|密封|签字|盖章|骑缝|页码|电子投标文件|加密|CA|暗标|字体|字号", U);
    private static final Pattern CLARIFY_RE = Pattern.compile(
            "(澄清|疑问|质疑|答疑).{0,12}(截止|之前|前)", U);
    private static final Pattern VALIDITY_RE = Pattern.compile("(\\d+)\\s*(日历天|天|日)", U);
    private static final Pattern BOND_DEADLINE_RE = Pattern.compile("截止|前.{0,4}(缴纳|到账|递交)", U);

    private static final Pattern FORM_QUAL_RE = Pattern.compile("资格|证明文件", U);
    private static final Pattern FORM_PLAN_RE = Pattern.compile("方案", U);

    private static final Pattern GENERIC_CLAUSE = Pattern.compile(
            "第二十二条|政府采购政策|特定资格要求[:：]?\\s*(无|不设|/)|失信被执行人|重大税收违法|政府采购严重违法|信用中国|"
                    + "具有独立承担民事责任|良好的商业信誉|健全的财务会计制度|依法缴纳税收|社会保障资金|必需的设备和专业技术能力|"
                    + "参加政府采购活动前三年内|法律、行政法规规定的其他条件|单位负责人为同一人|存在直接控股|中小企业", U);
    private static final Pattern TERM_RE = Pattern.compile(
            "([一-龥A-Za-z0-9（）()·]{2,30}?(?:资质|许可证|证书|认证证书|认证|备案证明|等级证书))", U);
    private static final Pattern CERT_KW = Pattern.compile("资质|证书|许可|认证|等级", U);
    private static final Pattern LEVEL_RE = Pattern.compile("([特甲乙丙丁一二三四壹贰叁])级", U);
    private static final Pattern TERM_CLEAN = Pattern.compile("[（）()·\\s]", U);
    private static final Pattern PUNCT_RE = Pattern.compile("^[\\W_]+$", U);

    private static final Pattern QUAL_YEJI = Pattern.compile("业绩|案例|合同", U);
    private static final Pattern QUAL_PERSON = Pattern.compile("项目经理|建造师|工程师|人员|负责人|社保|职称", U);
    private static final Pattern QUAL_FIN = Pattern.compile("财务|审计|注册资本|营业收入|资产", U);
    private static final Pattern QUAL_CREDIT = Pattern.compile("信用|失信|违法|处罚|纳税|社会保障", U);
    private static final Pattern QUAL_CERT = Pattern.compile("资质|证书|许可|认证|等级|备案", U);

    private static final Pattern SCORE_PRICE = Pattern.compile("价格|报价|投标价|评标价", U);
    private static final Pattern SCORE_BIZ = Pattern.compile(
            "业绩|资质|信誉|证书|财务|认证|荣誉|获奖|企业实力|诚信|社保|人员资格", U);

    private static final List<String> STANDARD_PROOF_NAMES = List.of(
            "营业执照",
            "财务状况报告（审计报告或银行资信证明）",
            "依法缴纳税收证明",
            "依法缴纳社会保障资金证明",
            "参加政府采购活动前三年内无重大违法记录声明",
            "信用记录查询截图（信用中国、中国政府采购网）");
    private static final List<String> STANDARD_PROOF_PATS = List.of(
            "营业执照",
            "审计|财务报告|资信证明",
            "纳税|完税|税收",
            "社保|社会保险|社会保障",
            "无重大违法|违法记录声明",
            "信用中国|信用记录|失信");

    private static final Map<String, Integer> LEVEL_ORDER = new HashMap<>();
    static {
        LEVEL_ORDER.put("特", 0);
        LEVEL_ORDER.put("甲", 1); LEVEL_ORDER.put("一", 1); LEVEL_ORDER.put("壹", 1);
        LEVEL_ORDER.put("乙", 2); LEVEL_ORDER.put("二", 2); LEVEL_ORDER.put("贰", 2);
        LEVEL_ORDER.put("丙", 3); LEVEL_ORDER.put("三", 3); LEVEL_ORDER.put("叁", 3);
        LEVEL_ORDER.put("丁", 4); LEVEL_ORDER.put("四", 4);
    }

    private static final JiebaSegmenter JIEBA = new JiebaSegmenter();
    private static final Set<String> STOP_WORDS = new HashSet<>(Arrays.asList(
            ("的 了 和 与 及 或 等 对 在 为 是 将 由 于 并 其 之 以 按 向 本 该 此 有 无 应 须 可 不 中 上 下 内 外 "
                    + "项目 公告 采购 招标 公开 年度 一批 服务 工程 关于 进行 相关 要求").split(" ")));
    private static final Set<String> TERM_STOP_WORDS = new HashSet<>(Arrays.asList(
            "证书", "资质", "认证", "许可证", "等级", "具有", "具备", "有效", "的", "级"));

    public static final String AI_SYSTEM = "你是资深招投标专家，负责从招标文件中抽取信息。要求：忠于原文，保留关键原话和数字；"
            + "不编造，原文没有的写空；每条尽量给出出处（页码或条款号，文本里的「【第N页】」标记即页码）。";

    private record AiTask(String kw, String ask) {}

    private static final Map<String, AiTask> TASKS = new LinkedHashMap<>();
    static {
        TASKS.put("qualifications", new AiTask(
                "资格|资质|业绩|证书|许可证|项目经理|建造师|注册资本|财务|信誉|社保",
                "抽取投标人资格要求（资质、业绩、人员、财务、信誉、其他），每条一项。输出："
                        + "{\"qualifications\":[{\"text\":\"要求原文要点\",\"type\":\"资质|业绩|人员|财务|信誉|其他\",\"mandatory\":true,\"source\":\"出处\"}]}"));
        TASKS.put("scoring", new AiTask(
                "评分|评审|分值|得分|权重|评标办法|综合评分",
                "抽取评分标准（综合评分法的每个评分项）。表格逐行拆开。category 取 价格/商务/技术。输出："
                        + "{\"scoring\":[{\"item\":\"评分项名称\",\"weight\":分值数字或null,\"criteria\":\"评分细则要点\",\"category\":\"技术\",\"source\":\"出处\"}]}"));
        TASKS.put("reject_clauses", new AiTask(
                "否决|无效|废标|不予受理|拒绝|重大偏差|实质性|★",
                "抽取会导致投标无效/被否决/废标的条款，以及★号实质性要求。每条给出规避建议。输出："
                        + "{\"reject_clauses\":[{\"text\":\"条款要点\",\"starred\":true,\"tip\":\"怎么避免\",\"source\":\"出处\"}]}"));
        TASKS.put("format", new AiTask(
                "投标文件格式|投标文件的组成|投标文件构成|响应文件|目录|正本|副本|装订|签字|盖章|密封|电子投标|加密",
                "抽取投标文件的组成目录（按顺序）、必须使用的格式文件、编制/签章/装订/份数/电子投标加密等硬性规则。输出："
                        + "{\"format\":{\"toc\":[\"第一部分 投标函\", \"...\"],\"required_forms\":[\"投标函\",\"...\"],\"rules\":[\"规则要点\"]}}"));
        TASKS.put("key_info", new AiTask(
                "截止|开标|保证金|有效期|澄清|答疑|递交|上传|平台|CA|获取",
                "抽取关键时间和投递信息。时间用 YYYY-MM-DD HH:MM。输出："
                        + "{\"key_info\":{\"deadline\":\"\",\"open_time\":\"\",\"clarify_deadline\":\"\",\"bond\":\"保证金金额与形式原文\",\"bond_amount\":数字(元)或null,"
                        + "\"bond_deadline\":\"\",\"validity\":\"投标有效期\",\"submit_method\":\"电子/纸质/两者\",\"platform\":\"投递平台名称或网址\"},"
                        + "\"clarify_questions\":[\"招标文件里表述不清、互相矛盾、可以向招标人提出澄清的问题\"],\"summary\":\"三句话说清这个项目要什么、怎么评、最大风险\"}"));
    }

    private final Db db;
    private final LlmService llm;
    private final ExtractService extractService;

    @Autowired
    public TenderAnalysisService(Db db, LlmService llm, ExtractService extractService) {
        this.db = db;
        this.llm = llm;
        this.extractService = extractService;
    }

    public TenderAnalysisService(Db db, LlmService llm) {
        this(db, llm, new ExtractService());
    }

    // ---------------------------------------------------------------- 行与标题工具

    private record PageLine(int page, String line) {}

    private static List<PageLine> linesWithPage(String text) {
        int page = 0;
        List<PageLine> out = new ArrayList<>();
        String src = text == null ? "" : text;
        for (String raw : src.split("\\n", -1)) {
            String stripped = raw.strip();
            Matcher m = PAGE_RE.matcher(stripped);
            if (m.lookingAt()) {
                try {
                    page = Integer.parseInt(m.group(1));
                } catch (NumberFormatException ignored) {
                    // 页码异常时保留当前页码
                }
                continue;
            }
            if (!stripped.isEmpty()) {
                out.add(new PageLine(page, stripped));
            }
        }
        return out;
    }

    private static String src(int page) {
        return page != 0 ? "第" + page + "页" : "";
    }

    /**
     * 标题层级：# 号数 / 第X章(1) / 第X节(2) / 一、(3) / （一）(4)；不是标题返回 null。
     */
    private static Integer headingLevel(String line) {
        Matcher m = HEAD_MARK.matcher(line);
        if (m.find()) {
            return m.group(1).length();
        }
        if (HEAD_CHAPTER.matcher(line).find()) return 1;
        if (HEAD_SECTION.matcher(line).find()) return 2;
        if (HEAD_CN_NUM.matcher(line).find()) return 3;
        if (HEAD_PAREN.matcher(line).find()) return 4;
        return null;
    }

    /**
     * 找到标题匹配 start_pat 的章节，取到下一个同级或更高级标题为止（取所有匹配处中最长的一段）。
     */
    private static List<PageLine> sectionLines(List<PageLine> lines, Pattern rx, int maxLines) {
        List<PageLine> best = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).line();
            if (!rx.matcher(line).find() || line.length() > 60) {
                continue;
            }
            Integer lv0 = headingLevel(line);
            int startLevel = lv0 != null ? lv0 : 3;
            List<PageLine> seg = new ArrayList<>();
            int end = Math.min(lines.size(), i + 1 + maxLines);
            for (int j = i + 1; j < end; j++) {
                PageLine pl = lines.get(j);
                Integer lv = headingLevel(pl.line());
                if (lv != null && lv <= startLevel) {
                    break;
                }
                seg.add(pl);
            }
            // 跳过目录页里的命中（目录行通常带「……12」页码）
            int tocDots = 0;
            for (int k = 0; k < Math.min(8, seg.size()); k++) {
                if (DIR_LINE.matcher(seg.get(k).line()).find()) tocDots++;
            }
            if (tocDots >= 3) {
                continue;
            }
            if (seg.size() > best.size()) {
                best = seg;
            }
        }
        return best;
    }

    // ---------------------------------------------------------------- 规则解析

    public Map<String, Object> ruleAnalyze(String text) {
        return ruleAnalyze(text, null);
    }

    /**
     * 对应 Python tender_analysis.rule_analyze(text, tables=None)。
     * tables 兼容 List<List<List<String>>>（docparse 的表格结构）以及 List<Map<String,Object>>
     * （每张表可带 header/rows/cells）。
     */
    public Map<String, Object> ruleAnalyze(String text, List<?> tables) {
        List<PageLine> lines = linesWithPage(text);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("by", "rule");
        List<String> warnings = new ArrayList<>();
        out.put("warnings", warnings);

        // 资格要求
        List<PageLine> qLines = sectionLines(lines, Q_START, 80);
        List<Map<String, Object>> quals = new ArrayList<>();
        for (PageLine pl : qLines) {
            String ln = pl.line();
            if (ln.length() < 6) {
                continue;
            }
            if (Q_MARKER.matcher(ln).find() || REQ_HINT.matcher(ln).find()) {
                Map<String, Object> q = new LinkedHashMap<>();
                q.put("text", prefix(ln, 300));
                q.put("type", qualType(ln));
                q.put("source", src(pl.page()));
                quals.add(q);
            }
        }
        out.put("qualifications", limitList(quals, 40));

        // 评分标准：表格优先
        List<Map<String, Object>> scoring = new ArrayList<>();
        if (tables != null) {
            for (Object tblObj : tables) {
                List<List<String>> tbl = tableRows(tblObj);
                if (tbl == null || tbl.isEmpty()) {
                    continue;
                }
                List<String> headerRow = tbl.get(0);
                String header = String.join(" ", headerRow);
                if (!SCORE_HEADER.matcher(header).find()) {
                    continue;
                }
                Map<String, Integer> hi = new LinkedHashMap<>();
                for (int i = 0; i < headerRow.size(); i++) {
                    hi.put(headerRow.get(i), i);
                }
                Integer wcol = null;
                for (Map.Entry<String, Integer> e : hi.entrySet()) {
                    if (WEIGHT_HEADER.matcher(e.getKey()).find()) {
                        wcol = e.getValue();
                        break;
                    }
                }
                int icol = 0;
                for (Map.Entry<String, Integer> e : hi.entrySet()) {
                    if (ITEM_HEADER.matcher(e.getKey()).find()) {
                        icol = e.getValue();
                        break;
                    }
                }
                Integer ccol = null;
                for (Map.Entry<String, Integer> e : hi.entrySet()) {
                    if (CRIT_HEADER.matcher(e.getKey()).find()) {
                        ccol = e.getValue();
                        break;
                    }
                }
                for (int r = 1; r < tbl.size(); r++) {
                    List<String> row = tbl.get(r);
                    if (row == null || row.isEmpty() || row.size() <= icol) {
                        continue;
                    }
                    String item = row.get(icol);
                    Double w = null;
                    if (wcol != null && wcol < row.size()) {
                        Matcher m = NUM_RE.matcher(row.get(wcol));
                        if (m.find()) {
                            try {
                                w = Double.parseDouble(m.group(1));
                            } catch (NumberFormatException ignored) {
                                w = null;
                            }
                        }
                    }
                    String crit = (ccol != null && ccol < row.size()) ? row.get(ccol) : String.join(" ", row);
                    if (item == null || item.isEmpty() || item.equals("合计") || item.equals("总分") || item.equals("小计")) {
                        continue;
                    }
                    Map<String, Object> s = new LinkedHashMap<>();
                    s.put("item", prefix(item, 60));
                    s.put("weight", w);
                    s.put("criteria", prefix(crit, 500));
                    s.put("category", scoreCat(item + crit));
                    s.put("source", "评分表");
                    scoring.add(s);
                }
            }
        }
        if (scoring.isEmpty()) {
            for (PageLine pl : lines) {
                String ln = pl.line();
                Matcher m = SCORE_LINE.matcher(ln);
                if (m.find() && !TOTAL_RE.matcher(m.group(1)).find()) {
                    Map<String, Object> s = new LinkedHashMap<>();
                    s.put("item", m.group(1));
                    try {
                        s.put("weight", Double.parseDouble(m.group(2)));
                    } catch (NumberFormatException ignored) {
                        s.put("weight", null);
                    }
                    s.put("criteria", prefix(ln, 500));
                    s.put("category", scoreCat(ln));
                    s.put("source", src(pl.page()));
                    scoring.add(s);
                }
            }
        }
        // 去重
        Set<String> seen = new HashSet<>();
        List<Map<String, Object>> uniq = new ArrayList<>();
        for (Map<String, Object> s : scoring) {
            String k = String.valueOf(s.get("item"));
            if (!seen.add(k)) {
                continue;
            }
            uniq.add(s);
        }
        out.put("scoring", limitList(uniq, 60));

        // 废标/否决
        List<Map<String, Object>> rejects = new ArrayList<>();
        for (PageLine pl : lines) {
            String ln = pl.line();
            if (REJECT_RE.matcher(ln).find() && ln.length() >= 8) {
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("text", prefix(ln, 300));
                r.put("starred", ln.contains("★"));
                r.put("tip", "");
                r.put("source", src(pl.page()));
                rejects.add(r);
            }
        }
        out.put("reject_clauses", limitList(rejects, 80));

        List<Map<String, Object>> starred = new ArrayList<>();
        for (PageLine pl : lines) {
            String ln = pl.line();
            if (ln.contains("★")) {
                Map<String, Object> s = new LinkedHashMap<>();
                s.put("text", prefix(ln, 300));
                s.put("source", src(pl.page()));
                starred.add(s);
            }
        }
        out.put("starred", limitList(starred, 80));

        // 投标文件组成 / 格式
        List<String> toc = new ArrayList<>();
        List<PageLine> tLines = sectionLines(lines, TOC_START, 120);
        for (PageLine pl : tLines) {
            String ln = pl.line();
            if (TOC_DOTS.matcher(ln).find()) {
                ln = TOC_DOTS.matcher(ln).replaceAll("");
            }
            Matcher m = TOC_LINE.matcher(ln);
            if (m.find()) {
                String title = stripChars(m.group(1), "：:；;。");
                if (!title.isEmpty() && !toc.contains(title) && !TOC_SKIP.matcher(title).find()) {
                    toc.add(title);
                }
            }
        }
        List<String> forms = new ArrayList<>();
        for (PageLine pl : lines) {
            String ln = pl.line();
            for (String name : FORMS) {
                if (!ln.contains(name)) continue;
                boolean covered = false;
                for (String f : forms) {
                    if (name.contains(f) || f.contains(name)) {
                        covered = true;
                        break;
                    }
                }
                if (!covered) {
                    forms.add(name);
                }
            }
        }
        Map<String, Object> format = new LinkedHashMap<>();
        format.put("toc", limitList(toc, 40));
        format.put("required_forms", forms);
        format.put("rules", formatRules(lines));
        out.put("format", format);

        // 关键时间与保证金
        Map<String, Object> f = extractService.extractFields(text);
        Map<String, Object> key = new LinkedHashMap<>();
        key.put("deadline", getOr(f, "deadline", ""));
        key.put("open_time", getOr(f, "open_time", ""));
        Object bondText = getOr(f, "bond_text", "");
        key.put("bond", bondText);
        key.put("bond_amount", truthy(bondText) ? ExtractService.parseAmountCn(String.valueOf(bondText)) : null);
        for (PageLine pl : lines) {
            String ln = pl.line();
            if (!truthy(key.get("clarify_deadline")) && CLARIFY_RE.matcher(ln).find()) {
                String v = ExtractService.parseDateTimeCn(ln);
                if (!v.isEmpty()) {
                    key.put("clarify_deadline", v);
                }
            }
            if (!truthy(key.get("validity")) && ln.contains("有效期") && ln.contains("投标")) {
                Matcher m = VALIDITY_RE.matcher(ln);
                if (m.find()) {
                    key.put("validity", m.group(1) + m.group(2));
                }
            }
            if (!truthy(key.get("bond_deadline")) && ln.contains("保证金") && BOND_DEADLINE_RE.matcher(ln).find()) {
                String v = ExtractService.parseDateTimeCn(ln);
                if (!v.isEmpty()) {
                    key.put("bond_deadline", v);
                }
            }
        }
        out.put("key_info", key);
        out.put("clarify_questions", new ArrayList<>());
        out.put("summary", "");
        if (quals.isEmpty()) {
            warnings.add("没有识别到资格要求章节，请人工确认或使用 AI 解析");
        }
        List<?> outScoring = (List<?>) out.get("scoring");
        if (outScoring == null || outScoring.isEmpty()) {
            warnings.add("没有识别到评分标准，请人工确认或使用 AI 解析");
        }
        return out;
    }

    private static List<String> formatRules(List<PageLine> lines) {
        List<String> rules = new ArrayList<>();
        for (PageLine pl : lines) {
            String ln = pl.line();
            if (FORMAT_RULE.matcher(ln).find() && ln.length() >= 8 && ln.length() <= 200) {
                if (!rules.contains(ln)) {
                    rules.add(ln);
                }
            }
        }
        return limitList(rules, 30);
    }

    public String qualType(String t) {
        if (t == null) t = "";
        if (QUAL_YEJI.matcher(t).find()) return "业绩";
        if (QUAL_PERSON.matcher(t).find()) return "人员";
        if (QUAL_FIN.matcher(t).find()) return "财务";
        if (QUAL_CREDIT.matcher(t).find()) return "信誉";
        if (QUAL_CERT.matcher(t).find()) return "资质";
        return "其他";
    }

    private static String scoreCat(String t) {
        if (SCORE_PRICE.matcher(t).find()) return "价格";
        if (SCORE_BIZ.matcher(t).find()) return "商务";
        return "技术";
    }

    // ---------------------------------------------------------------- AI 解析

    /**
     * 文档开头 + 关键词上下文窗口（在全文均匀采样，避开只命中目录页）。
     */
    private static String windows(String text, String keywords) {
        return windows(text, keywords, 15000, 14, 2400, 45000);
    }

    private static String windows(String text, String keywords, int headChars, int nWindows, int window, int maxInput) {
        if (text == null) text = "";
        String head = prefix(text, headChars);
        Matcher matcher = Pattern.compile(keywords, U).matcher(text);
        List<Integer> ms = new ArrayList<>();
        while (matcher.find()) {
            ms.add(matcher.start());
        }
        if (ms.size() > nWindows) {
            double step = (double) ms.size() / nWindows;
            List<Integer> sampled = new ArrayList<>();
            for (int i = 0; i < nWindows; i++) {
                int idx = (int) (i * step);
                idx = Math.min(idx, ms.size() - 1);
                sampled.add(ms.get(idx));
            }
            ms = sampled;
        }
        List<String> segs = new ArrayList<>();
        for (int start : ms) {
            int s = Math.max(0, start - window / 3);
            String seg = text.substring(s, Math.min(text.length(), s + window));
            if (!seg.strip().isEmpty()) {
                boolean dup = false;
                String seg150 = prefix(seg, 150);
                for (String x : segs) {
                    if (seg150.equals(prefix(x, 150))) {
                        dup = true;
                        break;
                    }
                }
                if (!dup) {
                    segs.add(seg);
                }
            }
        }
        String joined = head + "\n\n……（以下为相关片段）……\n\n" + String.join("\n---\n", segs);
        return prefix(joined, maxInput);
    }

    private Map<String, Object> aiAnalyze(String text) {
        List<String> keys = new ArrayList<>(TASKS.keySet());
        ExecutorService pool = Executors.newFixedThreadPool(3);
        List<Future<Map.Entry<String, Map<String, Object>>>> futures = new ArrayList<>();
        try {
            for (String key : keys) {
                AiTask task = TASKS.get(key);
                futures.add(pool.submit(() -> {
                    String prompt = "【任务】" + task.ask() + "\n\n【招标文件内容】\n" + windows(text, task.kw());
                    try {
                        Object json = llm.chatJson(prompt, AI_SYSTEM, "tender_" + key, 4000);
                        return new AbstractMap.SimpleEntry<>(key, toMap(json));
                    } catch (Exception e) {
                        String msg = e.getMessage() != null ? e.getMessage() : e.toString();
                        Map<String, Object> err = new LinkedHashMap<>();
                        err.put("_error", msg);
                        return new AbstractMap.SimpleEntry<>(key, err);
                    }
                }));
            }
            List<Map.Entry<String, Map<String, Object>>> results = new ArrayList<>();
            for (int i = 0; i < futures.size(); i++) {
                try {
                    results.add(futures.get(i).get());
                } catch (ExecutionException ee) {
                    Throwable cause = ee.getCause() != null ? ee.getCause() : ee;
                    String msg = cause.getMessage() != null ? cause.getMessage() : cause.toString();
                    Map<String, Object> err = new LinkedHashMap<>();
                    err.put("_error", msg);
                    results.add(new AbstractMap.SimpleEntry<>(keys.get(i), err));
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("by", "ai");
            List<String> warnings = new ArrayList<>();
            out.put("warnings", warnings);
            for (Map.Entry<String, Map<String, Object>> entry : results) {
                String key = entry.getKey();
                Map<String, Object> data = entry.getValue();
                if (data.containsKey("_error")) {
                    String err = String.valueOf(data.get("_error"));
                    warnings.add("AI 解析「" + key + "」失败：" + prefix(err, 150));
                    continue;
                }
                if ("key_info".equals(key)) {
                    Object ki = data.get("key_info");
                    out.put("key_info", truthy(ki) ? ki : new LinkedHashMap<>());
                    Object cq = data.get("clarify_questions");
                    out.put("clarify_questions", truthy(cq) ? cq : new ArrayList<>());
                    Object sm = data.get("summary");
                    out.put("summary", truthy(sm) ? sm : "");
                } else if ("format".equals(key)) {
                    Object fm = data.get("format");
                    out.put("format", truthy(fm) ? fm : new LinkedHashMap<>());
                } else {
                    Object v = data.get(key);
                    out.put(key, truthy(v) ? v : new ArrayList<>());
                }
            }
            return out;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("by", "ai");
            List<String> warnings = new ArrayList<>();
            warnings.add("AI 解析被中断");
            out.put("warnings", warnings);
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    public Map<String, Object> analyze(String text, boolean useAi) {
        return analyze(text, null, useAi);
    }

    /**
     * 对应 Python tender_analysis.analyze(text, tables=None, *, use_ai=True)。
     */
    public Map<String, Object> analyze(String text, List<?> tables, boolean useAi) {
        Map<String, Object> rule = ruleAnalyze(text, tables);
        if (!(useAi && llm.enabled())) {
            return rule;
        }
        Map<String, Object> ai = aiAnalyze(text);
        Map<String, Object> merged = new LinkedHashMap<>(rule);
        merged.put("by", "ai");
        for (String k : List.of("qualifications", "scoring", "reject_clauses", "clarify_questions", "summary")) {
            Object v = ai.get(k);
            if (truthy(v)) {
                merged.put(k, v);
            }
        }
        if (truthy(ai.get("format"))) {
            Map<String, Object> f = new LinkedHashMap<>();
            Object rf = rule.get("format");
            if (rf instanceof Map<?, ?> rm) f.putAll(toStringKeyMap(rm));
            Map<String, Object> af = toStringKeyMap((Map<?, ?>) ai.get("format"));
            for (Map.Entry<String, Object> e : af.entrySet()) {
                if (truthy(e.getValue())) {
                    f.put(e.getKey(), e.getValue());
                }
            }
            merged.put("format", f);
        }
        if (truthy(ai.get("key_info"))) {
            Map<String, Object> ki = new LinkedHashMap<>();
            Object rk = rule.get("key_info");
            if (rk instanceof Map<?, ?> rkm) ki.putAll(toStringKeyMap(rkm));
            Map<String, Object> ak = toStringKeyMap((Map<?, ?>) ai.get("key_info"));
            for (Map.Entry<String, Object> e : ak.entrySet()) {
                Object v = e.getValue();
                if (v == null) continue;
                if (v instanceof String s && s.isEmpty()) continue;
                if (v instanceof Collection<?> c && c.isEmpty()) continue;
                ki.put(e.getKey(), v);
            }
            merged.put("key_info", ki);
        }
        Object aiWarnObj = ai.get("warnings");
        List<Object> aiWarnings = aiWarnObj instanceof List<?> l ? new ArrayList<>(l) : new ArrayList<>();
        Object ruleWarnObj = rule.get("warnings");
        List<Object> ruleWarnings = ruleWarnObj instanceof List<?> l ? new ArrayList<>(l) : new ArrayList<>();
        List<Object> mergedWarnings = new ArrayList<>(aiWarnings);
        if (aiWarnings.size() >= 3) {
            mergedWarnings.addAll(ruleWarnings);
        }
        merged.put("warnings", mergedWarnings);
        return merged;
    }

    // ---------------------------------------------------------------- 投标准备清单

    /**
     * 对应 Python tender_analysis.build_checklist(analysis, company_id, deadline="")。
     */
    public List<Map<String, Object>> buildChecklist(Map<String, Object> analysis, long companyId, String deadline) {
        if (analysis == null) analysis = new LinkedHashMap<>();
        if (deadline == null) deadline = "";
        Map<String, Object> lib = librarySummary(companyId);
        List<Map<String, Object>> basics = db.q(
                "SELECT id, name, valid_to, file_ids FROM library_items WHERE company_id = ? AND category IN ('basic','qualification')",
                companyId);
        List<Map<String, Object>> items = new ArrayList<>();

        // 1. 格式文件（在标书编写里自动生成）
        Map<String, Object> format = analysis.get("format") instanceof Map<?, ?> fm
                ? toStringKeyMap(fm) : new LinkedHashMap<>();
        Object rf = format.get("required_forms");
        List<String> forms = new ArrayList<>();
        if (rf instanceof List<?> list && !list.isEmpty()) {
            for (Object o : list) forms.add(String.valueOf(o));
        } else {
            forms.addAll(List.of("投标函", "法定代表人身份证明", "授权委托书", "开标一览表"));
        }
        for (String fm : forms) {
            String note;
            if (FORM_QUAL_RE.matcher(fm).find()) {
                note = "在标书「资格证明文件」章节自动引用资料库原件扫描件";
            } else if (fm.contains("偏离")) {
                note = "标书里已按★条款生成偏离表框架，需逐条填写响应";
            } else if (FORM_PLAN_RE.matcher(fm).find()) {
                note = "在「标书编写」里按评分点起草";
            } else {
                note = "在「标书编写」里按资料库自动填写，需签字盖章";
            }
            items.add(checklistItem("格式文件", fm, "系统生成", new ArrayList<>(), note));
        }

        // 2. 通用证明材料
        for (int pi = 0; pi < STANDARD_PROOF_NAMES.size(); pi++) {
            String name = STANDARD_PROOF_NAMES.get(pi);
            Pattern pat = Pattern.compile(STANDARD_PROOF_PATS.get(pi), U);
            List<Map<String, Object>> hits = new ArrayList<>();
            for (Map<String, Object> b : basics) {
                String bname = b.get("name") == null ? "" : String.valueOf(b.get("name"));
                if (pat.matcher(bname).find()) {
                    hits.add(b);
                }
            }
            String status;
            String note;
            if (!hits.isEmpty()) {
                status = "已具备";
                note = "";
            } else {
                status = "缺失";
                note = "请在资料库「基础资料」里上传";
            }
            for (Map<String, Object> h : hits) {
                Object validToObj = h.get("valid_to");
                String validTo = validToObj == null ? "" : String.valueOf(validToObj);
                if (!validTo.isEmpty() && !deadline.isEmpty()
                        && prefix10(validTo).compareTo(prefix10(deadline)) < 0) {
                    status = "已过期";
                    note = "「" + String.valueOf(h.get("name")) + "」有效期至 " + validTo;
                }
            }
            if (name.contains("声明") && hits.isEmpty()) {
                status = "系统生成";
                note = "按格式在标书里生成声明函，需盖章";
            }
            List<Map<String, Object>> hitItems = new ArrayList<>();
            for (Map<String, Object> h : hits) {
                Map<String, Object> hi = new LinkedHashMap<>();
                hi.put("id", h.get("id"));
                hi.put("name", h.get("name"));
                hi.put("valid_to", h.get("valid_to"));
                hitItems.add(hi);
            }
            items.add(checklistItem("通用证明", name, status, hitItems, note));
        }

        // 3. 资格要求逐条
        Object qualsObj = analysis.get("qualifications");
        List<?> quals = qualsObj instanceof List<?> qs ? qs : List.of();
        for (Object qo : quals) {
            if (!(qo instanceof Map<?, ?> qm)) continue;
            Map<String, Object> q = toStringKeyMap(qm);
            String text = q.get("text") == null ? "" : String.valueOf(q.get("text"));
            if (GENERIC_CLAUSE.matcher(text).find() && !CERT_KW.matcher(text).find()) {
                continue;
            }
            List<String> terms = new ArrayList<>();
            Matcher tm = TERM_RE.matcher(text);
            while (tm.find()) {
                String t = tm.group(1);
                if (t.length() >= 4) terms.add(t);
            }
            if (terms.isEmpty()) {
                String type = q.get("type") == null ? "" : String.valueOf(q.get("type"));
                if ("业绩".equals(type)) {
                    List<Map<String, Object>> perf = listOfMaps(lib.get("performance"));
                    String st = !perf.isEmpty() ? "需人工确认" : "缺失";
                    List<Map<String, Object>> its = new ArrayList<>();
                    for (int i = 0; i < Math.min(5, perf.size()); i++) {
                        Map<String, Object> p = perf.get(i);
                        Map<String, Object> hi = new LinkedHashMap<>();
                        hi.put("id", p.get("id"));
                        hi.put("name", p.get("name"));
                        hi.put("valid_to", "");
                        its.add(hi);
                    }
                    items.add(checklistItem("资格要求", text, st, its, "从业绩库挑选符合要求的业绩"));
                } else if ("人员".equals(type)) {
                    List<Map<String, Object>> people = listOfMaps(lib.get("personnel"));
                    List<Map<String, Object>> its = new ArrayList<>();
                    for (int i = 0; i < Math.min(5, people.size()); i++) {
                        Map<String, Object> p = people.get(i);
                        Object certs = p.get("certs");
                        Object position = p.get("position");
                        String extra;
                        if (truthy(certs)) extra = String.valueOf(certs);
                        else if (truthy(position)) extra = String.valueOf(position);
                        else extra = "";
                        Map<String, Object> hi = new LinkedHashMap<>();
                        hi.put("id", p.get("id"));
                        hi.put("name", String.valueOf(p.get("name")) + "（" + extra + "）");
                        hi.put("valid_to", p.containsKey("cert_valid_to") ? p.get("cert_valid_to") : "");
                        its.add(hi);
                    }
                    items.add(checklistItem("资格要求", text, "需人工确认", its, "从人员库挑选，注意在建项目占用"));
                } else {
                    items.add(checklistItem("资格要求", text, "需人工确认", new ArrayList<>(), ""));
                }
                continue;
            }
            for (int ti = 0; ti < Math.min(3, terms.size()); ti++) {
                String term = terms.get(ti);
                Cover cover = findCover(term, lib, deadline);
                String st = switch (cover.status()) {
                    case "ok" -> "已具备";
                    case "expired" -> "已过期";
                    case "level" -> "等级不足";
                    default -> "缺失";
                };
                String requirement = term + (text.length() > term.length() + 4
                        ? "（" + prefix(text, 60) + "）" : "");
                List<Map<String, Object>> its = new ArrayList<>();
                if (cover.hit() != null) {
                    Map<String, Object> hit = cover.hit();
                    Map<String, Object> hi = new LinkedHashMap<>();
                    hi.put("id", hit.get("id"));
                    hi.put("name", hit.get("name"));
                    Object vt = hit.get("valid_to");
                    if (!truthy(vt)) {
                        vt = hit.containsKey("cert_valid_to") ? hit.get("cert_valid_to") : "";
                    }
                    hi.put("valid_to", vt);
                    its.add(hi);
                }
                items.add(checklistItem("资格要求", requirement, st, its, ""));
            }
        }
        return items;
    }

    // ---------------------------------------------------------------- 资料库摘要与资格覆盖

    private Map<String, Object> librarySummary(long companyId) {
        Map<String, Object> comp = db.get("companies", companyId);
        if (comp == null) comp = new LinkedHashMap<>();
        List<Map<String, Object>> rows = db.q(
                "SELECT id, category, name, number, issuer, level, valid_to, tags, data_json FROM library_items "
                        + "WHERE company_id = ? AND category IN ('qualification','personnel','performance','basic')",
                companyId);
        List<Map<String, Object>> quals = new ArrayList<>();
        List<Map<String, Object>> people = new ArrayList<>();
        List<Map<String, Object>> perfs = new ArrayList<>();
        List<Map<String, Object>> basics = new ArrayList<>();
        for (Map<String, Object> it : rows) {
            Map<String, Object> data = new LinkedHashMap<>();
            Object parsed = Json.parse(it.get("data_json") == null ? null : String.valueOf(it.get("data_json")), Map.of());
            if (parsed instanceof Map<?, ?> pm) data = toStringKeyMap(pm);
            String cat = it.get("category") == null ? "" : String.valueOf(it.get("category"));
            if ("qualification".equals(cat)) {
                Map<String, Object> q = new LinkedHashMap<>();
                q.put("id", it.get("id"));
                q.put("name", it.get("name"));
                q.put("level", it.get("level"));
                q.put("number", it.get("number"));
                q.put("valid_to", it.get("valid_to"));
                quals.add(q);
            } else if ("personnel".equals(cat)) {
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("id", it.get("id"));
                p.put("name", it.get("name"));
                p.put("position", data.containsKey("position") ? data.get("position") : "");
                p.put("certs", data.containsKey("certs") ? data.get("certs") : "");
                p.put("title", data.containsKey("title") ? data.get("title") : "");
                p.put("cert_valid_to", it.get("valid_to"));
                people.add(p);
            } else if ("performance".equals(cat)) {
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("id", it.get("id"));
                p.put("name", it.get("name"));
                p.put("client", data.containsKey("client") ? data.get("client") : "");
                p.put("amount_wan", data.get("amount_wan"));
                p.put("sign_date", data.containsKey("sign_date") ? data.get("sign_date") : "");
                Object industry = data.get("industry");
                p.put("industry", truthy(industry) ? industry : it.get("tags"));
                perfs.add(p);
            } else {
                Map<String, Object> b = new LinkedHashMap<>();
                b.put("id", it.get("id"));
                b.put("name", it.get("name"));
                b.put("valid_to", it.get("valid_to"));
                basics.add(b);
            }
        }
        Map<String, Object> company = new LinkedHashMap<>();
        company.put("name", comp.containsKey("name") ? comp.get("name") : "");
        company.put("reg_capital", comp.containsKey("reg_capital") ? comp.get("reg_capital") : "");
        company.put("is_sme", Payload.truthy(comp.get("is_sme")));
        company.put("annual_revenue_wan", comp.get("annual_revenue_wan"));
        company.put("staff_count", comp.get("staff_count"));
        company.put("industries", comp.containsKey("industries") ? comp.get("industries") : "");
        Object bs = comp.get("business_scope");
        company.put("business_scope", prefix(bs == null ? "" : String.valueOf(bs), 300));
        Map<String, Object> lib = new LinkedHashMap<>();
        lib.put("company", company);
        lib.put("qualifications", quals);
        lib.put("personnel", people);
        lib.put("performance", perfs);
        lib.put("basics", basics);
        return lib;
    }

    private record Cover(String status, Map<String, Object> hit) {}

    private static Set<String> tokenize(String text, boolean keepStop) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return new LinkedHashSet<>(out);
        for (String raw : JIEBA.sentenceProcess(text)) {
            String w = raw == null ? "" : raw.strip().toLowerCase(Locale.ROOT);
            if (w.isEmpty() || PUNCT_RE.matcher(w).matches()) continue;
            if (w.length() == 1 && !Character.isLetterOrDigit(w.charAt(0))) continue;
            if (!keepStop && STOP_WORDS.contains(w)) continue;
            out.add(w);
        }
        return new LinkedHashSet<>(out);
    }

    private static Set<String> termTokens(String term) {
        String t = TERM_CLEAN.matcher(term == null ? "" : term).replaceAll("");
        Set<String> toks = tokenize(t, true);
        toks.removeAll(TERM_STOP_WORDS);
        return toks;
    }

    private static boolean levelOk(String required, String have) {
        Matcher r = LEVEL_RE.matcher(required == null ? "" : required);
        if (!r.find()) return true;
        Matcher h = LEVEL_RE.matcher(have == null ? "" : have);
        if (!h.find()) return false;
        int haveRank = LEVEL_ORDER.getOrDefault(h.group(1), 9);
        int reqRank = LEVEL_ORDER.getOrDefault(r.group(1), 9);
        return haveRank <= reqRank;
    }

    /**
     * 在资料库里找能覆盖该要求的证书/人员证书。返回 (状态, 命中项)。状态：ok / expired / level / none
     */
    private static Cover findCover(String term, Map<String, Object> lib, String deadline) {
        Set<String> want = termTokens(term);
        if (want.isEmpty()) {
            return new Cover("none", null);
        }
        Map<String, Object> best = null;
        String bestKind = null;
        double bestRatio = 0.0;
        List<Object[]> candidates = new ArrayList<>();
        for (Map<String, Object> q : listOfMaps(lib.get("qualifications"))) {
            candidates.add(new Object[]{"q", q});
        }
        for (Map<String, Object> p : listOfMaps(lib.get("personnel"))) {
            candidates.add(new Object[]{"p", p});
        }
        for (Object[] cand : candidates) {
            String kind = (String) cand[0];
            @SuppressWarnings("unchecked")
            Map<String, Object> c = (Map<String, Object>) cand[1];
            String name;
            if ("q".equals(kind)) {
                name = c.get("name") == null ? "" : String.valueOf(c.get("name"));
            } else {
                name = (truthy(c.get("certs")) ? String.valueOf(c.get("certs")) : "")
                        + " " + (truthy(c.get("title")) ? String.valueOf(c.get("title")) : "");
            }
            Set<String> have = termTokens(name + " " + (truthy(c.get("level")) ? String.valueOf(c.get("level")) : ""));
            if (have.isEmpty()) continue;
            int inter = 0;
            for (String w : want) {
                if (have.contains(w)) inter++;
            }
            double ratio = inter / (double) want.size();
            if (name.contains(term.replace("证书", "")) || term.contains(name.replace("证书", ""))) {
                ratio = Math.max(ratio, 0.9);
            }
            if (ratio > bestRatio) {
                best = c;
                bestKind = kind;
                bestRatio = ratio;
            }
        }
        if (best == null || bestRatio < 0.5) {
            return new Cover("none", null);
        }
        String levelSrc;
        if ("q".equals(bestKind)) {
            levelSrc = (truthy(best.get("level")) ? String.valueOf(best.get("level")) : "")
                    + (truthy(best.get("name")) ? String.valueOf(best.get("name")) : "");
        } else {
            levelSrc = truthy(best.get("certs")) ? String.valueOf(best.get("certs")) : "";
        }
        if (!levelOk(term, levelSrc)) {
            return new Cover("level", best);
        }
        Object vt = "q".equals(bestKind) ? best.get("valid_to") : best.get("cert_valid_to");
        if (truthy(vt) && truthy(deadline)
                && prefix10(String.valueOf(vt)).compareTo(prefix10(String.valueOf(deadline))) < 0) {
            return new Cover("expired", best);
        }
        return new Cover("ok", best);
    }

    // ---------------------------------------------------------------- 辅助

    private static boolean truthy(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        if (v instanceof Number n) return n.doubleValue() != 0.0;
        if (v instanceof CharSequence s) return s.length() > 0;
        if (v instanceof Collection<?> c) return !c.isEmpty();
        if (v instanceof Map<?, ?> m) return !m.isEmpty();
        if (v.getClass().isArray()) return java.lang.reflect.Array.getLength(v) > 0;
        return true;
    }

    private static Map<String, Object> toStringKeyMap(Map<?, ?> m) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (m == null) return out;
        for (Map.Entry<?, ?> e : m.entrySet()) {
            out.put(String.valueOf(e.getKey()), e.getValue());
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> listOfMaps(Object obj) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (obj instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m) out.add((Map<String, Object>) m);
            }
        }
        return out;
    }

    private static Object getOr(Map<String, Object> m, String key, Object def) {
        return m.containsKey(key) ? m.get(key) : def;
    }

    private static String prefix(String s, int n) {
        if (s == null) return "";
        return s.length() > n ? s.substring(0, n) : s;
    }

    private static String prefix10(String s) {
        if (s == null) return "";
        return s.length() > 10 ? s.substring(0, 10) : s;
    }

    private static String stripChars(String s, String chars) {
        if (s == null) return "";
        int start = 0;
        int end = s.length();
        while (start < end && chars.indexOf(s.charAt(start)) >= 0) start++;
        while (end > start && chars.indexOf(s.charAt(end - 1)) >= 0) end--;
        return s.substring(start, end);
    }

    private static <T> List<T> limitList(List<T> list, int max) {
        if (list == null) return new ArrayList<>();
        return list.size() > max ? new ArrayList<>(list.subList(0, max)) : list;
    }

    private static Map<String, Object> checklistItem(String group, String requirement, String status,
                                                     List<Map<String, Object>> items, String note) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("group", group);
        m.put("requirement", requirement);
        m.put("status", status);
        m.put("items", items);
        m.put("note", note);
        return m;
    }

    private static Map<String, Object> toMap(Object json) {
        if (json instanceof Map<?, ?> m) {
            return toStringKeyMap(m);
        }
        throw new IllegalStateException("AI 返回格式不正确");
    }

    private static List<String> rowList(Object rowObj) {
        List<String> row = new ArrayList<>();
        if (rowObj == null) return row;
        if (rowObj instanceof List<?> cells) {
            for (Object c : cells) row.add(c == null ? "" : String.valueOf(c));
        } else if (rowObj instanceof Map<?, ?> m) {
            Object cells = m.get("cells");
            if (cells instanceof List<?> cs) {
                for (Object c : cs) row.add(c == null ? "" : String.valueOf(c));
            } else {
                for (Object v : m.values()) row.add(v == null ? "" : String.valueOf(v));
            }
        } else {
            row.add(String.valueOf(rowObj));
        }
        return row;
    }

    /**
     * 兼容 Python 的 List<List<List<String>>> 以及 List<Map<String,Object>> 表结构。
     */
    private static List<List<String>> tableRows(Object tblObj) {
        if (tblObj == null) return null;
        if (tblObj instanceof Map<?, ?> map) {
            List<List<String>> rows = new ArrayList<>();
            Object header = map.get("header");
            if (header instanceof List<?> hdr) {
                rows.add(rowList(hdr));
            }
            if (map.containsKey("rows")) {
                Object body = map.get("rows");
                if (body instanceof List<?> list) {
                    for (Object r : list) rows.add(rowList(r));
                }
            } else if (map.containsKey("cells")) {
                Object cells = map.get("cells");
                if (cells instanceof List<?> list) {
                    boolean nested = !list.isEmpty() && list.get(0) instanceof List<?>;
                    if (nested) {
                        for (Object r : list) rows.add(rowList(r));
                    } else {
                        rows.add(rowList(list));
                    }
                }
            } else if (header == null) {
                rows.add(rowList(map));
            }
            return rows;
        }
        if (tblObj instanceof List<?> rowsList) {
            List<List<String>> out = new ArrayList<>();
            for (Object r : rowsList) out.add(rowList(r));
            return out;
        }
        if (tblObj.getClass().isArray()) {
            int n = java.lang.reflect.Array.getLength(tblObj);
            List<List<String>> out = new ArrayList<>();
            for (int i = 0; i < n; i++) out.add(rowList(java.lang.reflect.Array.get(tblObj, i)));
            return out;
        }
        return null;
    }
}
