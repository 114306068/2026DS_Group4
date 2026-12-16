package com.example.horrorlens.service;

import com.example.horrorlens.model.KeywordList;
import com.example.horrorlens.model.WebNode;
import com.example.horrorlens.model.WebPage;
import com.example.horrorlens.model.WebTree;
import jakarta.annotation.PreDestroy;
import org.jsoup.nodes.Document;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
- 搜尋引擎核心協調模組 (SearchEngine — Façade 外觀模式)：
- 1. 嚴格對齊「關鍵詞 + 恐怖電影」與「關鍵詞 + 恐怖片」精準恐怖語境召回；
- 2. 平行抓取主網頁 DOM、建構 WebTree 並以 PriorityQueue 篩選前 2 名同站延伸子網頁；
- 3. 完整串接 AiReranker 進行 Claude AI 語意重排，低分候補保留傳給前端收入「待定候補抽屜」。
 */
// @Service 標記這是一個核心業務服務，將所有複雜的子模組（語言偵測、API 搜尋、爬蟲、計分、排序、AI 重排）封裝成單一 search() 入口
@Service
public class SearchEngine {

    // 平行抓取所有網頁的「總體死線」（1.2 秒）：不管有幾個網站卡住，時間一到就結算，確保使用者不會等太久
    private static final long CRAWL_DEADLINE_MS = 1200L;
    // 搜尋結果快取的有效期限：15 分鐘（毫秒），過期後重新抓最新資料
    private static final long CACHE_TTL_MS = 15 * 60 * 1000L;

    // 封裝快取項目的不可變紀錄：存下「寫入當下的時間戳記」與「排好序的結果清單」
    private record CachedSearch(long timestamp, List<WebTree> results) {}

