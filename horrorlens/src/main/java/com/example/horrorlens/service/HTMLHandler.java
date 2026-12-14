package com.example.horrorlens.service;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 網頁抓取與 DOM 解析處理器 (HTMLHandler)：
 * 直接提取主網頁裡面所有的有效超連結（<a href>），交由 WebTree 的 PriorityQueue 計分排序。
 */
@Service
public class HTMLHandler {

    private static final String USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    private static final Pattern NOISE_PATH_PATTERN = Pattern.compile(
        "(?i)(javascript:|mailto:|tel:|#|\\.jpg$|\\.jpeg$|\\.png$|\\.gif$|\\.svg$|\\.webp$|\\.pdf$|\\.css$|\\.js$)"
    );

    public record LinkItem(String url, String title) {}

    public Document fetch(String url) {
        return fetch(url, 2200);
    }

    public Document fetch(String url, int timeoutMs) {
        if (url == null || url.isBlank()) return null;
        try {
            return Jsoup.connect(url)
                .userAgent(USER_AGENT)
                .header("Accept-Language", "zh-TW,zh;q=0.9,en-US;q=0.8,en;q=0.7")
                .timeout(timeoutMs)
                .followRedirects(true)
                .ignoreHttpErrors(true)
                .get();
        } catch (Exception e) {
            return null;
        }
    }

    public String getTitle(Document doc) {
        if (doc == null) return "";
        String ogTitle = doc.select("meta[property=og:title]").attr("content").trim();
        String rawTitle = !ogTitle.isEmpty() ? ogTitle : (doc.title() != null ? doc.title().trim() : "");
        return normalizeTitle(rawTitle);
    }

    /**
     * 將 Instagram / Threads / X 等把整篇貼文塞進 <title> 或 og:title 的超長標題進行精簡截斷
     */
    public static String normalizeTitle(String rawTitle) {
        if (rawTitle == null || rawTitle.isBlank()) return "";
        String cleaned = rawTitle.replaceAll("\\s+", " ").trim();
        // 去除結尾未閉合的引號雜訊，並將超過 68 字元的社群長文截斷為乾淨的一行標題
        if (cleaned.length() > 68) {
            return cleaned.substring(0, 68).trim() + "...";
        }
        return cleaned;
    }

    public String getMetaDescription(Document doc) {
        if (doc == null) return "";
        String desc = doc.select("meta[name=description]").attr("content").trim();
        if (desc.isEmpty()) {
            desc = doc.select("meta[property=og:description]").attr("content").trim();
        }
        return desc;
    }

    public String getBodyText(Document doc) {
        if (doc == null || doc.body() == null) return "";
        Document clone = doc.clone();
        clone.select("script, style, nav, footer, header, aside, iframe, noscript").remove();
        String text = clone.body().text();
        return text.length() > 3500 ? text.substring(0, 3500) : text;
    }

    public List<String> getSubLinks(Document doc, String baseUrl, int limit) {
        return getSubLinkItems(doc, baseUrl, limit).stream().map(LinkItem::url).toList();
    }

    /**
     * 直接從已抓回的主網頁 DOM 中提取裡面所有的有效超連結
     */
    public List<LinkItem> getSubLinkItems(Document doc, String baseUrl, int limit) {
        if (doc == null || baseUrl == null || limit <= 0) {
            return List.of();
        }

        List<LinkItem> results = new ArrayList<>();
        Set<String> seenUrls = new LinkedHashSet<>();
        String normalizedBase = normalizeUrl(baseUrl);

        Elements allLinks = doc.select("a[href]");
        for (Element link : allLinks) {
            if (results.size() >= limit) break;

            String absUrl = link.absUrl("href").trim();
            if (absUrl.isEmpty() || !absUrl.startsWith("http")) continue;

            String cleanUrl = normalizeUrl(absUrl);
            if (cleanUrl.equals(normalizedBase) || seenUrls.contains(cleanUrl)) continue;
            if (NOISE_PATH_PATTERN.matcher(cleanUrl).find()) continue;

            String anchorText = extractAnchorTitle(link);
            seenUrls.add(cleanUrl);
            results.add(new LinkItem(cleanUrl, anchorText));
        }

        return results;
    }

    private String extractAnchorTitle(Element link) {
        String text = link.text().trim();
        if (!text.isEmpty()) return text;
        String titleAttr = link.attr("title").trim();
        if (!titleAttr.isEmpty()) return titleAttr;
        String ariaLabel = link.attr("aria-label").trim();
        if (!ariaLabel.isEmpty()) return ariaLabel;
        Element img = link.selectFirst("img[alt]");
        if (img != null) {
            String alt = img.attr("alt").trim();
            if (!alt.isEmpty()) return alt;
        }
        return "";
    }

    private String normalizeUrl(String url) {
        int hashIdx = url.indexOf('#');
        String noHash = hashIdx != -1 ? url.substring(0, hashIdx) : url;
        return noHash.endsWith("/") && noHash.length() > 8
            ? noHash.substring(0, noHash.length() - 1)
            : noHash;
    }
}