package com.aitoubiao.service;

import com.huaban.analysis.jieba.JiebaSegmenter;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Arrays;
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
 * 文本工具：HTML 转文本、中文日期/金额解析、大写金额、分词、SimHash、BM25、相似度。
 * 对应 Python 项目 app/textutil.py。
 */
public final class TextUtil {
    private TextUtil() {}

    // ---------------------------------------------------------------- HTML → 文本

    private static final String BLOCK_SELECTOR =
            "p, div, li, h1, h2, h3, h4, h5, h6, table, blockquote, section, article";

    /** 把 HTML 转成保留段落结构的纯文本；表格行转成「单元格 | 单元格」。 */
    public static String htmlToText(String html) {
        if (html == null) return "";
        Document doc = Jsoup.parse(html);
        doc.select("script, style, noscript").remove();
        for (Element tr : doc.select("tr")) {
            List<String> cells = new ArrayList<>();
            for (Element cell : tr.select("td, th")) {
                String t = cell.text().strip();
                if (!t.isEmpty()) cells.add(t);
            }
            tr.replaceWith(new TextNode("\n" + String.join(" | ", cells) + "\n"));
        }
        for (Element br : doc.select("br")) {
            br.replaceWith(new TextNode("\n"));
        }
        for (Element tag : doc.select(BLOCK_SELECTOR)) {
            tag.before(new TextNode("\n"));
            tag.after(new TextNode("\n"));
        }
        return normalizeText(doc.wholeText());
    }

    private static final Pattern LINE_SPACES = Pattern.compile("[ \t]+");
    private static final Pattern MANY_NEWLINES = Pattern.compile("\\n{3,}");

