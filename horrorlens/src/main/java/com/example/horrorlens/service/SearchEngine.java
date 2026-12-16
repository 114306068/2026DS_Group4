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
 */
@Service
public class SearchEngine {

    private static final double MIN_SATISFACTORY_SCORE = 35.0;
    private static final long CRAWL_DEADLINE_MS = 1200L;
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
            List<WebPage> primaryPages = tavilyQuery.query(detected.expandedQuery(), 20, customApiKey);
            for (WebPage p : primaryPages) mergedPages.putIfAbsent(canonicalUrlKey(p.getUrl()), p);
        }

        List<WebTree> trees = buildWebTreesParallel(new ArrayList<>(mergedPages.values()), scoringTerms, isEnglishInput);
        List<WebTree> ranked = ranker.rank(trees);

        // 只要合格候選池少於 15 筆，自動補發第三路「核心詞 + 電影」擴充召回池（確保標題含關鍵字的網頁全數納入排序）
        boolean needsFallback = ranked.size() < 15 || ranked.get(0).getScore() < MIN_SATISFACTORY_SCORE;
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

        // 保留最多 30 筆候選交給排序與補位管線
        if (ranked.size() > 30) {
            ranked = new ArrayList<>(ranked.subList(0, 30));
        }

        // 「同站子網頁抓取 (site:host)」與「Claude AI 語意重排與離題淘汰」並行執行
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

        // 嚴出與補位：剔除分數過低（< 22.0）的邊緣雜訊，並將後方合格結果自動遞補上來（最多呈現 20 筆精選）
        List<WebTree> qualifiedResults = new ArrayList<>();
        for (WebTree t : finalResults) {
            if (t.getScore() >= 22.0) {
                qualifiedResults.add(t);
            }
        }
        if (qualifiedResults.isEmpty() && !finalResults.isEmpty()) {
            qualifiedResults = finalResults;
        }
        if (qualifiedResults.size() > 20) {
            qualifiedResults = qualifiedResults.subList(0, 20);
        }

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

    private String extractHost(String url) {
        try {
            String host = URI.create(url).getHost();
            return host != null ? host.toLowerCase() : "";
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 正規化網址去除重複頁面（合併 /amp、/zh-tw/、/zh-hant/ 與尾部斜線等同一篇文章的多重網址）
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