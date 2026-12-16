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
 * 搜尋引擎核心協調模組 (SearchEngine)：
 * 1. 使用極速 basic 模式完整取回所有主網頁，確保結果數量不縮水；
 * 2. 針對每個主網頁所屬網域，透過同站索引 (site:host) 與 DOM 雙軌提取該網站內部的真實延伸文章，
 *    並交由 WebTree 的 PriorityQueue 選出分數最高的 2 篇作為子網頁。
 *
 * <p>一次搜尋 {@link #search(String, String)} 的完整流程：
 * <ol>
 *   <li>查快取：使用預設金鑰時，15 分鐘內同樣的查詢直接回傳；</li>
 *   <li>擴充查詢：QueryExpander 判斷語言並產生各路搜尋字串；</li>
 *   <li>Tavily 召回（三選一）：
 *     <ul>
 *       <li>英文：中文伴隨查詢 10 筆 + 英文主查詢 6 筆，並行；</li>
 *       <li>中文：「恐怖電影 關鍵詞」15 筆 +「關鍵詞 恐怖片」10 筆，並行；</li>
 *       <li>其他語言：主查詢 20 筆。</li>
 *     </ul>
 *     結果以正規化網址去重（合併 AMP、繁簡語系路徑）；</li>
 *   <li>建樹與計分：每個主網頁平行抓 HTML（750ms 逾時，整批 1.2 秒截止），計分並從 DOM 連結挑子網頁；</li>
 *   <li>規則排序：Ranker 依分數排序並過濾 0 分；</li>
 *   <li>補搜：結果少於 8 筆或第一名低於 35 分時，再搜「關鍵詞 電影」15 筆，只處理新出現的網頁；</li>
 *   <li>截斷到前 25 筆；</li>
 *   <li>並行執行「前 5 名沒子網頁的補 site: 同站子網頁」與「AI 重新排序」；</li>
 *   <li>寫入快取並回傳。</li>
 * </ol>
 *
 * <p>執行緒：所有平行工作共用一個 CachedThreadPool（需要多少執行緒就開多少，閒置 60 秒回收），
 * 應用程式關閉時由 {@link #shutdownPool} 停止。
 */
@Service
public class SearchEngine {

    /** 第一名分數低於此值時，視為結果品質不佳，觸發「關鍵詞 電影」補搜 */
    private static final double MIN_SATISFACTORY_SCORE = 35.0;
    /** 一批主網頁建樹的總時限；超時的網頁改用 Tavily 摘要計分（buildFallbackTree） */
    private static final long CRAWL_DEADLINE_MS = 1200L;
    /** 搜尋結果快取存活時間：15 分鐘 */
    private static final long CACHE_TTL_MS = 15 * 60 * 1000L;

    /**
     * 快取項目。
     *
     * @param timestamp 寫入時間（毫秒）
     * @param results   當時的搜尋結果
     */
    private record CachedSearch(long timestamp, List<WebTree> results) {}

    /**
     * 搜尋結果快取（key = 小寫查詢字串）。
     * 使用 LinkedHashMap 的 access-order 模式實作 LRU：超過 100 筆時移除最久沒被讀取的項目；
     * 外層包 synchronizedMap 讓多個請求同時存取時不會出錯。
     * 注意：快取的是 WebTree 物件本身，同一份結果會被多個請求共用。
     */
    private final Map<String, CachedSearch> searchCache = Collections.synchronizedMap(
        new LinkedHashMap<>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, CachedSearch> eldest) {
                return size() > 100;
            }
        }
    );

    private final QueryExpander queryExpander;
    private final TavilyQuery tavilyQuery;
    private final HTMLHandler htmlHandler;
    private final Ranker ranker;
    private final KeywordList keywordList;
    private final AiReranker aiReranker;

    /**
     * 共用執行緒池，負責 Tavily 搜尋、網頁抓取、子網頁補抓與 AI 呼叫。
     * 改用 CachedThreadPool 是因為巢狀的並行工作在固定大小的池裡會互相等待而卡死 (deadlock)。
     */
    private final ExecutorService crawlerPool = Executors.newCachedThreadPool();

    /** 由 Spring 注入所有依賴的模組 */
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

    /** 應用程式關閉時立即停止所有執行中的工作，避免執行緒殘留 */
    @PreDestroy
    public void shutdownPool() {
        crawlerPool.shutdownNow();
    }

    /**
     * 使用預設 Tavily 金鑰搜尋（目前專案中沒有被呼叫）。
     *
     * @see #search(String, String)
     */
    public List<WebTree> search(String rawQuery) {
        return search(rawQuery, null);
    }

    /**
     * 執行一次完整搜尋（流程見類別說明）。
     *
     * @param rawQuery     使用者原始輸入
     * @param customApiKey 使用者在網頁上輸入的 Tavily 金鑰；有提供時不讀寫快取，避免不同金鑰的結果互相混用
     * @return 排序後的搜尋結果（最多 25 筆）；輸入為空或無效時為空清單
     */
    public List<WebTree> search(String rawQuery, String customApiKey) {
        if (rawQuery == null || rawQuery.trim().isEmpty()) {
            return List.of();
        }

        // 1. 查快取（僅限使用預設金鑰）
        String cacheKey = rawQuery.trim().toLowerCase();
        boolean usingDefaultKey = (customApiKey == null || customApiKey.trim().isEmpty());
        if (usingDefaultKey) {
            CachedSearch cached = searchCache.get(cacheKey);
            if (cached != null && (System.currentTimeMillis() - cached.timestamp()) < CACHE_TTL_MS) {
                return cached.results();
            }
        }

        // 2. 語言偵測與查詢擴充；清理後為空（例如被判定為程式碼注入）就直接結束
        QueryExpander.DetectedQuery detected = queryExpander.detectAndExpand(rawQuery);
        if (detected.expandedQuery() == null || detected.expandedQuery().isEmpty()) {
            return List.of();
        }

        List<String> scoringTerms = queryExpander.extractScoringTerms(rawQuery);
        // 英文輸入時，含中文的網頁會額外加分（網站以繁中使用者為主）
        boolean isEnglishInput = "EN".equals(detected.langCode()) || "EN/ZH".equals(detected.langCode());

        // 3. Tavily 召回；key 為正規化網址，putIfAbsent 讓先加入的結果優先保留
        Map<String, WebPage> mergedPages = new LinkedHashMap<>();

        if (detected.zhCompanionQuery() != null && !detected.zhCompanionQuery().isEmpty()) {
            // 英文輸入：中文伴隨查詢（先加入、優先保留）+ 英文主查詢
            CompletableFuture<List<WebPage>> zhFuture = CompletableFuture.supplyAsync(
                () -> tavilyQuery.query(detected.zhCompanionQuery(), 10, customApiKey), crawlerPool
            );
            CompletableFuture<List<WebPage>> enFuture = CompletableFuture.supplyAsync(
                () -> tavilyQuery.query(detected.expandedQuery(), 6, customApiKey), crawlerPool
            );

            for (WebPage p : zhFuture.join()) mergedPages.putIfAbsent(canonicalUrlKey(p.getUrl()), p);
            for (WebPage p : enFuture.join()) mergedPages.putIfAbsent(canonicalUrlKey(p.getUrl()), p);
        } else if (detected.horrorShortQuery() != null && !detected.horrorShortQuery().isEmpty()) {
            // 中文輸入並行發出「恐怖電影 關鍵詞」與「關鍵詞 恐怖片」雙路互補召回（如「恐怖電影 髮廊」+「髮廊 恐怖片」）
            CompletableFuture<List<WebPage>> mainFuture = CompletableFuture.supplyAsync(
                () -> tavilyQuery.query(detected.expandedQuery(), 15, customApiKey), crawlerPool
            );
            CompletableFuture<List<WebPage>> shortFuture = CompletableFuture.supplyAsync(
                () -> tavilyQuery.query(detected.horrorShortQuery(), 10, customApiKey), crawlerPool
            );

            for (WebPage p : mainFuture.join()) mergedPages.putIfAbsent(canonicalUrlKey(p.getUrl()), p);
            for (WebPage p : shortFuture.join()) mergedPages.putIfAbsent(canonicalUrlKey(p.getUrl()), p);
        } else {
            // 其他語言（日、韓、泰…）：單一主查詢
            List<WebPage> primaryPages = tavilyQuery.query(detected.expandedQuery(), 20, customApiKey);
            for (WebPage p : primaryPages) mergedPages.putIfAbsent(canonicalUrlKey(p.getUrl()), p);
        }

        // 4、5. 平行建樹計分，再依規則分數排序（0 分者被過濾）
        List<WebTree> trees = buildWebTreesParallel(new ArrayList<>(mergedPages.values()), scoringTerms, isEnglishInput);
        List<WebTree> ranked = ranker.rank(trees);

        // 6. 結果太少或品質不佳時，補搜「關鍵詞 電影」，只對新出現的網頁增量建樹，不重複處理第一輪
        boolean needsFallback = ranked.size() < 8 || ranked.get(0).getScore() < MIN_SATISFACTORY_SCORE;
        if (needsFallback && detected.movieFallbackQuery() != null && !detected.movieFallbackQuery().isEmpty()) {
            List<WebPage> fallbackPages = tavilyQuery.query(detected.movieFallbackQuery(), 15, customApiKey);
            List<WebPage> newlyAddedPages = new ArrayList<>();
            for (WebPage p : fallbackPages) {
                if (mergedPages.putIfAbsent(canonicalUrlKey(p.getUrl()), p) == null) {
                    newlyAddedPages.add(p);
                }
            }
            if (!newlyAddedPages.isEmpty()) {
                List<WebTree> mergedTrees = new ArrayList<>(trees);
                mergedTrees.addAll(buildWebTreesParallel(newlyAddedPages, scoringTerms, isEnglishInput));
                ranked = ranker.rank(mergedTrees);
            }
        }

        // 7. 最多保留 25 筆
        if (ranked.size() > 25) {
            ranked = ranked.subList(0, 25);
        }

        // 8. 「同站子網頁抓取 (site:host)」與「Claude AI 語意重排」完全同時並行執行，省去 1.5 秒串行等待且品質零妥協
        final List<WebTree> topRanked = ranked;
        CompletableFuture<Void> subPagesFuture = CompletableFuture.runAsync(
            () -> attachSameSiteSubPages(topRanked, rawQuery, customApiKey, isEnglishInput), crawlerPool
        );
        CompletableFuture<List<WebTree>> aiFuture = CompletableFuture.supplyAsync(
            () -> aiReranker.rerank(rawQuery, topRanked), crawlerPool
        );

        // AI 排序完成後，最多再等子網頁補抓 0.9 秒；逾時就先回傳，沒補完的子網頁之後可能仍會被寫入同一批 WebTree
        List<WebTree> finalResults = aiFuture.join();
        try {
            subPagesFuture.get(900L, TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
        }

        // 9. 寫入快取（僅限預設金鑰，且有結果時）
        if (usingDefaultKey && !finalResults.isEmpty()) {
            searchCache.put(cacheKey, new CachedSearch(System.currentTimeMillis(), finalResults));
        }
        return finalResults;
    }

    /**
     * 只做語言偵測與查詢擴充，不實際搜尋；SearchController 用來在畫面上顯示偵測到的語言。
     *
     * @param rawQuery 使用者原始輸入
     * @return 偵測結果
     */
    public QueryExpander.DetectedQuery analyzeQuery(String rawQuery) {
        return queryExpander.detectAndExpand(rawQuery);
    }

    /**
     * 為每個主網頁平行建立一棵 WebTree 並計分。
     *
     * <p>每個主網頁各自在執行緒池中執行：
     * <ol>
     *   <li>清理標題（社群長標題截斷）與摘要；</li>
     *   <li>用 Jsoup 抓主網頁 HTML（750ms 逾時），成功時用 og:title 取代標題、補上內文，並取前 5 個 DOM 子連結；</li>
     *   <li>計算樹的分數（此時還沒有子節點，所以等於主網頁分數）；英文輸入時加上華語偏好分；</li>
     *   <li>主網頁分數 &gt; 0 才處理子連結：用連結文字當標題計算子網頁分數，交給 PriorityQueue 選前 2 名。
     *       子網頁不會再額外抓 HTML。</li>
     * </ol>
     *
     * <p>整批共用 {@value #CRAWL_DEADLINE_MS} 毫秒的截止時間，依序等待每個工作；
     * 每個工作至少再給 300ms。逾時或失敗的網頁改用 {@link #buildFallbackTree} 只以 Tavily 摘要計分，
     * 所以回傳的樹數量永遠等於輸入的網頁數量（分數為 0 的樹之後由 Ranker 過濾）。
     *
     * <p>注意：逾時的工作不會被取消，仍會在背景繼續修改同一個 WebPage 物件。
     *
     * @param pages                       要處理的主網頁
     * @param scoringTerms                計分用查詢詞
     * @param preferChineseOnEnglishQuery 是否為英文輸入（要加華語偏好分）
     * @return 每個主網頁對應的 WebTree
     */
    private List<WebTree> buildWebTreesParallel(
        List<WebPage> pages, List<String> scoringTerms, boolean preferChineseOnEnglishQuery
    ) {
        long deadline = System.currentTimeMillis() + CRAWL_DEADLINE_MS;
        List<CompletableFuture<WebTree>> futures = new ArrayList<>();

        for (WebPage rootPage : pages) {
            CompletableFuture<WebTree> task = CompletableFuture.supplyAsync(() -> {
                WebTree tree = new WebTree(rootPage);
                normalizeLongSocialTitle(rootPage);
                if (rootPage.getSnippet() != null) {
                    rootPage.setSnippet(cleanSnippetText(rootPage.getSnippet()));
                }

                // 嘗試快速抓取主網頁 DOM 補全內文與站內超連結（逾時壓縮至 750ms 避免慢站拖累整體速度）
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
                    domLinks = htmlHandler.getSubLinkItems(rootDoc, rootPage.getUrl(), 5);
                }

                // 計算主網頁分數；英文輸入時，先加華語分、重算樹分（重算會覆蓋掉加分），再加一次，
                // 結果是 WebPage.score 含 +10，但樹的總分 (nodeScore) 不含這 +10
                tree.computeScore(keywordList, scoringTerms);
                if (preferChineseOnEnglishQuery) {
                    rootPage.applyChineseAffinityBoost();
                    tree.computeScore(keywordList, scoringTerms);
                    rootPage.applyChineseAffinityBoost();
                }

                // 若 DOM 直接抓到站內超連結，先計分並交由 PriorityQueue 排序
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

        List<WebTree> results = new ArrayList<>();
        for (int i = 0; i < futures.size(); i++) {
            try {
                long remain = Math.max(300L, deadline - System.currentTimeMillis());
                WebTree t = futures.get(i).get(remain, TimeUnit.MILLISECONDS);
                if (t != null) results.add(t);
            } catch (Exception e) {
                results.add(buildFallbackTree(pages.get(i), scoringTerms, preferChineseOnEnglishQuery));
            }
        }
        return results;
    }

    /**
     * 針對 DOM 遭防火牆擋掉的主網頁，直接透過 Tavily 查詢該主網頁同一網域 (site:host) 內部的真實文章，
     * 保證子網頁 100% 來自該網站內部，且具備完整標題與摘要供 PriorityQueue 排序。
     *
     * <ul>
     *   <li>只檢查前 5 名、且目前還沒有子節點的樹；</li>
     *   <li>每棵樹各發一次 Tavily 查詢「site:網域 原始查詢」取 4 筆，彼此並行；</li>
     *   <li>略過已造訪的網址（含主網頁自己），計算子網頁分數後交給 PriorityQueue 選前 2 名；</li>
     *   <li>整體最多等 1.1 秒，逾時的查詢不會取消，之後仍可能把子網頁加進樹中。</li>
     * </ul>
     *
     * <p>注意：每次搜尋最多額外消耗 5 次 Tavily 額度；子網頁加入後不會重新計算樹的總分，只影響畫面顯示。
     *
     * @param trees                       已排序的搜尋結果
     * @param rawQuery                    使用者原始查詢
     * @param customApiKey                使用者自訂 Tavily 金鑰（可為 null）
     * @param preferChineseOnEnglishQuery 是否為英文輸入
     */
    private void attachSameSiteSubPages(
        List<WebTree> trees, String rawQuery, String customApiKey, boolean preferChineseOnEnglishQuery
    ) {
        int inspectCount = Math.min(5, trees.size());
        List<CompletableFuture<Void>> tasks = new ArrayList<>();

        for (int i = 0; i < inspectCount; i++) {
            WebTree tree = trees.get(i);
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
            CompletableFuture.allOf(tasks.toArray(new CompletableFuture[0])).get(1100L, TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
        }
    }

    /**
     * 從網址取出主機名稱（小寫），例如 "https://www.imdb.com/title/x" → "www.imdb.com"。
     *
     * @return 主機名稱；網址格式錯誤時回傳空字串
     */
    private String extractHost(String url) {
        try {
            String host = URI.create(url).getHost();
            return host != null ? host.toLowerCase() : "";
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 正規化網址去除重複頁面（合併 /amp、/zh-tw/、/zh-hant/ 與尾部斜線等同一篇文章的多重網址）。
     *
     * <p>處理步驟：轉小寫 → 去掉 http(s):// 與 www. → 去掉第一個語系路徑段 → 去掉結尾 /amp → 去掉結尾斜線。
     * 只用來當去重的 key，實際保存與顯示的仍是原始網址。
     * 注意：整個網址都轉小寫，大小寫不同但其實是不同頁面的網址（少數網站路徑區分大小寫）也會被合併。
     *
     * @param url 原始網址
     * @return 去重用的 key；null 時回傳空字串
     */
    private String canonicalUrlKey(String url) {
        if (url == null) return "";
        String norm = url.trim().toLowerCase()
            .replaceFirst("^https?://(www\\.)?", "")
            .replaceFirst("/(zh-tw|zh-hant|zh-hans|zh-hk|zh-cn)/", "/")
            .replaceFirst("/amp/?$", "")
            .replaceFirst("/+$", "");
        return norm;
    }

    /**
     * 主網頁抓取逾時或失敗時的備援：不抓 HTML，只用 Tavily 給的標題與摘要建立一棵沒有子節點的樹並計分，
     * 確保慢速網站不會從結果中消失。
     *
     * @param page                        主網頁
     * @param scoringTerms                計分用查詢詞
     * @param preferChineseOnEnglishQuery 是否為英文輸入
     * @return 只有根節點的 WebTree
     */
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

    /**
     * 若社群平台（IG / Threads / X）把整篇千字貼文塞進 title，將溢出文字轉移回 snippet 內文計分，
     * 並把 title 精簡為 68 字以內，避免標題高倍率權重灌水與版面撐爆。
     */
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

    /**
     * 清洗搜尋摘要中的雜訊，讓畫面上的摘要可讀：
     * <ol>
     *   <li>移除 Markdown 圖片 {@code ![alt](url)}；</li>
     *   <li>Markdown 連結 {@code [文字](url)} 只保留文字；</li>
     *   <li>移除殘留的 HTML 屬性片段（如 property="og:description"&gt;）與 Read more；</li>
     *   <li>移除 HTML 標籤；</li>
     *   <li>移除「跳至主要內容」「Skip to content」等無障礙導覽文字；</li>
     *   <li>移除 Markdown 標題符號 #，並合併連續空白。</li>
     * </ol>
     *
     * @param raw 原始摘要
     * @return 清洗後的摘要；null 時回傳空字串
     */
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