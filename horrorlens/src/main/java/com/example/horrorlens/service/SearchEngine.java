package com.example.horrorlens.service;

import com.example.horrorlens.model.KeywordList;
import com.example.horrorlens.model.WebNode;
import com.example.horrorlens.model.WebPage;
import com.example.horrorlens.model.WebTree;
import org.jsoup.nodes.Document;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 搜尋引擎核心入口 (Façade + Singleton)：
 * 協調 QueryExpander、GoogleQuery、HTMLHandler 與 Ranker 完成完整建樹與排名流程。
 */
@Service
public class SearchEngine {

    private final KeywordList keywordList;
    private final QueryExpander queryExpander;
    private final TavilyQuery tavilyQuery;
    private final HTMLHandler htmlHandler;
    private final Ranker ranker;

    // 使用執行緒池加速多網頁與子節點爬取，大幅縮短使用者等待時間
    private final ExecutorService executor = Executors.newFixedThreadPool(8);

    public SearchEngine(
        KeywordList keywordList,
        QueryExpander queryExpander,
        TavilyQuery tavilyQuery,
        HTMLHandler htmlHandler,
        Ranker ranker
    ) {
        this.keywordList = keywordList;
        this.queryExpander = queryExpander;
        this.tavilyQuery = tavilyQuery;
        this.htmlHandler = htmlHandler;
        this.ranker = ranker;
    }

    /**
     * 執行完整恐怖電影檢索與 WebTree 加權排序（支援使用者自訂 API Key）
     */
    public List<WebTree> search(String input) {
        return search(input, null);
    }

    public List<WebTree> search(String input, String customApiKey) {
        if (input == null || input.trim().isEmpty()) {
            return new ArrayList<>();
        }

        // 1. 產生中、英文兩組擴充查詢與計分關鍵字
        String zhQuery = queryExpander.expandZh(input);
        String enQuery = queryExpander.expandEn(input);
        List<String> scoringTerms = queryExpander.extractScoringTerms(input);

        // 2. 平行發送中文與英文搜尋請求 (各取前 7 筆)
        CompletableFuture<List<WebPage>> zhFuture =
            CompletableFuture.supplyAsync(() -> tavilyQuery.query(zhQuery, 7, customApiKey), executor);
        CompletableFuture<List<WebPage>> enFuture =
            CompletableFuture.supplyAsync(() -> tavilyQuery.query(enQuery, 7, customApiKey), executor);

        List<WebPage> zhPages = zhFuture.join();
        List<WebPage> enPages = enFuture.join();

        // 3. 使用 LinkedHashMap 合併中英文結果並去除重複網址
        List<WebPage> mergedPages = mergeResults(zhPages, enPages);

        // 4. 平行針對每筆結果建構 WebTree (抓取根網頁 + 前 5 個子連結選最高 2 個)
        List<CompletableFuture<WebTree>> treeFutures = new ArrayList<>();
        for (WebPage rootPage : mergedPages) {
            treeFutures.add(CompletableFuture.supplyAsync(
                () -> buildAndScoreTree(rootPage, scoringTerms, input), executor
            ));
        }

        List<WebTree> trees = new ArrayList<>();
        for (CompletableFuture<WebTree> future : treeFutures) {
            try {
                WebTree tree = future.join();
                if (tree != null) {
                    trees.add(tree);
                }
            } catch (Exception ignored) {
            }
        }

        // 5. 透過 Ranker (PriorityQueue) 依 TreeScore 由高到低排序
        return ranker.rank(trees);
    }

    /**
     * 使用 LinkedHashMap 以網址為 Key 合併中英文結果，自動去重複並保留順序
     */
    public List<WebPage> mergeResults(List<WebPage> zh, List<WebPage> en) {
        Map<String, WebPage> uniqueMap = new LinkedHashMap<>();
        int maxLen = Math.max(zh.size(), en.size());
        // 交錯合併中英文結果，兼顧華語影評與國際資料庫
        for (int i = 0; i < maxLen; i++) {
            if (i < zh.size()) {
                uniqueMap.putIfAbsent(zh.get(i).getUrl(), zh.get(i));
            }
            if (i < en.size()) {
                uniqueMap.putIfAbsent(en.get(i).getUrl(), en.get(i));
            }
        }
        return new ArrayList<>(uniqueMap.values());
    }

    /**
     * 建立單一 WebTree 並完成後序走訪計分
     */
    private WebTree buildAndScoreTree(WebPage rootPage, List<String> scoringTerms, String rawQuery) {
        WebTree tree = new WebTree(rootPage);

        // 抓取根網頁 DOM
        Document rootDoc = htmlHandler.fetch(rootPage.getUrl());
        if (rootDoc != null) {
            String fetchedTitle = htmlHandler.getTitle(rootDoc);
            if (!fetchedTitle.isEmpty() && rootPage.getTitle().isEmpty()) {
                rootPage.setTitle(fetchedTitle);
            }
            rootPage.setContent(htmlHandler.getBodyText(rootDoc));

            // 摘要備援策略 (報告 p.10)：搜尋摘要 -> Meta Description -> 內文關鍵字擷取
            if (rootPage.getSnippet() == null || rootPage.getSnippet().trim().isEmpty()) {
                String metaDesc = htmlHandler.getMetaDescription(rootDoc);
                if (!metaDesc.isEmpty()) {
                    rootPage.setSnippet(metaDesc);
                } else {
                    rootPage.setSnippet(rootPage.makeSnippet(rawQuery));
                }
            }

            // 取出最多 5 個候選子連結，逐一抓取並計分
            List<String> subLinks = htmlHandler.getSubLinks(rootDoc, rootPage.getUrl(), WebTree.getCandidateLimit());
            List<WebNode> candidateNodes = new ArrayList<>();

            for (String subUrl : subLinks) {
                if (tree.getVisited().contains(subUrl)) {
                    continue;
                }
                tree.getVisited().add(subUrl);

                Document subDoc = htmlHandler.fetch(subUrl);
                if (subDoc != null) {
                    String subTitle = htmlHandler.getTitle(subDoc);
                    if (subTitle.isEmpty()) subTitle = subUrl;
                    String subSnippet = htmlHandler.getMetaDescription(subDoc);
                    WebPage subPage = new WebPage(subUrl, subTitle, subSnippet);
                    subPage.setContent(htmlHandler.getBodyText(subDoc));
                    subPage.computeScore(keywordList, scoringTerms);
                    candidateNodes.add(new WebNode(subPage));
                }
            }

            // 利用 PriorityQueue 保留分數最高的 2 個子網頁
            tree.selectTopChildren(candidateNodes);
        }

        // 確保一定有摘要顯示
        if (rootPage.getSnippet() == null || rootPage.getSnippet().trim().isEmpty()) {
            rootPage.setSnippet(rootPage.makeSnippet(rawQuery));
        }

        // 後序走訪計算整棵樹總分
        tree.computeScore(keywordList, scoringTerms);
        return tree;
    }

    public String getExpandedZh(String input) {
        return queryExpander.expandZh(input);
    }

    public String getExpandedEn(String input) {
        return queryExpander.expandEn(input);
    }
}