package com.aitoubiao.crawler;

import com.aitoubiao.service.TextUtil;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 公告字段的规则提取（移植自 app/extract.py，不依赖 AI）。 */
public final class NoticeExtract {
    private NoticeExtract() {}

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
            "公开招标", "邀请招标", "竞争性磋商", "竞争性谈判", "询价", "单一来源", "资格预审", "招标公告",
            "采购公告", "比选", "遴选", "谈判公告", "磋商公告", "询比");
    private static final Pattern FAIL_RE = Pattern.compile("废标|流标|终止公告|失败公告|暂停公告|结果（废标）|结果\\(废标\\)");
    private static final Pattern CHANGE_RE = Pattern.compile("更正|澄清|变更|延期|补充公告|答疑|暂停");
    private static final Pattern AWARD_RE = Pattern.compile("中标|成交|结果公告|候选人|结果公示|中选");
    private static final Pattern TENDER_RE = Pattern.compile("招标|采购.*公告|谈判|磋商|询价");
    private static final Pattern SPLIT_PROJECT_NO = Pattern.compile("(?U)[\\s　）)，,；;]");
    private static final Pattern DATE_BEFORE = Pattern.compile("(?U)于\\s*(\\d{4}年\\d{1,2}月\\d{1,2}日[^前]{0,20})前递交");
    private static final Pattern CLEAN_SPLIT = Pattern.compile("(?U)\\s{2,}|地\\s*址|联系|电\\s*话|[，,；;]");
    private static final Pattern JOINT_RE = Pattern.compile("(?U)\\(\\s*(不接受|接受)\\s*\\)\\s*联合体|（\\s*(不接受|接受)\\s*）\\s*联合体|(不接受|接受)联合体");
    private static final Pattern SME_RE = Pattern.compile("专门面向中小企业|专门面向小微企业|预留.*中小企业");
    private static final Pattern UPPER_AMOUNT_RE = Pattern.compile("[零壹贰叁肆伍陆柒捌玖拾佰仟万亿圆元角分整]{2,}");
    private static final Pattern TABLE_WINNER_RE = Pattern.compile("\\n\\s*\\d+\\s*\\|\\s*([^|\\n]{4,60}(?:公司|集团|研究院|中心|厂|事务所|院|所|站))\\s*\\|");

    public static String classifyNotice(String title, String label) {
        String t = (title == null ? "" : title) + " " + (label == null ? "" : label);
        if (t.contains("采购意向") || t.contains("意向公开")) return "intention";
        if (FAIL_RE.matcher(t).find()) return "fail";
        if (CHANGE_RE.matcher(t).find()) return "change";
        if (AWARD_RE.matcher(t).find()) return "award";
        for (String w : TENDER_WORDS) if (t.contains(w)) return "tender";
        if (TENDER_RE.matcher(t).find()) return "tender";
        return "other";
    }

    public static String classifyNotice(String title) {
        return classifyNotice(title, "");
    }

    private static String after(String labelPat, String text, int maxLen) {
        if (text == null) return "";
        Pattern p = Pattern.compile("(?U)(?:" + labelPat + ")\\s*[:：]\\s*([^\\n]{1," + maxLen + "})");
        Matcher m = p.matcher(text);
        return m.find() ? m.group(1).strip() : "";
    }

    private static String cleanName(String v) {
        if (v == null) return "";
        String first = CLEAN_SPLIT.split(v, 2)[0];
        return stripChars(first, " 　:：。");
    }

    private static String stripChars(String s, String chars) {
        if (s == null) return "";
        int start = 0, end = s.length();
        while (start < end && chars.indexOf(s.charAt(start)) >= 0) start++;
        while (end > start && chars.indexOf(s.charAt(end - 1)) >= 0) end--;
        return s.substring(start, end);
    }

    private static String section(String text, String startPat, String endPat, int maxLen) {
        if (text == null) return "";
        Matcher m = Pattern.compile("(?U)" + startPat).matcher(text);
        if (!m.find()) return "";
        String rest = text.substring(m.end());
        Matcher e = Pattern.compile("(?U)" + endPat).matcher(rest);
        String seg;
        if (e.find()) seg = rest.substring(0, e.start());
        else seg = rest.length() > maxLen ? rest.substring(0, maxLen) : rest;
        seg = seg.strip();
        return seg.length() > maxLen ? seg.substring(0, maxLen) : seg;
    }

    private static String tableStr(Map<String, Object> table, String key) {
        if (table == null) return "";
        Object v = table.get(key);
        return v == null ? "" : String.valueOf(v);
    }

    /** 返回字段字典；table 是「公告概要」表格的 {标签: 值}。 */
    public static Map<String, Object> extractFields(String text, Map<String, Object> table) {
        if (table == null) table = Map.of();
        String t = text == null ? "" : text;
        Map<String, Object> out = new LinkedHashMap<>();

        String pn = after("项目编号|招标编号|采购编号|项目代码|采购项目编号|招标项目编号|标段编号", t, 80);
        if (!pn.isEmpty()) {
            pn = stripChars(pn, "（(【[");
            pn = SPLIT_PROJECT_NO.split(pn, 2)[0];
            out.put("project_no", stripChars(pn, "。"));
        }
        String name = tableStr(table, "采购项目名称");
        if (name.isEmpty()) name = after("项目名称|采购项目名称|招标项目名称", t, 150);
        if (!name.isEmpty()) out.put("project_name", stripChars(TextUtil.oneLine(name), "。"));

        String budgetSrc = tableStr(table, "预算金额");
        if (budgetSrc.isEmpty()) {
            budgetSrc = after("预算金额|采购预算|项目预算|最高限价|招标控制价|最高投标限价|控制价|采购预算金额", t, 80);
        }
        Double b = budgetSrc.isEmpty() ? null : TextUtil.parseAmountCn(budgetSrc);
        if (b != null && b != 0.0) out.put("budget", b);

        String dlSrc = after(
                "提交投标文件截止时间|投标截止时间|递交投标文件截止时间|响应文件提交截止时间|提交响应文件截止时间|"
                        + "首次响应文件提交截止时间|投标文件递交截止时间|递交响应文件截止时间|报价截止时间|截止时间",
                t, 80);
        String dl = TextUtil.parseDatetimeCn(dlSrc);
        if (dl.isEmpty()) {
            Matcher m = DATE_BEFORE.matcher(t);
            if (m.find()) dl = TextUtil.parseDatetimeCn(m.group(1));
        }
        if (!dl.isEmpty()) out.put("deadline", dl);

        String otSrc = tableStr(table, "开标时间");
        if (otSrc.isEmpty()) otSrc = after("开标时间|开启时间|开标日期", t, 80);
        String ot = TextUtil.parseDatetimeCn(otSrc);
        if (!ot.isEmpty()) out.put("open_time", ot);
        if (!out.containsKey("deadline") && !ot.isEmpty()) out.put("deadline", ot);

        String getSrc = tableStr(table, "获取招标文件时间");
        if (getSrc.isEmpty()) {
            getSrc = section(t, "获取(?:招标|采购|磋商|谈判|询价)?文件", "\\n[一二三四五六七八九十]+、|\\n地点", 300);
        }
        List<String> dates = TextUtil.findAllDates(getSrc);
        if (dates.size() >= 2) {
            out.put("doc_get_end", dates.get(1));
        } else if (dates.size() == 1 && !getSrc.contains("至")) {
            out.put("doc_get_end", dates.get(0));
        }

        String bond = after("投标保证金|保证金金额|磋商保证金|响应保证金|保证金", t, 100);
        if (!bond.isEmpty()) out.put("bond_text", bond.substring(0, Math.min(100, bond.length())));

        String purchaser = tableStr(table, "采购单位");
        if (purchaser.isEmpty()) {
            String sec = section(t, "采购人信息", "\\n\\s*2[\\.．、]|代理机构信息", 300);
            purchaser = sec.isEmpty() ? "" : cleanName(after("名\\s*称", sec, 60));
        }
        if (purchaser.isEmpty()) purchaser = cleanName(after("采购人|采购单位|招标人|建设单位", t, 60));
        if (!purchaser.isEmpty()) out.put("purchaser", purchaser);

        String agency = tableStr(table, "代理机构名称");
        if (agency.isEmpty()) {
            String sec = section(t, "采购代理机构信息|代理机构信息", "\\n\\s*3[\\.．、]|项目联系方式", 300);
            agency = sec.isEmpty() ? "" : cleanName(after("名\\s*称", sec, 60));
        }
        if (agency.isEmpty()) agency = cleanName(after("采购代理机构|招标代理机构|代理机构", t, 60));
        if (!agency.isEmpty()) out.put("agency", agency);

        if (!tableStr(table, "行政区域").isEmpty()) out.put("region", tableStr(table, "行政区域"));
        if (!tableStr(table, "品目").isEmpty()) out.put("category", tableStr(table, "品目"));

        Matcher jm = JOINT_RE.matcher(t);
        if (jm.find()) {
            String jv = jm.group(1) != null ? jm.group(1) : (jm.group(2) != null ? jm.group(2) : jm.group(3));
            if (jv != null) out.put("joint_venture", jv);
        }
        if (SME_RE.matcher(t).find()) out.put("sme_only", 1);

        String q = section(
                t,
                "(?:申请人|投标人|供应商|响应人|竞买人)的?资格要求[:：]?|资格要求[:：]|投标人资格条件[:：]?",
                "\\n\\s*[三四五六七八九十]+、|获取(?:招标|采购|磋商|谈判|询价)?文件",
                2500);
        if (!q.isEmpty()) out.put("qualification_text", q);

        String amtSrc = tableStr(table, "总中标金额");
        if (amtSrc.isEmpty()) {
            amtSrc = after("总中标金额|中标金额|成交金额|中标（成交）金额|中标价", t, 80);
        }
        if (!amtSrc.isEmpty()) {
            Double a = TextUtil.parseAmountCn(amtSrc);
            if (a != null && a != 0.0) out.put("award_amount", a);
        }
        return out;
    }

    /** 中标/成交供应商。优先用 ccgp 结构化表格单元格，其次用正文规则。 */
    public static List<Map<String, Object>> extractWinners(String text, Document soup) {
        List<Map<String, Object>> winners = new ArrayList<>();
        if (soup != null) {
            Elements names = soup.select("td.code-winningSupplierName");
            Elements prices = soup.select("td.code-summaryPrice");
            Elements scores = soup.select("td.code-reviewTotalScore");
            for (int i = 0; i < names.size(); i++) {
                Map<String, Object> w = new LinkedHashMap<>();
                w.put("name", names.get(i).text().strip());
                if (i < prices.size()) {
                    String amountText = prices.get(i).text().strip();
                    w.put("amount_text", amountText);
                    w.put("amount", TextUtil.parseAmountCn(amountText));
                }
                if (i < scores.size()) {
                    try {
                        w.put("score", Double.parseDouble(scores.get(i).text().strip()));
                    } catch (Exception ignored) {}
                }
                if (!String.valueOf(w.get("name")).isEmpty()) winners.add(w);
            }
        }
        if (!winners.isEmpty()) return winners;

        String[] patterns = {
                "中标（成交）供应商名称[:：]\\s*([^\\n]{2,60})",
                "中标供应商名称[:：]\\s*([^\\n]{2,60})",
                "成交供应商名称[:：]\\s*([^\\n]{2,60})",
                "中标人(?:名称)?[:：]\\s*([^\\n]{2,60})",
                "中标单位[:：]\\s*([^\\n]{2,60})",
                "成交人[:：]\\s*([^\\n]{2,60})",
                "供应商名称[:：]\\s*([^\\n]{2,60})"
        };
        String src = text == null ? "" : text;
        for (String pat : patterns) {
            Matcher mm = Pattern.compile(pat).matcher(src);
            while (mm.find()) {
                String name = cleanName(mm.group(1));
                if (!name.isEmpty() && name.length() >= 4) {
                    boolean exists = false;
                    for (Map<String, Object> w : winners) if (name.equals(w.get("name"))) { exists = true; break; }
                    if (!exists) {
                        Map<String, Object> w = new LinkedHashMap<>();
                        w.put("name", name);
                        winners.add(w);
                    }
                }
            }
            if (!winners.isEmpty()) break;
        }
        if (winners.isEmpty()) {
            Matcher mm = TABLE_WINNER_RE.matcher(src);
            while (mm.find()) {
                Map<String, Object> w = new LinkedHashMap<>();
                w.put("name", mm.group(1).strip());
                winners.add(w);
            }
        }
        return winners.size() > 10 ? new ArrayList<>(winners.subList(0, 10)) : winners;
    }
}
