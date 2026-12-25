package com.aitoubiao.service;

import com.aitoubiao.common.Db;
import com.aitoubiao.common.Json;
import com.aitoubiao.common.Payload;
import com.aitoubiao.common.Time;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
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
 * 合规体检（防废标）。对应 Python 项目 app/compliance.py。
 * 输出：必须修改(error) / 警告(warning) / 提示(info)。
 */
@Service
public class ComplianceService {
    private static final Pattern PH_RE = Pattern.compile("【待补充[^】]*】");
    private static final Pattern PROJECT_NO_RE = Pattern.compile(
            "项目编号[：:（(\\s]*([A-Za-z0-9\\-_/#\\[\\]（）()\\.]{4,40})",
            Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern MONEY_YUAN_RE = Pattern.compile(
            "[￥¥]\\s*([\\d,]+(?:\\.\\d+)?)\\s*元", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern LOWER_MONEY_RE = Pattern.compile(
            "[￥¥]\\s*([\\d,]+(?:\\.\\d+)?)", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern UPPER_AMOUNT_RE = Pattern.compile(
            "大写[）)]?[：:]?\\s*(?:人民币)?\\s*([零壹贰叁肆伍陆柒捌玖拾佰仟万亿元圆角分整正]{3,})",
            Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern PAREN_RE = Pattern.compile("[（(].*?[)）]");

    private final Db db;
    private final WriterService writer;
    private final LlmService llm;

    public ComplianceService(Db db, WriterService writer, LlmService llm) {
        this.db = db;
        this.writer = writer;
        this.llm = llm;
    }

    public Map<String, Object> runCheck(long docId, boolean useAi, Long userId) {
        Map<String, Object> doc = writer.docFull(docId);
        long projectId = asLong(doc.get("project_id"));
        Map<String, Object> ctx = writer.projectContext(projectId);
        Map<String, Object> p = asMap(ctx.get("project"));
        Map<String, Object> comp = asMap(ctx.get("company"));
        Map<String, Object> a = asMap(ctx.get("analysis"));
        List<Map<String, Object>> secs = asMapList(doc.get("sections"));
        Map<String, Object> fmt = asMap(a.get("format"));
        StringBuilder fullB = new StringBuilder();
        for (int i = 0; i < secs.size(); i++) {
            Map<String, Object> s = secs.get(i);
            if (i > 0) fullB.append("\n");
            fullB.append(str(s.get("title"))).append("\n").append(str(s.get("content")));
        }
        String full = fullB.toString();
        List<Map<String, Object>> items = new ArrayList<>();

        // 1. 待补充 & 空章节 & AI 起草未审核
        for (Map<String, Object> s : secs) {
            String content = str(s.get("content"));
            String title = str(s.get("title"));
            Long sid = longOrNull(s.get("id"));
            Matcher phm = PH_RE.matcher(content);
            int n = 0;
            LinkedHashSet<String> sampleSet = new LinkedHashSet<>();
            while (phm.find()) {
                n++;
                String m = stripChars(phm.group(), "【】");
                sampleSet.add(m.replace("待补充：", ""));
            }
            if (n > 0) {
                String sample = cpPrefix(String.join("、", sampleSet), 120);
                items.add(item("error", "未完成内容", "「" + title + "」还有 " + n + " 处【待补充】", sample, sid));
            }
            if (content.strip().isEmpty() && !"text".equals(str(s.get("kind")))) {
                items.add(item("error", "未完成内容", "「" + title + "」内容为空", "", sid));
            }
            if (Payload.truthy(s.get("ai_generated")) && !Payload.truthy(s.get("reviewed"))) {
                items.add(item("warning", "AI 起草待审核", "「" + title + "」为 AI 起草，尚未人工审核",
                        "请逐段核对事实与数字后点「标记已审核」", sid));
            }
        }

        // 3. 项目名称/编号一致性 & 残留
        Object pnoObj = p.get("project_no");
        String pno = pnoObj == null ? "" : String.valueOf(pnoObj).strip();
        for (Map<String, Object> s : secs) {
            String content = str(s.get("content"));
            Matcher m = PROJECT_NO_RE.matcher(content);
            while (m.find()) {
                String found = stripChars(m.group(1), "（）()");
                if (!pno.isEmpty() && !found.equals(pno) && !found.startsWith("【")) {
                    items.add(item("error", "前后不一致",
                            "「" + str(s.get("title")) + "」中的项目编号「" + found + "」与本项目编号「" + pno + "」不一致",
                            "", longOrNull(s.get("id"))));
                }
            }
        }
        String pname = p.get("name") == null ? "" : String.valueOf(p.get("name"));
        List<Map<String, Object>> others = db.q(
                "SELECT id, name, project_no FROM projects WHERE id != ? ORDER BY id", projectId);
        for (Map<String, Object> o : others) {
            String ono = o.get("project_no") == null ? "" : String.valueOf(o.get("project_no"));
            String oname = o.get("name") == null ? "" : String.valueOf(o.get("name"));
            for (Map<String, Object> s : secs) {
                String content = str(s.get("content"));
                String title = str(s.get("title"));
                if (!ono.isEmpty() && cpLen(ono) >= 5 && !ono.equals(pno) && content.contains(ono)) {
                    items.add(item("error", "残留旧项目信息",
                            "「" + title + "」出现了其他项目的编号「" + ono + "」",
                            "疑似复用旧标书未修改干净", longOrNull(s.get("id"))));
                }
                if (!oname.isEmpty() && cpLen(oname) >= 8 && !oname.equals(pname) && content.contains(oname)) {
                    items.add(item("error", "残留旧项目信息",
                            "「" + title + "」出现了其他项目名称「" + cpPrefix(oname, 30) + "」",
                            "疑似复用旧标书未修改干净", longOrNull(s.get("id"))));
                }
            }
        }
        Object purchaserObj = p.get("purchaser");
        if (Payload.truthy(purchaserObj)) {
            String pp = String.valueOf(purchaserObj);
            List<Map<String, Object>> purchaserRows = db.q(
                    "SELECT DISTINCT purchaser FROM projects WHERE id != ? AND purchaser != '' ORDER BY purchaser",
                    projectId);
            for (Map<String, Object> r : purchaserRows) {
                Object opRaw = r.get("purchaser");
                if (opRaw == null) continue;
                String op = String.valueOf(opRaw);
                if (cpLen(op) >= 4 && !pp.contains(op) && !op.contains(pp)) {
                    for (Map<String, Object> s : secs) {
                        if (str(s.get("content")).contains(op)) {
                            items.add(item("error", "残留旧项目信息",
                                    "「" + str(s.get("title")) + "」出现了其他采购人「" + op + "」",
                                    "", longOrNull(s.get("id"))));
                        }
                    }
                }
            }
        }

        // 4. 其他主体名称
        long compId = asLong(comp.get("id"));
        for (Map<String, Object> oc : db.q("SELECT name FROM companies WHERE id != ? ORDER BY id", compId)) {
            Object ocRaw = oc.get("name");
            if (ocRaw == null) continue;
            String ocName = String.valueOf(ocRaw);
            if (ocName.isEmpty() || !full.contains(ocName)) continue;
            Long hitId = null;
            for (Map<String, Object> s : secs) {
                if (str(s.get("content")).contains(ocName)) {
                    hitId = longOrNull(s.get("id"));
                    break;
                }
            }
            items.add(item("error", "主体混用", "标书里出现了其他投标主体「" + ocName + "」",
                    "一份标书只能是本投标人的信息", hitId));
        }

        // 5. 报价
        Map<String, Object> price = asMap(doc.get("price"));
        Object totalRaw = price.get("total");
        double total = Payload.truthy(totalRaw) ? asDouble(totalRaw) : 0.0;
        Map<String, Object> letter = null;
        for (Map<String, Object> s : secs) {
            if ("bid_letter".equals(str(s.get("form_key")))) {
                letter = s;
                break;
            }
        }
        if (total != 0.0) {
            Object budgetRaw = p.get("budget");
            if (Payload.truthy(budgetRaw)) {
                double budget = asDouble(budgetRaw);
                if (total > budget + 0.01) {
                    items.add(item("error", "报价",
                            "投标总价 " + fmt2(total) + " 元超过预算/最高限价 " + fmt2(budget) + " 元",
                            "超过最高限价的投标通常会被否决", null));
                }
            }
            if (letter != null) {
                Matcher m = MONEY_YUAN_RE.matcher(str(letter.get("content")));
                if (m.find()) {
                    double v = Double.parseDouble(m.group(1).replace(",", ""));
                    if (Math.abs(v - total) > 0.01) {
                        items.add(item("error", "报价",
                                "投标函金额 " + fmt2(v) + " 元与报价表合计 " + fmt2(total) + " 元不一致",
                                "", longOrNull(letter.get("id"))));
                    }
                }
            }
        }
        for (Map<String, Object> s : secs) {
            String content = str(s.get("content"));
            String title = str(s.get("title"));
            Matcher m = UPPER_AMOUNT_RE.matcher(content);
            while (m.find()) {
                Double up = TextUtil.cnUpperToNumber(m.group(1));
                int tailEnd = Math.min(content.length(), m.end() + 40);
                String tail = content.substring(m.end(), tailEnd);
                Matcher lm = LOWER_MONEY_RE.matcher(tail);
                boolean found = lm.find();
                if (!found) {
                    String before = content.substring(Math.max(0, m.start() - 60), m.start());
                    lm = LOWER_MONEY_RE.matcher(before);
                    found = lm.find();
                }
                if (up != null && found) {
                    double low = Double.parseDouble(lm.group(1).replace(",", ""));
                    if (Math.abs(up - low) > 0.01) {
                        items.add(item("error", "报价",
                                "「" + title + "」大写金额（" + fmt2(up) + "）与小写金额（" + fmt2(low) + "）不一致",
                                m.group(1), longOrNull(s.get("id"))));
                    }
                }
            }
        }
        boolean hasPriceSection = false;
        for (Map<String, Object> s : secs) {
            if ("price".equals(str(s.get("kind")))) {
                hasPriceSection = true;
                break;
            }
        }
        if (total == 0.0 && hasPriceSection) {
            items.add(item("error", "报价", "报价表还没有填写", "到「报价」里录入报价明细", null));
        }

        // 6. 资质有效期
        Object deadlineRaw = p.get("deadline");
        String deadline = deadlineRaw == null ? "" : String.valueOf(deadlineRaw);
        LocalDateTime dl = TextUtil.toDt(deadline);
        Set<Long> refIds = new HashSet<>();
        for (Map<String, Object> s : secs) {
            Object refsObj = s.get("refs");
            if (refsObj instanceof List<?> refs) {
                for (Object ro : refs) {
                    Map<String, Object> r = asMap(ro);
                    Object itemId = r.get("item_id");
                    if (Payload.truthy(itemId) && "library".equals(str(r.get("type")))) {
                        refIds.add(asLong(itemId));
                    }
                }
            }
        }
        List<Map<String, Object>> libRows = db.q(
                "SELECT id, name, valid_to, category FROM library_items WHERE company_id = ? AND valid_to != '' ORDER BY id",
                compId);
        for (Map<String, Object> r : libRows) {
            long rid = asLong(r.get("id"));
            if (!refIds.contains(rid) && !"basic".equals(str(r.get("category")))) continue;
            String validTo = str(r.get("valid_to"));
            LocalDateTime vt = TextUtil.toDt(validTo);
            if (vt == null || dl == null) continue;
            String name = str(r.get("name"));
            if (vt.isBefore(dl)) {
                items.add(item("error", "资质有效期",
                        "「" + name + "」有效期至 " + validTo + "，早于投标截止 " + cpPrefix(deadline, 10),
                        "过期证书会导致资格审查不通过", null));
            } else if (Duration.between(dl, vt).toDays() <= 30) {
                items.add(item("warning", "资质有效期",
                        "「" + name + "」将在 " + validTo + " 到期，距投标截止不足 30 天",
                        "注意合同履约期内是否需要有效", null));
            }
        }

        // 7. 格式文件
        Object formsObj = fmt.get("required_forms");
        if (formsObj instanceof List<?> forms) {
            for (Object fo : forms) {
                String form = fo == null ? "" : String.valueOf(fo);
                String key = cpPrefix(PAREN_RE.matcher(form).replaceAll(""), 6);
                if (!key.isEmpty() && !full.contains(key)) {
                    items.add(item("error", "缺少格式文件",
                            "招标文件要求的「" + form + "」在标书中没有找到", "请添加对应章节", null));
                }
            }
        }

        // 8. ★ 条款与评分点
        List<Map<String, Object>> sts = new ArrayList<>();
        Object starredObj = a.get("starred");
        if (starredObj instanceof List<?> sl) {
            int limit = Math.min(40, sl.size());
            for (int i = 0; i < limit; i++) sts.add(asMap(sl.get(i)));
        }
        Object rejectObj = a.get("reject_clauses");
        if (rejectObj instanceof List<?> rl) {
            int added = 0;
            for (Object ro : rl) {
                if (added >= 20) break;
                Map<String, Object> rm = asMap(ro);
                if (Payload.truthy(rm.get("starred"))) {
                    sts.add(rm);
                    added++;
                }
            }
        }
        for (Map<String, Object> st : sts) {
            String text = str(st.get("text"));
            LinkedHashSet<String> uniq = new LinkedHashSet<>();
            for (String tok : TextUtil.tokenize(text)) {
                if (cpLen(tok) >= 2 && !isAllDigits(tok)) uniq.add(tok);
            }
            List<String> toks = new ArrayList<>(uniq);
            toks.sort((x, y) -> Integer.compare(cpLen(y), cpLen(x)));
            if (toks.size() > 6) toks = new ArrayList<>(toks.subList(0, 6));
            if (toks.size() < 3) continue;
            int hit = 0;
            for (String tok : toks) {
                if (full.contains(tok)) hit++;
            }
            if ((double) hit / toks.size() < 0.5) {
                items.add(item("warning", "★实质性条款",
                        "★条款可能没有响应：" + cpPrefix(text, 80),
                        "请在技术偏离表或方案中逐条响应", null));
            }
        }
        for (Map<String, Object> s : secs) {
            if ("tech".equals(str(s.get("kind")))) {
                int chars = countNonWhitespace(str(s.get("content")));
                if (chars > 0 && chars < 200) {
                    items.add(item("warning", "评分点覆盖",
                            "评分点「" + str(s.get("title")) + "」内容过少（不足 200 字）",
                            "评委按评分点打分，内容过少容易丢分", longOrNull(s.get("id"))));
                }
            }
        }

        // 9. 雷同与串标风险
        Object noticeRaw = p.get("notice_id");
        if (Payload.truthy(noticeRaw) || !pno.isEmpty()) {
            Object noticeArg = noticeRaw == null ? Long.valueOf(-1L) : noticeRaw;
            String pnoArg = pno.isEmpty() ? "__none__" : pno;
            List<Map<String, Object>> same = db.q(
                    "SELECT pr.id, pr.company_id, c.name AS cname FROM projects pr JOIN companies c ON c.id = pr.company_id "
                            + "WHERE pr.id != ? AND pr.company_id != ? AND pr.status != 'abandoned' AND ((pr.notice_id IS NOT NULL AND pr.notice_id = ?) OR (pr.project_no != '' AND pr.project_no = ?)) ORDER BY pr.id",
                    projectId, compId, noticeArg, pnoArg);
            if (!same.isEmpty()) {
                List<String> names = new ArrayList<>();
                for (Map<String, Object> r : same) names.add(str(r.get("cname")));
                items.add(item("error", "串标风险",
                        "本系统中还有其他主体（" + String.join("、", names) + "）参与同一项目",
                        "单位负责人为同一人或存在控股、管理关系的不同单位，不得参加同一标段投标（《招标投标法实施条例》第三十四条、《政府采购法实施条例》第十八条）。请确认各主体之间不存在上述关系，并由负责人决定是否只保留一家。",
                        null));
                Set<String> my = TextUtil.shingles(full);
                for (Map<String, Object> r : same) {
                    Map<String, Object> od = db.q1(
                            "SELECT id FROM bid_docs WHERE project_id = ? ORDER BY id LIMIT 1", asLong(r.get("id")));
                    if (od == null) continue;
                    List<Map<String, Object>> osecs = db.q(
                            "SELECT content FROM bid_sections WHERE doc_id = ? ORDER BY order_no", asLong(od.get("id")));
                    StringBuilder otherFull = new StringBuilder();
                    for (int i = 0; i < osecs.size(); i++) {
                        if (i > 0) otherFull.append("\n");
                        otherFull.append(str(osecs.get(i).get("content")));
                    }
                    double sim = TextUtil.containment(my, TextUtil.shingles(otherFull.toString()));
                    if (sim >= 0.25) {
                        items.add(item("error", "雷同风险",
                                "与「" + str(r.get("cname")) + "」同一项目的标书内容重合度 " + pct0(sim),
                                "评标时文件雷同会被认定串通投标，请各自独立编写", null));
                    }
                }
            }
        }
        if (dl != null && dl.isBefore(TextUtil.toDt(Time.nowStr()))) {
            items.add(item("warning", "时间", "投标截止时间 " + deadline + " 已过", "", null));
        }

        // 10. 签字盖章清单
        List<String> sign = new ArrayList<>();
        for (Map<String, Object> s : secs) {
            String kind = str(s.get("kind"));
            if ("form".equals(kind) || "price".equals(kind) || str(s.get("content")).contains("盖章")) {
                sign.add(str(s.get("title")));
            }
        }
        if (!sign.isEmpty()) {
            items.add(item("info", "签字盖章", "以下章节需要签字/盖章：" + String.join("、", sign),
                    "电子投标需用 CA 电子签章；纸质投标注意骑缝章和逐页盖章要求", null));
        }
        Object rulesObj = fmt.get("rules");
        if (rulesObj instanceof List<?> rules && !rules.isEmpty()) {
            List<String> rs = new ArrayList<>();
            for (Object ro : rules) rs.add(str(ro));
            String detail = cpPrefix(String.join("；", rs.subList(0, Math.min(6, rs.size()))), 600);
            items.add(item("info", "编制要求",
                    "招标文件的编制/装订/加密要求共 " + rules.size() + " 条", detail, null));
        }

        // AI 语义核对（可选）：★条款与评分点逐条比对
        if (useAi && llm.enabled()) {
            try {
                items.addAll(aiCheck(secs, a));
            } catch (Exception e) {
                String msg = e.getMessage() == null ? "" : e.getMessage();
                items.add(item("info", "AI 核对", "AI 语义核对失败：" + cpPrefix(msg, 120), "", null));
            }
        }

        items.sort(Comparator.comparingInt(x -> levelOrder(str(x.get("level")))));
        Map<String, Integer> summary = new LinkedHashMap<>();
        summary.put("error", 0);
        summary.put("warning", 0);
        summary.put("info", 0);
        for (Map<String, Object> it : items) {
            summary.merge(str(it.get("level")), 1, Integer::sum);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", summary);
        result.put("items", items);
        result.put("checked_at", Time.nowStr());
        result.put("passed", summary.get("error") == 0);

        Map<String, Object> checkRow = new LinkedHashMap<>();
        checkRow.put("doc_id", docId);
        checkRow.put("summary", "必须修改 " + summary.get("error") + "，警告 " + summary.get("warning")
                + "，提示 " + summary.get("info"));
        checkRow.put("result_json", Json.encode(result));
        checkRow.put("created_by", userId);
        checkRow.put("created_at", Time.nowStr());
        db.insert("checks", checkRow);
        return result;
    }

    private List<Map<String, Object>> aiCheck(List<Map<String, Object>> secs, Map<String, Object> a) {
        List<Object> reqs = new ArrayList<>();
        Object starredObj = a.get("starred");
        if (starredObj instanceof List<?> sl) {
            int limit = Math.min(25, sl.size());
            for (int i = 0; i < limit; i++) reqs.add(asMap(sl.get(i)).get("text"));
        }
        Object rejectObj = a.get("reject_clauses");
        if (rejectObj instanceof List<?> rl) {
            int limit = Math.min(25, rl.size());
            for (int i = 0; i < limit; i++) reqs.add(asMap(rl.get(i)).get("text"));
        }
        if (reqs.isEmpty()) return new ArrayList<>();
        StringBuilder bodyB = new StringBuilder();
        for (int i = 0; i < secs.size(); i++) {
            Map<String, Object> s = secs.get(i);
            if (i > 0) bodyB.append("\n\n");
            bodyB.append("## ").append(str(s.get("title"))).append("\n")
                    .append(cpPrefix(str(s.get("content")), 3000));
        }
        String body = cpPrefix(bodyB.toString(), 40000);
        StringBuilder prompt = new StringBuilder();
        prompt.append("下面是招标文件中的★实质性要求和否决/废标条款，以及我方投标文件正文。请逐条判断投标文件是否已满足或已响应，只列出「未响应」或「可能不满足」的条款。输出 JSON：{\"issues\":[{\"clause\":\"条款\",\"problem\":\"问题\",\"suggest\":\"修改建议\"}]}\n\n【条款】\n");
        for (int i = 0; i < reqs.size(); i++) {
            if (i > 0) prompt.append("\n");
            prompt.append(i + 1).append(". ").append(pyStr(reqs.get(i)));
        }
        prompt.append("\n\n【投标文件】\n").append(body);
        Object data = llm.chatJson(prompt.toString(), "你是投标文件审查专家，判断要严格、具体。", "compliance", 3000);
        if (!(data instanceof Map<?, ?>)) throw new IllegalStateException("AI 返回格式不正确");
        Map<String, Object> dm = asMap(data);
        List<Map<String, Object>> out = new ArrayList<>();
        Object issuesObj = dm.get("issues");
        if (issuesObj instanceof List<?> issues) {
            int count = 0;
            for (Object o : issues) {
                if (count >= 30) break;
                Map<String, Object> it = asMap(o);
                String clause = pyStr(pyGet(it, "clause", ""));
                String problem = pyStr(pyGet(it, "problem", ""));
                String suggest = pyStr(pyGet(it, "suggest", ""));
                String title = "可能未满足：" + cpPrefix(clause, 80);
                String detail = cpPrefix(problem + "；建议：" + suggest, 400);
                out.add(item("warning", "AI 核对", title, detail, null));
                count++;
            }
        }
        return out;
    }

    private static Map<String, Object> item(String level, String category, String title, String detail, Long sectionId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("level", level);
        m.put("category", category);
        m.put("title", title);
        m.put("detail", detail == null ? "" : detail);
        m.put("section_id", sectionId);
        return m;
    }

    private static int levelOrder(String level) {
        if ("error".equals(level)) return 0;
        if ("warning".equals(level)) return 1;
        if ("info".equals(level)) return 2;
        return 3;
    }

    private static Object pyGet(Map<String, Object> m, String key, Object def) {
        return m.containsKey(key) ? m.get(key) : def;
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    private static String pyStr(Object v) {
        return v == null ? "None" : String.valueOf(v);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object v) {
        if (v instanceof Map<?, ?> m) return (Map<String, Object>) m;
        return new LinkedHashMap<>();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> asMapList(Object v) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (v instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> m) out.add((Map<String, Object>) m);
            }
        }
        return out;
    }

    private static long asLong(Object v) {
        if (v instanceof Number n) return n.longValue();
        if (v instanceof String s) {
            String t = s.strip();
            if (t.isEmpty()) return 0L;
            try {
                return Long.parseLong(t);
            } catch (NumberFormatException e) {
                try {
                    return (long) Double.parseDouble(t);
                } catch (NumberFormatException ignored) {
                    return 0L;
                }
            }
        }
        return 0L;
    }

    private static Long longOrNull(Object v) {
        if (v == null) return null;
        return asLong(v);
    }

    private static double asDouble(Object v) {
        if (v instanceof Number n) return n.doubleValue();
        if (v instanceof String s) return Double.parseDouble(s.strip().replace(",", ""));
        return 0.0;
    }

    private static String fmt2(double v) {
        return String.format(Locale.US, "%,.2f", v);
    }

    private static String pct0(double sim) {
        return BigDecimal.valueOf(sim).movePointRight(2).setScale(0, RoundingMode.HALF_EVEN).toPlainString() + "%";
    }

    private static int cpLen(String s) {
        return s.codePointCount(0, s.length());
    }

    private static String cpPrefix(String s, int n) {
        if (s == null) return "";
        int cp = s.codePointCount(0, s.length());
        if (cp <= n) return s;
        int end = s.offsetByCodePoints(0, n);
        return s.substring(0, end);
    }

    private static String stripChars(String s, String chars) {
        int start = 0;
        int end = s.length();
        while (start < end && chars.indexOf(s.charAt(start)) >= 0) start++;
        while (end > start && chars.indexOf(s.charAt(end - 1)) >= 0) end--;
        return s.substring(start, end);
    }

    private static boolean isAllDigits(String s) {
        return !s.isEmpty() && s.codePoints().allMatch(Character::isDigit);
    }

    private static int countNonWhitespace(String s) {
        int count = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            boolean ws = Character.isWhitespace(cp) || Character.isSpaceChar(cp) || cp == 0x0085;
            if (!ws) count++;
        }
        return count;
    }
}
