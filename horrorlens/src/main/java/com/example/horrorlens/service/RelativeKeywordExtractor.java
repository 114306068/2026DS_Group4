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
 * 無需事先寫死電影字典！自動從高分網頁標題與內文中動態萃取：
 * 1. 書名號《片名》與引號「專有名詞」（如演員、導演、民俗禁忌名稱）
 * 2. 網頁內文高頻出現的觀眾延伸意圖（串流平台、真實事件、結局、續集等）
 * 3. 領域關鍵字庫高頻實體
 */
@Service
public class RelativeKeywordExtractor {

    private static final int TOP_TREES_ANALYZED = 5;
    private static final int TITLE_WEIGHT = 3;
    private static final int BODY_WEIGHT = 1;
    private static final Pattern BOOK_TITLE_PATTERN = Pattern.compile("《([^》]{1,12})》");
    private static final Pattern QUOTED_ENTITY_PATTERN = Pattern.compile("「([\\u4E00-\\u9FFFA-Za-z0-9]{2,8})」");

    private static final List<String> INTENT_ENTITIES = List.of(
        "Netflix", "Disney+", "HamiVideo", "MyVideo",
        "真實事件", "劇情解析", "結局", "彩蛋", "預告片", "刪減片段", "續集", "演員"
    );

    private static final Set<String> STOP_WORDS = Set.of(
        "電影", "恐怖", "恐怖電影", "驚悚", "影評", "劇情", "推薦", "線上看", "完整版",
        "解析", "心得", "預告", "片單", "免費", "維基百科", "wikipedia", "movie", "movies",
        "horror", "film", "review", "thriller", "the", "and", "with", "for", "from", "that", "this",
        "영화", "공포", "스릴러", "추천", "리뷰", "줄거리", "결말",
        "ホラー", "映画", "レビュー", "สยองขวัญ", "หนัง", "horor", "terror", "horreur"
    );

    private final KeywordList keywordList;

    public RelativeKeywordExtractor(KeywordList keywordList) {
        this.keywordList = keywordList;
    }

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

    private void accumulatePageKeywords(WebPage page, Set<String> excluded, Map<String, Integer> freqMap) {
        String title = page.getTitle() != null ? page.getTitle() : "";
        String body = (page.getContent() != null && !page.getContent().isEmpty())
            ? page.getContent()
            : (page.getSnippet() != null ? page.getSnippet() : "");
        String combined = title + " " + body;

        // 1. 統計網頁實際提及的觀眾高頻延伸意圖（例如 Netflix、真實事件、結局、預告片）
        for (String intentTerm : INTENT_ENTITIES) {
            if (excluded.contains(intentTerm.toLowerCase())) continue;
            int count = page.countKeyword(combined, intentTerm);
            if (count > 0) {
                freqMap.merge(intentTerm, Math.min(count, 4) * 2, Integer::sum);
            }
        }

        // 2. 統計領域關鍵字庫高頻實體
        for (Keyword kw : keywordList.getKeywords()) {
            if (kw.getCategory() != Keyword.Category.HORROR) continue;
            String term = kw.getName();
            if (term.length() < 2 || excluded.contains(term.toLowerCase())) continue;

            int score = page.countKeyword(title, term) * TITLE_WEIGHT
                      + Math.min(page.countKeyword(body, term), 5) * BODY_WEIGHT;
            if (score > 0) {
                freqMap.merge(term, score, Integer::sum);
            }
        }

        // 3. 擷取內文出現的其他相關電影書名號《片名》
        Matcher matcher = BOOK_TITLE_PATTERN.matcher(combined);
        while (matcher.find()) {
            String movieTitle = matcher.group(1).trim();
            if (movieTitle.length() >= 1 && !excluded.contains(movieTitle.toLowerCase())) {
                freqMap.merge("《" + movieTitle + "》", TITLE_WEIGHT, Integer::sum);
            }
        }

        // 4. 動態擷取引號「專有名詞」（如任何新片獨特的禁忌詞、神明名、角色名、導演名，無需事先寫死）
        Matcher quoteMatcher = QUOTED_ENTITY_PATTERN.matcher(combined);
        while (quoteMatcher.find()) {
            String entity = quoteMatcher.group(1).trim();
            if (entity.length() >= 2 && !excluded.contains(entity.toLowerCase())) {
                freqMap.merge(entity, 2, Integer::sum);
            }
        }
    }

    private List<String> rankTopEntities(Map<String, Integer> freqMap, int limit) {
        return freqMap.entrySet().stream()
            .filter(entry -> entry.getValue() >= 2)
            .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
            .limit(limit)
            .map(Map.Entry::getKey)
            .toList();
    }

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