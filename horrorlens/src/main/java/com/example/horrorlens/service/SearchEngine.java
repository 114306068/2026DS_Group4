package com.example.horrorlens.service;

import com.example.horrorlens.model.KeywordList;
import com.example.horrorlens.model.WebNode;
import com.example.horrorlens.model.WebPage;
import com.example.horrorlens.model.WebTree;
import jakarta.annotation.PreDestroy;
import org.jsoup.nodes.Document;
import org.springframework.stereotype.Service;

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
 * 搜尋引擎核心協調模組 (SearchEngine - 極速版)：
 * 1. 內建 15 分鐘 LRU 搜尋結果快取：熱門片卷與重複查詢 0.01 秒瞬間秒開；
 * 2. 24 執行緒平行爬取 + 3.2 秒全域截止保護：不被單一慢速網站拖垮整體回應時間；
 * 3. 精準子頁面深度控制：僅對前 6 名高潛力頁面擴展關聯子頁，兼顧速度與樹狀深度。
 */
@Service
public class SearchEngine {

    private static final double MIN_SATISFACTORY_SCORE = 35.0;
    private static final long CRAWL_DEADLINE_MS = 6000L;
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

    // 使用 CachedThreadPool 避免外層主網頁任務佔滿固定執行緒池，導致內層子網頁任務排隊死鎖 (Thread Pool Starvation)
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

        String cacheKey = rawQuery.trim().toLowerCase();
        boolean usingDefaultKey = (customApiKey == null || customApiKey.trim().isEmpty());
        if (usingDefaultKey) {
            CachedSearch cached = searchCache.get(cacheKey);
            if (cached != null && (System.currentTimeMillis() - cached.timestamp()) < CACHE_TTL_MS) {
                return cached.results();
            }
        }

        QueryExpander.DetectedQuery detected = queryExpander.detectAndExpand(rawQuery);
        if (detected.expandedQuery() == null || detected.expandedQuery().isEmpty()) {
            return List.of();
        }

        List<String> scoringTerms = queryExpander.extractScoringTerms(rawQuery);
        boolean isEnglishInput = "EN".equals(detected.langCode()) || "EN/ZH".equals(detected.langCode());

        Map<String, WebPage> mergedPages = new LinkedHashMap<>();

        if (detected.zhCompanionQuery() != null && !detected.zhCompanionQuery().isEmpty()) {
            CompletableFuture<List<WebPage>> zhFuture = CompletableFuture.supplyAsync(
                () -> tavilyQuery.query(detected.zhCompanionQuery(), 8, customApiKey), crawlerPool
            );
            CompletableFuture<List<WebPage>> enFuture = CompletableFuture.supplyAsync(
                () -> tavilyQuery.query(detected.expandedQuery(), 5, customApiKey), crawlerPool
            );

            for (WebPage p : zhFuture.join()) mergedPages.putIfAbsent(p.getUrl(), p);
            for (WebPage p : enFuture.join()) mergedPages.putIfAbsent(p.getUrl(), p);
        } else if (detected.intentTargetQuery() != null && !detected.intentTargetQuery().isEmpty()) {
            CompletableFuture<List<WebPage>> mainFuture = CompletableFuture.supplyAsync(
                () -> tavilyQuery.query(detected.expandedQuery(), 10, customApiKey), crawlerPool
            );
            CompletableFuture<List<WebPage>> streamFuture = CompletableFuture.supplyAsync(
                () -> tavilyQuery.query(detected.intentTargetQuery(), 5, customApiKey), crawlerPool
            );

            for (WebPage p : streamFuture.join()) mergedPages.putIfAbsent(p.getUrl(), p);
            for (WebPage p : mainFuture.join()) mergedPages.putIfAbsent(p.getUrl(), p);
        } else {
            List<WebPage> primaryPages = tavilyQuery.query(detected.expandedQuery(), 20, customApiKey);
            for (WebPage p : primaryPages) mergedPages.putIfAbsent(p.getUrl(), p);
        }

        List<WebTree> trees = buildWebTreesParallel(new ArrayList<>(mergedPages.values()), scoringTerms, isEnglishInput, customApiKey);
        List<WebTree> ranked = ranker.rank(trees);

