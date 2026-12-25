package com.aitoubiao.service;

import com.aitoubiao.common.ApiException;
import com.aitoubiao.common.Db;
import com.aitoubiao.common.Json;
import com.aitoubiao.common.Time;
import com.huaban.analysis.jieba.JiebaSegmenter;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 标书编写（移植自 Python app/writer.py）。
 *
 * 原则：
 * 1. 格式文件（投标函、授权书、声明函等）用固定模板 + 资料库字段填充，不经过 AI；缺的字段写【待补充：…】；
 * 2. 资格证明、业绩、人员只「引用」资料库里的真实条目，AI 不生成这类内容；
 * 3. 技术/服务方案可以由 AI 起草：只能用项目事实、招标文件原文、企业方案素材；
 *    任何数字（工期、人数、金额、参数）必须有出处，没有出处写【待补充】；禁止写其他项目名称和其他公司名称；
 * 4. 所有 AI 生成的章节标记「AI 起草·待审核」，审核通过后才算定稿。
 */
@Service
public class WriterService {

    public static final String PH = "【待补充：{}】";

    private static final JiebaSegmenter JIEBA = new JiebaSegmenter();

    private static final Pattern PUNCT_ALL = Pattern.compile("^[\\W_]+$", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern IMAGE_EXT = Pattern.compile("\\.(png|jpe?g|bmp|gif)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern HEADING_RE = Pattern.compile("^(#{1,2})\\s", Pattern.MULTILINE | Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern PARA_SPLIT = Pattern.compile("\\n\\s*\\n|\\n(?=#)", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern SENT_SPLIT = Pattern.compile("(?<=[。；！？])");
    private static final Pattern FENCE_RE = Pattern.compile("^```(?:markdown|md)?\\s*|\\s*```$");
    private static final Pattern GREETING_RE = Pattern.compile("^(好的|以下是|下面是)[^\\n]{0,40}\\n");

    private static final Set<String> STOP = Set.of(
            "的", "了", "和", "与", "及", "或", "等", "对", "在", "为", "是", "将", "由", "于", "并", "其", "之",
            "以", "按", "向", "本", "该", "此", "有", "无", "应", "须", "可", "不", "中", "上", "下", "内", "外",
            "项目", "公告", "采购", "招标", "公开", "年度", "一批", "服务", "工程", "关于", "进行", "相关", "要求");

    private static final String DIGITS = "零壹贰叁肆伍陆柒捌玖";
    private static final String[] UNITS = {"", "拾", "佰", "仟"};
    private static final String[] BIG = {"", "万", "亿", "兆"};

    private static final List<Rule> KIND_RULES = List.of(
            new Rule(Pattern.compile("投标函|响应函|磋商响应函|报价函"), "form", "bid_letter"),
            new Rule(Pattern.compile("开标一览表|报价一览表|报价表|报价明细|分项报价|投标报价|价格"), "price", ""),
            new Rule(Pattern.compile("法定代表人.*(身份证明|资格证明)"), "form", "legal_rep"),
            new Rule(Pattern.compile("授权委托书|授权书"), "form", "authorization"),
            new Rule(Pattern.compile("无重大违法|违法记录"), "form", "no_violation"),
            new Rule(Pattern.compile("中小企业声明"), "form", "sme"),
            new Rule(Pattern.compile("资格证明|资质证明|资格审查|资格文件|证明文件"), "qualification", ""),
            new Rule(Pattern.compile("业绩"), "performance", ""),
            new Rule(Pattern.compile("人员|项目班子|团队|拟派|项目组"), "personnel", ""),
            new Rule(Pattern.compile("偏离"), "deviation", ""),
            new Rule(Pattern.compile("承诺"), "form", "commitment"),
            new Rule(Pattern.compile("技术|方案|服务|实施|施工组织|组织设计|售后|培训|质量|进度|应急|设计"), "tech", ""));

    private static final List<Tech> DEFAULT_TECH = List.of(
            new Tech("项目理解与需求分析", "结合招标需求说明对项目背景、目标、范围和重点难点的理解"),
            new Tech("总体实施（服务/供货）方案", "围绕采购需求逐项给出实施思路、方法和步骤"),
            new Tech("进度计划及保障措施", "满足招标文件规定的工期/服务期要求"),
            new Tech("质量保证措施", "质量目标、质量管理体系与控制措施"),
            new Tech("项目组织机构与人员配置", "组织架构、岗位职责，人员只引用人员库"),
            new Tech("售后服务与培训方案", "响应时间、服务内容、培训计划"),
            new Tech("应急预案与风险控制", "可能风险及应对措施"));

    public static final String WRITER_SYSTEM = String.join("\n",
            "你是资深投标文件（技术/服务方案）编写专家，负责撰写投标文件中的一个章节。",
            "",
            "硬性规则（必须严格遵守）：",
            "1. 只能基于提供的材料撰写：【项目事实】【招标文件相关原文】【企业方案素材】。企业方案素材可借鉴结构和通用表述；",
            "2. 所有项目特定数字（工期、人数、数量、金额、参数、响应时间等）必须来自【项目事实】或【招标文件相关原文】；找不到依据的，一律写【待补充：说明】，禁止编造；",
            "3. 严禁编造或写入：资质证书、获奖、业绩案例、人员姓名与证书、检测报告、合作客户。这些内容在其他章节引用资料库，本章不写；",
            "4. 严禁出现其他项目名称、其他采购人名称或其他公司名称（素材里出现的历史项目信息一律不要照搬）；",
            "5. 紧扣【本章评分要求】逐条响应，每一个得分点都要有对应的小节或段落，让评委一眼找到；",
            "6. 输出简化 Markdown：用 # / ## 表示本章内的小标题，表格用 | 分隔，列表用 - ；不要输出本章标题本身，不要任何解释或开场白。");

    public static final Map<String, String> REWRITE_PRESETS = new LinkedHashMap<>();
    static {
        REWRITE_PRESETS.put("polish", "在不改变事实和数字的前提下润色，使语言更专业、规范、有条理。");
        REWRITE_PRESETS.put("expand", "在不编造任何新事实和数字的前提下扩写，补充实施步骤、保障措施和管理要点，缺依据的数字写【待补充】。");
        REWRITE_PRESETS.put("shorten", "精简为原来一半左右的篇幅，保留全部得分点和关键数字。");
        REWRITE_PRESETS.put("formal", "改写为正式的投标文件书面语，去掉口语化表达。");
        REWRITE_PRESETS.put("score", "对照本章评分要求，检查是否每个得分点都有对应内容，缺失的补上小节（缺依据写【待补充】），并让得分点标题醒目。");
    }

    private final Db db;
    private final LlmService llm;

    public WriterService(Db db, LlmService llm) {
        this.db = db;
        this.llm = llm;
    }

    private record Rule(Pattern pattern, String kind, String key) {}
    private record Tech(String title, String req) {}
    private record Kind(String kind, String key) {}
    public record ContentRefs(String content, List<Long> ids) {}
    private record GenTechResult(String content, List<Map<String, Object>> refs, boolean aiUsed) {}

    // ---------------------------------------------------------------- 基础工具

    public static String ph(String name) {
        return PH.replace("{}", name == null ? "" : name);
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    private static String text(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static boolean truthy(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        if (v instanceof Number n) return n.doubleValue() != 0.0;
        if (v instanceof CharSequence cs) return cs.length() > 0;
        if (v instanceof java.util.Collection<?> c) return !c.isEmpty();
        if (v instanceof Map<?, ?> m) return !m.isEmpty();
        return true;
    }

    private static String orDefault(Object v, String def) {
        return truthy(v) ? String.valueOf(v) : def;
    }

    private static String orDash(Object v) {
        return truthy(v) ? String.valueOf(v) : "—";
    }

    private static String orLongTerm(Object v) {
        return truthy(v) ? String.valueOf(v) : "长期";
    }

    private static String v(Object value, String name) {
        String val = (value == null || "".equals(value)) ? "" : String.valueOf(value).strip();
        return val.isEmpty() ? ph(name) : val;
    }

    private static long asLong(Object v) {
        if (v == null) return 0L;
        if (v instanceof Number n) return n.longValue();
        return Long.parseLong(String.valueOf(v).strip());
    }

    private static double toDouble(Object v) {
        if (v == null) return 0.0;
        if (v instanceof Number n) return n.doubleValue();
        if (v instanceof Boolean b) return b ? 1.0 : 0.0;
        return Double.parseDouble(String.valueOf(v).strip());
    }

    private static double toDoubleOrZero(Object v) {
        if (v == null) return 0.0;
        if (v instanceof Boolean b) return b ? 1.0 : 0.0;
        if (v instanceof Number n) return n.doubleValue();
        String s = String.valueOf(v);
        if (s.isEmpty()) return 0.0;
        return Double.parseDouble(s.strip());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object v) {
        if (v instanceof Map<?, ?> m) return (Map<String, Object>) m;
        return new LinkedHashMap<>();
    }

    private static String trunc(String s, int n) {
        if (s == null) return "";
        if (s.codePointCount(0, s.length()) <= n) return s;
        return s.substring(0, s.offsetByCodePoints(0, n));
    }

    private static double pyRound2(double v) {
        if (!Double.isFinite(v)) return v;
        return new BigDecimal(v).setScale(2, RoundingMode.HALF_EVEN).doubleValue();
    }

    private static String fmt2(double v) {
        if (!Double.isFinite(v)) return String.valueOf(v);
        BigDecimal bd = new BigDecimal(v).setScale(2, RoundingMode.HALF_EVEN);
        DecimalFormat df = new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.ROOT));
        df.setRoundingMode(RoundingMode.UNNECESSARY);
        return df.format(bd);
    }

    private static String fmtG(double d) {
        if (!Double.isFinite(d)) return String.valueOf(d);
        if (d == 0.0) return (1.0 / d < 0) ? "-0" : "0";
        BigDecimal bd = new BigDecimal(d).round(new MathContext(6, RoundingMode.HALF_EVEN)).stripTrailingZeros();
        int exp = bd.precision() - bd.scale() - 1;
        if (exp < -4 || exp >= 6) {
            String mant = bd.movePointLeft(exp).stripTrailingZeros().toPlainString();
            return mant + "e" + (exp < 0 ? "-" : "+") + String.format(Locale.ROOT, "%02d", Math.abs(exp));
        }
        return bd.toPlainString();
    }

    // ---------------------------------------------------------------- 上下文

    public Map<String, Object> projectContext(long projectId) {
        Map<String, Object> p = db.get("projects", projectId);
        if (p == null) throw ApiException.notFound("项目不存在");
        Map<String, Object> c = db.get("companies", asLong(p.get("company_id")));
        if (c == null) c = new LinkedHashMap<>();
        Map<String, Object> td = db.q1(
                "SELECT * FROM tender_docs WHERE project_id = ? AND analysis_json != '' ORDER BY id DESC LIMIT 1",
                projectId);
        Map<String, Object> analysis = new LinkedHashMap<>();
        if (td != null) analysis = Json.parseMap(text(td.get("analysis_json")));
        Map<String, Object> notice = null;
        if (truthy(p.get("notice_id"))) notice = db.get("notices", asLong(p.get("notice_id")));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("project", p);
        out.put("company", c);
        out.put("analysis", analysis == null ? new LinkedHashMap<>() : analysis);
        out.put("tender_doc", td);
        out.put("notice", notice);
        return out;
    }

    public String tenderText(Map<String, Object> ctx) {
        Object tdObj = ctx.get("tender_doc");
        if (tdObj instanceof Map<?, ?> td) {
            Object tp = td.get("text_path");
            if (truthy(tp)) {
                try {
                    String content = new String(Files.readAllBytes(Path.of(str(tp))), StandardCharsets.UTF_8);
                    return content.replace("\r\n", "\n").replace('\r', '\n');
                } catch (Exception ignored) {
                    // 与 Python except OSError 一致：读取失败时回退到公告正文
                }
            }
        }
        Object nObj = ctx.get("notice");
        if (nObj instanceof Map<?, ?> n) {
            Object ct = n.get("content_text");
            return truthy(ct) ? String.valueOf(ct) : "";
        }
        return "";
    }

    // ---------------------------------------------------------------- 目录

    private static Kind kindFor(String title) {
        for (Rule r : KIND_RULES) {
            if (r.pattern.matcher(title == null ? "" : title).find()) return new Kind(r.kind, r.key);
        }
        return new Kind("text", "");
    }

    private static Map<String, Object> section(String title, int level, String kind, String formKey, String requirement) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("title", title);
        m.put("level", level);
        m.put("kind", kind);
        m.put("form_key", formKey);
        if (requirement != null) m.put("requirement", requirement);
        return m;
    }

    public List<Map<String, Object>> defaultOutline(Map<String, Object> ctx) {
        Map<String, Object> analysis = asMap(ctx.get("analysis"));
        Map<String, Object> notice = ctx.get("notice") instanceof Map<?, ?> ? asMap(ctx.get("notice")) : new LinkedHashMap<>();
        Map<String, Object> td = ctx.get("tender_doc") instanceof Map<?, ?> ? asMap(ctx.get("tender_doc")) : null;
        boolean sme = truthy(notice.get("sme_only"));
        if (!sme && td != null) {
            String tt = tenderText(ctx);
            sme = trunc(tt, 20000).contains("中小企业");
        }
        Map<String, Object> format = asMap(analysis.get("format"));
        List<?> toc = format.get("toc") instanceof List<?> l ? l : List.of();
        List<Map<String, Object>> sections = new ArrayList<>();
        if (toc.size() >= 3) {
            Set<String> kinds = new HashSet<>();
            for (Object tObj : toc) {
                String title = str(tObj);
                Kind k = kindFor(title);
                sections.add(section(title, 1, k.kind, k.key, null));
                kinds.add(k.kind);
            }
            if (!kinds.contains("qualification")) sections.add(section("资格证明文件", 1, "qualification", "", null));
            if (!kinds.contains("tech")) sections.add(section("技术（服务）方案", 1, "tech", "", null));
        } else {
            sections.add(section("投标函", 1, "form", "bid_letter", null));
            sections.add(section("开标一览表（报价一览表）", 1, "price", "", null));
            sections.add(section("法定代表人身份证明", 1, "form", "legal_rep", null));
            sections.add(section("法定代表人授权委托书", 1, "form", "authorization", null));
            sections.add(section("资格证明文件", 1, "qualification", "", null));
            sections.add(section("参加政府采购活动前三年内无重大违法记录声明", 1, "form", "no_violation", null));
            if (sme) sections.add(section("中小企业声明函", 1, "form", "sme", null));
            sections.add(section("类似项目业绩", 1, "performance", "", null));
            sections.add(section("拟派项目人员", 1, "personnel", "", null));
            sections.add(section("技术（服务）方案", 1, "tech", "", null));
            sections.add(section("技术偏离表", 1, "deviation", "", null));
            sections.add(section("其他承诺", 1, "form", "commitment", null));
        }
        List<Map<String, Object>> techItems = new ArrayList<>();
        if (analysis.get("scoring") instanceof List<?> scoring) {
            for (Object itObj : scoring) {
                if (itObj instanceof Map<?, ?> m && "技术".equals(str(m.get("category")))) {
                    techItems.add(asMap(itObj));
                }
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        boolean techDone = false;
        for (Map<String, Object> s : sections) {
            out.add(s);
            if ("tech".equals(s.get("kind")) && !techDone) {
                techDone = true;
                s.put("kind", "text");
                s.put("requirement", "技术部分总述（可留空）");
                if (!techItems.isEmpty()) {
                    int limit = Math.min(30, techItems.size());
                    for (int idx = 0; idx < limit; idx++) {
                        Map<String, Object> it = techItems.get(idx);
                        Object w = it.get("weight");
                        Object item = it.get("item");
                        String itemName = item != null ? String.valueOf(item) : "评分项";
                        if (w instanceof Number wn) {
                            itemName += "（" + fmtG(wn.doubleValue()) + "分）";
                        }
                        String requirement = trunc(str(it.get("criteria")), 1500);
                        out.add(section(itemName, 2, "tech", "", requirement));
                    }
                } else {
                    for (Tech tech : DEFAULT_TECH) {
                        out.add(section(tech.title, 2, "tech", "", tech.req));
                    }
                }
            }
        }
        return out;
    }

    public long createBidDoc(long projectId, Long userId) {
        Map<String, Object> ctx = projectContext(projectId);
        Map<String, Object> existing = db.q1("SELECT id FROM bid_docs WHERE project_id = ?", projectId);
        if (existing != null) return asLong(existing.get("id"));
        String t = Time.nowStr();
        Map<String, Object> p = asMap(ctx.get("project"));
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("project_id", projectId);
        doc.put("title", str(p.get("name")) + " 投标文件");
        doc.put("status", "draft");
        Map<String, Object> emptyPrice = new LinkedHashMap<>();
        emptyPrice.put("items", new ArrayList<>());
        doc.put("price_json", Json.encode(emptyPrice));
        doc.put("created_at", t);
        doc.put("updated_at", t);
        long docId = db.insert("bid_docs", doc);
        List<Map<String, Object>> outline = defaultOutline(ctx);
        int i = 0;
        for (Map<String, Object> s : outline) {
            i++;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("doc_id", docId);
            row.put("order_no", (double) i);
            Object level = s.get("level");
            row.put("level", level instanceof Number n ? n.intValue() : 1);
            row.put("title", str(s.get("title")));
            row.put("kind", str(s.get("kind")));
            row.put("form_key", str(s.get("form_key")));
            row.put("requirement", str(s.get("requirement")));
            row.put("content", "");
            row.put("updated_by", userId);
            row.put("updated_at", t);
            long sid = db.insert("bid_sections", row);
            String kind = str(s.get("kind"));
            if (kind.equals("form") || kind.equals("price") || kind.equals("qualification")
                    || kind.equals("performance") || kind.equals("personnel") || kind.equals("deviation")) {
                try {
                    generateSection(sid, userId, false, "");
                } catch (Exception ignored) {
                    // 与 Python 的 except Exception: pass 一致
                }
            }
        }
        return docId;
    }

    // ---------------------------------------------------------------- 格式文件模板

    public String formContent(String key, Map<String, Object> ctx, Map<String, Object> doc) {
        Map<String, Object> p = asMap(ctx.get("project"));
        Map<String, Object> c = asMap(ctx.get("company"));
        Map<String, Object> a = asMap(ctx.get("analysis"));
        Map<String, Object> ki = a.get("key_info") instanceof Map<?, ?> ? asMap(a.get("key_info")) : new LinkedHashMap<>();
        Map<String, Object> price = Json.parseMap(text(doc.get("price_json")));
        Object total = price.get("total");
        String company = v(c.get("name"), "投标人名称");
        String pname = v(p.get("name"), "项目名称");
        String pno = v(p.get("project_no"), "项目编号");
        String purchaser = v(p.get("purchaser"), "采购人名称");
        String agency = truthy(p.get("agency")) ? String.valueOf(p.get("agency")) : "";
        String validity = truthy(ki.get("validity")) ? String.valueOf(ki.get("validity")) : ph("投标有效期，见招标文件");
        String legal = v(c.get("legal_person"), "法定代表人姓名");
        String auth = ph("授权代表姓名、职务");
        if (truthy(c.get("contact_person"))) {
            auth = String.valueOf(c.get("contact_person")) + "（" + ph("职务") + "）";
        }
        String dateLine = "日期：" + ph("年 月 日（按递交日期填写）");
        String seal = "\n\n投标人名称（盖单位公章）：" + company
                + "\n\n法定代表人或授权代表（签字或盖章）：________________\n\n" + dateLine;

        if ("bid_letter".equals(key)) {
            String amtUpper = truthy(total) ? numberToCnUpper(toDouble(total)) : ph("投标总价大写");
            String amt = truthy(total) ? fmt2(toDouble(total)) : ph("投标总价小写");
            String toLine = "致：" + purchaser
                    + (truthy(agency) ? "（采购人）、" + agency + "（采购代理机构）" : "（采购人）");
            return toLine + "\n\n"
                    + "根据贵方「" + pname + "」（项目编号：" + pno + "）的招标公告及招标文件，签字代表" + auth
                    + "经正式授权并代表投标人" + company + "（地址：" + v(c.get("address"), "投标人地址")
                    + "）提交投标文件。据此函，签字代表宣布同意如下：\n\n"
                    + "1. 我方投标总报价为：人民币（大写）" + amtUpper + "（￥" + amt + "元）。\n"
                    + "2. 我方已详细审查全部招标文件，包括修改文件（如有）以及全部参考资料和有关附件，完全理解并接受招标文件的各项规定和要求。\n"
                    + "3. 我方同意在招标文件规定的投标截止之日起" + validity + "内遵守本投标文件中的承诺，在此期限届满之前均具有约束力。\n"
                    + "4. 我方承诺本投标文件中提供的全部资料真实、准确、完整，如有虚假，愿意承担由此产生的一切法律责任。\n"
                    + "5. 如在投标有效期内撤回投标或中标后拒绝签订合同，我方愿按招标文件和法律规定承担相应责任。\n"
                    + "6. 与本投标有关的一切正式往来通讯请寄：地址 " + v(c.get("address"), "地址")
                    + "，邮编 " + v(c.get("postcode"), "邮编")
                    + "，电话 " + v(c.get("phone"), "电话") + "，电子邮箱 " + v(c.get("email"), "电子邮箱") + "。"
                    + seal;
        }
        if ("legal_rep".equals(key)) {
            return "投标人名称：" + company + "\n\n"
                    + "统一社会信用代码：" + v(c.get("credit_code"), "统一社会信用代码") + "\n\n"
                    + "地址：" + v(c.get("address"), "注册地址") + "\n\n"
                    + "成立时间：" + v(c.get("founded_date"), "成立日期") + "\n\n"
                    + "姓名：" + legal + "　　性别：" + ph("性别") + "　　职务：" + v(c.get("legal_person_title"), "职务") + "\n\n"
                    + "系 " + company + " 的法定代表人。\n\n"
                    + "特此证明。\n\n"
                    + "附：法定代表人身份证正反面复印件\n\n"
                    + "投标人名称（盖单位公章）：" + company + "\n\n" + dateLine;
        }
        if ("authorization".equals(key)) {
            return "致：" + purchaser + "\n\n"
                    + "本人 " + legal + " 系 " + company + " 的法定代表人，现委托 " + auth + " 为我方代理人。"
                    + "代理人根据授权，以我方名义签署、澄清、说明、补正、递交、撤回、修改「" + pname + "」（项目编号：" + pno + "）投标文件，"
                    + "签订合同和处理有关事宜，其法律后果由我方承担。\n\n"
                    + "委托期限：自本授权书签署之日起至投标有效期满。\n\n代理人无转委托权。\n\n"
                    + "附：法定代表人身份证复印件、委托代理人身份证复印件\n\n"
                    + "投标人名称（盖单位公章）：" + company + "\n\n"
                    + "法定代表人（签字或盖章）：________________\n\n委托代理人（签字）：________________\n\n" + dateLine;
        }
        if ("no_violation".equals(key)) {
            return "致：" + purchaser + "\n\n"
                    + "我方 " + company + " 郑重声明：参加本次政府采购活动前三年内，在经营活动中没有因违法经营受到刑事处罚或者"
                    + "责令停产停业、吊销许可证或者执照、较大数额罚款等行政处罚的重大违法记录。\n\n"
                    + "我方对上述声明的真实性负责。如有虚假，将依法承担相应责任。" + seal;
        }
        if ("sme".equals(key)) {
            String size = ph("企业规模：中型/小型/微型");
            String staff = truthy(c.get("staff_count")) ? str(c.get("staff_count")) + "人" : ph("人数");
            String revenue = truthy(c.get("annual_revenue_wan"))
                    ? fmtG(toDouble(c.get("annual_revenue_wan"))) + "万元" : ph("营业收入");
            return "> 提示：中小企业声明函必须如实填写。只有满足条件时才能提交，虚假声明属于提供虚假材料谋取中标，将承担法律责任。\n\n"
                    + "本公司（联合体）郑重声明，根据《政府采购促进中小企业发展管理办法》（财库〔2020〕46 号）的规定，"
                    + "本公司（联合体）参加 " + purchaser + " 的「" + pname + "」采购活动，提供的货物/服务全部由符合政策要求的中小企业制造/承接。相关企业的具体情况如下：\n\n"
                    + "| 序号 | 标的名称 | 制造商/承接企业 | 所属行业 | 从业人员 | 营业收入 | 资产总额 | 企业规模 |\n"
                    + "| 1 | " + ph("标的名称") + " | " + company + " | " + ph("行业") + " | "
                    + staff + " | " + revenue + " | " + ph("资产总额") + " | " + size + " |\n\n"
                    + "以上企业，不属于大企业的分支机构，不存在控股股东为大企业的情形，也不存在与大企业的负责人为同一人的情形。\n\n"
                    + "本企业对上述声明内容的真实性负责。如有虚假，将依法承担相应责任。\n\n"
                    + "企业名称（盖章）：" + company + "\n\n" + dateLine;
        }
        if ("commitment".equals(key)) {
            return "致：" + purchaser + "\n\n"
                    + "我方就「" + pname + "」（项目编号：" + pno + "）郑重承诺：\n\n"
                    + "1. 我方提交的投标文件及所有证明材料真实、合法、有效；\n"
                    + "2. 我方未与其他投标人相互串通投标，未与采购人、采购代理机构恶意串通，未向采购人、采购代理机构或评标委员会成员行贿或提供其他不正当利益；\n"
                    + "3. 若我方中标，将严格按照招标文件要求和投标承诺签订并履行合同；\n"
                    + "4. " + ph("招标文件要求的其他承诺事项") + "\n" + seal;
        }
        return ph("本章节内容");
    }

    // ---------------------------------------------------------------- 引用资料库的章节

    private List<Map<String, Object>> library(long companyId, String category, List<Long> ids) {
        if (ids != null && !ids.isEmpty()) {
            String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
            Object[] args = new Object[2 + ids.size()];
            args[0] = companyId;
            args[1] = category;
            Map<Long, Integer> order = new HashMap<>();
            for (int i = 0; i < ids.size(); i++) {
                args[2 + i] = ids.get(i);
                order.put(ids.get(i), i);
            }
            List<Map<String, Object>> rows = db.q(
                    "SELECT * FROM library_items WHERE company_id = ? AND category = ? AND id IN (" + placeholders + ")",
                    args);
            rows.sort(Comparator.comparingInt(r -> order.getOrDefault(asLong(r.get("id")), 999)));
            return rows;
        }
        return db.q("SELECT * FROM library_items WHERE company_id = ? AND category = ? ORDER BY valid_to DESC, id DESC",
                companyId, category);
    }

    private List<String> imagesFor(Map<String, Object> item) {
        List<String> out = new ArrayList<>();
        Object parsed = Json.parse(text(item.get("file_ids")), List.of());
        if (!(parsed instanceof List<?> fids)) return out;
        for (Object fidObj : fids) {
            if (fidObj == null) continue;
            Map<String, Object> f = db.get("files", asLong(fidObj));
            if (f == null) continue;
            String filename = str(f.get("filename"));
            if (IMAGE_EXT.matcher(filename).find()) {
                out.add("![" + str(item.get("name")) + "](file:" + fidObj + ")");
            } else {
                out.add("（附件：" + filename + "，打印/上传时随附原件扫描件）");
            }
        }
        return out;
    }

    public ContentRefs qualificationContent(Map<String, Object> ctx, List<Long> refs) {
        long cid = asLong(asMap(ctx.get("company")).get("id"));
        List<Map<String, Object>> basics = library(cid, "basic", null);
        List<Map<String, Object>> quals = library(cid, "qualification", (refs == null || refs.isEmpty()) ? null : refs);
        List<String> lines = new ArrayList<>(List.of(
                "以下材料均引用自企业资料库的原件扫描件，请核对与原件一致并逐页加盖公章。", ""));
        lines.add("# 一、基本证明材料");
        if (!basics.isEmpty()) {
            lines.add("| 序号 | 材料名称 | 编号 | 有效期至 |");
            int i = 1;
            for (Map<String, Object> b : basics) {
                lines.add("| " + i + " | " + str(b.get("name")) + " | " + orDash(b.get("number"))
                        + " | " + orLongTerm(b.get("valid_to")) + " |");
                i++;
            }
        } else {
            lines.add(ph("营业执照、财务状况报告、纳税和社保证明、信用记录查询截图等（资料库「基础资料」为空）"));
        }
        lines.add("");
        lines.add("# 二、资质证书");
        if (!quals.isEmpty()) {
            lines.add("| 序号 | 证书名称 | 等级 | 证书编号 | 发证机关 | 有效期至 |");
            int i = 1;
            for (Map<String, Object> q : quals) {
                lines.add("| " + i + " | " + str(q.get("name")) + " | " + orDash(q.get("level"))
                        + " | " + orDash(q.get("number")) + " | " + orDash(q.get("issuer"))
                        + " | " + orLongTerm(q.get("valid_to")) + " |");
                i++;
            }
        } else {
            lines.add(ph("资质证书（资料库「资质证书」为空）"));
        }
        lines.add("");
        lines.add("# 三、证书扫描件");
        List<String> imgs = new ArrayList<>();
        for (Map<String, Object> it : basics) imgs.addAll(imagesFor(it));
        for (Map<String, Object> it : quals) imgs.addAll(imagesFor(it));
        if (imgs.isEmpty()) lines.add("（资料库中尚未上传证书扫描件图片，导出后请手动插入）");
        else lines.addAll(imgs);
        List<Long> ids = new ArrayList<>();
        for (Map<String, Object> q : quals) ids.add(asLong(q.get("id")));
        return new ContentRefs(String.join("\n", lines), ids);
    }

    public ContentRefs performanceContent(Map<String, Object> ctx, List<Long> refs) {
        long cid = asLong(asMap(ctx.get("company")).get("id"));
        boolean useAll = refs == null || refs.isEmpty();
        List<Map<String, Object>> rows = library(cid, "performance", useAll ? null : refs);
        if (useAll && !rows.isEmpty()) {
            Map<String, Object> proj = asMap(ctx.get("project"));
            String query = str(proj.get("name")) + " " + str(proj.get("category"));
            List<String> docs = new ArrayList<>();
            for (Map<String, Object> r : rows) {
                docs.add(str(r.get("name")) + " " + str(r.get("tags")) + " " + str(r.get("content")));
            }
            BM25 bm = new BM25(docs);
            List<Integer> ranked = new ArrayList<>();
            for (BM25.Hit h : bm.top(query, 8, 0.0)) ranked.add(h.index());
            if (ranked.isEmpty()) {
                for (int i = 0; i < rows.size(); i++) ranked.add(i);
            }
            List<Map<String, Object>> selected = new ArrayList<>();
            for (int idx : ranked) selected.add(rows.get(idx));
            if (selected.size() > 8) selected = new ArrayList<>(selected.subList(0, 8));
            rows = selected;
        }
        List<String> lines = new ArrayList<>(List.of(
                "以下业绩均引用自企业业绩库，附合同关键页、中标通知书或验收证明扫描件。", ""));
        if (rows.isEmpty()) {
            lines.add(ph("类似项目业绩（业绩库为空，请先在资料库录入真实业绩）"));
            return new ContentRefs(String.join("\n", lines), new ArrayList<>());
        }
        lines.add("| 序号 | 项目名称 | 采购人/客户 | 合同金额（万元） | 签订日期 | 项目内容 |");
        int i = 1;
        for (Map<String, Object> r : rows) {
            Map<String, Object> d = Json.parseMap(text(r.get("data_json")));
            Object amt = d.get("amount_wan");
            String amtStr = !(amt == null || (amt instanceof String as && as.isEmpty())) ? String.valueOf(amt) : "—";
            String scopeRaw = truthy(r.get("content")) ? str(r.get("content"))
                    : (truthy(d.get("scope")) ? str(d.get("scope")) : "");
            String scope = trunc(scopeRaw, 60);
            if (scope.isEmpty()) scope = "—";
            lines.add("| " + i + " | " + str(r.get("name")) + " | " + orDash(d.get("client")) + " | " + amtStr
                    + " | " + orDash(d.get("sign_date")) + " | " + scope + " |");
            i++;
        }
        lines.add("");
        for (Map<String, Object> r : rows) lines.addAll(imagesFor(r));
        List<Long> ids = new ArrayList<>();
        for (Map<String, Object> r : rows) ids.add(asLong(r.get("id")));
        return new ContentRefs(String.join("\n", lines), ids);
    }

    public ContentRefs personnelContent(Map<String, Object> ctx, List<Long> refs) {
        long cid = asLong(asMap(ctx.get("company")).get("id"));
        List<Map<String, Object>> all = library(cid, "personnel", (refs == null || refs.isEmpty()) ? null : refs);
        List<Map<String, Object>> rows = all.size() > 15 ? new ArrayList<>(all.subList(0, 15)) : all;
        List<String> lines = new ArrayList<>(List.of(
                "以下人员均引用自企业人员库，附身份证、职称/执业证书及近期社保缴纳证明。", ""));
        if (rows.isEmpty()) {
            lines.add(ph("拟派项目人员（人员库为空）"));
            return new ContentRefs(String.join("\n", lines), new ArrayList<>());
        }
        lines.add("| 序号 | 姓名 | 拟任岗位 | 职称/执业证书 | 证书编号 | 备注 |");
        int i = 1;
        for (Map<String, Object> r : rows) {
            Map<String, Object> d = Json.parseMap(text(r.get("data_json")));
            String note = truthy(d.get("occupied_by")) ? "在建项目：" + str(d.get("occupied_by")) : "";
            String position = truthy(d.get("position")) ? str(d.get("position")) : ph("岗位");
            String cert = truthy(d.get("certs")) ? str(d.get("certs"))
                    : (truthy(d.get("title")) ? str(d.get("title")) : "—");
            lines.add("| " + i + " | " + str(r.get("name")) + " | " + position + " | " + cert
                    + " | " + orDash(r.get("number")) + " | " + orDash(note) + " |");
            i++;
        }
        lines.add("");
        for (Map<String, Object> r : rows) lines.addAll(imagesFor(r));
        List<Long> ids = new ArrayList<>();
        for (Map<String, Object> r : rows) ids.add(asLong(r.get("id")));
        return new ContentRefs(String.join("\n", lines), ids);
    }

    public String priceContent(Map<String, Object> doc, Map<String, Object> ctx) {
        Map<String, Object> price = Json.parseMap(text(doc.get("price_json")));
        List<Map<String, Object>> items = new ArrayList<>();
        if (price.get("items") instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?>) items.add(asMap(o));
            }
        }
        Map<String, Object> p = asMap(ctx.get("project"));
        List<String> lines = new ArrayList<>();
        lines.add("项目名称：" + v(p.get("name"), "项目名称") + "　　项目编号：" + v(p.get("project_no"), "项目编号"));
        lines.add("");
        lines.add("| 序号 | 名称 | 品牌/规格型号 | 数量 | 单位 | 单价（元） | 小计（元） |");
        double total = 0.0;
        int i = 1;
        for (Map<String, Object> it : items) {
            double qty = toDoubleOrZero(it.get("qty"));
            double up = toDoubleOrZero(it.get("unit_price"));
            double sub = pyRound2(qty * up);
            total += sub;
            lines.add("| " + i + " | " + orDash(it.get("name")) + " | " + orDash(it.get("spec")) + " | "
                    + fmtG(qty) + " | " + orDash(it.get("unit")) + " | " + fmt2(up) + " | " + fmt2(sub) + " |");
            i++;
        }
        if (items.isEmpty()) {
            lines.add("| 1 | " + ph("报价明细，在「报价」里填写") + " |  |  |  |  |  |");
        }
        total = pyRound2(total);
        lines.add("");
        if (!items.isEmpty()) {
            lines.add("投标总价（小写）：￥" + fmt2(total) + " 元");
            lines.add("投标总价（大写）：人民币" + numberToCnUpper(total));
        } else {
            lines.add("投标总价（小写）：" + ph("金额"));
            lines.add("投标总价（大写）：" + ph("大写金额"));
        }
        for (String[] pair : new String[][]{{"delivery", "交货期/服务期"}, {"warranty", "质保期"}, {"tax_note", "报价说明"}}) {
            Object val = price.get(pair[0]);
            if (truthy(val)) lines.add(pair[1] + "：" + String.valueOf(val));
        }
        lines.add("\n投标人名称（盖单位公章）：" + v(asMap(ctx.get("company")).get("name"), "投标人名称")
                + "\n\n法定代表人或授权代表（签字）：________________");
        return String.join("\n", lines);
    }

    public String deviationContent(Map<String, Object> ctx) {
        Map<String, Object> a = asMap(ctx.get("analysis"));
        List<String> rows = new ArrayList<>();
        if (a.get("starred") instanceof List<?> starred) {
            for (Object o : starred) {
                if (o instanceof Map<?, ?> m) rows.add(str(asMap(o).get("text")));
                if (rows.size() >= 30) break;
            }
        }
        if (rows.isEmpty()) {
            if (a.get("reject_clauses") instanceof List<?> clauses) {
                for (Object o : clauses) {
                    if (o instanceof Map<?, ?> m) {
                        Map<String, Object> rm = asMap(o);
                        if (truthy(rm.get("starred"))) rows.add(str(rm.get("text")));
                    }
                    if (rows.size() >= 30) break;
                }
            }
        }
        List<String> lines = new ArrayList<>(List.of(
                "说明：逐条响应招标文件的技术要求，★号条款必须完全满足，不允许负偏离。", "",
                "| 序号 | 招标文件要求 | 投标响应 | 偏离情况 | 说明 |"));
        if (!rows.isEmpty()) {
            int i = 1;
            for (String r : rows) {
                lines.add("| " + i + " | " + trunc(r, 200) + " | " + ph("响应内容") + " | "
                        + ph("无偏离/正偏离/负偏离") + " |  |");
                i++;
            }
        } else {
            lines.add("| 1 | " + ph("按招标文件技术要求逐条填写") + " |  |  |  |");
        }
        return String.join("\n", lines);
    }

    // ---------------------------------------------------------------- 技术章节

    private List<Map<String, Object>> retrieveSolutions(long companyId, String query, int k) {
        List<Map<String, Object>> rows = db.q(
                "SELECT id, name, content, category FROM library_items WHERE company_id = ? AND category IN ('solution','history_bid') AND content != ''",
                companyId);
        List<Map<String, Object>> chunks = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            for (String ch : chunkText(str(r.get("content")), 700)) {
                Map<String, Object> c = new LinkedHashMap<>();
                c.put("item_id", r.get("id"));
                c.put("title", r.get("name"));
                c.put("text", ch);
                chunks.add(c);
            }
        }
        if (chunks.isEmpty()) return new ArrayList<>();
        List<String> docs = new ArrayList<>();
        for (Map<String, Object> c : chunks) docs.add(str(c.get("title")) + "\n" + str(c.get("text")));
        BM25 bm = new BM25(docs);
        List<Map<String, Object>> out = new ArrayList<>();
        for (BM25.Hit h : bm.top(query, k, 0.5)) {
            Map<String, Object> m = new LinkedHashMap<>(chunks.get(h.index()));
            m.put("score", pyRound2(h.score()));
            out.add(m);
        }
        return out;
    }

    private List<String> tenderExcerpts(String text, String query, int k) {
        if (text == null || text.isEmpty()) return new ArrayList<>();
        List<String> chunks = chunkText(text, 900);
        if (chunks.isEmpty()) return new ArrayList<>();
        BM25 bm = new BM25(chunks);
        List<String> out = new ArrayList<>();
        for (BM25.Hit h : bm.top(query, k, 0.3)) out.add(chunks.get(h.index()));
        return out;
    }

    private String facts(Map<String, Object> ctx) {
        Map<String, Object> p = asMap(ctx.get("project"));
        Map<String, Object> n = ctx.get("notice") instanceof Map<?, ?> ? asMap(ctx.get("notice")) : new LinkedHashMap<>();
        Map<String, Object> a = asMap(ctx.get("analysis"));
        Map<String, Object> ki = a.get("key_info") instanceof Map<?, ?> ? asMap(a.get("key_info")) : new LinkedHashMap<>();
        List<String> lines = new ArrayList<>();
        lines.add("项目名称：" + str(p.get("name")));
        lines.add("项目编号：" + orDefault(p.get("project_no"), "未知"));
        lines.add("采购人：" + orDefault(p.get("purchaser"), "未知"));
        lines.add("地区：" + orDefault(p.get("region"), "未知"));
        String category = truthy(p.get("category")) ? str(p.get("category"))
                : (truthy(n.get("category")) ? str(n.get("category")) : "未知");
        lines.add("品目：" + category);
        String budget = fmtAmount(p.get("budget"));
        lines.add("预算/最高限价：" + (budget.isEmpty() ? "未知" : budget));
        lines.add("投标截止：" + orDefault(p.get("deadline"), "未知"));
        if (truthy(ki.get("validity"))) lines.add("投标有效期：" + str(ki.get("validity")));
        if (truthy(a.get("summary"))) lines.add("项目概要：" + str(a.get("summary")));
        return String.join("\n", lines);
    }

    private static String fmtAmount(Object yuanObj) {
        if (yuanObj == null) return "";
        double yuan = toDouble(yuanObj);
        if (Math.abs(yuan) >= 1e4) return fmt2(yuan / 1e4) + " 万元";
        return fmt2(yuan) + " 元";
    }

    private GenTechResult generateTech(Map<String, Object> section, Map<String, Object> ctx, boolean useAi, String extra) {
        String title = str(section.get("title"));
        String requirement = str(section.get("requirement"));
        String query = title + " " + requirement;
        long companyId = asLong(asMap(ctx.get("company")).get("id"));
        List<Map<String, Object>> sols = retrieveSolutions(companyId, query, 5);
        List<String> excerpts = tenderExcerpts(tenderText(ctx), query, 4);
        List<Map<String, Object>> refs = new ArrayList<>();
        for (Map<String, Object> s : sols) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("type", "solution");
            r.put("item_id", s.get("item_id"));
            r.put("title", s.get("title"));
            r.put("score", s.get("score"));
            refs.add(r);
        }
        if (useAi && llm.enabled()) {
            StringBuilder prompt = new StringBuilder();
            prompt.append("【本章标题】").append(title).append("\n");
            prompt.append("【本章评分要求/编写要求】\n")
                    .append(truthy(requirement) ? requirement : "（无，按标题撰写）").append("\n\n");
            prompt.append("【项目事实】\n").append(facts(ctx)).append("\n\n");
            prompt.append("【招标文件相关原文】\n")
                    .append(!excerpts.isEmpty() ? String.join("\n---\n", excerpts) : "（未上传招标文件或无相关内容）")
                    .append("\n\n");
            prompt.append("【企业方案素材（只借鉴写法，不照搬其中的项目数据）】\n");
            if (!sols.isEmpty()) {
                List<String> parts = new ArrayList<>();
                for (Map<String, Object> s : sols) {
                    parts.add("◆ " + str(s.get("title")) + "\n" + str(s.get("text")));
                }
                prompt.append(String.join("\n---\n", parts));
            } else {
                prompt.append("（资料库没有相关素材）");
            }
            prompt.append("\n\n");
            if (truthy(extra)) prompt.append("【本次特别要求】").append(extra).append("\n\n");
            prompt.append("【篇幅】1200~2500 字，结构清晰，多用小标题和表格，便于评委查找得分点。");
            String text = llm.chat(prompt.toString(), WRITER_SYSTEM, "write_tech", 4096, 0.5, 2);
            return new GenTechResult(sanitizeAiText(text, ctx), refs, true);
        }
        List<String> lines = new ArrayList<>();
        if (truthy(section.get("requirement"))) {
            lines.add("# 评分要求");
            lines.add(requirement);
            lines.add("");
        }
        lines.add("# 响应方案");
        lines.add(ph("结合本项目实际情况，逐条响应上述评分要求"));
        lines.add("");
        if (!sols.isEmpty()) {
            lines.add("# 可参考的企业方案素材（请改写后使用，删除不适用内容）");
            int limit = Math.min(3, sols.size());
            for (int i = 0; i < limit; i++) {
                Map<String, Object> s = sols.get(i);
                lines.add("## 素材：" + str(s.get("title")));
                lines.add(demoteHeadings(str(s.get("text"))));
                lines.add("");
            }
        }
        if (!excerpts.isEmpty()) {
            lines.add("# 招标文件相关原文（供对照，定稿前删除本节）");
            int limit = Math.min(2, excerpts.size());
            for (int i = 0; i < limit; i++) {
                String e = excerpts.get(i).replace("\n", " ");
                lines.add("> " + trunc(e, 600));
                lines.add("");
            }
        }
        return new GenTechResult(String.join("\n", lines).strip(), refs, false);
    }

