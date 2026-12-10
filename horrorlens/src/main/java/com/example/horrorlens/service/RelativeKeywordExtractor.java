package com.example.horrorlens.service;

import com.example.horrorlens.model.Keyword;
import com.example.horrorlens.model.KeywordList;
import com.example.horrorlens.model.WebPage;
import com.example.horrorlens.model.WebTree;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stage 4 獨立模組 (RelativeKeywordExtractor)：
 * 從排名前 N 名的高分 WebTree 標題與內文中統計高頻實體與領域關鍵字，
 * 自動組裝出類似 Google「其他人也搜尋了以下項目」的關聯推薦查詢詞組。
 */
@Service
public class RelativeKeywordExtractor {

    private static final int TOP_TREES_ANALYZED = 5;
    private static final int TITLE_WEIGHT = 3;
    private static final int BODY_WEIGHT = 1;
    private static final Pattern BOOK_TITLE_PATTERN = Pattern.compile("《([^》]{1,12})》");

    private static final Set<String> STOP_WORDS = Set.of(
        "電影", "恐怖", "恐怖電影", "驚悚", "影評", "劇情", "推薦", "線上看", "完整版",
        "解析", "心得", "預告", "片單", "免費", "維基百科", "wikipedia", "movie", "movies",
        "horror", "film", "review", "the", "and", "with", "for", "from", "that", "this"
    );

    private final KeywordList keywordList;

    public RelativeKeywordExtractor(KeywordList keywordList) {
        this.keywordList = keywordList;
    }

    /**
     * 主進入點：從高分網站清單萃取出最多 limit 組推薦搜尋詞
     */
    public List<String> extract(List<WebTree> rankedTrees, String rawQuery, int limit) {
        if (rankedTrees == null || rankedTrees.isEmpty()) {
            return List.of();
        }

        Set<String> excludedTokens = buildExcludedSet(rawQuery);
        Map<String, Integer> frequencyMap = new HashMap<>();

        int inspectLimit = Math.min(TOP_TREES_ANALYZED, rankedTrees.size());
        for (int i = 0; i < inspectLimit; i++) {
            WebPage page = rankedTrees.get(i).getRoot().getPage();
            accumulatePageKeywords(page, excludedTokens, frequencyMap);
        }

        List<String> topEntities = rankTopEntities(frequencyMap, limit);
        return formatAsSearchQueries(topEntities, rawQuery);
    }

    /**
     * 建立排除集合（過濾停用詞與使用者原本已輸入的查詢詞）
     */
    private Set<String> buildExcludedSet(String rawQuery) {
        Set<String> excluded = new HashSet<>(STOP_WORDS);
        if (rawQuery != null) {
            for (String token : rawQuery.replaceAll("[《》]", " ").trim().split("\\s+")) {
                if (!token.isEmpty()) {
                    excluded.add(token.toLowerCase());
                }
            }
        }
        return excluded;
    }

    /**
     * 統計單一高分網頁的領域關鍵字與書名號《》片名實體頻率
     */
    private void accumulatePageKeywords(WebPage page, Set<String> excluded, Map<String, Integer> freqMap) {
        String title = page.getTitle() != null ? page.getTitle() : "";
        String body = (page.getContent() != null && !page.getContent().isEmpty())
            ? page.getContent()
            : (page.getSnippet() != null ? page.getSnippet() : "");

        // 1. 掃描領域關鍵字庫 (HorrorList)
        for (Keyword kw : keywordList.getKeywords()) {
            if (kw.getCategory() != Keyword.Category.HORROR
                && kw.getCategory() != Keyword.Category.ENTITY) continue;
            String term = kw.getName();
            if (term.length() < 2 || excluded.contains(term.toLowerCase())) continue;

            int score = page.countKeyword(title, term) * TITLE_WEIGHT
                      + Math.min(page.countKeyword(body, term), 5) * BODY_WEIGHT;
            if (score > 0) {
                freqMap.merge(term, score, Integer::sum);
            }
        }

        // 2. 掃描標題與摘要中出現的其他《關聯恐怖片名》
        Matcher matcher = BOOK_TITLE_PATTERN.matcher(title + " " + body);
        while (matcher.find()) {
            String movieTitle = matcher.group(1).trim();
            if (movieTitle.length() >= 1 && !excluded.contains(movieTitle.toLowerCase())) {
                freqMap.merge("《" + movieTitle + "》", TITLE_WEIGHT, Integer::sum);
            }
        }
    }

    /**
     * 依累計熱度由高到低篩選前 limit 個實體詞
     */
    private List<String> rankTopEntities(Map<String, Integer> freqMap, int limit) {
        return freqMap.entrySet().stream()
            .filter(entry -> entry.getValue() >= 2)
            .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
            .limit(limit)
            .map(Map.Entry::getKey)
            .toList();
    }

    /**
     * 將高頻實體詞組合成自然長尾推薦查詢（例如「咒」+「邪教」->「咒 邪教」）
     */
    private List<String> formatAsSearchQueries(List<String> entities, String rawQuery) {
        String anchor = (rawQuery != null && !rawQuery.isBlank())
            ? rawQuery.replaceAll("[《》]", " ").trim().split("\\s+")[0]
            : "";

        List<String> queries = new ArrayList<>();
        for (String entity : entities) {
            boolean isBookTitle = entity.startsWith("《");
            String cleanEntity = entity.replaceAll("[《》]", "").trim();
            if (!anchor.isEmpty() && !isBookTitle && !cleanEntity.equalsIgnoreCase(anchor)) {
                queries.add(anchor + " " + cleanEntity);
            } else {
                queries.add(cleanEntity);
            }
        }
        return queries;
    }
}