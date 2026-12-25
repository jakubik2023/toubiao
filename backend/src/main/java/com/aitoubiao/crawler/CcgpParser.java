package com.aitoubiao.crawler;

import com.aitoubiao.common.Time;
import com.aitoubiao.service.TextUtil;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 中国政府采购网（www.ccgp.gov.cn）采集器（移植自 app/crawler/ccgp.py）。 */
public final class CcgpParser {
    private CcgpParser() {}

    public static final String BASE = "http://www.ccgp.gov.cn/cggg/";

    public static final Map<String, Map<String, Object>> CHANNELS = new LinkedHashMap<>();
    static {
        channel("zygg/gkzb", "中央·公开招标", true);
        channel("dfgg/gkzb", "地方·公开招标", true);
        channel("zygg/jzxcs", "中央·竞争性磋商", false);
        channel("dfgg/jzxcs", "地方·竞争性磋商", true);
        channel("zygg/jzxtp", "中央·竞争性谈判", false);
        channel("dfgg/jzxtp", "地方·竞争性谈判", false);
        channel("zygg/xjgg", "中央·询价", false);
        channel("dfgg/xjgg", "地方·询价", false);
        channel("dfgg/dylyly", "地方·单一来源", false);
        channel("zygg/gzgg", "中央·更正公告", true);
        channel("dfgg/gzgg", "地方·更正公告", true);
        channel("zygg/zbgg", "中央·中标公告", true);
        channel("dfgg/zbgg", "地方·中标公告", true);
        channel("dfgg/cjgg", "地方·成交公告", true);
        channel("dfgg/qtgg", "地方·其他公告", true);
    }
    private static void channel(String key, String label, boolean verified) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("label", label);
        m.put("verified", verified);
        CHANNELS.put(key, m);
    }

    public static final List<String> DEFAULT_CHANNELS = List.of(
            "zygg/gkzb", "dfgg/gkzb", "dfgg/jzxcs", "zygg/gzgg", "dfgg/gzgg", "zygg/zbgg", "dfgg/zbgg", "dfgg/cjgg");

    private static final Map<String, String> CH_LABEL = new LinkedHashMap<>();
    static {
        CH_LABEL.put("gkzb", "公开招标");
        CH_LABEL.put("jzxcs", "竞争性磋商");
        CH_LABEL.put("jzxtp", "竞争性谈判");
        CH_LABEL.put("xjgg", "询价公告");
        CH_LABEL.put("dylyly", "单一来源");
        CH_LABEL.put("gzgg", "更正公告");
        CH_LABEL.put("zbgg", "中标公告");
        CH_LABEL.put("cjgg", "成交公告");
        CH_LABEL.put("qtgg", "其他公告");
        CH_LABEL.put("fblbgg", "废标公告");
    }

    private static final Pattern DETAIL_LINK = Pattern.compile("t\\d{8}_\\d+\\.htm");
    private static final Pattern CHANNEL_IN_URL = Pattern.compile("/cggg/(?:zygg|dfgg)/([a-z]+)/");
    private static final Pattern PUB_RE = Pattern.compile("发布时间[:：]\\s*([\\d\\-: ]{10,19})");
    private static final Pattern REGION_RE = Pattern.compile("地域[:：]\\s*(\\S+)");
    private static final Pattern PURCHASER_RE = Pattern.compile("采购人[:：]\\s*(.+)$");
    private static final Pattern PAGER_RE = Pattern.compile("Pager\\(\\{\\s*size\\s*:\\s*(\\d+)");
    private static final Pattern SEARCH_TOTAL = Pattern.compile("共找到\\s*(?:<[^>]+>)?\\s*(\\d+)");
    private static final Pattern SEARCH_PURCHASER = Pattern.compile("采购人[:：]\\s*([^|]+)");
    private static final Pattern SEARCH_AGENCY = Pattern.compile("代理机构[:：]\\s*([^|]+)");
    private static final Pattern ATTACH_RE = Pattern.compile("\\.(pdf|docx?|xlsx?|zip|rar|7z)(\\?|$)", Pattern.CASE_INSENSITIVE);

    public static String listUrl(String channel, int page) {
        String base = BASE + channel.replaceAll("^/+|/+$", "") + "/";
        return page <= 1 ? base : base + "index_" + (page - 1) + ".htm";
    }

    public static List<Map<String, Object>> parseList(String html, String pageUrl) {
        Document soup = Jsoup.parse(html == null ? "" : html, pageUrl);
        List<Map<String, Object>> items = new ArrayList<>();
        for (Element li : soup.select("ul.c_list_bid li")) {
            Element a = li.selectFirst("a[href]");
            if (a == null) continue;
            String href = a.attr("href").strip();
            if (!DETAIL_LINK.matcher(href).find()) continue;
            String url = Urls.resolve(pageUrl, href);
            String titleAttr = a.attr("title");
            String title = (titleAttr == null || titleAttr.isEmpty() ? a.text().strip() : titleAttr).strip();
            String text = li.text();
            Elements ems = li.select("em");
            String label = "";
            Element bx = li.selectFirst("em[rel=bxlx]");
            if (bx != null) {
                label = bx.text().strip();
            } else {
                Matcher m = CHANNEL_IN_URL.matcher(url);
                if (m.find()) label = CH_LABEL.getOrDefault(m.group(1), "");
            }
            String pub = "";
            String region = "";
            String purchaser = "";
            Matcher m = PUB_RE.matcher(text);
            if (m.find()) pub = TextUtil.parseDatetimeCn(m.group(1));
            m = REGION_RE.matcher(text);
            if (m.find()) region = m.group(1);
            m = PURCHASER_RE.matcher(text);
            if (m.find()) purchaser = m.group(1).strip();
            if (purchaser.isEmpty() && !ems.isEmpty()) {
                purchaser = ems.last().text().strip();
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("url", url);
            item.put("title", TextUtil.oneLine(title));
            item.put("publish_time", pub);
            item.put("region", region);
            item.put("purchaser", purchaser);
            item.put("type_label", label);
            item.put("notice_type", NoticeExtract.classifyNotice(title, label));
            items.add(item);
        }
        return items;
    }

    public static int parsePageCount(String html) {
        Matcher m = PAGER_RE.matcher(html == null ? "" : html);
        return m.find() ? Integer.parseInt(m.group(1)) : 1;
    }

    public static Map<String, Object> parseDetail(String html, String url) {
        Document soup = Jsoup.parse(html == null ? "" : html, url == null ? "" : url);
        String title = "";
        Element h = soup.selectFirst(".vF_detail_header h2");
        if (h == null) h = soup.selectFirst("h2");
        if (h != null) title = TextUtil.oneLine(h.text());
        if (title.isEmpty() && !soup.title().isEmpty()) {
            title = TextUtil.oneLine(soup.title()).split("_")[0];
        }
        String pub = "";
        Element pt = soup.getElementById("pubTime");
        if (pt != null) pub = TextUtil.parseDatetimeCn(pt.text());

        Map<String, Object> table = new LinkedHashMap<>();
        List<Map<String, Object>> attachments = new ArrayList<>();
        Element tdiv = soup.selectFirst("div.table");
        if (tdiv != null) {
            for (Element tr : tdiv.select("tr")) {
                Elements tds = tr.select("td");
                int i = 0;
                while (i < tds.size() - 1) {
                    Element td = tds.get(i);
                    if (td.hasClass("title")) {
                        String k = td.text().strip();
                        String v = tds.get(i + 1).text();
                        if (!k.isEmpty() && !table.containsKey(k)) table.put(k, v);
                        i += 2;
                    } else {
                        i++;
                    }
                }
            }
        }
        for (Element a : soup.select("a.bizDownload")) {
            String fid = a.attr("id").strip();
            String name = a.text().strip();
            if (name.isEmpty()) name = a.attr("title");
            if (name.isEmpty()) name = "附件";
            if (!fid.isEmpty() && !fid.equals("null")) {
                Map<String, Object> att = new LinkedHashMap<>();
                att.put("name", name);
                att.put("url", "http://download.ccgp.gov.cn/oss/download?uuid=" + fid);
                if (!attachments.contains(att)) attachments.add(att);
            }
        }
        Element contentNode = soup.selectFirst("div.vF_detail_content");
        if (contentNode == null) contentNode = soup.selectFirst("div.vF_detail_main");
        if (contentNode == null) contentNode = soup.body();
        if (contentNode != null) {
            for (Element a : contentNode.select("a[href]")) {
                String href = a.attr("href");
                if (ATTACH_RE.matcher(href).find() || href.contains("/oss/download")) {
                    String name = a.text().strip();
                    if (name.isEmpty()) {
                        int slash = href.lastIndexOf('/');
                        name = slash >= 0 ? href.substring(slash + 1) : href;
                    }
                    Map<String, Object> att = new LinkedHashMap<>();
                    att.put("name", name);
                    att.put("url", Urls.resolve(url == null || url.isEmpty() ? "http://www.ccgp.gov.cn/" : url, href));
                    if (!attachments.contains(att)) attachments.add(att);
                }
            }
        }
        String contentText = contentNode != null ? TextUtil.htmlToText(contentNode.html()) : "";
        StringBuilder tableText = new StringBuilder();
        for (Map.Entry<String, Object> e : table.entrySet()) {
            if (tableText.length() > 0) tableText.append("\n");
            tableText.append(e.getKey()).append("：").append(e.getValue());
        }
        String fullText = (tableText + "\n\n" + contentText).strip();
        Map<String, Object> fields = NoticeExtract.extractFields(fullText, table);
        List<Map<String, Object>> winners = NoticeExtract.extractWinners(contentText, soup);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("title", title);
        out.put("publish_time", pub);
        out.put("table", table);
        out.put("content_text", fullText);
        out.put("attachments", attachments);
        out.put("winners", winners);
        out.put("fields", fields);
        return out;
    }

    public record ParsedSearch(List<Map<String, Object>> items, int total) {}

    public static ParsedSearch parseSearch(String html) {
        String src = html == null ? "" : html;
        Document soup = Jsoup.parse(src);
        int total = 0;
        Matcher m = SEARCH_TOTAL.matcher(src);
        if (m.find()) {
            try { total = Integer.parseInt(m.group(1)); } catch (Exception ignored) {}
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (Element li : soup.select("ul.vT-srch-result-list-bid li")) {
            Element a = li.selectFirst("a[href]");
            if (a == null) continue;
            String title = TextUtil.oneLine(a.text()).replace(" ", "");
            Element span = li.selectFirst("span");
            String meta = span != null ? span.text().strip() : "";
            Element p = li.selectFirst("p");
            String snippet = p != null ? p.text().strip() : "";
            String pub = TextUtil.parseDatetimeCn(meta.length() > 25 ? meta.substring(0, 25) : meta);
            String purchaser = "";
            String agency = "";
            Matcher mm = SEARCH_PURCHASER.matcher(meta);
            if (mm.find()) purchaser = mm.group(1).strip();
            mm = SEARCH_AGENCY.matcher(meta);
            if (mm.find()) agency = mm.group(1).strip();
            Elements strongs = li.select("strong");
            String label = strongs.isEmpty() ? "" : strongs.get(0).text().strip();
            String category = strongs.size() > 1 ? strongs.get(1).text().strip() : "";
            String region = "";
            String[] parts = meta.split("\\|", -1);
            for (int i = 0; i < parts.length; i++) {
                String part = parts[i].strip();
                if (!label.isEmpty() && part.contains(label) && i + 1 < parts.length) {
                    String next = parts[i + 1];
                    region = next.isEmpty() ? "" : next.trim().split("\\s+")[0];
                    break;
                }
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("url", a.attr("href").strip());
            item.put("title", title);
            item.put("publish_time", pub);
            item.put("purchaser", purchaser);
            item.put("agency", agency);
            item.put("type_label", label);
            item.put("category", category);
            item.put("region", region);
            item.put("snippet", snippet);
            item.put("notice_type", NoticeExtract.classifyNotice(title, label));
            items.add(item);
        }
        return new ParsedSearch(items, total);
    }

    private static String quote(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8)
                    .replace("+", "%20").replace("%2F", "/").replace("*", "%2A").replace("%7E", "~");
        } catch (Exception e) {
            return s;
        }
    }

    /** start_date / end_date: YYYY-MM-DD。bid_type=1 实测为「公开招标」类。 */
    public static String searchUrl(String keyword, String startDate, String endDate, int page, String bidType) {
        String st = startDate.replace("-", ":");
        String et = endDate.replace("-", ":");
        return "http://search.ccgp.gov.cn/bxsearch?searchtype=1&page_index=" + page
                + "&bidSort=0&pinMu=0&bidType=" + quote(bidType)
                + "&dbselect=bidx&kw=" + quote(keyword)
                + "&start_time=" + quote(st)
                + "&end_time=" + quote(et)
                + "&timeType=2&pppStatus=0";
    }

    public static List<Map<String, Object>> collectList(
            Map<String, Object> cfg, Fetcher fetcher, Predicate<String> isKnown, Consumer<String> log) {
        List<Object> channels = CrawlerValues.list(cfg.get("channels"));
        if (channels.isEmpty()) channels = new ArrayList<>(DEFAULT_CHANNELS);
        int maxPages = CrawlerValues.intOr(cfg.get("max_pages"), 25);
        if (maxPages <= 0) maxPages = 25;
        int lookback = CrawlerValues.intOr(cfg.get("lookback_days"), 3);
        if (lookback <= 0) lookback = 3;
        double interval = CrawlerValues.doubleOr(cfg.get("interval"), 4);
        if (interval <= 0) interval = 4;
        String oldest = Time.now().minusDays(lookback).format(Time.DAY);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object chObj : channels) {
            String ch = String.valueOf(chObj);
            int pagesTotal = maxPages;
            for (int page = 1; page <= maxPages; page++) {
                if (page > pagesTotal) break;
                String url = listUrl(ch, page);
                String html;
                try {
                    html = fetcher.get(url, interval);
                } catch (Fetcher.StopCrawl e) {
                    throw e;
                } catch (Exception e) {
                    log.accept("[" + ch + "] 第" + page + "页抓取失败：" + e.getClass().getSimpleName() + " " + e.getMessage());
                    break;
                }
                if (page == 1) pagesTotal = Math.min(maxPages, parsePageCount(html));
                List<Map<String, Object>> items = parseList(html, url);
                if (items.isEmpty()) {
                    log.accept("[" + ch + "] 第" + page + "页没有解析到公告，停止该栏目");
                    break;
                }
                int known = 0;
                int tooOld = 0;
                for (Map<String, Object> it : items) {
                    it.put("channel", ch);
                    if (isKnown.test(CrawlerValues.str(it.get("url")))) known++;
                    String pt = CrawlerValues.str(it.get("publish_time"));
                    if (!pt.isEmpty() && pt.length() >= 10 && pt.substring(0, 10).compareTo(oldest) < 0) tooOld++;
                    out.add(it);
                }
                if (known == items.size()) {
                    log.accept("[" + ch + "] 第" + page + "页全部已采集，增量停止");
                    break;
                }
                if (tooOld == items.size()) {
                    log.accept("[" + ch + "] 第" + page + "页均早于 " + oldest + "，停止");
                    break;
                }
            }
        }
        return out;
    }

    public static List<Map<String, Object>> collectSearch(
            Map<String, Object> cfg, Fetcher fetcher, List<String> keywords, Consumer<String> log) {
        int days = CrawlerValues.intOr(cfg.get("days"), 2);
        if (days <= 0) days = 2;
        int pages = CrawlerValues.intOr(cfg.get("pages"), 1);
        if (pages <= 0) pages = 1;
        double interval = Math.max(20.0, CrawlerValues.doubleOr(cfg.get("interval"), 30));
        String bidType = CrawlerValues.str(cfg.get("bid_type"));
        if (bidType.isEmpty()) bidType = "1";
        String end = Time.now().format(Time.DAY);
        String start = Time.now().minusDays(days).format(Time.DAY);
        int limit = CrawlerValues.intOr(cfg.get("max_keywords"), 10);
        if (limit <= 0) limit = 10;
        List<Map<String, Object>> out = new ArrayList<>();
        int kwCount = 0;
        for (String kw : keywords) {
            if (kwCount >= limit) break;
            kwCount++;
            for (int page = 1; page <= pages; page++) {
                String url = searchUrl(kw, start, end, page, bidType);
                String html = fetcher.get(url, interval);
                ParsedSearch parsed = parseSearch(html);
                log.accept("[搜索「" + kw + "」] 第" + page + "页 " + parsed.items().size() + " 条（共 " + parsed.total() + " 条）");
                for (Map<String, Object> it : parsed.items()) {
                    it.put("search_keyword", kw);
                    out.add(it);
                }
                if (parsed.items().size() < 20) break;
            }
        }
        return out;
    }
}