    private static String demoteHeadings(String text) {
        Matcher m = HEADING_RE.matcher(text == null ? "" : text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String rep = "#".repeat(m.group(1).length() + 2) + " ";
            m.appendReplacement(sb, Matcher.quoteReplacement(rep));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    public String sanitizeAiText(String text, Map<String, Object> ctx) {
        String t = (text == null ? "" : text).strip();
        t = FENCE_RE.matcher(t).replaceAll("");
        t = GREETING_RE.matcher(t).replaceFirst("");
        Map<String, Object> company = asMap(ctx.get("company"));
        String own = str(company.get("name"));
        long cid = asLong(company.get("id"));
        List<Map<String, Object>> others = db.q("SELECT name FROM companies WHERE id != ?", cid);
        for (Map<String, Object> row : others) {
            String o = str(row.get("name"));
            if (!o.isEmpty() && !o.equals(own) && t.contains(o)) {
                t = t.replace(o, ph("核实：此处出现了其他主体名称"));
            }
        }
        return t;
    }

    public String rewriteSection(long sectionId, String instruction, Long userId) {
        Map<String, Object> sec = db.get("bid_sections", sectionId);
        if (sec == null) throw ApiException.notFound("章节不存在");
        Map<String, Object> doc = db.get("bid_docs", asLong(sec.get("doc_id")));
        if (doc == null) throw ApiException.notFound("标书不存在");
        Map<String, Object> ctx = projectContext(asLong(doc.get("project_id")));
        String instr = instruction == null ? "" : REWRITE_PRESETS.getOrDefault(instruction, instruction);
        String req = truthy(sec.get("requirement")) ? str(sec.get("requirement")) : "无";
        String prompt = "【改写要求】" + instr + "\n\n"
                + "【本章标题】" + str(sec.get("title")) + "\n【本章评分要求】" + req + "\n\n"
                + "【项目事实】\n" + facts(ctx) + "\n\n【原文】\n" + str(sec.get("content"));
        String text = llm.chat(prompt, WRITER_SYSTEM, "rewrite", 4096, 0.4, 2);
        text = sanitizeAiText(text, ctx);
        saveSection(sectionId, text, userId, "AI改写：" + trunc(instr, 20), true, null);
        return text;
    }

    // ---------------------------------------------------------------- 生成与保存

    public void saveSection(long sectionId, String content, Long userId, String note, Boolean ai,
                            List<Map<String, Object>> refs) {
        Map<String, Object> sec = db.get("bid_sections", sectionId);
        if (sec == null) throw ApiException.notFound("章节不存在");
        String oldContent = str(sec.get("content"));
        if (!oldContent.strip().isEmpty() && !oldContent.equals(content)) {
            Map<String, Object> version = new LinkedHashMap<>();
            version.put("section_id", sectionId);
            version.put("content", sec.get("content"));
            version.put("note", truthy(note) ? note : "修改前版本");
            version.put("user_id", userId);
            version.put("created_at", Time.nowStr());
            db.insert("section_versions", version);
        }
        Map<String, Object> upd = new LinkedHashMap<>();
        upd.put("content", content);
        upd.put("updated_by", userId);
        upd.put("updated_at", Time.nowStr());
        if (ai != null) {
            upd.put("ai_generated", ai ? 1 : 0);
            upd.put("reviewed", 0);
        }
        if (refs != null) {
            upd.put("refs_json", Json.encode(refs));
        }
        db.update("bid_sections", sectionId, upd);
        Map<String, Object> docUpd = new LinkedHashMap<>();
        docUpd.put("updated_at", Time.nowStr());
        db.update("bid_docs", asLong(sec.get("doc_id")), docUpd);
    }

    private static List<Map<String, Object>> libraryRefs(List<Long> ids) {
        List<Map<String, Object>> refs = new ArrayList<>();
        for (Long id : ids) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", "library");
            m.put("item_id", id);
            refs.add(m);
        }
        return refs;
    }

    public Map<String, Object> generateSection(long sectionId, Long userId, boolean useAi, String extra) {
        Map<String, Object> sec = db.get("bid_sections", sectionId);
        if (sec == null) throw ApiException.notFound("章节不存在");
        Map<String, Object> doc = db.get("bid_docs", asLong(sec.get("doc_id")));
        if (doc == null) throw ApiException.notFound("标书不存在");
        Map<String, Object> ctx = projectContext(asLong(doc.get("project_id")));
        List<Long> refsIn = new ArrayList<>();
        Object parsed = Json.parse(text(sec.get("refs_json")), List.of());
        if (parsed instanceof List<?> list) {
            for (Object r : list) {
                if (r instanceof Map<?, ?> rm) {
                    Object iid = rm.get("item_id");
                    if (truthy(iid)) refsIn.add(asLong(iid));
                }
            }
        }
        String kind = str(sec.get("kind"));
        boolean aiUsed = false;
        List<Map<String, Object>> refs = new ArrayList<>();
        String content;
        switch (kind) {
            case "form":
                content = formContent(str(sec.get("form_key")), ctx, doc);
                break;
            case "price":
                content = priceContent(doc, ctx);
                break;
            case "qualification": {
                ContentRefs r = qualificationContent(ctx, refsIn.isEmpty() ? null : refsIn);
                content = r.content();
                refs = libraryRefs(r.ids());
                break;
            }
            case "performance": {
                ContentRefs r = performanceContent(ctx, refsIn.isEmpty() ? null : refsIn);
                content = r.content();
                refs = libraryRefs(r.ids());
                break;
            }
            case "personnel": {
                ContentRefs r = personnelContent(ctx, refsIn.isEmpty() ? null : refsIn);
                content = r.content();
                refs = libraryRefs(r.ids());
                break;
            }
            case "deviation":
                content = deviationContent(ctx);
                break;
            case "tech": {
                GenTechResult r = generateTech(sec, ctx, useAi, extra == null ? "" : extra);
                content = r.content();
                refs = r.refs();
                aiUsed = r.aiUsed();
                break;
            }
            default:
                content = str(sec.get("content"));
                break;
        }
        saveSection(sectionId, content, userId, "重新生成", aiUsed, refs);
        return db.get("bid_sections", sectionId);
    }

    public Map<String, Object> updatePrice(long docId, Map<String, Object> price, Long userId) {
        Map<String, Object> src = price == null ? new LinkedHashMap<>() : price;
        List<Map<String, Object>> items = new ArrayList<>();
        double total = 0.0;
        if (src.get("items") instanceof List<?> list) {
            for (Object itObj : list) {
                Map<String, Object> it = new LinkedHashMap<>(asMap(itObj));
                double qty = toDoubleOrZero(it.get("qty"));
                double up = toDoubleOrZero(it.get("unit_price"));
                double sub = pyRound2(qty * up);
                total += sub;
                it.put("qty", qty);
                it.put("unit_price", up);
                it.put("total", sub);
                items.add(it);
            }
        }
        Map<String, Object> data = new LinkedHashMap<>(src);
        data.put("items", items);
        data.put("total", pyRound2(total));
        data.put("updated_at", Time.nowStr());
        Map<String, Object> docUpd = new LinkedHashMap<>();
        docUpd.put("price_json", Json.encode(data));
        docUpd.put("updated_at", Time.nowStr());
        db.update("bid_docs", docId, docUpd);
        Map<String, Object> doc = db.get("bid_docs", docId);
        if (doc == null) throw ApiException.notFound("标书不存在");
        Map<String, Object> ctx = projectContext(asLong(doc.get("project_id")));
        List<Map<String, Object>> secs = db.q(
                "SELECT * FROM bid_sections WHERE doc_id = ? AND (kind = 'price' OR form_key = 'bid_letter')", docId);
        for (Map<String, Object> s : secs) {
            generateSection(asLong(s.get("id")), userId, false, "");
        }
        Map<String, Object> projUpd = new LinkedHashMap<>();
        double totalVal = ((Number) data.get("total")).doubleValue();
        projUpd.put("bid_amount", totalVal == 0.0 ? null : totalVal);
        projUpd.put("updated_at", Time.nowStr());
        db.update("projects", asLong(asMap(ctx.get("project")).get("id")), projUpd);
        return data;
    }

    public Map<String, Object> docFull(long docId) {
        Map<String, Object> doc = db.get("bid_docs", docId);
        if (doc == null) throw ApiException.notFound("标书不存在");
        List<Map<String, Object>> secs = db.q("SELECT * FROM bid_sections WHERE doc_id = ? ORDER BY order_no", docId);
        for (Map<String, Object> sec : secs) {
            Object refsRaw = sec.remove("refs_json");
            sec.put("refs", Json.parse(text(refsRaw), List.of()));
            String content = str(sec.get("content"));
            int count = 0;
            int idx = 0;
            String token = "【待补充";
            while ((idx = content.indexOf(token, idx)) >= 0) {
                count++;
                idx += token.length();
            }
            sec.put("placeholders", count);
            sec.put("chars", countNonWhitespace(content));
        }
        Object priceRaw = doc.remove("price_json");
        doc.put("price", Json.parse(text(priceRaw), new LinkedHashMap<>()));
        doc.put("sections", secs);
        return doc;
    }

    private static int countNonWhitespace(String s) {
        if (s == null) return 0;
        int count = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            boolean ws = Character.isWhitespace(cp) || Character.isSpaceChar(cp) || cp == 0x0085;
            if (!ws) count++;
        }
        return count;
    }

