package com.aitoubiao.crawler;

import com.aitoubiao.service.TextUtil;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 通用网页解析：任意公告详情页的正文/标题/附件提取，自定义列表页的条目提取（移植自 generic.py）。 */
public final class GenericParser {
    private GenericParser() {}

    private static final Pattern NOTICE_WORDS = Pattern.compile("公告|招标|采购|磋商|谈判|询价|中标|成交|结果|比选|遴选|更正|澄清|候选人|单一来源|意向");
    private static final Pattern ATTACH_RE = Pattern.compile("\\.(pdf|docx?|xlsx?|zip|rar|7z|wps)(\\?|$)", Pattern.CASE_INSENSITIVE);
    private static final Pattern PUB_RE = Pattern.compile("(?:发布时间|发布日期|公告时间|信息时间)[:：]?\\s*([0-9]{4}[^\\n]{4,20})");
    private static final String[] MAIN_SELECTORS = {
            "div.vF_detail_content", "#content", ".content", ".article", "article", ".detail", "#detail",
            ".ewb-article", ".news_content", ".con", ".main-text", ".TRS_Editor"
    };

    private static double linkDensity(Element node) {
        String text = node.text();
        if (text.isEmpty()) return 1.0;
        int links = 0;
        for (Element a : node.select("a")) links += a.text().length();
        return (double) links / Math.max(text.length(), 1);
    }

    /** 找正文所在节点：文字最多、链接密度低的块。 */
    public static Element mainNode(Document soup) {
        for (String sel : MAIN_SELECTORS) {
            Element n = soup.selectFirst(sel);
            if (n != null && n.text().strip().length() > 200) return n;
        }
        Element best = null;
        double bestScore = 0.0;
        for (Element n : soup.select("div, td, section, article")) {
            String txt = n.text();
            if (txt.strip().length() < 150) continue;
            double ld = linkDensity(n);
            if (ld > 0.4) continue;
            double score = txt.length() * (1 - ld);
            int depth = 0;
            for (Element p = n.parent(); p != null; p = p.parent()) depth++;
            score += depth * 0.5;
            if (score > bestScore) {
                best = n;
                bestScore = score;
            }
        }
        if (best != null) return best;
        return soup.body() != null ? soup.body() : soup;
    }

    public static Map<String, Object> parseDetail(String html, String url) {
        Document soup = Jsoup.parse(html == null ? "" : html, url == null ? "" : url);
        soup.select("script, style, noscript, header, footer, nav").remove();
        String title = "";
        for (String sel : new String[]{"h1", ".title", "h2", "h3"}) {
            Element n = soup.selectFirst(sel);
            if (n != null) {
                String txt = n.text().strip();
                if (txt.length() >= 6 && txt.length() <= 150) {
                    title = TextUtil.oneLine(n.text());
                    break;
                }
            }
        }
        if (title.isEmpty() && !soup.title().isEmpty()) {
            title = TextUtil.oneLine(soup.title()).split("_")[0].split("-")[0];
        }
        Element node = mainNode(soup);
        String text = node != null ? TextUtil.htmlToText(node.html()) : "";
        String pub = "";
        Matcher m = PUB_RE.matcher(soup.text());
        if (m.find()) pub = TextUtil.parseDatetimeCn(m.group(1));
        List<Map<String, Object>> attachments = new ArrayList<>();
        for (Element a : soup.select("a[href]")) {
            String href = a.attr("href").strip();
            if (ATTACH_RE.matcher(href).find() || href.toLowerCase().contains("download")) {
                String name = a.text().strip();
                if (name.isEmpty()) {
                    int slash = href.lastIndexOf('/');
                    name = slash >= 0 ? href.substring(slash + 1) : href;
                }
                Map<String, Object> att = new LinkedHashMap<>();
                att.put("name", name);
                att.put("url", Urls.resolve(url == null ? "" : url, href));
                if (CrawlerValues.str(att.get("url")).startsWith("http") && !attachments.contains(att)) {
                    attachments.add(att);
                }
            }
        }
        if (attachments.size() > 20) attachments = new ArrayList<>(attachments.subList(0, 20));
        Map<String, Object> fields = NoticeExtract.extractFields(text, null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("title", title);
        out.put("publish_time", pub);
        out.put("table", new LinkedHashMap<String, Object>());
        out.put("content_text", text);
        out.put("attachments", attachments);
        out.put("winners", NoticeExtract.extractWinners(text, soup));
        out.put("fields", fields);
        return out;
    }

    public static List<Map<String, Object>> parseList(String html, String pageUrl, Map<String, Object> cfg) {
        Document soup = Jsoup.parse(html == null ? "" : html, pageUrl == null ? "" : pageUrl);
        if (cfg == null) cfg = Map.of();
        String itemSel = CrawlerValues.str(cfg.get("item_selector")).strip();
        String pat = CrawlerValues.str(cfg.get("link_pattern")).strip();
        Pattern linkRe = pat.isEmpty() ? null : Pattern.compile(pat);
        Elements nodes;
        if (!itemSel.isEmpty()) nodes = soup.select(itemSel);
        else nodes = soup.select("a[href]");
        List<Map<String, Object>> items = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Element n : nodes) {
            Element a = "a".equals(n.tagName()) ? n : n.selectFirst("a[href]");
            if (a == null || a.attr("href").isEmpty()) continue;
            String href = a.attr("href").strip();
            if (href.startsWith("javascript") || href.startsWith("#") || href.startsWith("mailto")) continue;
            if (linkRe != null && !linkRe.matcher(href).find()) continue;
            String titleAttr = a.attr("title");
            String title = TextUtil.oneLine(titleAttr == null || titleAttr.isEmpty() ? a.text() : titleAttr);
            if (itemSel.isEmpty() && linkRe == null) {
                if (title.length() < 8 || !NOTICE_WORDS.matcher(title).find()) continue;
            }
            String url = Urls.resolve(pageUrl == null ? "" : pageUrl, href);
            if (seen.contains(url)) continue;
            seen.add(url);
            String ctx;
            if (!"a".equals(n.tagName())) ctx = n.text();
            else ctx = a.parent() != null ? a.parent().text() : "";
            String pub = TextUtil.parseDatetimeCn(ctx.replace(title, ""));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("url", url);
            item.put("title", title);
            item.put("publish_time", pub);
            item.put("region", CrawlerValues.str(cfg.get("region")));
            item.put("purchaser", "");
            item.put("type_label", "");
            item.put("notice_type", NoticeExtract.classifyNotice(title));
            items.add(item);
        }
        return items;
    }
}
