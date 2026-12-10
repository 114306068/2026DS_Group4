package com.example.horrorlens.service;

import com.example.horrorlens.model.KeywordList;
import com.example.horrorlens.model.WebNode;
import com.example.horrorlens.model.WebPage;
import com.example.horrorlens.model.WebTree;
import org.jsoup.nodes.Document;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
    private final AiReranker aiReranker;

    // 使用執行緒池加速多網頁與子節點爬取，大幅縮短使用者等待時間
    private final ExecutorService executor = Executors.newFixedThreadPool(8);

    public SearchEngine(
        KeywordList keywordList,
        QueryExpander queryExpander,
        TavilyQuery tavilyQuery,
        HTMLHandler htmlHandler,
        Ranker ranker,
        AiReranker aiReranker
    ) {
        this.aiReranker = aiReranker;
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
        List<WebTree> ranked = ranker.rank(trees);

        // 6. AI 重新排序：Claude 評估語意相關度，與規則分數混合（未設定金鑰或失敗時維持原排序）
        return aiReranker.rerank(input, ranked);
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
                uniqueMap.putIfAbsent(htmlHandler.normalizeUrl(zh.get(i).getUrl()), zh.get(i));
            }
            if (i < en.size()) {
                uniqueMap.putIfAbsent(htmlHandler.normalizeUrl(en.get(i).getUrl()), en.get(i));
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
                    // 重新導向後若落回主網頁（或標題完全相同），視為同一頁而略過
                    if (htmlHandler.normalizeUrl(subDoc.location()).equals(htmlHandler.normalizeUrl(rootPage.getUrl()))) {
                        continue;
                    }
                    String subTitle = htmlHandler.getTitle(subDoc);
                    if (!subTitle.isEmpty() && subTitle.equalsIgnoreCase(rootPage.getTitle().trim())) {
                        continue;
                    }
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

    /**
     * Stage 4 核心演算法：Derive relative keywords by top-ranked web sites
     * 從排名前 5 名的高分 WebTree 網頁（標題權重×3、摘要與內文權重×1）中，
     * 統計高頻恐怖電影詞彙與片名實體，過濾停用詞與原始查詢詞後，推薦前 N 個延伸關鍵字。
     */
    public List<String> deriveRelativeKeywords(List<WebTree> rankedTrees, String rawQuery, int limit) {
        if (rankedTrees == null || rankedTrees.isEmpty()) {
            return new ArrayList<>();
        }

        // 1. 建立排除集合（原始查詢詞、通用停用詞、無意義網站雜訊詞）
        Set<String> excluded = new HashSet<>(Set.of(
            "電影", "恐怖", "恐怖電影", "驚悚", "推薦", "影評", "劇情", "線上看", "預告",
            "維基百科", "wikipedia", "imdb", "netflix", "youtube", "movie", "movies",
            "horror", "film", "films", "review", "reviews", "watch", "online", "best",
            "top", "full", "free", "trailer", "cast", "plot", "ending", "explained",
            "the", "and", "for", "with", "from", "that", "this", "are", "was", "have"
        ));
        if (rawQuery != null) {
            for (String token : rawQuery.replaceAll("[《》]", " ").toLowerCase().split("\\s+")) {
                if (!token.isEmpty()) {
                    excluded.add(token);
                }
            }
        }

        // 2. 使用 HashMap 統計前 5 名高分網頁的詞彙權重頻率
        Map<String, Integer> freqMap = new HashMap<>();
        int topN = Math.min(5, rankedTrees.size());

        // 領域高價值詞彙清單（優先加分）
        List<String> domainTerms = List.of(
            "喪屍", "zombie", "邪教", "cult", "民俗", "folklore", "驅魔", "exorcism",
            "心理恐怖", "psychological", "偽紀錄片", "found footage", "靈異", "supernatural",
            "詛咒", "curse", "惡魔", "demon", "巫術", "witchcraft", "殺人魔", "slasher",
            "都市怪談", "urban legend", "薩滿", "shaman", "風水", "血腥", "gore",
            "溫子仁", "James Wan", "柯孟融", "Ari Aster", "Stephen King", "A24",
            "厲陰宅", "Conjuring", "咒", "Incantation", "仲夏魘", "Midsommar",
            "屍速列車", "Train to Busan", "破墓", "Exhuma", "宿怨", "Hereditary",
            "陰兒房", "Insidious", "鬼店", "Shining", "返校", "Detention", "薩滿", "Medium",
            "台灣", "韓國", "日本", "泰國", "歐美", "奧斯卡", "金馬獎"
        );

        Pattern enWordPattern = Pattern.compile("\\b[A-Z][a-zA-Z]{3,14}\\b");
        Pattern bookTitlePattern = Pattern.compile("《([^》]{1,12})》");

        for (int i = 0; i < topN; i++) {
            WebPage page = rankedTrees.get(i).getRoot().getPage();
            String title = page.getTitle() != null ? page.getTitle() : "";
            String body = (page.getSnippet() != null ? page.getSnippet() : "") + " " +
                          (page.getContent() != null ? page.getContent() : "");

            // (A) 比對領域高價值詞彙（標題出現 +4 分，內文出現 +1 分）
            String titleLower = title.toLowerCase();
            String bodyLower = body.toLowerCase();
            for (String term : domainTerms) {
                String tLower = term.toLowerCase();
                if (excluded.contains(tLower)) continue;
                int score = 0;
                if (titleLower.contains(tLower)) score += 4;
                if (bodyLower.contains(tLower)) score += 1;
                if (score > 0) {
                    freqMap.merge(term, score, Integer::sum);
                }
            }

            // (B) 自動從高分網頁中萃取書名號《片名》實體（標題 +5 分，內文 +2 分）
            Matcher titleBookMatcher = bookTitlePattern.matcher(title);
            while (titleBookMatcher.find()) {
                String entity = titleBookMatcher.group(1).trim();
                if (!excluded.contains(entity.toLowerCase())) {
                    freqMap.merge("《" + entity + "》", 5, Integer::sum);
                }
            }
            Matcher bodyBookMatcher = bookTitlePattern.matcher(body);
            while (bodyBookMatcher.find()) {
                String entity = bodyBookMatcher.group(1).trim();
                if (!excluded.contains(entity.toLowerCase())) {
                    freqMap.merge("《" + entity + "》", 2, Integer::sum);
                }
            }

            // (C) 從標題中萃取大寫專有名詞（導演/片名英文詞，如 Kubrick, Aster, Blumhouse）
            Matcher enMatcher = enWordPattern.matcher(title);
            while (enMatcher.find()) {
                String word = enMatcher.group();
                if (!excluded.contains(word.toLowerCase())) {
                    freqMap.merge(word, 2, Integer::sum);
                }
            }
        }

        // 3. 依累計關聯分數由高到低排序，回傳前 limit 個推薦關鍵字
        return freqMap.entrySet().stream()
            .filter(e -> e.getValue() >= 2)
            .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
            .limit(limit)
            .map(Map.Entry::getKey)
            .toList();
    }
}