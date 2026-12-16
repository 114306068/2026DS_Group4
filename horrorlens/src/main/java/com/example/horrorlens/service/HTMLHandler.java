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
 * 用 Jsoup 下載網頁 HTML，並從 DOM 中取出計分與展示需要的資訊：
 * <ul>
 *   <li>標題（優先 og:title，其次 &lt;title&gt;，過長會截斷）；</li>
 *   <li>描述（meta description 或 og:description）；</li>
 *   <li>正文（移除 script、導覽列、頁尾等雜訊後的前 3500 字）；</li>
 *   <li>子連結：直接提取主網頁裡面所有的有效超連結（&lt;a href&gt;），交由 WebTree 的 PriorityQueue 計分排序。</li>
 * </ul>
 *
 * <p>所有方法遇到 null 或錯誤都回傳空值（null Document、空字串、空清單），不會丟出例外。
 * 前端渲染 (SPA) 的網站或有防爬蟲機制的網站，常常抓不到內容或連結；
 * 這時 SearchEngine 會改用 Tavily site: 搜尋補子網頁。
 *
 * <p><b>在流程中的位置：</b>TavilyQuery 只給網址、標題和一小段摘要；
 * SearchEngine 拿這些網址呼叫本類別抓整頁 HTML（逾時 0.75 秒），補上整頁內文與子連結。
 * 抓不到時，該網頁就只用 Tavily 的摘要計分，搜尋結果照樣會出現。
 */
@Service
public class HTMLHandler {

    /** 模擬一般 Chrome 瀏覽器的 User-Agent，降低被網站拒絕的機率 */
    private static final String USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    /**
     * 雜訊連結：JavaScript、郵件、電話、錨點，以及圖片、PDF、CSS、JS 等非網頁資源。
     * 注意：因為包含 "#"，比對前網址必須先去掉 #fragment（由 {@link #normalizeUrl} 處理）。
     */
    private static final Pattern NOISE_PATH_PATTERN = Pattern.compile(
        "(?i)(javascript:|mailto:|tel:|#|\\.jpg$|\\.jpeg$|\\.png$|\\.gif$|\\.svg$|\\.webp$|\\.pdf$|\\.css$|\\.js$)"
    );

    /**
     * 從 DOM 取出的一個子連結。
     *
     * @param url   正規化後的絕對網址
     * @param title 連結文字（取不到時為空字串）
     */
    public record LinkItem(String url, String title) {}

    /**
     * 以預設逾時 2200 毫秒抓取網頁（目前專案中沒有被呼叫，SearchEngine 使用可指定逾時的版本）。
     *
     * @param url 網址
     * @return 解析後的 Document；失敗時為 null
     */
    public Document fetch(String url) {
        return fetch(url, 2200);
    }

