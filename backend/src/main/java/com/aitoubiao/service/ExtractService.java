package com.aitoubiao.service;

import org.jsoup.nodes.Element;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 公告字段的规则提取（不依赖 AI）。
 *
 * 从公告正文（以及中国政府采购网的「公告概要」表）里抽：项目编号、预算/最高限价、投标截止、开标时间、
 * 获取文件截止、保证金、采购人、代理机构、地区、品目、联合体、是否专门面向中小企业、资格要求原文、
 * 中标人与中标金额。抽不到的字段留空，由人工补充或 AI 补全。
 */
@Service
public class ExtractService {

    private static final int U = Pattern.UNICODE_CHARACTER_CLASS;

    public static final Map<String, String> TYPE_LABELS = new LinkedHashMap<>();
    static {
        TYPE_LABELS.put("tender", "招标/采购公告");
        TYPE_LABELS.put("change", "更正/澄清");
        TYPE_LABELS.put("award", "中标/成交结果");
        TYPE_LABELS.put("fail", "废标/流标/终止");
        TYPE_LABELS.put("intention", "采购意向");
        TYPE_LABELS.put("other", "其他");
    }

    private static final List<String> TENDER_WORDS = List.of(
            "公开招标", "邀请招标", "竞争性磋商", "竞争性谈判", "询价", "单一来源", "资格预审",
            "招标公告", "采购公告", "比选", "遴选", "谈判公告", "磋商公告", "询比");

    private static final Pattern FAIL_RE = Pattern.compile(
            "废标|流标|终止公告|失败公告|暂停公告|结果（废标）|结果\\(废标\\)", U);
    private static final Pattern CHANGE_RE = Pattern.compile(
            "更正|澄清|变更|延期|补充公告|答疑|暂停", U);
    private static final Pattern AWARD_RE = Pattern.compile(
            "中标|成交|结果公告|候选人|结果公示|中选", U);
    private static final Pattern TENDER_RE = Pattern.compile(
            "招标|采购.*公告|谈判|磋商|询价", U);

    private static final Pattern NAME_SPLIT = Pattern.compile(
            "\\s{2,}|地\\s*址|联系|电\\s*话|[，,；;]", U);
    private static final String NAME_TRIM = " 　:：。";

    private static final Pattern CN_DT = Pattern.compile(
            "(\\d{4})\\s*[年/.-]\\s*(\\d{1,2})\\s*[月/.-]\\s*(\\d{1,2})\\s*日?"
                    + "(?:\\s*[（(]?[^0-9:：点时）)]{0,6}[）)]?)?"
                    + "(?:\\s*(\\d{1,2})\\s*[:：时点]\\s*(\\d{1,2})?\\s*分?(?:\\s*[:：]\\s*(\\d{1,2}))?)?", U);
    private static final DateTimeFormatter DT_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private static final Pattern AMOUNT = Pattern.compile(
            "([￥¥]?\\s*(\\d{1,3}(?:,\\d{3})+(?:\\.\\d+)?|\\d+(?:\\.\\d+)?)\\s*(亿元|亿|万元|万|元)?)", U);
    private static final Pattern UPPER_AMOUNT = Pattern.compile(
            "[零壹贰叁肆伍陆柒捌玖拾佰仟万亿圆元角分整]{2,}", U);
    private static final Pattern JIAO_RE = Pattern.compile("([零壹贰叁肆伍陆柒捌玖])角");
    private static final Pattern FEN_RE = Pattern.compile("([零壹贰叁肆伍陆柒捌玖])分");

    private static final Map<Character, Integer> CN_DIGITS = new HashMap<>();
    private static final Map<Character, Integer> CN_SMALL = new HashMap<>();
    private static final Map<Character, Double> CN_BIG = new HashMap<>();
    static {
        String digits = "零壹贰叁肆伍陆柒捌玖";
        for (int i = 0; i < digits.length(); i++) CN_DIGITS.put(digits.charAt(i), i);
        CN_DIGITS.put('两', 2);
        CN_DIGITS.put('〇', 0);
        CN_SMALL.put('拾', 10);
        CN_SMALL.put('佰', 100);
        CN_SMALL.put('仟', 1000);
        CN_BIG.put('万', 10000.0);
        CN_BIG.put('亿', 100000000.0);
    }

    private static final Pattern WS = Pattern.compile("\\s+", U);

    // ---------------------------------------------------------------- 公告类型

    public String classifyNotice(String title) {
        return classifyNotice(title, "");
    }

