package com.example.horrorlens.service;

import com.example.horrorlens.model.KeywordList;
import com.example.horrorlens.model.WebNode;
import com.example.horrorlens.model.WebPage;
import com.example.horrorlens.model.WebTree;
import jakarta.annotation.PreDestroy;
import org.jsoup.nodes.Document;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 搜尋引擎核心協調模組 (SearchEngine)：
 * 串接 QueryExpander (Lingua 多語系偵測) -> GoogleQuery -> HTMLHandler -> WebTree -> Ranker -> AiReranker。
 */
@Service
public class SearchEngine {

    private final QueryExpander queryExpander;
    private final TavilyQuery tavilyQuery;
    private final HTMLHandler htmlHandler;
    private final Ranker ranker;
    private final KeywordList keywordList;
    private final AiReranker aiReranker;

    private final ExecutorService crawlerPool = Executors.newFixedThreadPool(10);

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

        // 1. 透過 Lingua 偵測語系並擴充對應語言的恐怖片查詢詞
        QueryExpander.DetectedQuery detected = queryExpander.detectAndExpand(rawQuery);
        List<String> scoringTerms = queryExpander.extractScoringTerms(rawQuery);

        // 2. 送出多語系原生檢索取得前 10 筆高關聯結果
        List<WebPage> mergedPages = tavilyQuery.query(detected.expandedQuery(), 10, customApiKey);

        // 3. 平行抓取每個網頁 HTML、解析內文與子連結並建置 WebTree
        List<WebTree> trees = buildWebTreesParallel(mergedPages, scoringTerms);

        // 4. 使用最大堆積 (PriorityQueue) 排序
        List<WebTree> ranked = ranker.rank(trees);

        // 5. 交由後端重排管線處理（無金鑰時自動保持規則排序）
        return aiReranker.rerank(rawQuery, ranked);
    }

    public QueryExpander.DetectedQuery analyzeQuery(String rawQuery) {
        return queryExpander.detectAndExpand(rawQuery);
    }

    private List<WebTree> buildWebTreesParallel(List<WebPage> pages, List<String> scoringTerms) {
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

                        candidateNodes.add(new WebNode(childPage));
                    }

                    tree.selectTopChildren(candidateNodes);
                }

                tree.computeScore(keywordList, scoringTerms);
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