    public static String normalizeText(String text) {
        String t = Parser.unescapeEntities(text == null ? "" : text, false);
        t = t.replace("\u00a0", " ").replace("\u3000", " ").replace("\r", "");
        String[] lines = t.split("\n", -1);
        StringBuilder sb = new StringBuilder(t.length());
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) sb.append('\n');
            String line = LINE_SPACES.matcher(lines[i]).replaceAll(" ");
            sb.append(line.strip());
        }
        t = MANY_NEWLINES.matcher(sb.toString()).replaceAll("\n\n");
        return t.strip();
    }

    private static final Pattern ANY_SPACE = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);

    public static String oneLine(String text) {
        return ANY_SPACE.matcher(text == null ? "" : text).replaceAll(" ").strip();
    }

    // ---------------------------------------------------------------- 日期

    private static final Pattern CN_DT = Pattern.compile(
            "(\\d{4})\\s*[年\\-/\\.]\\s*(\\d{1,2})\\s*[月\\-/\\.]\\s*(\\d{1,2})\\s*日?"
                    + "(?:\\s*[（(]?[^0-9:：点时）)]{0,6}[）)]?)?"
                    + "(?:\\s*(\\d{1,2})\\s*[:：时点]\\s*(\\d{1,2})?\\s*分?(?:\\s*[:：]\\s*(\\d{1,2}))?)?"
    );

    /** 把「2026年11月05日 09点30分」「2026.10.15 14:16:39」等解析为 YYYY-MM-DD HH:MM；仅日期返回 YYYY-MM-DD；失败返回空串。 */
    public static String parseDatetimeCn(String text) {
        if (text == null || text.isEmpty()) return "";
        Matcher m = CN_DT.matcher(text);
        if (!m.find()) return "";
        String y = m.group(1), mo = m.group(2), d = m.group(3), hh = m.group(4), mm = m.group(5);
        try {
            int year = Integer.parseInt(y);
            int month = Integer.parseInt(mo);
            int day = Integer.parseInt(d);
            if (year < 1 || year > 9999) return "";
            if (hh != null) {
                int h = Integer.parseInt(hh);
                int start4 = m.start(4);
                String prefix = text.substring(Math.max(0, start4 - 4), start4);
                if (prefix.contains("下午") && h < 12) h += 12;
                int minute = mm == null || mm.isEmpty() ? 0 : Integer.parseInt(mm);
                LocalDateTime.of(year, month, day, h, minute);
                return String.format(Locale.ROOT, "%04d-%02d-%02d %02d:%02d", year, month, day, h, minute);
            }
            LocalDateTime.of(year, month, day, 0, 0);
            return String.format(Locale.ROOT, "%04d-%02d-%02d", year, month, day);
        } catch (DateTimeException | NumberFormatException e) {
            return "";
        }
    }

    public static List<String> findAllDates(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) return out;
        Matcher m = CN_DT.matcher(text);
        while (m.find()) {
            String v = parseDatetimeCn(m.group(0));
            if (!v.isEmpty()) out.add(v);
        }
        return out;
    }

    private static final Pattern FIXED_SECONDS = Pattern.compile("^(\\d{4})-(\\d{1,2})-(\\d{1,2}) (\\d{1,2}):(\\d{1,2}):(\\d{1,2})$");
    private static final Pattern FIXED_MINUTES = Pattern.compile("^(\\d{4})-(\\d{1,2})-(\\d{1,2}) (\\d{1,2}):(\\d{1,2})$");
    private static final Pattern FIXED_DATE = Pattern.compile("^(\\d{4})-(\\d{1,2})-(\\d{1,2})$");

    private static LocalDateTime tryFixed(String s, Pattern p, boolean hasTime) {
        Matcher m = p.matcher(s);
        if (!m.matches()) return null;
        try {
            int year = Integer.parseInt(m.group(1));
            int month = Integer.parseInt(m.group(2));
            int day = Integer.parseInt(m.group(3));
            if (year < 1 || year > 9999) return null;
            if (!hasTime) return LocalDateTime.of(year, month, day, 0, 0);
            int h = Integer.parseInt(m.group(4));
            int mi = Integer.parseInt(m.group(5));
            int se = p == FIXED_SECONDS ? Integer.parseInt(m.group(6)) : 0;
            return LocalDateTime.of(year, month, day, h, mi, se);
        } catch (DateTimeException | NumberFormatException e) {
            return null;
        }
    }

    /** 对应 Python to_dt：依次按秒/分/日格式解析，失败再尝试中文日期解析。 */
    public static LocalDateTime toDt(String value) {
        if (value == null || value.isEmpty()) return null;
        LocalDateTime dt = tryFixed(cut(value, 19).strip(), FIXED_SECONDS, true);
        if (dt == null) dt = tryFixed(cut(value, 16).strip(), FIXED_MINUTES, true);
        if (dt == null) dt = tryFixed(cut(value, 10).strip(), FIXED_DATE, false);
        if (dt != null) return dt;
        String v = parseDatetimeCn(value);
        if (!v.isEmpty() && !v.equals(value)) return toDt(v);
        return null;
    }

    // ---------------------------------------------------------------- 金额

    private static final Pattern AMOUNT = Pattern.compile(
            "([￥¥]?\\s*(\\d{1,3}(?:,\\d{3})+(?:\\.\\d+)?|\\d+(?:\\.\\d+)?)\\s*(亿元|亿|万元|万|元)?)");
    private static final Pattern UPPER_AMOUNT = Pattern.compile("[零壹贰叁肆伍陆柒捌玖拾佰仟万亿圆元角分整]{2,}");

    private static double round2(double v) {
        return new BigDecimal(v).setScale(2, RoundingMode.HALF_EVEN).doubleValue();
    }

    public static Double parseAmountCn(String text) {
        return parseAmountCn(text, "元");
    }

    /** 解析「￥255.000000万元」「478029.00(元)」「人民币壹佰万元整」等，统一返回「元」。 */
    public static Double parseAmountCn(String text, String defaultUnit) {
        if (text == null || text.isEmpty()) return null;
        if (defaultUnit == null) defaultUnit = "元";
        String t = text.replace("（", "(").replace("）", ")");
        Matcher m = AMOUNT.matcher(t);
        if (m.find()) {
            double num = Double.parseDouble(m.group(2).replace(",", ""));
            String unit = m.group(3);
            if (unit == null || unit.isEmpty()) {
                int end = m.end();
                String tail = t.substring(end, Math.min(t.length(), end + 6));
                if (tail.contains("万元") || tail.startsWith("万")) unit = "万元";
                else if (tail.contains("元")) unit = "元";
                else unit = defaultUnit;
            }
            if (unit.equals("亿元") || unit.equals("亿")) num *= 1e8;
            else if (unit.equals("万元") || unit.equals("万")) num *= 1e4;
            return round2(num);
        }
        Matcher up = UPPER_AMOUNT.matcher(t);
        if (up.find()) return cnUpperToNumber(up.group(0));
        return null;
    }

    public static String fmtAmount(Double yuan) {
        if (yuan == null) return "";
        if (Math.abs(yuan) >= 1e4) return String.format(Locale.US, "%,.2f 万元", yuan / 1e4);
        return String.format(Locale.US, "%,.2f 元", yuan);
    }

    private static final String DIGITS = "零壹贰叁肆伍陆柒捌玖";
    private static final String[] UNITS = {"", "拾", "佰", "仟"};
    private static final String[] BIG = {"", "万", "亿", "兆"};

    /** 金额小写转大写，如 1234567.89 → 壹佰贰拾叁万肆仟伍佰陆拾柒元捌角玖分。 */
    public static String numberToCnUpper(Double amount) {
        if (amount == null) return "";
        if (amount < 0) return "负" + numberToCnUpper(-amount);
        long fenTotal = new BigDecimal(amount * 100).setScale(0, RoundingMode.HALF_EVEN).longValue();
        long integer = fenTotal / 100;
        long frac = fenTotal % 100;
        long jiao = frac / 10;
        long fen = frac % 10;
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
                int unitPos = pos % 4, bigPos = pos / 4;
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
                    if (Long.parseLong(group) != 0 && bigPos < BIG.length) out.append(BIG[bigPos]);
                }
            }
            intStr = out + "元";
        }
        if (jiao == 0 && fen == 0) return (intStr.isEmpty() ? "零元" : intStr) + "整";
        StringBuilder sb = new StringBuilder(intStr);
        if (jiao != 0) sb.append(DIGITS.charAt((int) jiao)).append("角");
        else if (integer != 0) sb.append("零");
        if (fen != 0) sb.append(DIGITS.charAt((int) fen)).append("分");
        return sb.toString();
    }

    private static final Map<Character, Integer> CN_DIGIT = new HashMap<>();
    private static final Map<Character, Integer> CN_SMALL = new HashMap<>();
    private static final Map<Character, Long> CN_BIG = new HashMap<>();
    static {
        for (int i = 0; i < DIGITS.length(); i++) CN_DIGIT.put(DIGITS.charAt(i), i);
        CN_DIGIT.put('两', 2);
        CN_DIGIT.put('〇', 0);
        CN_SMALL.put('拾', 10);
        CN_SMALL.put('佰', 100);
        CN_SMALL.put('仟', 1000);
        CN_BIG.put('万', 10000L);
        CN_BIG.put('亿', 100000000L);
    }
    private static final Pattern JIAO = Pattern.compile("([零壹贰叁肆伍陆柒捌玖])角");
    private static final Pattern FEN = Pattern.compile("([零壹贰叁肆伍陆柒捌玖])分");

    /** 大写金额转小写（用于核对大小写是否一致）。 */
    public static Double cnUpperToNumber(String text) {
        if (text == null) return null;
        String t = text.replace("圆", "元").replace("整", "").replace("正", "").strip();
        if (t.isEmpty()) return null;
        double total = 0.0;
        int section = 0;
        int number = 0;
        String yuanPart, rest;
        int idx = t.indexOf('元');
        if (idx >= 0) {
            yuanPart = t.substring(0, idx);
            rest = t.substring(idx + 1);
        } else if (t.indexOf('角') >= 0 || t.indexOf('分') >= 0) {
            yuanPart = "";
            rest = t;
        } else {
            yuanPart = t;
            rest = "";
        }
        for (int i = 0; i < yuanPart.length(); i++) {
            char ch = yuanPart.charAt(i);
            Integer d = CN_DIGIT.get(ch);
            if (d != null) {
                number = d;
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
        Matcher jiao = JIAO.matcher(rest);
        Matcher fen = FEN.matcher(rest);
        if (jiao.find()) {
            Integer d = CN_DIGIT.get(jiao.group(1).charAt(0));
            if (d != null) total += d / 10.0;
        }
        if (fen.find()) {
            Integer d = CN_DIGIT.get(fen.group(1).charAt(0));
            if (d != null) total += d / 100.0;
        }
        return round2(total);
    }

    // ---------------------------------------------------------------- 分词与相似度

    private static final JiebaSegmenter SEGMENTER = new JiebaSegmenter();
    private static final Set<String> STOP = new HashSet<>(Arrays.asList(
            ("的 了 和 与 及 或 等 对 在 为 是 将 由 于 并 其 之 以 按 向 本 该 此 有 无 应 须 可 不 中 上 下 内 外 "
                    + "项目 公告 采购 招标 公开 年度 一批 服务 工程 关于 进行 相关 要求").split(" ")));
    private static final Pattern PUNCT = Pattern.compile("^[\\W_]+$", Pattern.UNICODE_CHARACTER_CLASS);

    public static List<String> tokenize(String text) {
        return tokenize(text, false);
    }

    public static List<String> tokenize(String text, boolean keepStop) {
        List<String> out = new ArrayList<>();
        String src = text == null ? "" : text;
        List<String> words;
        try {
            words = SEGMENTER.sentenceProcess(src);
        } catch (Exception e) {
            words = List.of();
        }
        for (String raw : words) {
            String w = raw.strip().toLowerCase(Locale.ROOT);
            if (w.isEmpty() || PUNCT.matcher(w).matches()) continue;
            if (cpLen(w) == 1 && !w.codePoints().allMatch(Character::isLetterOrDigit)) continue;
            if (!keepStop && STOP.contains(w)) continue;
            out.add(w);
        }
        return out;
    }

    public static long simhash64(String text) {
        Map<String, Integer> weights = new LinkedHashMap<>();
        for (String tok : tokenize(text)) weights.merge(tok, 1, Integer::sum);
        if (weights.isEmpty()) return 0L;
        int[] v = new int[64];
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("MD5");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        for (Map.Entry<String, Integer> e : weights.entrySet()) {
            byte[] digest = md.digest(e.getKey().getBytes(StandardCharsets.UTF_8));
            long h = 0L;
            for (int i = 0; i < 8; i++) h = (h << 8) | (digest[i] & 0xFFL);
            int w = e.getValue();
            for (int i = 0; i < 64; i++) v[i] += ((h >>> i) & 1L) != 0 ? w : -w;
        }
        long out = 0L;
        for (int i = 0; i < 64; i++) {
            if (v[i] > 0) out |= (1L << i);
        }
        return out;
    }

    public static int hamming(long a, long b) {
        return Long.bitCount(a ^ b);
    }

    private static final Pattern SHINGLE_WS = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern SHINGLE_CLEAN = Pattern.compile("[【】\\[\\]（）()：:，,。.；;、|#\\-*]");

    public static Set<String> shingles(String text) {
        return shingles(text, 8);
    }

    public static Set<String> shingles(String text, int k) {
        String t = SHINGLE_WS.matcher(text == null ? "" : text).replaceAll("");
        t = SHINGLE_CLEAN.matcher(t).replaceAll("");
        int[] cps = t.codePoints().toArray();
        Set<String> out = new LinkedHashSet<>();
        if (cps.length <= k) {
            if (cps.length > 0) out.add(t);
            return out;
        }
        for (int i = 0; i <= cps.length - k; i++) {
            out.add(new String(cps, i, k));
        }
        return out;
    }

    public static double jaccard(Set<String> a, Set<String> b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) return 0.0;
        int inter = 0;
        for (String s : a) if (b.contains(s)) inter++;
        int union = a.size() + b.size() - inter;
        return union == 0 ? 0.0 : (double) inter / union;
    }

    /** a 中有多大比例出现在 b 里（用于判断「抄了多少」）。 */
    public static double containment(Set<String> a, Set<String> b) {
        if (a == null || a.isEmpty()) return 0.0;
        if (b == null) b = Set.of();
        int inter = 0;
        for (String s : a) if (b.contains(s)) inter++;
        return (double) inter / a.size();
    }

    private static final Pattern KEYWORD_SPLIT = Pattern.compile("[,，;；、\\s\\n]+", Pattern.UNICODE_CHARACTER_CLASS);

    public static List<String> splitKeywords(String text) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        for (String p : KEYWORD_SPLIT.split(text, -1)) {
            String s = p.strip();
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }

    /** 小规模语料的 BM25 检索（资料库方案素材、历史标书段落）。 */
    public static final class BM25 {
        public final List<String> docs;
        public final List<List<String>> toks;
        public final double k1;
        public final double b;
        public final double avgdl;
        private final Map<String, Double> idf;
        private final List<Map<String, Integer>> tf;

        public BM25(List<String> docs) {
            this(docs, 1.5, 0.75);
        }

        public BM25(List<String> docs, double k1, double b) {
            this.docs = docs == null ? new ArrayList<>() : new ArrayList<>(docs);
            this.toks = new ArrayList<>();
            this.tf = new ArrayList<>();
            this.k1 = k1;
            this.b = b;
            int totalLen = 0;
            Map<String, Integer> df = new HashMap<>();
            for (String d : this.docs) {
                List<String> t = tokenize(d);
                this.toks.add(t);
                totalLen += t.size();
                Map<String, Integer> counts = new LinkedHashMap<>();
                for (String w : t) counts.merge(w, 1, Integer::sum);
                this.tf.add(counts);
                for (String w : new HashSet<>(t)) df.merge(w, 1, Integer::sum);
            }
            int n = this.toks.size();
            this.avgdl = n == 0 ? 0.0 : (double) totalLen / n;
            Map<String, Double> idfMap = new HashMap<>();
            for (Map.Entry<String, Integer> e : df.entrySet()) {
                int f = e.getValue();
                idfMap.put(e.getKey(), Math.log(1.0 + (n - f + 0.5) / (f + 0.5)));
            }
            this.idf = idfMap;
        }

        public List<Double> scores(String query) {
            List<String> qt = tokenize(query);
            List<Double> out = new ArrayList<>();
            for (int i = 0; i < tf.size(); i++) {
                Map<String, Integer> tfMap = tf.get(i);
                int dl = toks.get(i).isEmpty() ? 1 : toks.get(i).size();
                double s = 0.0;
                for (String w : qt) {
                    Integer f = tfMap.get(w);
                    if (f == null) continue;
                    double idfVal = idf.getOrDefault(w, 0.0);
                    double denom = f + k1 * (1 - b + b * dl / (avgdl == 0.0 ? 1.0 : avgdl));
                    s += idfVal * f * (k1 + 1) / denom;
                }
                out.add(s);
            }
            return out;
        }

        public List<Map.Entry<Integer, Double>> top(String query, int k, double minScore) {
            List<Double> sc = scores(query);
            List<Integer> ranked = new ArrayList<>();
            for (int i = 0; i < sc.size(); i++) ranked.add(i);
            ranked.sort((a, c) -> Double.compare(sc.get(c), sc.get(a)));
            List<Map.Entry<Integer, Double>> out = new ArrayList<>();
            int limit = Math.min(Math.max(k, 0), ranked.size());
            for (int j = 0; j < limit; j++) {
                int i = ranked.get(j);
                if (sc.get(i) >= minScore) out.add(new AbstractMap.SimpleImmutableEntry<>(i, sc.get(i)));
            }
            return out;
        }

        public List<Map.Entry<Integer, Double>> top(String query) {
            return top(query, 5, 0.1);
        }
    }

    private static final Pattern PARA_SPLIT = Pattern.compile("\\n\\s*\\n|\\n(?=#)", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern SENT_SPLIT = Pattern.compile("(?<=[。；！？])");

    /** 按段落切块，过长段落再按句号切。 */
    public static List<String> chunkText(String text) {
        return chunkText(text, 600);
    }

    public static List<String> chunkText(String text, int maxChars) {
        String src = text == null ? "" : text;
        List<String> paras = new ArrayList<>();
        for (String p : PARA_SPLIT.split(src, -1)) {
            String ps = p.strip();
            if (!ps.isEmpty()) paras.add(ps);
        }
        List<String> out = new ArrayList<>();
        String buf = "";
        for (String p : paras) {
            if (cpLen(p) > maxChars) {
                if (!buf.isEmpty()) {
                    out.add(buf);
                    buf = "";
                }
                String[] sents = SENT_SPLIT.split(p);
                StringBuilder cur = new StringBuilder();
                for (String s : sents) {
                    if (cpLen(cur.toString()) + cpLen(s) > maxChars && cur.length() > 0) {
                        out.add(cur.toString());
                        cur.setLength(0);
                    }
                    cur.append(s);
                }
                if (cur.length() > 0) out.add(cur.toString());
                continue;
            }
            if (cpLen(buf) + cpLen(p) + 1 > maxChars && !buf.isEmpty()) {
                out.add(buf);
                buf = "";
            }
            buf = (buf + "\n" + p).strip();
        }
        if (!buf.isEmpty()) out.add(buf);
        return out;
    }

    // ---------------------------------------------------------------- internal helpers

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
}