    /**
     * 抓取網頁並解析成 Jsoup Document。
     * 會跟隨重新導向、忽略 HTTP 錯誤碼（所以 404 頁面也會回傳內容），並要求繁體中文優先。
     *
     * @param url       網址
     * @param timeoutMs 逾時毫秒數
     * @return 解析後的 Document；網址為空、逾時或連線失敗時回傳 null
     */
    public Document fetch(String url, int timeoutMs) {
        if (url == null || url.isBlank()) return null;
        try {
            // userAgent：假裝成一般瀏覽器；Accept-Language：要求繁中優先
            // ignoreHttpErrors：404 / 500 也回傳內容，不丟例外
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

    /**
     * 取得網頁標題：優先使用 og:title（通常比 &lt;title&gt; 乾淨，不含網站名稱後綴），
     * 沒有才用 &lt;title&gt;，最後經 {@link #normalizeTitle} 截斷。
     *
     * @param doc 網頁 Document
     * @return 標題；doc 為 null 時回傳空字串
     */
    public String getTitle(Document doc) {
        if (doc == null) return "";
        String ogTitle = doc.select("meta[property=og:title]").attr("content").trim();
        String rawTitle = !ogTitle.isEmpty() ? ogTitle : (doc.title() != null ? doc.title().trim() : "");
        return normalizeTitle(rawTitle);
    }

    /**
     * 將 Instagram / Threads / X 等把整篇貼文塞進 <title> 或 og:title 的超長標題進行精簡截斷。
     * 做法：把連續空白合併成一個空白，超過 68 個字元就截斷並加上 "..."。
     * 為 static 是因為 SearchEngine 也會直接呼叫它處理 Tavily 回傳的標題。
     *
     * @param rawTitle 原始標題
     * @return 清理後的標題；null 或空白時回傳空字串
     */
    public static String normalizeTitle(String rawTitle) {
        if (rawTitle == null || rawTitle.isBlank()) return "";
        String cleaned = rawTitle.replaceAll("\\s+", " ").trim();
        // 將超過 68 字元的社群長文截斷為乾淨的一行標題
        if (cleaned.length() > 68) {
            return cleaned.substring(0, 68).trim() + "...";
        }
        return cleaned;
    }

    /**
     * 取得網頁描述：優先 meta name="description"，沒有再用 og:description。
     *
     * @param doc 網頁 Document
     * @return 描述；都沒有或 doc 為 null 時回傳空字串
     */
    public String getMetaDescription(Document doc) {
        if (doc == null) return "";
        String desc = doc.select("meta[name=description]").attr("content").trim();
        if (desc.isEmpty()) {
            desc = doc.select("meta[property=og:description]").attr("content").trim();
        }
        return desc;
    }

    /**
     * 取得網頁正文純文字：先複製一份 Document（避免改到原本的 DOM，之後還要從中抽連結），
     * 移除 script、style、導覽列、頁尾、側欄、iframe 等雜訊，再取 body 文字的前 3500 字。
     *
     * @param doc 網頁 Document
     * @return 正文文字；doc 或 body 為 null 時回傳空字串
     */
    public String getBodyText(Document doc) {
        if (doc == null || doc.body() == null) return "";
        Document clone = doc.clone();
        clone.select("script, style, nav, footer, header, aside, iframe, noscript").remove();
        String text = clone.body().text();
        return text.length() > 3500 ? text.substring(0, 3500) : text;
    }

    /**
     * 只取子連結網址的簡便版本（目前專案中沒有被呼叫）。
     *
     * @see #getSubLinkItems
     */
    public List<String> getSubLinks(Document doc, String baseUrl, int limit) {
        return getSubLinkItems(doc, baseUrl, limit).stream().map(LinkItem::url).toList();
    }

    /**
     * 直接從已抓回的主網頁 DOM 中提取裡面所有的有效超連結。
     *
     * <p>依 HTML 中出現的順序掃描所有 &lt;a href&gt;，符合下列條件的才收錄，收滿 limit 個就停止：
     * <ul>
     *   <li>是 http / https 絕對網址（相對路徑會由 Jsoup 轉成絕對網址）；</li>
     *   <li>不是主網頁自己、也還沒收錄過；</li>
     *   <li>不是雜訊連結（見 {@link #NOISE_PATH_PATTERN}）。</li>
     * </ul>
     *
     * <p>注意：不限同網站、也不看連結位置，所以頁首導覽列、登入、分享按鈕等連結
     * 常常會排在前面先被收進來；真正的延伸文章可能因此搶不到名額。
     *
     * @param doc     主網頁 Document
     * @param baseUrl 主網頁網址，用來排除連回自己的連結
     * @param limit   最多收錄幾個
     * @return 子連結清單；任一參數無效時回傳空清單
     */
    public List<LinkItem> getSubLinkItems(Document doc, String baseUrl, int limit) {
        if (doc == null || baseUrl == null || limit <= 0) {
            return List.of();
        }

        List<LinkItem> results = new ArrayList<>();
        Set<String> seenUrls = new LinkedHashSet<>();
        String normalizedBase = normalizeUrl(baseUrl);

        // 依 HTML 出現順序逐一檢查所有 <a href>，收滿 limit 個就停
        Elements allLinks = doc.select("a[href]");
        for (Element link : allLinks) {
            if (results.size() >= limit) break;

            // absUrl：把相對路徑（例如 /news/123）轉成完整網址；不是 http(s) 的跳過
            String absUrl = link.absUrl("href").trim();
            if (absUrl.isEmpty() || !absUrl.startsWith("http")) continue;

            // 去掉 # 與結尾斜線後，排除：連回主網頁自己、已收錄過、雜訊連結（圖片、PDF、mailto 等）
            String cleanUrl = normalizeUrl(absUrl);
            if (cleanUrl.equals(normalizedBase) || seenUrls.contains(cleanUrl)) continue;
            if (NOISE_PATH_PATTERN.matcher(cleanUrl).find()) continue;

            String anchorText = extractAnchorTitle(link);
            seenUrls.add(cleanUrl);
            results.add(new LinkItem(cleanUrl, anchorText));
        }

        return results;
    }

    /**
     * 取得連結的顯示文字，依序嘗試：連結文字 → title 屬性 → aria-label → 內含圖片的 alt。
     * 子網頁計分時這個文字就是它的標題，所以盡量找到有意義的文字。
     *
     * @return 找到的文字；都沒有時回傳空字串
     */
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

    /**
     * 網址正規化：去掉 #fragment，並去掉結尾的一個斜線（網址長度 &gt; 8 才去，避免把 "https://" 截壞）。
     * 讓 "a.com/post/" 與 "a.com/post#top" 視為同一個網址。
     */
    private String normalizeUrl(String url) {
        int hashIdx = url.indexOf('#');
        String noHash = hashIdx != -1 ? url.substring(0, hashIdx) : url;
        return noHash.endsWith("/") && noHash.length() > 8
            ? noHash.substring(0, noHash.length() - 1)
            : noHash;
    }
}