    public static String dateTodayCn() {
        String t = Time.today();
        return t.substring(0, 4) + "年" + Integer.parseInt(t.substring(5, 7)) + "月"
                + Integer.parseInt(t.substring(8, 10)) + "日";
    }

    public static double tokensOverlap(String a, String b) {
        Set<String> ta = new HashSet<>(tokenize(a, false));
        Set<String> tb = new HashSet<>(tokenize(b, false));
        if (ta.isEmpty() || tb.isEmpty()) return 0.0;
        Set<String> inter = new HashSet<>(ta);
        inter.retainAll(tb);
        Set<String> union = new HashSet<>(ta);
        union.addAll(tb);
        return (double) inter.size() / union.size();
    }

    // ---------------------------------------------------------------- 金额大写

    public static String numberToCnUpper(Double amount) {
        if (amount == null) return "";
        if (amount < 0) return "负" + numberToCnUpper(-amount);
        long fenTotal = (long) Math.rint(amount * 100.0);
        long integer = fenTotal / 100;
        int frac = (int) (fenTotal % 100);
        int jiao = frac / 10;
        int fen = frac % 10;
        String intStr;
        if (integer == 0) {
            intStr = "";
        } else {
            String s = Long.toString(integer);
            StringBuilder out = new StringBuilder();
            boolean zeroFlag = false;
            for (int i = 0; i < s.length(); i++) {
                int pos = s.length() - i - 1;
                int d = s.charAt(i) - '0';
                int unitPos = pos % 4;
                int bigPos = pos / 4;
                if (d == 0) {
                    zeroFlag = true;
                } else {
                    if (zeroFlag) {
                        out.append("零");
                        zeroFlag = false;
                    }
                    out.append(DIGITS.charAt(d)).append(UNITS[unitPos]);
                }
                if (unitPos == 0 && bigPos > 0) {
                    String group = s.substring(Math.max(0, i - 3), i + 1);
                    if (Long.parseLong(group) != 0) out.append(BIG[bigPos]);
                }
            }
            intStr = out + "元";
        }
        if (jiao == 0 && fen == 0) {
            return (intStr.isEmpty() ? "零元" : intStr) + "整";
        }
        StringBuilder sb = new StringBuilder(intStr);
        if (jiao != 0) sb.append(DIGITS.charAt(jiao)).append("角");
        else if (integer != 0) sb.append("零");
        if (fen != 0) sb.append(DIGITS.charAt(fen)).append("分");
        return sb.toString();
    }