    /**
     * 对应 Python extract.classify_notice(title, label="")。
     */
    public String classifyNotice(String title, String label) {
        String t = (title == null ? "" : title) + " " + (label == null ? "" : label);
        if (t.contains("采购意向") || t.contains("意向公开")) {
            return "intention";
        }
        if (FAIL_RE.matcher(t).find()) {
            return "fail";
        }
        if (CHANGE_RE.matcher(t).find()) {
            return "change";
        }
        if (AWARD_RE.matcher(t).find()) {
            return "award";
        }
        for (String w : TENDER_WORDS) {
            if (t.contains(w)) return "tender";
        }
        if (TENDER_RE.matcher(t).find()) {
            return "tender";
        }
        return "other";
    }

    // ---------------------------------------------------------------- 工具

    /**
     * 取「标签：内容」中的内容（到行尾）。对应 Python extract._after。
     */
    private String after(String labelPat, String text, int maxLen) {
        if (text == null || text.isEmpty()) return "";
        Pattern p = Pattern.compile("(?:" + labelPat + ")\\s*[:：]\\s*([^\\n]{1," + maxLen + "})", U);
        Matcher m = p.matcher(text);
        return m.find() ? m.group(1).strip() : "";
    }

    private static String stripChars(String s, String chars) {
        if (s == null) return "";
        int start = 0;
        int end = s.length();
        while (start < end && chars.indexOf(s.charAt(start)) >= 0) start++;
        while (end > start && chars.indexOf(s.charAt(end - 1)) >= 0) end--;
        return s.substring(start, end);
    }

    private String cleanName(String v) {
        if (v == null) return "";
        Matcher m = NAME_SPLIT.matcher(v);
        String first = m.find() ? v.substring(0, m.start()) : v;
        return stripChars(first, NAME_TRIM);
    }

    private String section(String text, String startPat, String endPat, int maxLen) {
        if (text == null) text = "";
        Matcher m = Pattern.compile(startPat, U).matcher(text);
        if (!m.find()) return "";
        String rest = text.substring(m.end());
        Matcher e = Pattern.compile(endPat, U).matcher(rest);
        String seg;
        if (e.find()) {
            seg = rest.substring(0, e.start());
        } else {
            seg = rest.substring(0, Math.min(maxLen, rest.length()));
        }
        seg = seg.strip();
        return seg.length() > maxLen ? seg.substring(0, maxLen) : seg;
    }

    private static String splitFirst(String s, String regex) {
        Matcher m = Pattern.compile(regex, U).matcher(s);
        return m.find() ? s.substring(0, m.start()) : s;
    }

    // ---------------------------------------------------------------- 主函数

    public Map<String, Object> extractFields(String text) {
        return extractFields(text, null);
    }

