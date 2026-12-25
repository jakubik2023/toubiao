package com.aitoubiao.crawler;

import com.aitoubiao.common.Json;
import com.aitoubiao.common.Time;
import com.aitoubiao.service.TextUtil;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** 全国公共资源交易平台（www.ggzy.gov.cn）采集器 —— 实验性（移植自 ggzy.py）。 */
public final class GgzyParser {
    private GgzyParser() {}

    public static final String API = "https://www.ggzy.gov.cn/information/pubTradingInfo/getTradList";
    public static final String REFERER = "https://www.ggzy.gov.cn/deal/dealList.html";
    public static final Map<String, String> CLASSIFY = new LinkedHashMap<>();
    static {
        CLASSIFY.put("01", "工程建设");
        CLASSIFY.put("02", "政府采购");
        CLASSIFY.put("03", "土地使用权");
        CLASSIFY.put("04", "矿业权");
        CLASSIFY.put("05", "国有产权");
        CLASSIFY.put("90", "其他");
    }

    public static List<Map<String, Object>> parseRecords(Map<String, Object> data) {
        List<Map<String, Object>> items = new ArrayList<>();
        Map<String, Object> inner = data == null ? null : CrawlerValues.map(data.get("data"));
        List<Map<String, Object>> recs = inner == null ? List.of() : CrawlerValues.mapList(inner.get("records"));
        for (Map<String, Object> r : recs) {
            String url = CrawlerValues.str(r.get("url")).strip();
            if (url.isEmpty()) continue;
            url = Urls.resolve("https://www.ggzy.gov.cn/", url);
            String title = TextUtil.oneLine(CrawlerValues.str(r.get("title")));
            String label = CrawlerValues.str(r.get("informationTypeText"));
            String category = java.util.stream.Stream.of(
                            CrawlerValues.str(r.get("businessTypeText")),
                            CrawlerValues.str(r.get("industryTypeText")))
                    .filter(x -> !x.isEmpty())
                    .reduce((a, b) -> a + " / " + b).orElse("");
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("url", url);
            item.put("title", title);
            item.put("publish_time", TextUtil.parseDatetimeCn(CrawlerValues.str(r.get("publishTime"))));
            item.put("region", CrawlerValues.str(r.get("provinceText")));
            item.put("purchaser", "");
            item.put("type_label", label);
            item.put("category", category);
            item.put("platform", CrawlerValues.str(r.get("transactionSourcesPlatformText")));
            item.put("notice_type", NoticeExtract.classifyNotice(title, label));
            items.add(item);
        }
        return items;
    }

    public static List<Map<String, Object>> collect(
            Map<String, Object> cfg, Fetcher fetcher, Predicate<String> isKnown, Consumer<String> log) {
        int pages = CrawlerValues.intOr(cfg.get("max_pages"), 3);
        if (pages <= 0) pages = 3;
        double interval = Math.max(15.0, CrawlerValues.doubleOr(cfg.get("interval"), 30));
        int days = CrawlerValues.intOr(cfg.get("days"), 1);
        if (days <= 0) days = 1;
        List<Object> classifyList = CrawlerValues.list(cfg.get("classify"));
        if (classifyList.isEmpty()) classifyList = new ArrayList<>(List.of("02", "01"));
        String keyword = CrawlerValues.str(cfg.get("keyword")).strip();
        String end = Time.now().format(Time.DAY);
        String begin = Time.now().minusDays(days).format(Time.DAY);
        String dealTime = CrawlerValues.str(cfg.get("deal_time"));
        if (dealTime.isEmpty()) dealTime = "02";
        boolean useDateRange = CrawlerValues.truthy(cfg.get("use_date_range"));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object clObj : classifyList) {
            String cl = String.valueOf(clObj);
            String label = CLASSIFY.getOrDefault(cl, cl);
            for (int page = 1; page <= pages; page++) {
                Map<String, String> form = new LinkedHashMap<>();
                form.put("SOURCE_TYPE", "1");
                form.put("DEAL_TIME", dealTime);
                form.put("DEAL_CLASSIFY", cl);
                form.put("PAGENUMBER", String.valueOf(page));
                if (useDateRange) {
                    form.put("TIMEBEGIN", begin);
                    form.put("TIMEEND", end);
                }
                if (!keyword.isEmpty()) form.put("FINDTXT", keyword);
                Map<String, String> headers = new LinkedHashMap<>();
                headers.put("Referer", REFERER);
                headers.put("X-Pass-Token", "");
                headers.put("Content-Type", "application/x-www-form-urlencoded");
                Fetcher.Response r = fetcher.postForm(API, form, headers, interval);
                Object parsed = Json.parse(r.body(), null);
                Map<String, Object> data = parsed instanceof Map ? CrawlerValues.map(parsed) : null;
                if (data == null) {
                    throw new Fetcher.StopCrawl("全国公共资源交易平台返回的不是数据（可能被拦截），已停止");
                }
                Object codeObj = data.get("code");
                int code = -1;
                if (codeObj instanceof Number n) code = n.intValue();
                else if (codeObj != null) {
                    try { code = (int) Double.parseDouble(String.valueOf(codeObj).strip()); } catch (Exception ignored) {}
                }
                if (code == 800) {
                    throw new Fetcher.StopCrawl("全国公共资源交易平台提示「操作过于频繁」，已停止并暂停该来源");
                }
                if (code == 829) {
                    throw new Fetcher.StopCrawl("全国公共资源交易平台要求输入验证码，系统不会自动识别验证码，已暂停该来源；可降低频率或改用人工导入");
                }
                if (code == 804) {
                    log.accept("[" + label + "] 平台要求细化查询条件，跳过");
                    break;
                }
                if (code != 200) {
                    log.accept("[" + label + "] 平台返回 " + codeObj + "：" + CrawlerValues.str(data.get("message")));
                    break;
                }
                List<Map<String, Object>> items = parseRecords(data);
                log.accept("[" + label + "] 第" + page + "页 " + items.size() + " 条");
                if (items.isEmpty()) break;
                int known = 0;
                for (Map<String, Object> it : items) {
                    if (isKnown.test(CrawlerValues.str(it.get("url")))) known++;
                    out.add(it);
                }
                if (known == items.size()) break;
            }
        }
        return out;
    }
}