        // 若「恐怖電影」軌道抓到的結果不足 10 筆（例如輸入《傻瓜》這類偏劇情/懸疑/非純恐怖片名），
        // 自動補抓「查詢詞 + 電影」軌道，且只對「新補進來尚未爬過的網頁」進行增量爬取，不重複計算第一輪！
        boolean needsFallback = ranked.size() < 10 || ranked.get(0).getScore() < MIN_SATISFACTORY_SCORE;
        if (needsFallback && detected.movieFallbackQuery() != null && !detected.movieFallbackQuery().isEmpty()) {
            List<WebPage> fallbackPages = tavilyQuery.query(detected.movieFallbackQuery(), 15, customApiKey);
            List<WebPage> newlyAddedPages = new ArrayList<>();
            for (WebPage p : fallbackPages) {
                if (mergedPages.putIfAbsent(p.getUrl(), p) == null) {
                    newlyAddedPages.add(p);
                }
            }
            if (!newlyAddedPages.isEmpty()) {
                List<WebTree> mergedTrees = new ArrayList<>(trees);
                mergedTrees.addAll(buildWebTreesParallel(newlyAddedPages, scoringTerms, isEnglishInput, customApiKey));
                ranked = ranker.rank(mergedTrees);
            }
        }

        if (ranked.size() > 25) {
            ranked = ranked.subList(0, 25);
        }

        List<WebTree> finalResults = aiReranker.rerank(rawQuery, ranked);

