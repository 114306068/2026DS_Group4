package com.example.horrorlens.service;

import com.example.horrorlens.model.KeywordList;
import com.example.horrorlens.model.WebNode;
import com.example.horrorlens.model.WebPage;
import com.example.horrorlens.model.WebTree;
import jakarta.annotation.PreDestroy;
import org.jsoup.nodes.Document;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 搜尋引擎核心協調模組 (SearchEngine)：
 * 1. 若為英文專有名詞輸入（如 IVE、A24），並行發送「華語主檢索 (10 篇)」與「國際權威檢索 (6 篇)」，
 *    讓華語圈使用者能以中文內容為主、國際權威為輔。
 * 2. 若為其他語系（韓、日、泰、印尼、西、法等），直接以原生語系抓取 15 篇。
 * 3. 若找不到純恐怖片，自動觸發「一般電影/影視降級補救 (Graceful Movie Fallback)」。
 */
@Service
public class SearchEngine {

    private static final double MIN_SATISFACTORY_SCORE = 35.0;

    private final QueryExpander queryExpander;
    private final TavilyQuery tavilyQuery;
    private final HTMLHandler htmlHandler;
    private final Ranker ranker;
    private final KeywordList keywordList;
    private final AiReranker aiReranker;

    private final ExecutorService crawlerPool = Executors.newFixedThreadPool(12);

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

        QueryExpander.DetectedQuery detected = queryExpander.detectAndExpand(rawQuery);
        List<String> scoringTerms = queryExpander.extractScoringTerms(rawQuery);
        boolean isEnglishInput = "EN".equals(detected.langCode()) || "EN/ZH".equals(detected.langCode());

        Map<String, WebPage> mergedPages = new LinkedHashMap<>();

        if (detected.zhCompanionQuery() != null && !detected.zhCompanionQuery().isEmpty()) {
            // 英文專有名詞輸入：華語圈內容抓 10 篇 + 國際英文內容抓 6 篇，並行請求並交錯去重
            CompletableFuture<List<WebPage>> zhFuture = CompletableFuture.supplyAsync(
                () -> tavilyQuery.query(detected.zhCompanionQuery(), 10, customApiKey), crawlerPool
            );
            CompletableFuture<List<WebPage>> enFuture = CompletableFuture.supplyAsync(
                () -> tavilyQuery.query(detected.expandedQuery(), 6, customApiKey), crawlerPool
            );

            List<WebPage> zhList = zhFuture.join();
            List<WebPage> enList = enFuture.join();
            for (WebPage p : zhList) mergedPages.putIfAbsent(p.getUrl(), p);
            for (WebPage p : enList) mergedPages.putIfAbsent(p.getUrl(), p);
        } else {
            // 繁中、韓、日、泰、印尼、西、法等原生語系：直接抓取前 15 筆
            List<WebPage> primaryPages = tavilyQuery.query(detected.expandedQuery(), 15, customApiKey);
            for (WebPage p : primaryPages) mergedPages.putIfAbsent(p.getUrl(), p);
        }

        List<WebTree> trees = buildWebTreesParallel(new ArrayList<>(mergedPages.values()), scoringTerms, isEnglishInput);
        List<WebTree> ranked = ranker.rank(trees);

        // 智慧降級補救：若純恐怖電影結果太少或最高分低於門檻，自動補搜「一般電影/影視」語境
        double topScore = ranked.isEmpty() ? 0.0 : ranked.get(0).getScore();
        if (ranked.size() < 5 || topScore < MIN_SATISFACTORY_SCORE) {
            List<WebPage> fallbackPages = tavilyQuery.query(detected.movieFallbackQuery(), 10, customApiKey);
            Map<String, WebPage> deduplicated = new LinkedHashMap<>();
            for (WebPage p : fallbackPages) {
                deduplicated.putIfAbsent(p.getUrl(), p);
            }
            for (WebTree existing : ranked) {
                deduplicated.remove(existing.getRoot().getPage().getUrl());
            }

            if (!deduplicated.isEmpty()) {
                List<WebTree> fallbackTrees = buildWebTreesParallel(
                    new ArrayList<>(deduplicated.values()), scoringTerms, isEnglishInput
                );
                List<WebTree> combined = new ArrayList<>(ranked);
                combined.addAll(fallbackTrees);
                ranked = ranker.rank(combined);
            }
        }

        if (ranked.size() > 15) {
            ranked = ranked.subList(0, 15);
        }

        return aiReranker.rerank(rawQuery, ranked);
    }

    public QueryExpander.DetectedQuery analyzeQuery(String rawQuery) {
        return queryExpander.detectAndExpand(rawQuery);
    }

    private List<WebTree> buildWebTreesParallel(
        List<WebPage> pages, List<String> scoringTerms, boolean preferChineseOnEnglishQuery
    ) {
        List<CompletableFuture<WebTree>> futures = pages.stream()
            .map(rootPage -> CompletableFuture.supplyAsync(() -> {
                WebTree tree = new WebTree(rootPage);

                if (rootPage.getSnippet() != null) {
                    rootPage.setSnippet(cleanSnippetText(rootPage.getSnippet()));
                }

                Document rootDoc = htmlHandler.fetch(rootPage.getUrl());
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

                    List<String> subLinks = htmlHandler.getSubLinks(
                        rootDoc, rootPage.getUrl(), WebTree.getCandidateLimit()
                    );
                    List<WebNode> candidateNodes = new ArrayList<>();

                    for (String subUrl : subLinks) {
                        if (tree.getVisited().contains(subUrl)) continue;
                        tree.getVisited().add(subUrl);

                        Document subDoc = htmlHandler.fetch(subUrl);
                        if (subDoc == null) continue;

                        String subTitle = htmlHandler.getTitle(subDoc);
                        if (subTitle.isEmpty()) subTitle = subUrl;
                        String subBody = htmlHandler.getMetaDescription(subDoc) + " " + htmlHandler.getBodyText(subDoc);

                        WebPage childPage = new WebPage(subUrl, subTitle, "");
                        childPage.setContent(subBody);
                        childPage.computeScore(keywordList, scoringTerms);
                        if (preferChineseOnEnglishQuery) {
                            childPage.applyChineseAffinityBoost();
                        }

                        candidateNodes.add(new WebNode(childPage));
                    }

                    tree.selectTopChildren(candidateNodes);
                }

                tree.computeScore(keywordList, scoringTerms);
                if (preferChineseOnEnglishQuery) {
                    rootPage.applyChineseAffinityBoost();
                    tree.computeScore(keywordList, scoringTerms);
                    rootPage.applyChineseAffinityBoost();
                }
                return tree;
            }, crawlerPool))
            .toList();

        return futures.stream()
            .map(CompletableFuture::join)
            .filter(Objects::nonNull)
            .toList();
    }

    private String cleanSnippetText(String raw) {
        if (raw == null) return "";
        return raw.replaceAll("(^|\\s)#+\\s*", " ")
                  .replaceAll("\\s+", " ")
                  .trim();
    }
}