    /**
     * 返回字段字典；table 是「公告概要」表格的 {标签: 值}。对应 Python extract.extract_fields。
     */
    public Map<String, Object> extractFields(String text, Map<String, Object> table) {
        if (table == null) table = new LinkedHashMap<>();
        String t = text == null ? "" : text;
        Map<String, Object> out = new LinkedHashMap<>();

        // 项目编号
        String pn = after("项目编号|招标编号|采购编号|项目代码|采购项目编号|招标项目编号|标段编号", t, 80);
        if (!pn.isEmpty()) {
            pn = splitFirst(stripChars(pn, "（(【["), "[\\s　）)，,；;]");
            out.put("project_no", stripChars(pn, "。"));
        }

        // 项目名称
        String name = tableString(table, "采购项目名称");
        if (name.isEmpty()) {
            name = after("项目名称|采购项目名称|招标项目名称", t, 150);
        }
        if (!name.isEmpty()) {
            out.put("project_name", stripChars(oneLine(name), "。"));
        }

        // 预算/最高限价
        String budgetSrc = tableString(table, "预算金额");
        if (budgetSrc.isEmpty()) {
            budgetSrc = after("预算金额|采购预算|项目预算|最高限价|招标控制价|最高投标限价|控制价|采购预算金额", t, 80);
        }
        Double b = budgetSrc.isEmpty() ? null : parseAmountCn(budgetSrc);
        if (b != null && b != 0.0) {
            out.put("budget", b);
        }

        // 截止时间（优先正文的精确时间）
        String dlSrc = after("提交投标文件截止时间|投标截止时间|递交投标文件截止时间|响应文件提交截止时间|提交响应文件截止时间|"
                + "首次响应文件提交截止时间|投标文件递交截止时间|递交响应文件截止时间|报价截止时间|截止时间", t, 80);
        String dl = parseDateTimeCn(dlSrc);
        if (dl.isEmpty()) {
            Matcher m = Pattern.compile("于\\s*(\\d{4}年\\d{1,2}月\\d{1,2}日[^前]{0,20})前递交", U).matcher(t);
            if (m.find()) {
                dl = parseDateTimeCn(m.group(1));
            }
        }
        if (!dl.isEmpty()) {
            out.put("deadline", dl);
        }

        String otSrc = tableString(table, "开标时间");
        if (otSrc.isEmpty()) {
            otSrc = after("开标时间|开启时间|开标日期", t, 80);
        }
        String ot = parseDateTimeCn(otSrc);
        if (!ot.isEmpty()) {
            out.put("open_time", ot);
        }
        if (!truthy(out.get("deadline")) && !ot.isEmpty()) {
            out.put("deadline", ot);
        }

        // 获取招标文件截止
        String getSrc = tableString(table, "获取招标文件时间");
        if (getSrc.isEmpty()) {
            getSrc = section(t, "获取(?:招标|采购|磋商|谈判|询价)?文件", "\\n[一二三四五六七八九十]+、|\\n地点", 300);
        }
        List<String> dates = findAllDates(getSrc);
        if (dates.size() >= 2) {
            out.put("doc_get_end", dates.get(1));
        } else if (dates.size() == 1 && !getSrc.contains("至")) {
            out.put("doc_get_end", dates.get(0));
        }

        // 保证金
        String bond = after("投标保证金|保证金金额|磋商保证金|响应保证金|保证金", t, 100);
        if (!bond.isEmpty()) {
            out.put("bond_text", bond.length() > 100 ? bond.substring(0, 100) : bond);
        }

        // 采购人 / 代理机构
        String purchaser = tableString(table, "采购单位");
        if (purchaser.isEmpty()) {
            String sec = section(t, "采购人信息", "\\n\\s*2[\\.．、]|代理机构信息", 300);
            purchaser = !sec.isEmpty() ? cleanName(after("名\\s*称", sec, 60)) : "";
        }
        if (purchaser.isEmpty()) {
            purchaser = cleanName(after("采购人|采购单位|招标人|建设单位", t, 60));
        }
        if (!purchaser.isEmpty()) {
            out.put("purchaser", purchaser);
        }

        String agency = tableString(table, "代理机构名称");
        if (agency.isEmpty()) {
            String sec = section(t, "采购代理机构信息|代理机构信息", "\\n\\s*3[\\.．、]|项目联系方式", 300);
            agency = !sec.isEmpty() ? cleanName(after("名\\s*称", sec, 60)) : "";
        }
        if (agency.isEmpty()) {
            agency = cleanName(after("采购代理机构|招标代理机构|代理机构", t, 60));
        }
        if (!agency.isEmpty()) {
            out.put("agency", agency);
        }

        Object region = table.get("行政区域");
        if (truthy(region)) {
            out.put("region", region);
        }
        Object cat = table.get("品目");
        if (truthy(cat)) {
            out.put("category", cat);
        }

        // 联合体
        Matcher jv = Pattern.compile(
                "\\(\\s*(不接受|接受)\\s*\\)\\s*联合体|（\\s*(不接受|接受)\\s*）\\s*联合体|(不接受|接受)联合体", U)
                .matcher(t);
        if (jv.find()) {
            String val = null;
            for (int g = 1; g <= 3; g++) {
                String cand = jv.group(g);
                if (cand != null) {
                    val = cand;
                    break;
                }
            }
            if (val != null) out.put("joint_venture", val);
        }
        if (Pattern.compile("专门面向中小企业|专门面向小微企业|预留.*中小企业", U).matcher(t).find()) {
            out.put("sme_only", 1);
        }

        // 资格要求原文
        String q = section(
                t,
                "(?:申请人|投标人|供应商|响应人|竞买人)的?资格要求[:：]?|资格要求[:：]|投标人资格条件[:：]?",
                "\\n\\s*[三四五六七八九十]+、|获取(?:招标|采购|磋商|谈判|询价)?文件",
                2500);
        if (!q.isEmpty()) {
            out.put("qualification_text", q);
        }

        // 中标信息
        String amtSrc = tableString(table, "总中标金额");
        if (amtSrc.isEmpty()) {
            amtSrc = after("总中标金额|中标金额|成交金额|中标（成交）金额|中标价", t, 80);
        }
        if (!amtSrc.isEmpty()) {
            Double a = parseAmountCn(amtSrc);
            if (a != null && a != 0.0) {
                out.put("award_amount", a);
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- 中标供应商

    public List<Map<String, Object>> extractWinners(String text) {
        return extractWinners(text, (Element) null);
    }

    /**
     * 中标/成交供应商。优先用 ccgp 结构化表格单元格，其次用正文规则。
     * 对应 Python extract.extract_winners(text, soup=None)。
     */
    public List<Map<String, Object>> extractWinners(String text, Element soup) {
        List<Map<String, Object>> winners = new ArrayList<>();
        if (soup != null) {
            org.jsoup.select.Elements names = soup.select("td.code-winningSupplierName");
            org.jsoup.select.Elements prices = soup.select("td.code-summaryPrice");
            org.jsoup.select.Elements scores = soup.select("td.code-reviewTotalScore");
            for (int i = 0; i < names.size(); i++) {
                Map<String, Object> w = new LinkedHashMap<>();
                String nm = names.get(i).text().strip();
                w.put("name", nm);
                if (i < prices.size()) {
                    String amountText = prices.get(i).text().strip();
                    w.put("amount_text", amountText);
                    w.put("amount", parseAmountCn(amountText));
                }
                if (i < scores.size()) {
                    String scoreText = scores.get(i).text().strip();
                    try {
                        w.put("score", Double.parseDouble(scoreText));
                    } catch (NumberFormatException ignored) {
                        // pass
                    }
                }
                if (!nm.isEmpty()) {
                    winners.add(w);
                }
            }
        }
        if (!winners.isEmpty()) {
            return winners;
        }

        List<String> patterns = List.of(
                "中标（成交）供应商名称[:：]\\s*([^\\n]{2,60})",
                "中标供应商名称[:：]\\s*([^\\n]{2,60})",
                "成交供应商名称[:：]\\s*([^\\n]{2,60})",
                "中标人(?:名称)?[:：]\\s*([^\\n]{2,60})",
                "中标单位[:：]\\s*([^\\n]{2,60})",
                "成交人[:：]\\s*([^\\n]{2,60})",
                "供应商名称[:：]\\s*([^\\n]{2,60})");
        String t = text == null ? "" : text;
        for (String pat : patterns) {
            Matcher m = Pattern.compile(pat, U).matcher(t);
            while (m.find()) {
                String nm = cleanName(m.group(1));
                if (!nm.isEmpty() && nm.length() >= 4) {
                    boolean exists = false;
                    for (Map<String, Object> w : winners) {
                        if (nm.equals(w.get("name"))) {
                            exists = true;
                            break;
                        }
                    }
                    if (!exists) {
                        Map<String, Object> w = new LinkedHashMap<>();
                        w.put("name", nm);
                        winners.add(w);
                    }
                }
            }
            if (!winners.isEmpty()) {
                break;
            }
        }

        // ccgp 表格转文本后的形式：「1 | 公司名 | 地址 | 金额 | 得分」
        if (winners.isEmpty()) {
            Matcher m = Pattern.compile(
                    "\\n\\s*\\d+\\s*\\|\\s*([^|\\n]{4,60}(?:公司|集团|研究院|中心|厂|事务所|院|所|站))\\s*\\|", U)
                    .matcher(t);
            while (m.find()) {
                Map<String, Object> w = new LinkedHashMap<>();
                w.put("name", m.group(1).strip());
                winners.add(w);
            }
        }
        return winners.size() > 10 ? new ArrayList<>(winners.subList(0, 10)) : winners;
    }

    // ---------------------------------------------------------------- 公共文本工具

    private static boolean truthy(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        if (v instanceof Number n) return n.doubleValue() != 0.0;
        if (v instanceof CharSequence s) return s.length() > 0;
        if (v instanceof java.util.Collection<?> c) return !c.isEmpty();
        if (v instanceof Map<?, ?> m) return !m.isEmpty();
        if (v.getClass().isArray()) return java.lang.reflect.Array.getLength(v) > 0;
        return true;
    }

    private static String tableString(Map<String, Object> table, String key) {
        if (table == null) return "";
        Object v = table.get(key);
        return v == null ? "" : String.valueOf(v);
    }

    public static String oneLine(String text) {
        return WS.matcher(text == null ? "" : text).replaceAll(" ").strip();
    }

    /**
     * 把「2026年11月05日 09点30分」「2026.10.15 14:16:39」等解析为 'YYYY-MM-DD HH:MM'。
     * 只有日期没有时间时返回 'YYYY-MM-DD'；解析失败返回空串。
     */
    public static String parseDateTimeCn(String text) {
        if (text == null || text.isEmpty()) return "";
        Matcher m = CN_DT.matcher(text);
        if (!m.find()) return "";
        String y = m.group(1), mo = m.group(2), d = m.group(3), hh = m.group(4), mm = m.group(5);
        try {
            int yi = Integer.parseInt(y);
            int moi = Integer.parseInt(mo);
            int di = Integer.parseInt(d);
            if (hh != null) {
                int h = Integer.parseInt(hh);
                String prefix = m.start(4) >= 0
                        ? text.substring(Math.max(0, m.start(4) - 4), m.start(4))
                        : "";
                if (prefix.contains("下午") && h < 12) h += 12;
                int mi = (mm == null || mm.isEmpty()) ? 0 : Integer.parseInt(mm);
                LocalDateTime dt = LocalDateTime.of(yi, moi, di, h, mi);
                return dt.format(DT_FMT);
            }
            LocalDate dt = LocalDate.of(yi, moi, di);
            return dt.format(DATE_FMT);
        } catch (DateTimeException | NumberFormatException e) {
            return "";
        }
    }

    public static List<String> findAllDates(String text) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        Matcher m = CN_DT.matcher(text);
        while (m.find()) {
            String v = parseDateTimeCn(m.group(0));
            if (!v.isEmpty()) out.add(v);
        }
        return out;
    }

    /**
     * 解析「￥255.000000万元」「478029.00(元)」「人民币壹佰万元整」等，统一返回「元」。
     */
    public static Double parseAmountCn(String text) {
        return parseAmountCn(text, "元");
    }

    public static Double parseAmountCn(String text, String defaultUnit) {
        if (text == null || text.isEmpty()) return null;
        String t = text.replace("（", "(").replace("）", ")");
        Matcher m = AMOUNT.matcher(t);
        if (m.find()) {
            double num = Double.parseDouble(m.group(2).replace(",", ""));
            String unit = m.group(3);
            if (unit == null || unit.isEmpty()) {
                int end = m.end();
                String tail = t.substring(end, Math.min(t.length(), end + 6));
                if (tail.contains("万元") || tail.startsWith("万")) {
                    unit = "万元";
                } else if (tail.contains("元")) {
                    unit = "元";
                } else {
                    unit = defaultUnit;
                }
            }
            if ("亿元".equals(unit) || "亿".equals(unit)) {
                num *= 1e8;
            } else if ("万元".equals(unit) || "万".equals(unit)) {
                num *= 1e4;
            }
            return round2(num);
        }
        Matcher up = UPPER_AMOUNT.matcher(t);
        if (up.find()) {
            return cnUpperToNumber(up.group(0));
        }
        return null;
    }

    private static double round2(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_EVEN).doubleValue();
    }

    /**
     * 大写金额转小写（用于核对大小写是否一致）。
     */
    private static Double cnUpperToNumber(String text) {
        String t = text.replace("圆", "元").replace("整", "").replace("正", "").strip();
        if (t.isEmpty()) return null;
        double total = 0.0;
        double section = 0.0;
        int number = 0;
        String yuanPart;
        String rest;
        if (!t.contains("元")) {
            if (t.contains("角") || t.contains("分")) {
                yuanPart = "";
                rest = t;
            } else {
                yuanPart = t;
                rest = "";
            }
        } else {
            int idx = t.indexOf('元');
            yuanPart = t.substring(0, idx);
            rest = t.substring(idx + 1);
        }
        for (int i = 0; i < yuanPart.length(); i++) {
            char ch = yuanPart.charAt(i);
            Integer dv = CN_DIGITS.get(ch);
            if (dv != null) {
                number = dv;
            } else if (CN_SMALL.containsKey(ch)) {
                section += (number != 0 ? number : 1) * CN_SMALL.get(ch);
                number = 0;
            } else if (CN_BIG.containsKey(ch)) {
                section += number;
                total += section * CN_BIG.get(ch);
                section = 0;
                number = 0;
            } else {
                return null;
            }
        }
        total += section + number;
        Matcher jiao = JIAO_RE.matcher(rest);
        if (jiao.find()) total += CN_DIGITS.get(jiao.group(1)) / 10.0;
        Matcher fen = FEN_RE.matcher(rest);
        if (fen.find()) total += CN_DIGITS.get(fen.group(1)) / 100.0;
        return round2(total);
    }
}
