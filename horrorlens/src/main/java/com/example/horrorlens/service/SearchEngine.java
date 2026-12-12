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
 * 串接 QueryExpander -> GoogleQuery -> HTMLHandler -> WebTree -> Ranker -> AiReranker 完整管線，
 * 並以多執行緒平行抓取網頁內容以大幅縮短回應時間。
 */
@Service
public class SearchEngine {

    private final QueryExpander queryExpander;
    private final GoogleQuery googleQuery;
    private final HTMLHandler htmlHandler;
    private final Ranker ranker;
    private final KeywordList keywordList;
    private final AiReranker aiReranker;

    // 平行抓取網頁的執行緒池（最多同時 10 條連線，大幅壓低總等待秒數）
    private final ExecutorService crawlerPool = Executors.newFixedThreadPool(10);

    public SearchEngine(
        QueryExpander queryExpander,
        GoogleQuery googleQuery,
        HTMLHandler htmlHandler,
        Ranker ranker,
        KeywordList keywordList,
        AiReranker aiReranker
    ) {
        this.queryExpander = queryExpander;
        this.googleQuery = googleQuery;
        this.htmlHandler = htmlHandler;
        this.ranker = ranker;
        this.keywordList = keywordList;
        this.aiReranker = aiReranker;
    }

    @PreDestroy
    public void shutdownPool() {
        crawlerPool.shutdownNow();
    }

    /**
     * 主搜尋管線：接收使用者輸入並回傳依總分排序的 WebTree 清單
     */
    public List<WebTree> search(String rawQuery) {
        return search(rawQuery, null);
    }

    public List<WebTree> search(String rawQuery, String customApiKey) {
        if (rawQuery == null || rawQuery.trim().isEmpty()) {
            return List.of();
        }

        // 1. 自動偵測輸入語言並產生原生查詢字串 (QueryExpander)
        String nativeQuery = queryExpander.expandNative(rawQuery);
        List<String> scoringTerms = queryExpander.extractScoringTerms(rawQuery);

        // 2. 直接以偵測到的語言送出檢索取得前 10 筆高關聯結果 (GoogleQuery)
        List<WebPage> mergedPages = googleQuery.query(nativeQuery, 10, customApiKey);

        // 3. 平行抓取每個網頁 HTML、解析內文與子連結並建置 WebTree
        List<WebTree> trees = buildWebTreesParallel(mergedPages, scoringTerms);

        // 4. 使用最大堆積 (PriorityQueue) 排序 (Ranker)
        List<WebTree> ranked = ranker.rank(trees);

        // 5. 若有設定 Anthropic API Key，請 Claude 依語意相關程度做混合重新排序
        return aiReranker.rerank(rawQuery, ranked);
    }

    public String getDetectedLangCode(String rawQuery) {
        return queryExpander.detectLanguage(rawQuery).getCode();
    }

    public String getDetectedLangLabel(String rawQuery) {
        return queryExpander.detectLanguage(rawQuery).getLabel();
    }

    public String getExpandedNative(String rawQuery) {
        return queryExpander.expandNative(rawQuery);
    }

    /**
     * 使用固定大小執行緒池平行抓取各搜尋結果網頁與其候選子連結
     */
    private List<WebTree> buildWebTreesParallel(List<WebPage> pages, List<String> scoringTerms) {
        List<CompletableFuture<WebTree>> futures = pages.stream()
            .map(rootPage -> CompletableFuture.supplyAsync(() -> {
                WebTree tree = new WebTree(rootPage);

                // 抓取主網頁 HTML 並補充內文與 Meta Description
                Document rootDoc = htmlHandler.fetch(rootPage.getUrl());
                if (rootDoc != null) {
                    String fetchedTitle = htmlHandler.getTitle(rootDoc);
                    if (!fetchedTitle.isEmpty()) {
                        rootPage.setTitle(fetchedTitle);
                    }
                    String metaDesc = htmlHandler.getMetaDescription(rootDoc);
                    String bodyText = htmlHandler.getBodyText(rootDoc);
                    rootPage.setContent(metaDesc + " " + bodyText);

                    // 若原本摘要過短，改用 Meta Description 或內文前 180 字
                    if (rootPage.getSnippet().length() < 40) {
                        String fallback = !metaDesc.isEmpty() ? metaDesc : bodyText;
                        if (!fallback.isEmpty()) {
                            rootPage.setSnippet(
                                fallback.length() > 180 ? fallback.substring(0, 180) + "..." : fallback
                            );
                        }
                    }

                    // 取出候選子連結（受 WebTree.getCandidateLimit() 限制，避免無限擴張）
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

                    // 用 PriorityQueue 選出分數最高的 2 個子節點加入 WebTree
                    tree.selectTopChildren(candidateNodes);
                }

                // 計算整棵樹總分：TreeScore = RootScore + 0.5 * sum(ChildScore)
                tree.computeScore(keywordList, scoringTerms);
                return tree;
            }, crawlerPool))
            .toList();

        return futures.stream()
            .map(CompletableFuture::join)
            .filter(Objects::nonNull)
            .toList();
    }
}