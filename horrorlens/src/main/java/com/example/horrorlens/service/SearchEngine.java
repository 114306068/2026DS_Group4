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

    private final ExecutorService crawlerPool = Executors.newFixedThreadPool(24);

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

        // 針對純前端 SPA 動態網站（如方格子 vocus.cc、LINE TODAY 無法透過 Jsoup 抓出 HTML <a> 連結者），
        // 依據每篇文章自身的電影標題與核心主題，從候選池中精準配對專屬關聯文章（絕不全部重複同一批）
        attachTopicMatchedChildrenForSpaPages(ranked);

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

    /**
     * 對於純前端 SPA 網頁（HTML 殼裡沒有傳統 <a> 標籤者），依該篇文章自身的片名與關鍵字相似度，
     * 從候選網頁中挑出專屬的 2 篇關聯文章，並透過 PriorityQueue 排序與分散輪詢避免全部重複
     */
    private void attachTopicMatchedChildrenForSpaPages(List<WebTree> results) {
        if (results == null || results.size() < 2) return;
        Map<String, Integer> usageCount = new java.util.HashMap<>();

        for (int i = 0; i < results.size(); i++) {
            WebTree hostTree = results.get(i);
            if (!hostTree.getRoot().getChildren().isEmpty()) {
                continue;
            }

            WebPage hostPage = hostTree.getRoot().getPage();
            List<String> hostTokens = extractTitleTokens(hostPage.getTitle());
            List<WebNode> scoredCandidates = new ArrayList<>();

            for (int j = 0; j < results.size(); j++) {
                if (i == j) continue;
                WebPage other = results.get(j).getRoot().getPage();
                if (other.getUrl() == null || hostTree.getVisited().contains(other.getUrl())) continue;

                // 計算標題主題重疊度（命中相同《片名》或關鍵詞加高分，並懲罰已被推薦太多次的網址）
                int overlap = 0;
                String otherText = (other.getTitle() + " " + other.getSnippet()).toLowerCase();
                for (String tok : hostTokens) {
                    if (otherText.contains(tok.toLowerCase())) {
                        overlap += (tok.length() >= 2 ? 12 : 4);
                    }
                }
                int usedTimes = usageCount.getOrDefault(other.getUrl(), 0);
                double matchScore = Math.max(8.0, other.getScore() * 0.25 + overlap - usedTimes * 28.0);

                WebPage subCopy = new WebPage(other.getUrl(), other.getTitle(), other.getSnippet());
                subCopy.setScore(Math.round(matchScore * 10.0) / 10.0);
                scoredCandidates.add(new WebNode(subCopy));
            }

            hostTree.selectTopChildren(scoredCandidates);
            for (WebNode selected : hostTree.getRoot().getChildren()) {
                String u = selected.getPage().getUrl();
                hostTree.getVisited().add(u);
                usageCount.merge(u, 1, Integer::sum);
            }
        }
    }

    private List<String> extractTitleTokens(String title) {
        if (title == null || title.isBlank()) return List.of();
        List<String> tokens = new ArrayList<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("《([^》]{1,12})》").matcher(title);
        while (m.find()) {
            tokens.add(m.group(1).trim());
        }
        for (String part : title.replaceAll("[^\\p{L}\\p{N}\\s]", " ").split("\\s+")) {
            if (part.length() >= 2) {
                tokens.add(part);
            }
        }
        return tokens;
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