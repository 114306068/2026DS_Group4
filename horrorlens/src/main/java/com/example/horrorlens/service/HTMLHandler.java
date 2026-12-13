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
import java.util.regex.Pattern;

/**
 * 網頁抓取與 DOM 解析處理器 (HTMLHandler)：
 * 針對 WordPress (arielhsu.tw)、方格子 (vocus.cc)、痞客邦、Medium 與影視媒體優化，
 * 優先從「延伸閱讀 / 相關文章 / 文章內文」精準提取高關聯子頁面連結。
 */
@Service
public class HTMLHandler {

    private static final String USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    private static final Pattern NOISE_PATH_PATTERN = Pattern.compile(
        "(?i)(/tag/|/tags/|/category/|/categories/|/author/|/page/\\d+|/search|/login|/signup|/register|/privacy|/terms|/about|/contact|/feed|/wp-admin|/wp-login|javascript:|mailto:|tel:|#)"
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
        if (!ogTitle.isEmpty()) return ogTitle;
        return doc.title() != null ? doc.title().trim() : "";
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

    /**
     * 從主網頁精準提取「延伸閱讀 / 相關文章」同站或影視關聯連結
     */
    public List<String> getSubLinks(Document doc, String baseUrl, int limit) {
        return getSubLinkItems(doc, baseUrl, limit).stream().map(LinkItem::url).toList();
    }

    /**
     * 直接從已抓回的主網頁 DOM 中提取「延伸閱讀 / 相關文章」的網址與標題（零額外 HTTP 請求，0ms 完成）
     */
    public List<LinkItem> getSubLinkItems(Document doc, String baseUrl, int limit) {
        if (doc == null || baseUrl == null || limit <= 0) {
            return List.of();
        }

        List<LinkItem> results = new ArrayList<>();
        Set<String> seenUrls = new LinkedHashSet<>();
        String normalizedBase = normalizeUrl(baseUrl);
        String baseHost = extractHost(normalizedBase);

        // 第一優先：明確標示「延伸閱讀 / 相關文章 / related / recommend / entry-content」的區塊連結
        Elements priorityLinks = doc.select(
            "[class*=related] a[href], [id*=related] a[href], " +
            "[class*=recommend] a[href], [class*=yarpp] a[href], " +
            "article a[href], .entry-content a[href], .post-content a[href], main a[href]"
        );
        collectValidLinkItems(priorityLinks, normalizedBase, baseHost, true, seenUrls, results, limit);

        // 第二優先：掃描全頁同站 <a> 連結
        if (results.size() < limit) {
            Elements allLinks = doc.select("a[href]");
            collectValidLinkItems(allLinks, normalizedBase, baseHost, true, seenUrls, results, limit);
        }

        // 第三優先：若為 Next.js / SPA 網站（HTML 殼裡沒有傳統 <a>），從 __NEXT_DATA__ JSON 提取同站真實文章路徑
        if (results.size() < limit && !baseHost.isEmpty()) {
            collectNextDataSameHostLinks(doc, normalizedBase, baseHost, seenUrls, results, limit);
        }

        return results;
    }

    private void collectValidLinkItems(
        Elements links, String normalizedBase, String baseHost, boolean sameHostOnly,
        Set<String> seenUrls, List<LinkItem> out, int limit
    ) {
        for (Element link : links) {
            if (out.size() >= limit) break;

            String absUrl = link.absUrl("href").trim();
            if (absUrl.isEmpty() || !absUrl.startsWith("http")) continue;

            String cleanUrl = normalizeUrl(absUrl);
            if (cleanUrl.equals(normalizedBase) || seenUrls.contains(cleanUrl)) continue;
            if (NOISE_PATH_PATTERN.matcher(cleanUrl).find()) continue;

            String linkHost = extractHost(cleanUrl);
            boolean hostAllowed = sameHostOnly
                ? (!baseHost.isEmpty() && baseHost.equals(linkHost) && hasMeaningfulArticlePath(cleanUrl))
                : isRelevantExternalCinemaHost(linkHost);

            if (hostAllowed) {
                String anchorText = extractAnchorTitle(link);
                if (anchorText.length() >= 3 && anchorText.length() <= 90
                    && !anchorText.matches("(?i)^(read\\s*more|more|next|prev|上一頁|下一頁|首頁|返回|留言|登入|註冊|分享|點此|這裡|連結)$")) {
                    seenUrls.add(cleanUrl);
                    out.add(new LinkItem(cleanUrl, anchorText));
                }
            }
        }
    }

    private String extractAnchorTitle(Element link) {
        String text = link.text().trim();
        if (text.length() >= 3) return text;
        String titleAttr = link.attr("title").trim();
        if (titleAttr.length() >= 3) return titleAttr;
        String ariaLabel = link.attr("aria-label").trim();
        if (ariaLabel.length() >= 3) return ariaLabel;
        Element img = link.selectFirst("img[alt]");
        if (img != null) {
            String alt = img.attr("alt").trim();
            if (alt.length() >= 3) return alt;
        }
        return "";
    }

    /**
     * 從 Next.js / 現代前端框架內嵌的 __NEXT_DATA__ JSON 中提取真實同站文章連結（不離開該主網頁內部資料）
     */
    private void collectNextDataSameHostLinks(
        Document doc, String normalizedBase, String baseHost,
        Set<String> seenUrls, List<LinkItem> out, int limit
    ) {
        Element nextData = doc.selectFirst("script#__NEXT_DATA__");
        if (nextData == null) return;
        String json = nextData.html();
        if (json == null || json.isEmpty()) return;

        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile("https?://[^\"'\\\\\\s<>]+")
            .matcher(json);
        while (m.find() && out.size() < limit) {
            String candidate = normalizeUrl(m.group());
            if (candidate.equals(normalizedBase) || seenUrls.contains(candidate)) continue;
            if (NOISE_PATH_PATTERN.matcher(candidate).find()) continue;
            if (baseHost.equals(extractHost(candidate)) && hasMeaningfulArticlePath(candidate)) {
                seenUrls.add(candidate);
                out.add(new LinkItem(candidate, ""));
            }
        }
    }

    private boolean isRelevantExternalCinemaHost(String host) {
        if (host == null || host.isEmpty()) return false;
        return host.contains("wikipedia.org") || host.contains("imdb.com")
            || host.contains("atmovies.com.tw") || host.contains("vocus.cc")
            || host.contains("letterboxd.com") || host.contains("rottentomatoes.com")
            || host.contains("youtube.com") || host.contains("youtu.be");
    }

    private boolean hasMeaningfulArticlePath(String url) {
        try {
            URI uri = URI.create(url);
            String path = uri.getPath();
            return path != null && path.length() > 2 && !"/".equals(path);
        } catch (Exception e) {
            return false;
        }
    }

    private String normalizeUrl(String url) {
        int hashIdx = url.indexOf('#');
        String noHash = hashIdx != -1 ? url.substring(0, hashIdx) : url;
        return noHash.endsWith("/") && noHash.length() > 8
            ? noHash.substring(0, noHash.length() - 1)
            : noHash;
    }

    private String extractHost(String url) {
        try {
            String host = URI.create(url).getHost();
            return host != null ? host.toLowerCase() : "";
        } catch (Exception e) {
            return "";
        }
    }
}