package com.aitoubiao.crawler;

import java.net.URI;
import java.net.URL;

/** URL 解析（等价于 Python urljoin 的常用场景）。 */
public final class Urls {
    private Urls() {}

    public static String resolve(String base, String href) {
        if (href == null) href = "";
        href = href.trim();
        if (href.startsWith("http://") || href.startsWith("https://")) return href;
        if (base == null || base.isEmpty()) return href;
        try {
            URI b = URI.create(base);
            if (href.startsWith("//")) return b.getScheme() + ":" + href;
            return b.resolve(href).toString();
        } catch (Exception e) {
            try {
                return new URL(new URL(base), href).toString();
            } catch (Exception e2) {
                return href;
            }
        }
    }

    public static String host(String url) {
        if (url == null || url.isEmpty()) return "";
        try {
            String h = URI.create(url).getHost();
            if (h != null) return h;
        } catch (Exception ignored) {}
        try {
            return new URL(url).getHost();
        } catch (Exception e) {
            return "";
        }
    }
}
