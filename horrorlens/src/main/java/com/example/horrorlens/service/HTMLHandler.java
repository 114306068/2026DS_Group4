package com.example.horrorlens.service;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 網頁爬蟲與解析模組 (HTMLHandler)：
 * 使用 Jsoup 連線抓取網頁，過濾導覽列與頁尾雜訊，擷取標題、內文、Meta Description 與子連結。
 */
@Service
public class HTMLHandler {

    // 縮短單頁逾時至 1.8 秒，避免遇到 Cloudflare / 防爬蟲網站時拖慢整體搜尋體感
    private static final int TIMEOUT_MS = 1800;
    private static final String USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    public Document fetch(String url) {
        try {
            return Jsoup.connect(url)
                .userAgent(USER_AGENT)
                .timeout(TIMEOUT_MS)
                .followRedirects(true)
                .ignoreHttpErrors(true)
                .get();
        } catch (Exception e) {
            return null;
        }
    }

    public String getTitle(Document doc) {
        if (doc == null) return "";
        return doc.title() != null ? doc.title().trim() : "";
    }

    public String getMetaDescription(Document doc) {
        if (doc == null) return "";
        Element metaDesc = doc.selectFirst("meta[name=description]");
        if (metaDesc != null && !metaDesc.attr("content").isEmpty()) {
            return metaDesc.attr("content").trim();
        }
        Element ogDesc = doc.selectFirst("meta[property=og:description]");
        if (ogDesc != null && !ogDesc.attr("content").isEmpty()) {
            return ogDesc.attr("content").trim();
        }
        return "";
    }

    /**
     * 針對報告 Challenge 2a 優化：移除 header / nav / footer / script 等雜訊標籤，
     * 只擷取文章主體文字，避免側邊欄無關文字灌水。
     */
    public String getBodyText(Document doc) {
        if (doc == null || doc.body() == null) return "";
        Document clone = doc.clone();
        clone.select("script, style, nav, header, footer, aside, .sidebar, .menu, .ads").remove();
        String text = clone.body().text();
        // 限制單頁最多保留 6000 字元，兼顧準確度與記憶體效能
        return text.length() > 6000 ? text.substring(0, 6000) : text;
    }

    /**
     * 擷取網頁內的有效子連結（排除錨點 #、登入頁、社群分享連結）
     */
    public List<String> getSubLinks(Document doc, String baseUrl, int limit) {
        Set<String> links = new LinkedHashSet<>();
        if (doc == null) return new ArrayList<>();

        String baseHost = extractHost(baseUrl);
        // 根網頁的正規化鍵（同時考慮原始網址與重新導向後的最終網址），避免子網頁與主網頁重複
        Set<String> selfKeys = new java.util.HashSet<>();
        selfKeys.add(normalizeUrl(baseUrl));
        if (doc.location() != null && !doc.location().isEmpty()) {
            selfKeys.add(normalizeUrl(doc.location()));
        }
        Element canonical = doc.selectFirst("link[rel=canonical]");
        if (canonical != null && !canonical.absUrl("href").isEmpty()) {
            selfKeys.add(normalizeUrl(canonical.absUrl("href")));
        }
        Set<String> seenKeys = new java.util.HashSet<>();
        Elements anchors = doc.select("a[href]");

        for (Element a : anchors) {
            String absUrl = a.absUrl("href").trim();
            if (absUrl.isEmpty() || !absUrl.startsWith("http")) continue;
            // 去除頁內錨點
            int hashIdx = absUrl.indexOf('#');
            if (hashIdx != -1) {
                absUrl = absUrl.substring(0, hashIdx);
            }
            String key = normalizeUrl(absUrl);
            if (selfKeys.contains(key) || isNoiseUrl(absUrl)) continue;
            if (!seenKeys.add(key)) continue;

            // 優先收錄同網站的相關文章連結，或知名影評/維基百科連結
            String linkHost = extractHost(absUrl);
            if (linkHost.equals(baseHost) || isTrustedMovieDomain(linkHost)) {
                links.add(absUrl);
            }

            if (links.size() >= limit) {
                break;
            }
        }
        return new ArrayList<>(links);
    }

    /**
     * 將網址正規化為比對用的鍵：去除錨點 (#、#:~:text=)、協定、www./m. 前綴、結尾斜線，
     * 並解碼 %XX，使「同一頁的不同寫法」能被判定為相同。
     */
    public String normalizeUrl(String url) {
        if (url == null) return "";
        String u = url.trim();
        int hashIdx = u.indexOf('#');
        if (hashIdx != -1) u = u.substring(0, hashIdx);
        try {
            u = java.net.URLDecoder.decode(u.replace("+", "%2B"), java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception ignored) {
        }
        u = u.replaceFirst("(?i)^https?://", "");
        u = u.replaceFirst("(?i)^www\\.", "");
        u = u.replaceFirst("(?i)^([a-z]{2,3})\\.m\\.wikipedia\\.org", "$1.wikipedia.org");
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        int slash = u.indexOf('/');
        String host = slash == -1 ? u : u.substring(0, slash);
        String rest = slash == -1 ? "" : u.substring(slash);
        return host.toLowerCase() + rest;
    }

    private String extractHost(String url) {
        try {
            String host = URI.create(url).getHost();
            return host != null ? host.toLowerCase() : "";
        } catch (Exception e) {
            return "";
        }
    }

    private boolean isTrustedMovieDomain(String host) {
        return host.contains("wikipedia.org") || host.contains("imdb.com")
            || host.contains("atmovies.com.tw") || host.contains("rottentomatoes.com")
            || host.contains("letterboxd.com") || host.contains("vocus.cc");
    }

    private boolean isNoiseUrl(String url) {
        String lower = url.toLowerCase();
        return lower.contains("login") || lower.contains("signup") || lower.contains("register")
            || lower.contains("share=") || lower.contains("facebook.com") || lower.contains("twitter.com")
            || lower.contains("x.com") || lower.contains("line.me") || lower.endsWith(".pdf")
            || lower.endsWith(".jpg") || lower.endsWith(".png");
    }
}