    // 執行緒安全的 LRU 快取（最多保留 100 組搜尋紀錄，超過自動淘汰最久沒人查的紀錄）
    private final Map<String, CachedSearch> searchCache = Collections.synchronizedMap(
        new LinkedHashMap<>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, CachedSearch> eldest) {
                return size() > 100;
            }
        }
    );

    // 宣告 6 個核心協作模組（由 Spring 透過建構子自動注入）
    private final QueryExpander queryExpander;
    private final TavilyQuery tavilyQuery;
    private final HTMLHandler htmlHandler;
    private final Ranker ranker;
    private final KeywordList keywordList;
    private final AiReranker aiReranker;

    // 建立動態執行緒池（CachedThreadPool）：專門用來同時發送多路 API 請求與平行爬取多個網頁
    private final ExecutorService crawlerPool = Executors.newCachedThreadPool();

    public SearchEngine(
        QueryExpander queryExpander,
        TavilyQuery tavilyQuery,
        HTMLHandler htmlHandler,
        Ranker ranker,
        KeywordList keywordList,
        AiReranker aiReranker
    ) {
        this.queryExpander = queryExpander;
        this.tavilyQuery = tavilyQuery;
        this.htmlHandler = htmlHandler;
        this.ranker = ranker;
        this.keywordList = keywordList;
        this.aiReranker = aiReranker;
    }

    // @PreDestroy 確保當 Spring Boot 伺服器關閉或重啟時，立即關閉執行緒池並釋放系統資源，避免記憶體洩漏
    @PreDestroy
    public void shutdownPool() {
        crawlerPool.shutdownNow();
    }

    // 快捷多載方法：不傳自訂 API Key 時，預設使用系統內建的金鑰
    public List<WebTree> search(String rawQuery) {
        return search(rawQuery, null);
    }

    // =========================================================================
    // 搜尋引擎主流程總指揮（從輸入查詢詞到產出最終排序結果）
    // =========================================================================
    public List<WebTree> search(String rawQuery, String customApiKey) {
        if (rawQuery == null || rawQuery.trim().isEmpty()) {
            return List.of();
        }

        // 1. 【快取檢查】：只有在「使用系統預設金鑰」且「距離上次搜尋未超過 15 分鐘」時才直接回傳快取
        // （快取鑰匙有區分 AI 是否啟用，避免開啟/關閉 AI 後拿到舊模式的結果）
        String cacheKey = rawQuery.trim().toLowerCase() + "|ai:" + aiReranker.isAiActive();
        boolean usingDefaultKey = (customApiKey == null || customApiKey.trim().isEmpty());
        if (usingDefaultKey) {
            CachedSearch cached = searchCache.get(cacheKey);
            if (cached != null && (System.currentTimeMillis() - cached.timestamp()) < CACHE_TTL_MS) {
                return cached.results();
            }
        }

        // 2. 【語系偵測與查詢擴充】：分析語言並產生多組對應的恐怖片搜尋字串
        QueryExpander.DetectedQuery detected = queryExpander.detectAndExpand(rawQuery);
        if (detected.expandedQuery() == null || detected.expandedQuery().isEmpty()) {
            return List.of();
        }

        // 拆解出計分用的關鍵詞，並判斷是否為英文輸入（英文輸入時稍後會給予中文網頁額外加分）
        List<String> scoringTerms = queryExpander.extractScoringTerms(rawQuery);
        boolean isEnglishInput = "EN".equals(detected.langCode()) || "EN/ZH".equals(detected.langCode());

        // 用 LinkedHashMap 合併多路搜尋回來的網頁，既能維持出現順序又能去除重複網址
        Map<String, WebPage> mergedPages = new LinkedHashMap<>();

        // 3. 【多路並發召回】：依照語言特性，同時向 Tavily 搜尋引擎發出 1~2 條平行查詢
        if (detected.zhCompanionQuery() != null && !detected.zhCompanionQuery().isEmpty()) {
            // 情況 A（英文片名輸入）：雙軌並發——一路搜中文影評（最多 12 筆）+ 一路搜英文原文（最多 8 筆）
            CompletableFuture<List<WebPage>> zhFuture = CompletableFuture.supplyAsync(
                () -> tavilyQuery.query(detected.zhCompanionQuery(), 12, customApiKey), crawlerPool
            );
            CompletableFuture<List<WebPage>> enFuture = CompletableFuture.supplyAsync(
                () -> tavilyQuery.query(detected.expandedQuery(), 8, customApiKey), crawlerPool
            );

            // join() 會等待兩條非同步查詢都完成後，將結果去重合併
            for (WebPage p : zhFuture.join()) mergePagePreferHigherTavilyScore(mergedPages, p);
            for (WebPage p : enFuture.join()) mergePagePreferHigherTavilyScore(mergedPages, p);
        } else if (detected.horrorShortQuery() != null && !detected.horrorShortQuery().isEmpty()) {
            // 情況 B（中文輸入）：雙軌並發——一路搜「關鍵詞 + 恐怖電影」（15 筆）+ 一路搜「關鍵詞 + 恐怖片」（10 筆）
            String exactOrderHorrorMovie = rawQuery.trim() + " 恐怖電影";
            CompletableFuture<List<WebPage>> mainFuture = CompletableFuture.supplyAsync(
                () -> tavilyQuery.query(exactOrderHorrorMovie, 15, customApiKey), crawlerPool
            );
            CompletableFuture<List<WebPage>> shortFuture = CompletableFuture.supplyAsync(
                () -> tavilyQuery.query(detected.horrorShortQuery(), 10, customApiKey), crawlerPool
            );

            for (WebPage p : mainFuture.join()) mergePagePreferHigherTavilyScore(mergedPages, p);
            for (WebPage p : shortFuture.join()) mergePagePreferHigherTavilyScore(mergedPages, p);
        } else {
            // 情況 C（日、韓、泰等其他語言）：直接發送該語言專屬的擴充查詢（最多 20 筆）
            List<WebPage> primaryPages = tavilyQuery.query(detected.expandedQuery(), 20, customApiKey);
            for (WebPage p : primaryPages) mergePagePreferHigherTavilyScore(mergedPages, p);
        }

        // 4. 【平行爬蟲與規則初排】：同時抓取所有網頁內文、建立網頁樹並計分，接著用最大堆積選出前 25 名
        List<WebTree> trees = buildWebTreesParallel(new ArrayList<>(mergedPages.values()), scoringTerms, isEnglishInput);
        List<WebTree> ranked = ranker.rank(trees);

        if (ranked.size() > 25) {
            ranked = new ArrayList<>(ranked.subList(0, 25));
        }

        // 5. 【平行雙工：同站子連結補齊 + Claude AI 語意重排】：
        // 讓耗時的「AI 評分」與「補抓子網頁」同時在背景執行，大幅縮短總等待時間
        final List<WebTree> candidatePool = ranked;
        CompletableFuture<Void> subPagesFuture = CompletableFuture.runAsync(
            () -> attachSameSiteSubPages(candidatePool, rawQuery, customApiKey, isEnglishInput), crawlerPool
        );
        CompletableFuture<List<WebTree>> aiFuture = CompletableFuture.supplyAsync(
            () -> aiReranker.rerank(rawQuery, candidatePool), crawlerPool
        );

        // 等待 AI 重排完成；子網頁補抓最多再等 0.9 秒，若超時就直接放行不拖累整體速度
        List<WebTree> finalResults = aiFuture.join();
        try {
            subPagesFuture.get(900L, TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
        }

        // 6. 【最終篩選與榜首資料繼承】：
        // 保留全部 25 筆正分結果（包含低相關候補），讓前端 CategoryFilterModule 自動把低分候補收進「待定候補抽屜」
        List<WebTree> qualifiedResults = new ArrayList<>();
        for (WebTree t : finalResults) {
            if (t.getScore() > 0.0) {
                qualifiedResults.add(t);
            }
        }
        if (qualifiedResults.isEmpty() && !finalResults.isEmpty()) {
            qualifiedResults = new ArrayList<>(finalResults);
        }
        if (qualifiedResults.size() > 25) {
            qualifiedResults = new ArrayList<>(qualifiedResults.subList(0, 25));
        }

        // 確保最終榜首一定繼承 AI 午夜策展人導讀與延伸關鍵詞
        // （防止過濾後第一名換人，導致原本掛在第一名身上的導讀不見）
        if (!finalResults.isEmpty() && !qualifiedResults.isEmpty()) {
            String summary = finalResults.stream()
                .map(WebTree::getAiCuratorSummary)
                .filter(s -> s != null && !s.isEmpty())
                .findFirst()
                .orElse(null);
            List<String> refs = finalResults.stream()
                .map(WebTree::getAiSuggestedRefinements)
                .filter(r -> r != null && !r.isEmpty())
                .findFirst()
                .orElse(List.of());
            AiReranker.attachCuratorMetaToTop(qualifiedResults, summary, refs);
        }

        // 7. 若使用系統預設金鑰且有結果，寫入 15 分鐘快取供後續重複查詢秒回
        if (usingDefaultKey && !qualifiedResults.isEmpty()) {
            searchCache.put(cacheKey, new CachedSearch(System.currentTimeMillis(), qualifiedResults));
        }
        return qualifiedResults;
    }

    // =========================================================================
    // 網頁合併與雙重去重（依正規化網址 + 標題比對），並保留較高的 Tavily 相關度分數
    // =========================================================================
    private void mergePagePreferHigherTavilyScore(Map<String, WebPage> mergedPages, WebPage incoming) {
        if (incoming == null || incoming.getUrl() == null) return;
        String key = canonicalUrlKey(incoming.getUrl());
        WebPage existing = mergedPages.get(key);
        // 如果網址不同，再多檢查一次「標題是否完全相同」（避免同一篇新聞因為不同網址參數重複出現）
        if (existing == null) {
            String incomingTitleKey = normalizeTitleKey(incoming.getTitle());
            if (!incomingTitleKey.isEmpty()) {
                for (WebPage p : mergedPages.values()) {
                    if (incomingTitleKey.equals(normalizeTitleKey(p.getTitle()))) {
                        existing = p;
                        break;
                    }
                }
            }
        }
        if (existing == null) {
            mergedPages.put(key, incoming);
        } else if (incoming.getTavilyScore() > existing.getTavilyScore()) {
            // 若兩路搜尋都抓到同一頁，保留較高的語意相關度分數並補齊空白摘要
            existing.setTavilyScore(incoming.getTavilyScore());
            if ((existing.getSnippet() == null || existing.getSnippet().isEmpty()) && incoming.getSnippet() != null) {
                existing.setSnippet(incoming.getSnippet());
            }
        }
    }

    // 標題正規化：合併多餘空白並轉小寫，用於比對重複標題
    private String normalizeTitleKey(String title) {
        if (title == null) return "";
        return title.replaceAll("\\s+", " ").trim().toLowerCase();
    }

    // 供外部（如 SearchController）呼叫的查詢分析快捷入口
    public QueryExpander.DetectedQuery analyzeQuery(String rawQuery) {
        return queryExpander.detectAndExpand(rawQuery);
    }

    // =========================================================================
    // 平行爬蟲與網頁樹建構器：同時派出多條執行緒抓網頁內文、抽子連結並計算樹狀總分
    // =========================================================================
    private List<WebTree> buildWebTreesParallel(
        List<WebPage> pages, List<String> scoringTerms, boolean preferChineseOnEnglishQuery
    ) {
        // 設定整批爬蟲的統一截止時間（現在時間 + 1.2 秒）
        long deadline = System.currentTimeMillis() + CRAWL_DEADLINE_MS;
        List<CompletableFuture<WebTree>> futures = new ArrayList<>();

        for (WebPage rootPage : pages) {
            CompletableFuture<WebTree> task = CompletableFuture.supplyAsync(() -> {
                WebTree tree = new WebTree(rootPage);
                // 處理超長社群標題並清理摘要裡的 HTML/Markdown 雜訊
                normalizeLongSocialTitle(rootPage);
                if (rootPage.getSnippet() != null) {
                    rootPage.setSnippet(cleanSnippetText(rootPage.getSnippet()));
                }

                // 限時 750 毫秒抓取主網頁 HTML
                Document rootDoc = htmlHandler.fetch(rootPage.getUrl(), 750);
                List<HTMLHandler.LinkItem> domLinks = List.of();
                if (rootDoc != null) {
                    String fetchedTitle = htmlHandler.getTitle(rootDoc);
                    if (!fetchedTitle.isEmpty()) {
                        rootPage.setTitle(fetchedTitle);
                    }
                    normalizeLongSocialTitle(rootPage);
                    String metaDesc = htmlHandler.getMetaDescription(rootDoc);
                    String bodyText = htmlHandler.getBodyText(rootDoc);
                    rootPage.setContent(metaDesc + " " + bodyText);
                    // 從主網頁 DOM 中提取最多 5 個候選超連結
                    domLinks = htmlHandler.getSubLinkItems(rootDoc, rootPage.getUrl(), 5);
                }

                // 計算主網頁與整棵樹的規則得分
                tree.computeScore(keywordList, scoringTerms);
                if (preferChineseOnEnglishQuery) {
                    rootPage.applyChineseAffinityBoost();
                    tree.computeScore(keywordList, scoringTerms);
                    rootPage.applyChineseAffinityBoost();
                }

                // 若主網頁及格（> 0 分）且有抓到超連結，幫每個子連結計分並透過最大堆積挑出前 2 名掛在樹下
                if (tree.getScore() > 0 && !domLinks.isEmpty()) {
                    List<WebNode> candidateNodes = new ArrayList<>();
                    for (HTMLHandler.LinkItem item : domLinks) {
                        String subUrl = item.url();
                        if (subUrl == null || tree.getVisited().contains(subUrl)) continue;
                        tree.getVisited().add(subUrl);

                        WebPage subPage = new WebPage(subUrl, item.title(), "");
                        subPage.computeSubPageScore(keywordList);
                        if (preferChineseOnEnglishQuery) {
                            subPage.applyChineseAffinityBoost();
                        }
                        if (subPage.getScore() > 0) {
                            candidateNodes.add(new WebNode(subPage));
                        }
                    }
                    tree.selectTopChildren(candidateNodes);
                }

                return tree;
            }, crawlerPool);

            futures.add(task);
        }

        // 依序回收每條執行緒的建樹結果
        List<WebTree> results = new ArrayList<>();
        for (int i = 0; i < futures.size(); i++) {
            try {
                // 動態計算距離 1.2 秒死線還剩下多少毫秒（至少給 300 毫秒寬限）
                long remain = Math.max(300L, deadline - System.currentTimeMillis());
                WebTree t = futures.get(i).get(remain, TimeUnit.MILLISECONDS);
                if (t != null) results.add(t);
            } catch (Exception e) {
                // 若某個網站回應太慢超時或連線失敗，啟動降級備援：直接用 Tavily 給的摘要算分，不讓整次搜尋卡死
                results.add(buildFallbackTree(pages.get(i), scoringTerms, preferChineseOnEnglishQuery));
            }
        }
        return results;
    }

    // =========================================================================
    // 子網頁備援補抓機制：針對前 5 名「抓不到 DOM 連結」的網站（例如防爬蟲或純 JS 網頁），
    // 改用 Tavily 的 "site:網域 關鍵字" 語法搜尋同網站內的相關文章當作子節點
    // =========================================================================
    private void attachSameSiteSubPages(
        List<WebTree> trees, String rawQuery, String customApiKey, boolean preferChineseOnEnglishQuery
    ) {
        int inspectCount = Math.min(5, trees.size());
        List<CompletableFuture<Void>> tasks = new ArrayList<>();

        for (int i = 0; i < inspectCount; i++) {
            WebTree tree = trees.get(i);
            // 如果這棵樹在前面已經成功從 HTML 抓到子網頁了，就跳過不重複浪費 API 額度
            if (!tree.getRoot().getChildren().isEmpty()) continue;

            String rootUrl = tree.getRoot().getPage().getUrl();
            String host = extractHost(rootUrl);
            if (host.isEmpty()) continue;

            CompletableFuture<Void> f = CompletableFuture.runAsync(() -> {
                String siteQuery = "site:" + host + " " + rawQuery;
                List<WebPage> sameSitePages = tavilyQuery.query(siteQuery, 4, customApiKey);
                List<WebNode> candidates = new ArrayList<>();

                for (WebPage sp : sameSitePages) {
                    if (sp.getUrl() == null || tree.getVisited().contains(sp.getUrl())) continue;
                    tree.getVisited().add(sp.getUrl());
                    sp.setSnippet(cleanSnippetText(sp.getSnippet()));
                    sp.computeSubPageScore(keywordList);
                    if (preferChineseOnEnglishQuery) {
                        sp.applyChineseAffinityBoost();
                    }
                    if (sp.getScore() > 0) {
                        candidates.add(new WebNode(sp));
                    }
                }
                tree.selectTopChildren(candidates);
            }, crawlerPool);

            tasks.add(f);
        }

        try {
            // 等待所有同站搜尋任務完成，最長不超過 1.1 秒
            CompletableFuture.allOf(tasks.toArray(new CompletableFuture[0])).get(1100L, TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
        }
    }

    // 從完整網址中萃取出網域名稱（例如 "https://www.imdb.com/title/123" -> "www.imdb.com"）
    private String extractHost(String url) {
        try {
            String host = URI.create(url).getHost();
            return host != null ? host.toLowerCase() : "";
        } catch (Exception e) {
            return "";
        }
    }

    // =========================================================================
    // 網址指紋正規化（Canonical URL Key）：
    // 把同一篇文章的各種變形網址（如 http/https、有無 www、追蹤參數 utm_source、語系路徑 /zh-tw/、/amp）
    // 統一還原成乾淨的基準字串，確保重複網頁能被精準合併
    // =========================================================================
    private String canonicalUrlKey(String url) {
        if (url == null) return "";
        String decoded = url;
        try {
            decoded = java.net.URLDecoder.decode(url, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception ignored) {
        }
        return decoded.trim().toLowerCase()
            .replaceFirst("#.*$", "")
            .replaceAll("([?&])(utm_[^=&]+|fbclid|gclid|srsltid|ref|source)=[^&]*", "$1")
            .replaceAll("[?&]+$", "")
            .replaceFirst("^https?://(www\\.)?", "")
            .replaceFirst("/(zh-tw|zh-hant|zh-hans|zh-hk|zh-cn)/", "/")
            .replaceFirst("/amp/?$", "")
            .replaceFirst("/+$", "");
    }

    // 爬蟲超時時的備援建樹方法：不抓網頁 HTML，直接根據 Tavily 回傳的標題與摘要計算分數
    private WebTree buildFallbackTree(WebPage page, List<String> scoringTerms, boolean preferChineseOnEnglishQuery) {
        normalizeLongSocialTitle(page);
        if (page.getSnippet() != null) {
            page.setSnippet(cleanSnippetText(page.getSnippet()));
        }
        WebTree fallback = new WebTree(page);
        fallback.computeScore(keywordList, scoringTerms);
        if (preferChineseOnEnglishQuery) {
            page.applyChineseAffinityBoost();
            fallback.computeScore(keywordList, scoringTerms);
            page.applyChineseAffinityBoost();
        }
        return fallback;
    }

    // 社群貼文超長標題救援：
    // 針對 IG / Threads 把整篇貼文塞進標題的情況，先把超過 68 字的後半段文字搬移到摘要（snippet）中保留，再截斷標題
    private void normalizeLongSocialTitle(WebPage page) {
        if (page == null || page.getTitle() == null) return;
        String rawTitle = page.getTitle().replaceAll("\\s+", " ").trim();
        if (rawTitle.length() > 68) {
            String overflowText = rawTitle.substring(68).trim();
            String currentSnippet = page.getSnippet() != null ? page.getSnippet() : "";
            if (!overflowText.isEmpty() && !currentSnippet.contains(overflowText.substring(0, Math.min(20, overflowText.length())))) {
                page.setSnippet((overflowText + " " + currentSnippet).trim());
            }
            page.setTitle(HTMLHandler.normalizeTitle(rawTitle));
        }
    }

    // 摘要文字大掃除：剔除 Markdown 圖片語法、殘留的 HTML 標籤、無障礙跳轉提示與標題井字號（#）
    private String cleanSnippetText(String raw) {
        if (raw == null) return "";
        return raw.replaceAll("!\\[[^\\]]*\\]\\([^)]*\\)", " ")
                  .replaceAll("\\[([^\\]]+)\\]\\([^)]*\\)", "$1")
                  .replaceAll("(?i)(read\\s*more\"?\\s*)?(property|name|content)\\s*=\\s*\"[^\"]*\"\\s*>?", " ")
                  .replaceAll("<[^>]+>", " ")
                  .replaceAll("跳至主要內容|Skip to (main )?content|內容目錄\\s*Toggle", " ")
                  .replaceAll("(^|\\s)#+\\s*", " ")
                  .replaceAll("\\s+", " ")
                  .trim();
    }
}