    // ---------------------------------------------------------------- 文本工具（本地自包含，对应 textutil.py）

    public static List<String> tokenize(String text, boolean keepStop) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        List<String> words = JIEBA.sentenceProcess(text);
        if (words == null) return out;
        for (String raw : words) {
            if (raw == null) continue;
            String w = raw.strip().toLowerCase(Locale.ROOT);
            if (w.isEmpty()) continue;
            if (PUNCT_ALL.matcher(w).matches()) continue;
            if (w.codePointCount(0, w.length()) == 1 && !Character.isLetterOrDigit(w.codePointAt(0))) continue;
            if (!keepStop && STOP.contains(w)) continue;
            out.add(w);
        }
        return out;
    }

    public static List<String> chunkText(String text, int maxChars) {
        String src = text == null ? "" : text;
        List<String> paras = new ArrayList<>();
        for (String p : PARA_SPLIT.split(src)) {
            String ps = p.strip();
            if (!ps.isEmpty()) paras.add(ps);
        }
        List<String> out = new ArrayList<>();
        String buf = "";
        for (String p : paras) {
            if (p.length() > maxChars) {
                if (!buf.isEmpty()) {
                    out.add(buf);
                    buf = "";
                }
                String[] sents = SENT_SPLIT.split(p, -1);
                StringBuilder cur = new StringBuilder();
                for (String s : sents) {
                    if (cur.length() + s.length() > maxChars && cur.length() > 0) {
                        out.add(cur.toString());
                        cur.setLength(0);
                    }
                    cur.append(s);
                }
                if (cur.length() > 0) out.add(cur.toString());
                continue;
            }
            if (buf.length() + p.length() + 1 > maxChars && !buf.isEmpty()) {
                out.add(buf);
                buf = "";
            }
            buf = (buf + "\n" + p).strip();
        }
        if (!buf.isEmpty()) out.add(buf);
        return out;
    }

    private static final class BM25 {
        final List<List<String>> toks = new ArrayList<>();
        final List<Map<String, Integer>> tf = new ArrayList<>();
        final Map<String, Double> idf = new HashMap<>();
        final double k1;
        final double b;
        final double avgdl;

        record Hit(int index, double score) {}

        BM25(List<String> docs) {
            this(docs, 1.5, 0.75);
        }

        BM25(List<String> docs, double k1, double b) {
            this.k1 = k1;
            this.b = b;
            int total = 0;
            Map<String, Integer> df = new HashMap<>();
            for (String d : docs) {
                List<String> t = tokenize(d, false);
                toks.add(t);
                total += t.size();
                Map<String, Integer> counts = new HashMap<>();
                for (String w : t) counts.merge(w, 1, Integer::sum);
                tf.add(counts);
                for (String w : counts.keySet()) df.merge(w, 1, Integer::sum);
            }
            avgdl = toks.isEmpty() ? 0.0 : (double) total / toks.size();
            int n = toks.size();
            for (Map.Entry<String, Integer> e : df.entrySet()) {
                idf.put(e.getKey(), Math.log(1 + (n - e.getValue() + 0.5) / (e.getValue() + 0.5)));
            }
        }

        List<Double> scores(String query) {
            List<String> qt = tokenize(query, false);
            List<Double> out = new ArrayList<>();
            for (int i = 0; i < tf.size(); i++) {
                Map<String, Integer> tfi = tf.get(i);
                int dl = toks.get(i).isEmpty() ? 1 : toks.get(i).size();
                double sc = 0.0;
                for (String w : qt) {
                    Integer fObj = tfi.get(w);
                    if (fObj == null) continue;
                    int f = fObj;
                    double idfW = idf.getOrDefault(w, 0.0);
                    sc += idfW * f * (k1 + 1) / (f + k1 * (1 - b + b * dl / (avgdl == 0.0 ? 1.0 : avgdl)));
                }
                out.add(sc);
            }
            return out;
        }

        List<Hit> top(String query, int k, double minScore) {
            List<Double> sc = scores(query);
            List<Integer> ranked = new ArrayList<>();
            for (int i = 0; i < sc.size(); i++) ranked.add(i);
            ranked.sort((a, b) -> Double.compare(sc.get(b), sc.get(a)));
            List<Hit> out = new ArrayList<>();
            int limit = Math.min(k, ranked.size());
            for (int i = 0; i < limit; i++) {
                int idx = ranked.get(i);
                double score = sc.get(idx);
                if (score >= minScore) out.add(new Hit(idx, score));
            }
            return out;
        }
    }
}
