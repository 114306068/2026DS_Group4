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
 * 搜尋引擎核心協調模組 (SearchEngine — Façade 外觀模式)：
 * 1. 嚴格對齊「關鍵詞 + 恐怖電影」與「關鍵詞 + 恐怖片」精準恐怖語境召回（不再補發寬泛的「關鍵詞 + 電影」以免混入無關雜訊）；
 * 2. 平行抓取主網頁 DOM、建構 WebTree 並以 PriorityQueue 篩選前 2 名同站延伸子網頁；
 * 3. 完整串接 AiReranker 進行 Claude AI 語意重排、離題淘汰與後方合格結果自動遞補。
 */
@Service
public class SearchEngine {

    /** 平行抓取所有主網頁 DOM 的整體截止時間（毫秒） */
    private static final long CRAWL_DEADLINE_MS = 1200L;
    /** 搜尋結果 LRU 快取存活時間：15 分鐘 */
    private static final long CACHE_TTL_MS = 15 * 60 * 1000L;

    private record CachedSearch(long timestamp, List<WebTree> results) {}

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

    @PreDestroy
    public void shutdownPool() {
        crawlerPool.shutdownNow();
    }

    public List<WebTree> search(String rawQuery) {
        return search(rawQuery, null);
    }

    public List<WebTree> search(String rawQuery, String customApiKey) {
        if (rawQuery == null || rawQuery.trim().isEmpty()) {
            return List.of();
        }

        // 1. 快取檢查（僅在使用系統預設金鑰時啟用；若 AI 狀態剛切換則不誤用舊無 AI 快取）
        String cacheKey = rawQuery.trim().toLowerCase() + "|ai:" + aiReranker.isAiActive();
        boolean usingDefaultKey = (customApiKey == null || customApiKey.trim().isEmpty());
        if (usingDefaultKey) {
            CachedSearch cached = searchCache.get(cacheKey);
            if (cached != null && (System.currentTimeMillis() - cached.timestamp()) < CACHE_TTL_MS) {
                return cached.results();
            }
        }

        // 2. 語系辨識與精準恐怖查詢擴充
        QueryExpander.DetectedQuery detected = queryExpander.detectAndExpand(rawQuery);
        if (detected.expandedQuery() == null || detected.expandedQuery().isEmpty()) {
            return List.of();
        }

        List<String> scoringTerms = queryExpander.extractScoringTerms(rawQuery);
        boolean isEnglishInput = "EN".equals(detected.langCode()) || "EN/ZH".equals(detected.langCode());

        // 3. 精準恐怖語境並行召回（嚴格鎖定恐怖電影語境，不發散抓取無關一般影片）
        Map<String, WebPage> mergedPages = new LinkedHashMap<>();

        if (detected.zhCompanionQuery() != null && !detected.zhCompanionQuery().isEmpty()) {
            // 路線 A：英文片名輸入 -> 並行發出「中文恐怖電影（12筆）」與「英文 horror movie（8筆）」
            CompletableFuture<List<WebPage>> zhFuture = CompletableFuture.supplyAsync(
                () -> tavilyQuery.query(detected.zhCompanionQuery(), 12, customApiKey), crawlerPool
            );
            CompletableFuture<List<WebPage>> enFuture = CompletableFuture.supplyAsync(
                () -> tavilyQuery.query(detected.expandedQuery(), 8, customApiKey), crawlerPool
            );

            for (WebPage p : zhFuture.join()) mergedPages.putIfAbsent(canonicalUrlKey(p.getUrl()), p);
            for (WebPage p : enFuture.join()) mergedPages.putIfAbsent(canonicalUrlKey(p.getUrl()), p);
        } else if (detected.horrorShortQuery() != null && !detected.horrorShortQuery().isEmpty()) {
            // 路線 B：中文關鍵詞輸入 -> 並行發出「關鍵詞 恐怖電影（15筆）」與「關鍵詞 恐怖片（10筆）」
            String exactOrderHorrorMovie = rawQuery.trim() + " 恐怖電影";
            CompletableFuture<List<WebPage>> mainFuture = CompletableFuture.supplyAsync(
                () -> tavilyQuery.query(exactOrderHorrorMovie, 15, customApiKey), crawlerPool
            );
            CompletableFuture<List<WebPage>> shortFuture = CompletableFuture.supplyAsync(
                () -> tavilyQuery.query(detected.horrorShortQuery(), 10, customApiKey), crawlerPool
            );

            for (WebPage p : mainFuture.join()) mergedPages.putIfAbsent(canonicalUrlKey(p.getUrl()), p);
            for (WebPage p : shortFuture.join()) mergedPages.putIfAbsent(canonicalUrlKey(p.getUrl()), p);
        } else {
            // 路線 C：其他語系（韓、日、泰、印尼等）-> 單路取回 20 筆精準恐怖電影資料
            List<WebPage> primaryPages = tavilyQuery.query(detected.expandedQuery(), 20, customApiKey);
            for (WebPage p : primaryPages) mergedPages.putIfAbsent(canonicalUrlKey(p.getUrl()), p);
        }

        // 4. 平行建樹與規則權重排序（已自動過濾 score == 0 的非恐怖無關網頁）
        List<WebTree> trees = buildWebTreesParallel(new ArrayList<>(mergedPages.values()), scoringTerms, isEnglishInput);
        List<WebTree> ranked = ranker.rank(trees);

        if (ranked.size() > 25) {
            ranked = new ArrayList<>(ranked.subList(0, 25));
        }

        // 5. 並行執行「同站子網頁抓取 (site:host)」與「Claude AI 語意重排與離題淘汰」
        final List<WebTree> candidatePool = ranked;
        CompletableFuture<Void> subPagesFuture = CompletableFuture.runAsync(
            () -> attachSameSiteSubPages(candidatePool, rawQuery, customApiKey, isEnglishInput), crawlerPool
        );
        CompletableFuture<List<WebTree>> aiFuture = CompletableFuture.supplyAsync(
            () -> aiReranker.rerank(rawQuery, candidatePool), crawlerPool
        );

        List<WebTree> finalResults = aiFuture.join();
        try {
            subPagesFuture.get(900L, TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
        }

        // 6. 嚴格品質過濾與自動補位：AI 啟用時嚴格信任 AI 控管結果（僅過濾 score < 18）；純規則模式則提高至 score >= 36 過濾大雜燴
        double minThreshold = aiReranker.isAiActive() ? 18.0 : 36.0;
        List<WebTree> qualifiedResults = new ArrayList<>();
        for (WebTree t : finalResults) {
            if (t.getScore() >= minThreshold) {
                qualifiedResults.add(t);
            }
        }
        if (qualifiedResults.isEmpty() && !finalResults.isEmpty()) {
            qualifiedResults = finalResults;
        }
        if (qualifiedResults.size() > 20) {
            qualifiedResults = qualifiedResults.subList(0, 20);
        }

        // 7. 寫入 LRU 快取並回傳
        if (usingDefaultKey && !qualifiedResults.isEmpty()) {
            searchCache.put(cacheKey, new CachedSearch(System.currentTimeMillis(), qualifiedResults));
        }
        return qualifiedResults;
    }

    public QueryExpander.DetectedQuery analyzeQuery(String rawQuery) {
        return queryExpander.detectAndExpand(rawQuery);
    }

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

                tree.computeScore(keywordList, scoringTerms);
                if (preferChineseOnEnglishQuery) {
                    rootPage.applyChineseAffinityBoost();
                    tree.computeScore(keywordList, scoringTerms);
                    rootPage.applyChineseAffinityBoost();
                }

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

    private String extractHost(String url) {
        try {
            String host = URI.create(url).getHost();
            return host != null ? host.toLowerCase() : "";
        } catch (Exception e) {
            return "";
        }
    }

    private String canonicalUrlKey(String url) {
        if (url == null) return "";
        String decoded = url;
        try {
            decoded = java.net.URLDecoder.decode(url, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception ignored) {
        }
        return decoded.trim().toLowerCase()
            .replaceFirst("^https?://(www\\.)?", "")
            .replaceFirst("/(zh-tw|zh-hant|zh-hans|zh-hk|zh-cn)/", "/")
            .replaceFirst("/amp/?$", "")
            .replaceFirst("/+$", "");
    }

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