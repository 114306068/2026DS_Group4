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
<<<<<<< HEAD
- 搜尋引擎核心協調模組 (SearchEngine — Façade 外觀模式)：
- 1. 嚴格對齊「關鍵詞 + 恐怖電影」與「關鍵詞 + 恐怖片」精準恐怖語境召回；
- 2. 平行抓取主網頁 DOM、建構 WebTree 並以 PriorityQueue 篩選前 2 名同站延伸子網頁；
- 3. 完整串接 AiReranker 進行 Claude AI 語意重排，低分候補保留傳給前端收入「待定候補抽屜」。
=======
 * 搜尋引擎核心協調模組 (SearchEngine — Façade 外觀模式)：
 * 1. 嚴格對齊「關鍵詞 + 恐怖電影」與「關鍵詞 + 恐怖片」精準恐怖語境召回；
 * 2. 平行抓取主網頁 DOM、建構 WebTree 並以 PriorityQueue 篩選前 2 名同站延伸子網頁；
 * 3. 完整串接 AiReranker 進行 Claude AI 語意重排，低分候補保留傳給前端收入「待定候補抽屜」。
 *
 * <p><b>角色：</b>整個搜尋流程的總指揮。SearchController 只需要呼叫 {@link #search}，
 * 其他服務（QueryExpander、TavilyQuery、HTMLHandler、Ranker、AiReranker）都由這裡依序呼叫，
 * Controller 不需要知道內部細節，這就是 Façade（外觀）模式。
 *
 * <p><b>{@link #search} 的完整流程：</b>
 * <ol>
 *   <li>查快取：同一個查詢 15 分鐘內直接回傳上次結果；</li>
 *   <li>分析查詢：QueryExpander 判斷語言、產生搜尋字串與計分用的查詢詞；</li>
 *   <li>Tavily 搜尋：依語言同時發 1–2 組搜尋，合併並去除重複網址 / 重複標題；</li>
 *   <li>建樹計分：每個網頁一條執行緒，抓 HTML、算分、挑子網頁（總時限 1.2 秒）；</li>
 *   <li>規則排序：Ranker 依分數排序，取前 25 筆；</li>
 *   <li>同時進行兩件事：前 5 名用 site:網域 補抓子網頁、AiReranker 交給 Claude 評分重排；</li>
 *   <li>整理結果：濾掉 0 分、最多 25 筆、確保第一名帶有 AI 導讀，存入快取後回傳。</li>
 * </ol>
 *
 * <p><b>多執行緒：</b>所有平行工作都跑在 {@link #crawlerPool}（CachedThreadPool，需要多少條就開多少條）。
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
 */
// @Service 標記這是一個核心業務服務，將所有複雜的子模組（語言偵測、API 搜尋、爬蟲、計分、排序、AI 重排）封裝成單一 search() 入口
@Service
public class SearchEngine {

<<<<<<< HEAD
    // 平行抓取所有網頁的「總體死線」（1.2 秒）：不管有幾個網站卡住，時間一到就結算，確保使用者不會等太久
    private static final long CRAWL_DEADLINE_MS = 1200L;
    // 搜尋結果快取的有效期限：15 分鐘（毫秒），過期後重新抓最新資料
    private static final long CACHE_TTL_MS = 15 * 60 * 1000L;

    // 封裝快取項目的不可變紀錄：存下「寫入當下的時間戳記」與「排好序的結果清單」
    private record CachedSearch(long timestamp, List<WebTree> results) {}

    // 執行緒安全的 LRU 快取（最多保留 100 組搜尋紀錄，超過自動淘汰最久沒人查的紀錄）
=======
    /** 建樹階段的總時限（毫秒）：所有網頁要在 1.2 秒內抓完，逾時的網頁改用 Tavily 摘要計分 */
    private static final long CRAWL_DEADLINE_MS = 1200L;
    /** 搜尋結果快取的有效時間：15 分鐘 */
    private static final long CACHE_TTL_MS = 15 * 60 * 1000L;

    /**
     * 一筆快取資料。
     *
     * @param timestamp 存入的時間（毫秒）
     * @param results   當時的搜尋結果
     */
    private record CachedSearch(long timestamp, List<WebTree> results) {}

    /**
     * 搜尋結果快取（LRU：最近最少使用的先淘汰）。
     *
     * <ul>
     *   <li>LinkedHashMap 第三個參數 {@code true} 代表「存取順序」：每次 get 都會把該筆移到最後，
     *       所以最前面的就是最久沒用到的；</li>
     *   <li>removeEldestEntry：超過 100 筆時，自動刪掉最前面（最久沒用）的那筆；</li>
     *   <li>{@code 64} 只是初始容量，真正的上限是 100 筆；</li>
     *   <li>外面包一層 synchronizedMap，讓多個使用者同時搜尋時不會互相弄壞資料。</li>
     * </ul>
     * 快取的 key 是「查詢字串 | AI 是否開啟」，開關 AI 不會拿到另一種模式的結果。
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    private final Map<String, CachedSearch> searchCache = Collections.synchronizedMap(
        new LinkedHashMap<>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, CachedSearch> eldest) {
                return size() > 100;
            }
        }
    );

<<<<<<< HEAD
    // 宣告 6 個核心協作模組（由 Spring 透過建構子自動注入）
=======
    // ---- 依賴的服務（由 Spring 透過建構子注入） ----
    /** 語言偵測與查詢擴充 */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    private final QueryExpander queryExpander;
    /** Tavily 搜尋 API */
    private final TavilyQuery tavilyQuery;
    /** 抓取網頁 HTML、內文與子連結 */
    private final HTMLHandler htmlHandler;
    /** 依樹的總分排序 */
    private final Ranker ranker;
    /** 關鍵字權重表，計分時使用 */
    private final KeywordList keywordList;
    /** Claude AI 評分與重新排序 */
    private final AiReranker aiReranker;

<<<<<<< HEAD
    // 建立動態執行緒池（CachedThreadPool）：專門用來同時發送多路 API 請求與平行爬取多個網頁
=======
    /**
     * 執行緒池：Tavily 搜尋、抓網頁、補子網頁、AI 評分都在這裡平行執行。
     * <p>用 CachedThreadPool（沒有固定上限、閒置執行緒會回收），
     * 避免「外層任務等內層任務、但池子滿了內層排不進去」造成的死結。
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    private final ExecutorService crawlerPool = Executors.newCachedThreadPool();

    /**
     * 建構子注入：Spring 啟動時會自動把這六個元件建立好並傳進來。
     */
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

<<<<<<< HEAD
    // @PreDestroy 確保當 Spring Boot 伺服器關閉或重啟時，立即關閉執行緒池並釋放系統資源，避免記憶體洩漏
=======
    /**
     * 應用程式關閉時，停止所有還在執行的爬蟲執行緒，避免程式關不掉。
     * {@code @PreDestroy} 代表 Spring 銷毀這個元件前會自動呼叫。
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    @PreDestroy
    public void shutdownPool() {
        crawlerPool.shutdownNow();
    }

<<<<<<< HEAD
    // 快捷多載方法：不傳自訂 API Key 時，預設使用系統內建的金鑰
=======
    /**
     * 使用預設 API Key 搜尋（目前專案中沒有被呼叫，Controller 用的是兩個參數的版本）。
     *
     * @param rawQuery 使用者輸入的查詢
     * @return 搜尋結果
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    public List<WebTree> search(String rawQuery) {
        return search(rawQuery, null);
    }

<<<<<<< HEAD
    // =========================================================================
    // 搜尋引擎主流程總指揮（從輸入查詢詞到產出最終排序結果）
    // =========================================================================
=======
    /**
     * 搜尋主流程（步驟見類別說明）。
     *
     * @param rawQuery     使用者輸入的查詢
     * @param customApiKey 使用者在網頁上填的 Tavily API Key；null 或空字串代表用伺服器預設的 Key
     * @return 排序好的結果（最多 25 筆）；查詢為空時回傳空清單
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    public List<WebTree> search(String rawQuery, String customApiKey) {
        if (rawQuery == null || rawQuery.trim().isEmpty()) {
            return List.of();
        }

<<<<<<< HEAD
        // 1. 【快取檢查】：只有在「使用系統預設金鑰」且「距離上次搜尋未超過 15 分鐘」時才直接回傳快取
        // （快取鑰匙有區分 AI 是否啟用，避免開啟/關閉 AI 後拿到舊模式的結果）
=======
        // ---- 1. 查快取 ----
        // 只有使用預設 Key 時才用快取：使用者自己的 Key 可能額度、結果不同，不共用
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
        String cacheKey = rawQuery.trim().toLowerCase() + "|ai:" + aiReranker.isAiActive();
        boolean usingDefaultKey = (customApiKey == null || customApiKey.trim().isEmpty());
        if (usingDefaultKey) {
            CachedSearch cached = searchCache.get(cacheKey);
            if (cached != null && (System.currentTimeMillis() - cached.timestamp()) < CACHE_TTL_MS) {
                return cached.results();
            }
        }

<<<<<<< HEAD
        // 2. 【語系偵測與查詢擴充】：分析語言並產生多組對應的恐怖片搜尋字串
=======
        // ---- 2. 分析查詢 ----
        // detected：語言、擴充後的搜尋字串；scoringTerms：計分時用來判斷「網頁有沒有提到查詢」的詞
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
        QueryExpander.DetectedQuery detected = queryExpander.detectAndExpand(rawQuery);
        if (detected.expandedQuery() == null || detected.expandedQuery().isEmpty()) {
            return List.of();
        }

        // 拆解出計分用的關鍵詞，並判斷是否為英文輸入（英文輸入時稍後會給予中文網頁額外加分）
        List<String> scoringTerms = queryExpander.extractScoringTerms(rawQuery);
        boolean isEnglishInput = "EN".equals(detected.langCode()) || "EN/ZH".equals(detected.langCode());

<<<<<<< HEAD
        // 用 LinkedHashMap 合併多路搜尋回來的網頁，既能維持出現順序又能去除重複網址
        Map<String, WebPage> mergedPages = new LinkedHashMap<>();

        // 3. 【多路並發召回】：依照語言特性，同時向 Tavily 搜尋引擎發出 1~2 條平行查詢
=======
        // ---- 3. Tavily 搜尋，合併去重 ----
        // LinkedHashMap 保留加入順序；key 是正規化後的網址（見 canonicalUrlKey）
        Map<String, WebPage> mergedPages = new LinkedHashMap<>();

        // 三種情況擇一（由 QueryExpander 產生的欄位決定）：
        // (a) 英文查詢（有 zhCompanionQuery）：同時搜「中文版：關鍵詞 恐怖電影」12 筆 +「英文版：關鍵詞 horror movie」8 筆
        // (b) 中文查詢且沒有恐怖語境（有 horrorShortQuery）：同時搜「原始輸入 恐怖電影」15 筆 +「關鍵詞 恐怖片」10 筆
        //     注意第一組用的是 rawQuery 原文，沒有經過 QueryExpander 的清理
        // (c) 其他（日、韓等語言，或查詢本身已含「恐怖」「線上看」等字）：只搜一次擴充查詢 20 筆
        // supplyAsync 讓兩組搜尋同時進行，join 等兩組都回來再合併
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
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

<<<<<<< HEAD
        // 4. 【平行爬蟲與規則初排】：同時抓取所有網頁內文、建立網頁樹並計分，接著用最大堆積選出前 25 名
=======
        // ---- 4. 平行建樹計分 ----
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
        List<WebTree> trees = buildWebTreesParallel(new ArrayList<>(mergedPages.values()), scoringTerms, isEnglishInput);
        // ---- 5. 規則排序，只留前 25 筆（也就是送給 AI 的數量） ----
        List<WebTree> ranked = ranker.rank(trees);

        if (ranked.size() > 25) {
            ranked = new ArrayList<>(ranked.subList(0, 25));
        }

<<<<<<< HEAD
        // 5. 【平行雙工：同站子連結補齊 + Claude AI 語意重排】：
        // 讓耗時的「AI 評分」與「補抓子網頁」同時在背景執行，大幅縮短總等待時間
=======
        // ---- 6. 同時補子網頁與 AI 評分 ----
        // 兩件事互不依賴，一起跑可以省時間；AI 通常比較慢，所以先等 AI，
        // 再最多多等 0.9 秒讓子網頁補完，等不到就先回傳（子網頁晚到也不影響排名，只是可能不會顯示）
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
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

<<<<<<< HEAD
        // 7. 若使用系統預設金鑰且有結果，寫入 15 分鐘快取供後續重複查詢秒回
=======
        // ---- 7. 存入快取 ----
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
        if (usingDefaultKey && !qualifiedResults.isEmpty()) {
            searchCache.put(cacheKey, new CachedSearch(System.currentTimeMillis(), qualifiedResults));
        }
        return qualifiedResults;
    }

<<<<<<< HEAD
    // =========================================================================
    // 網頁合併與雙重去重（依正規化網址 + 標題比對），並保留較高的 Tavily 相關度分數
    // =========================================================================
=======
    /**
     * 把一個新網頁合併進結果集合，遇到重複時只保留一筆。
     *
     * <p>判斷重複的方式有兩種：
     * <ol>
     *   <li>正規化後的網址相同（見 {@link #canonicalUrlKey}）；</li>
     *   <li>網址不同但標題完全相同（忽略空白與大小寫），例如同一篇文章被轉貼到不同網址。</li>
     * </ol>
     * 重複時保留先加入的那筆，但如果新的 Tavily 相關度比較高，就把高的分數（和摘要，若原本沒有）
     * 搬到舊的那筆上，確保不會因為合併而損失 Tavily 語意加分。
     *
     * <p>標題比對是逐筆掃描，O(n) 一次；搜尋結果最多二三十筆，所以成本可以忽略。
     *
     * @param mergedPages 目前已合併的網頁（key 為正規化網址）
     * @param incoming    新進來的網頁
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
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

<<<<<<< HEAD
    // 標題正規化：合併多餘空白並轉小寫，用於比對重複標題
=======
    /**
     * 標題正規化：連續空白變成一個、去頭尾空白、轉小寫，用來比對兩個標題是否相同。
     *
     * @param title 標題
     * @return 正規化後的標題；null 時回傳空字串
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    private String normalizeTitleKey(String title) {
        if (title == null) return "";
        return title.replaceAll("\\s+", " ").trim().toLowerCase();
    }

<<<<<<< HEAD
    // 供外部（如 SearchController）呼叫的查詢分析快捷入口
=======
    /**
     * 只分析查詢、不搜尋。Controller 用它取得偵測到的語言，顯示在畫面上。
     *
     * @param rawQuery 使用者輸入
     * @return 語言與擴充查詢等資訊
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    public QueryExpander.DetectedQuery analyzeQuery(String rawQuery) {
        return queryExpander.detectAndExpand(rawQuery);
    }

<<<<<<< HEAD
    // =========================================================================
    // 平行爬蟲與網頁樹建構器：同時派出多條執行緒抓網頁內文、抽子連結並計算樹狀總分
    // =========================================================================
=======
    /**
     * 平行建樹：每個網頁開一個任務，同時進行，最後在總時限內收集結果。
     *
     * <p><b>每個任務做的事：</b>
     * <ol>
     *   <li>建立只有根節點的 WebTree，整理過長標題、清理摘要裡的 Markdown / HTML 雜訊；</li>
     *   <li>用 HTMLHandler 抓主網頁（逾時 0.75 秒）：抓到的話換成原始標題、填入 meta 描述與內文、取出最多 5 個子連結；</li>
     *   <li>計算樹的分數（此時樹只有根節點）；英文查詢時加上華語親和加成；</li>
     *   <li>分數 &gt; 0 才處理子連結：每個連結建成子網頁、用 computeSubPageScore 計分，
     *       再交給 WebTree.selectTopChildren 用 PriorityQueue 挑前 2 名。</li>
     * </ol>
     *
     * <p><b>關於分數：</b>樹的總分是在加入子網頁「之前」算的，之後沒有重算，
     * 所以子網頁只用於畫面顯示，不會影響排名。
     *
     * <p><b>逾時處理：</b>所有任務共用一個截止時間（現在 + 1.2 秒），
     * 每個任務至少再等 0.3 秒；逾時或發生錯誤的網頁改用 {@link #buildFallbackTree}，
     * 只用 Tavily 的摘要計分，所以結果不會因為網站太慢而消失。
     *
     * @param pages                       Tavily 回傳並去重後的網頁
     * @param scoringTerms                查詢詞
     * @param preferChineseOnEnglishQuery 是否為英文查詢（要加華語親和加成）
     * @return 每個網頁一棵樹，順序與 pages 相同
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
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
<<<<<<< HEAD
                // 動態計算距離 1.2 秒死線還剩下多少毫秒（至少給 300 毫秒寬限）
=======
                // 剩餘時間 = 截止時間 - 現在，但至少給 0.3 秒，避免後面的任務一點時間都沒有
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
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

<<<<<<< HEAD
    // =========================================================================
    // 子網頁備援補抓機制：針對前 5 名「抓不到 DOM 連結」的網站（例如防爬蟲或純 JS 網頁），
    // 改用 Tavily 的 "site:網域 關鍵字" 語法搜尋同網站內的相關文章當作子節點
    // =========================================================================
=======
    /**
     * 幫排名前 5、但還沒有子網頁的結果補子網頁。
     *
     * <p>有些網站（例如前端渲染的 SPA）抓不到 HTML 連結，或根本沒抓成功，
     * 這時改用 Tavily 搜尋「site:網域 原始查詢」，找同一個網站裡和查詢相關的其他文章，
     * 最多 4 篇，用 computeSubPageScore 計分後挑前 2 名掛上去。
     *
     * <p>每棵樹一個任務平行執行，最多等 1.1 秒。這個方法和 AI 評分同時進行。
     *
     * @param trees                       規則排序後的結果
     * @param rawQuery                    原始查詢
     * @param customApiKey                Tavily API Key
     * @param preferChineseOnEnglishQuery 是否為英文查詢
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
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

<<<<<<< HEAD
    // 從完整網址中萃取出網域名稱（例如 "https://www.imdb.com/title/123" -> "www.imdb.com"）
=======
    /**
     * 從網址取出網域，例如 https://www.imdb.com/title/... → www.imdb.com。
     *
     * @param url 網址
     * @return 小寫網域；網址格式錯誤時回傳空字串
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    private String extractHost(String url) {
        try {
            String host = URI.create(url).getHost();
            return host != null ? host.toLowerCase() : "";
        } catch (Exception e) {
            return "";
        }
    }

<<<<<<< HEAD
    // =========================================================================
    // 網址指紋正規化（Canonical URL Key）：
    // 把同一篇文章的各種變形網址（如 http/https、有無 www、追蹤參數 utm_source、語系路徑 /zh-tw/、/amp）
    // 統一還原成乾淨的基準字串，確保重複網頁能被精準合併
    // =========================================================================
=======
    /**
     * 把網址整理成統一格式，用來判斷兩個網址是不是同一篇文章。依序處理：
     * <ol>
     *   <li>URL 解碼：%E5%92%92 這類編碼轉回中文，讓編碼版和中文版網址相同；</li>
     *   <li>去頭尾空白、轉小寫；</li>
     *   <li>去掉 # 後面的錨點；</li>
     *   <li>去掉追蹤參數：utm_*、fbclid、gclid、srsltid、ref、source；</li>
     *   <li>去掉結尾多餘的 ? 或 &amp;；</li>
     *   <li>去掉 http:// 或 https:// 和 www.；</li>
     *   <li>去掉語系路徑 /zh-tw/、/zh-cn/ 等（繁簡版視為同一篇）；</li>
     *   <li>去掉結尾的 /amp（手機加速版）和多餘的斜線。</li>
     * </ol>
     * 例：{@code https://www.example.com/zh-tw/news/123/amp?utm_source=fb}
     * → {@code example.com/news/123}
     *
     * @param url 原始網址
     * @return 正規化後的字串（只用來比對，不能拿來開網頁）
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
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

<<<<<<< HEAD
    // 爬蟲超時時的備援建樹方法：不抓網頁 HTML，直接根據 Tavily 回傳的標題與摘要計算分數
=======
    /**
     * 備援樹：網頁抓取逾時或失敗時使用。不抓 HTML、沒有子網頁，只用 Tavily 的標題和摘要計分。
     *
     * @param page                        網頁
     * @param scoringTerms                查詢詞
     * @param preferChineseOnEnglishQuery 是否為英文查詢
     * @return 只有根節點的樹
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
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

<<<<<<< HEAD
    // 社群貼文超長標題救援：
    // 針對 IG / Threads 把整篇貼文塞進標題的情況，先把超過 68 字的後半段文字搬移到摘要（snippet）中保留，再截斷標題
=======
    /**
     * 處理過長的標題（超過 68 字）。
     *
     * <p>Instagram、Threads 這類網站常把整篇貼文塞進標題，畫面會很難看，也會讓標題計分失真。
     * 做法：把第 68 字之後的文字移到摘要最前面（如果摘要裡還沒有），標題則用 HTMLHandler.normalizeTitle 截短。
     *
     * @param page 要處理的網頁（直接修改）
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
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

<<<<<<< HEAD
    // 摘要文字大掃除：剔除 Markdown 圖片語法、殘留的 HTML 標籤、無障礙跳轉提示與標題井字號（#）
=======
    /**
     * 清理摘要裡的雜訊，讓畫面顯示和計分更乾淨。依序：
     * <ol>
     *   <li>刪掉 Markdown 圖片 {@code ![說明](網址)}；</li>
     *   <li>Markdown 連結 {@code [文字](網址)} 只留文字；</li>
     *   <li>刪掉殘留的 HTML 屬性，例如 property="..."、content="..."；</li>
     *   <li>刪掉 HTML 標籤；</li>
     *   <li>刪掉「跳至主要內容」「Skip to content」等導覽文字；</li>
     *   <li>刪掉 Markdown 標題的 # 符號；</li>
     *   <li>連續空白合併成一個。</li>
     * </ol>
     *
     * @param raw 原始摘要
     * @return 清理後的摘要；null 時回傳空字串
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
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