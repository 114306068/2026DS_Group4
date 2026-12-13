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
 * 搜尋引擎核心協調模組 (SearchEngine)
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

            for (WebPage p : zhFuture.join()) mergedPages.putIfAbsent(p.getUrl(), p);
            for (WebPage p : enFuture.join()) mergedPages.putIfAbsent(p.getUrl(), p);
        } else if (detected.intentTargetQuery() != null && !detected.intentTargetQuery().isEmpty()) {
            CompletableFuture<List<WebPage>> mainFuture = CompletableFuture.supplyAsync(
                () -> tavilyQuery.query(detected.expandedQuery(), 12, customApiKey), crawlerPool
            );
            CompletableFuture<List<WebPage>> streamFuture = CompletableFuture.supplyAsync(
                () -> tavilyQuery.query(detected.intentTargetQuery(), 5, customApiKey), crawlerPool
            );

            for (WebPage p : streamFuture.join()) mergedPages.putIfAbsent(p.getUrl(), p);
            for (WebPage p : mainFuture.join()) mergedPages.putIfAbsent(p.getUrl(), p);
        } else {
            List<WebPage> primaryPages = tavilyQuery.query(detected.expandedQuery(), 15, customApiKey);
            for (WebPage p : primaryPages) mergedPages.putIfAbsent(p.getUrl(), p);
        }

        List<WebTree> trees = buildWebTreesParallel(new ArrayList<>(mergedPages.values()), scoringTerms, isEnglishInput);
        List<WebTree> ranked = ranker.rank(trees);

        boolean needsFallback = ranked.isEmpty() || ranked.get(0).getScore() < MIN_SATISFACTORY_SCORE;
        if (needsFallback && detected.movieFallbackQuery() != null && !detected.movieFallbackQuery().isEmpty()) {
            List<WebPage> fallbackPages = tavilyQuery.query(detected.movieFallbackQuery(), 10, customApiKey);
            for (WebPage p : fallbackPages) {
                mergedPages.putIfAbsent(p.getUrl(), p);
            }
            trees = buildWebTreesParallel(new ArrayList<>(mergedPages.values()), scoringTerms, isEnglishInput);
            ranked = ranker.rank(trees);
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