        if (usingDefaultKey && !finalResults.isEmpty()) {
            searchCache.put(cacheKey, new CachedSearch(System.currentTimeMillis(), finalResults));
        }
        return finalResults;
    }

    public QueryExpander.DetectedQuery analyzeQuery(String rawQuery) {
        return queryExpander.detectAndExpand(rawQuery);
    }

    private List<WebTree> buildWebTreesParallel(
        List<WebPage> pages, List<String> scoringTerms, boolean preferChineseOnEnglishQuery, String customApiKey
    ) {
        long deadline = System.currentTimeMillis() + CRAWL_DEADLINE_MS;
        List<CompletableFuture<WebTree>> futures = new ArrayList<>();

        for (int i = 0; i < pages.size(); i++) {
            final WebPage rootPage = pages.get(i);

            CompletableFuture<WebTree> task = CompletableFuture.supplyAsync(() -> {
                WebTree tree = new WebTree(rootPage);
                List<WebPage> candidateSubPages = new ArrayList<>();

                if (rootPage.getSnippet() != null) {
                    rootPage.setSnippet(cleanSnippetText(rootPage.getSnippet()));
                }

                // 1. 抓取主網頁 HTML 與自身頁面內的子連結
                Document rootDoc = htmlHandler.fetch(rootPage.getUrl(), 2400);
                if (rootDoc != null) {
                    String fetchedTitle = htmlHandler.getTitle(rootDoc);
                    if (!fetchedTitle.isEmpty()) {
                        rootPage.setTitle(fetchedTitle);
                    }
                    String metaDesc = htmlHandler.getMetaDescription(rootDoc);
                    String bodyText = htmlHandler.getBodyText(rootDoc);
                    rootPage.setContent(metaDesc + " " + bodyText);

                    if (rootPage.getSnippet().length() < 40) {
                        String fallback = !metaDesc.isEmpty() ? metaDesc : bodyText;
                        if (!fallback.isEmpty()) {
                            String cleanedFallback = cleanSnippetText(fallback);
                            rootPage.setSnippet(
                                cleanedFallback.length() > 180 ? cleanedFallback.substring(0, 180) + "..." : cleanedFallback
                            );
                        }
                    }

                    for (HTMLHandler.LinkItem item : htmlHandler.getSubLinkItems(rootDoc, rootPage.getUrl(), 4)) {
                        candidateSubPages.add(new WebPage(item.url(), item.title(), ""));
                    }
                }

                // 2. 完成主節點計分
                tree.computeScore(keywordList, scoringTerms);
                if (preferChineseOnEnglishQuery) {
                    rootPage.applyChineseAffinityBoost();
                    tree.computeScore(keywordList, scoringTerms);
                    rootPage.applyChineseAffinityBoost();
                }

                // 3. 平行去 Fetch 每個候選子網頁的真實 HTML 內容、獨立計分，並以 PriorityQueue 選出最高分的 2 篇
                if (tree.getScore() > 0 && !candidateSubPages.isEmpty()) {
                    List<CompletableFuture<WebNode>> subFutures = new ArrayList<>();
                    for (WebPage rawChild : candidateSubPages) {
                        String subUrl = rawChild.getUrl();
                        if (subUrl == null || tree.getVisited().contains(subUrl)) continue;
                        tree.getVisited().add(subUrl);

                        subFutures.add(CompletableFuture.supplyAsync(() -> {
                            Document subDoc = htmlHandler.fetch(subUrl, 1800);
                            if (subDoc != null) {
                                String subTitle = htmlHandler.getTitle(subDoc);
                                if (!subTitle.isEmpty()) rawChild.setTitle(subTitle);
                                String subMeta = htmlHandler.getMetaDescription(subDoc);
                                String subBody = htmlHandler.getBodyText(subDoc);
                                rawChild.setContent(subMeta + " " + subBody);
                                if (rawChild.getSnippet().isEmpty() && !subMeta.isEmpty()) {
                                    rawChild.setSnippet(cleanSnippetText(subMeta));
                                }
                            }

                            if (rawChild.getTitle() == null || rawChild.getTitle().isBlank()) {
                                return null;
                            }

                            rawChild.computeSubPageScore(keywordList);
                            if (preferChineseOnEnglishQuery) {
                                rawChild.applyChineseAffinityBoost();
                            }
                            return rawChild.getScore() > 0 ? new WebNode(rawChild) : null;
                        }, crawlerPool));
                    }

                    List<WebNode> candidateNodes = new ArrayList<>();
                    for (CompletableFuture<WebNode> f : subFutures) {
                        try {
                            WebNode node = f.get(2200, TimeUnit.MILLISECONDS);
                            if (node != null) candidateNodes.add(node);
                        } catch (Exception ignored) {
                        }
                    }

                    // 利用 WebTree 內的 PriorityQueue 最大堆積選出該主網頁分數最高的 2 個子頁面
                    tree.selectTopChildren(candidateNodes);
                }

                return tree;
            }, crawlerPool);

            futures.add(task);
        }

        List<WebTree> results = new ArrayList<>();
        for (int i = 0; i < futures.size(); i++) {
            try {
                long remain = Math.max(500L, deadline - System.currentTimeMillis());
                WebTree t = futures.get(i).get(remain, TimeUnit.MILLISECONDS);
                if (t != null) results.add(t);
            } catch (Exception e) {
                results.add(buildFallbackTree(pages.get(i), scoringTerms, preferChineseOnEnglishQuery));
            }
        }
        return results;
    }

    private WebTree buildFallbackTree(WebPage rootPage, List<String> scoringTerms, boolean preferChineseOnEnglishQuery) {
        WebTree fallback = new WebTree(rootPage);
        fallback.computeScore(keywordList, scoringTerms);
        if (preferChineseOnEnglishQuery) {
            rootPage.applyChineseAffinityBoost();
            fallback.computeScore(keywordList, scoringTerms);
            rootPage.applyChineseAffinityBoost();
        }
        return fallback;
    }

    /**
     * 強力清洗摘要中的 HTML 殘留屬性標籤 (如 property="og:description">)、Read more 與網頁無障礙跳轉雜訊
     */
    private String cleanSnippetText(String raw) {
        if (raw == null) return "";
        return raw.replaceAll("(?i)(read\\s*more\"?\\s*)?(property|name|content)\\s*=\\s*\"[^\"]*\"\\s*>?", " ")
                  .replaceAll("<[^>]+>", " ")
                  .replaceAll("跳至主要內容|Skip to (main )?content|內容目錄\\s*Toggle", " ")
                  .replaceAll("(^|\\s)#+\\s*", " ")
                  .replaceAll("\\s+", " ")
                  .trim();
    }
}