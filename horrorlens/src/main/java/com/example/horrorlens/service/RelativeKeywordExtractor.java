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
 * 1. 書名號《片名》與引號「專有名詞」（過濾簡體中文雜訊，統一繁體呈現）
 * 2. 網頁內文高頻出現的觀眾延伸意圖（串流平台、真實事件、結局、續集等）
 * 3. 領域關鍵字庫高頻實體
 *
 * <p>產出結果顯示在畫面上的「相關關鍵字」區，使用者點擊即可再搜尋；
 * SearchController 也會把它們記進自動補全的記憶池。
 *
 * <p>流程：只分析排序後前 {@value #TOP_TREES_ANALYZED} 名的主網頁 →
 * 依四種來源累加每個候選詞的分數 → 取分數 &ge; 2 的前 N 名 → 組成可直接搜尋的字串。
 * 使用者查詢本身的詞與泛用停用字會被排除。
 */
@Service
public class RelativeKeywordExtractor {

    /** 只分析前幾名的網頁（排名越後越可能離題） */
    private static final int TOP_TREES_ANALYZED = 5;
    /** 出現在標題的權重 */
    private static final int TITLE_WEIGHT = 3;
    /** 出現在內文的權重 */
    private static final int BODY_WEIGHT = 1;
    /** 書名號片名，例如《咒怨》，內容 1–12 字 */
    private static final Pattern BOOK_TITLE_PATTERN = Pattern.compile("《([^》]{1,12})》");
    /** 引號專有名詞，例如「紅衣小女孩」，內容 2–8 個漢字或英數字 */
    private static final Pattern QUOTED_ENTITY_PATTERN = Pattern.compile("「([\\u4E00-\\u9FFFA-Za-z0-9]{2,8})」");
    /** 常見簡體獨特字元偵測，避免「惊魂记 / 闪灵 / 恶魔」等簡體字混入繁體介面 */
    private static final Pattern SIMPLIFIED_CHAR_PATTERN = Pattern.compile(
        "[惊灵恶声记实导剧观线国语东这为发开对时后里会过还进远选连运达]"
    );

    /** 觀眾常見的延伸意圖（觀看平台、真實事件、結局等），網頁有提到就列為候選 */
    private static final List<String> INTENT_ENTITIES = List.of(
        "Netflix", "Disney+", "HamiVideo", "MyVideo",
        "真實事件", "劇情解析", "結局", "彩蛋", "預告片", "刪減片段", "續集", "演員"
    );

    /** 太泛用、推薦出來沒有幫助的詞（多語系），一律不列入候選 */
    private static final Set<String> STOP_WORDS = Set.of(
        "電影", "恐怖", "恐怖電影", "驚悚", "影評", "劇情", "推薦", "線上看", "完整版",
        "解析", "心得", "預告", "片單", "免費", "維基百科", "wikipedia", "movie", "movies",
        "horror", "film", "review", "thriller", "the", "and", "with", "for", "from", "that", "this",
        "영화", "공포", "스릴러", "추천", "리뷰", "줄거리", "결말",
        "ホラー", "映画", "レビュー", "สยองขวัญ", "หนัง", "horor", "terror", "horreur"
    );

    /** 關鍵字權重表，借用其中 HORROR 類別的詞當候選 */
    private final KeywordList keywordList;

    /** 由 Spring 注入關鍵字權重表 */
    public RelativeKeywordExtractor(KeywordList keywordList) {
        this.keywordList = keywordList;
    }

    /**
     * 從排序後的搜尋結果萃取相關關鍵字。
     *
     * @param rankedTrees 已排序的搜尋結果
     * @param rawQuery    使用者原始查詢（其中的詞會被排除，並用第一個詞當組合字串的錨點）
     * @param limit       最多回傳幾個
     * @return 可直接拿去搜尋的字串清單；沒有結果時為空清單
     */
    public List<String> extract(List<WebTree> rankedTrees, String rawQuery, int limit) {
        if (rankedTrees == null || rankedTrees.isEmpty()) {
            return List.of();
        }

        // 1. 建立排除清單（停用字 + 使用者自己查的詞）
        Set<String> excludedTokens = buildExcludedSet(rawQuery);
        Map<String, Integer> frequencyMap = new HashMap<>();

        // 2. 只看前幾名主網頁，累加每個候選詞的分數
        int inspectLimit = Math.min(TOP_TREES_ANALYZED, rankedTrees.size());
        for (int i = 0; i < inspectLimit; i++) {
            WebPage page = rankedTrees.get(i).getRoot().getPage();
            accumulatePageKeywords(page, excludedTokens, frequencyMap);
        }

        // 3. 取分數最高的前 limit 個，4. 組成可以直接點擊搜尋的字串
        List<String> topEntities = rankTopEntities(frequencyMap, limit);
        return formatAsSearchQueries(topEntities, rawQuery);
    }

    /**
     * 建立排除清單：停用字 + 使用者查詢中以空白切開的每個詞（小寫），
     * 避免把使用者已經搜過的詞再推薦回去。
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
     * 從單一網頁累加候選詞分數到 freqMap，共四種來源：
     * <ol>
     *   <li>延伸意圖詞：每次出現 +2，最多算 4 次；</li>
     *   <li>KeywordList 的恐怖詞：標題每次 +3、內文每次 +1（內文最多 5 次）；</li>
     *   <li>書名號《片名》：每次 +3，含簡體獨有字的片名略過；</li>
     *   <li>引號「專有名詞」：每次 +2，含簡體獨有字的略過。</li>
     * </ol>
     *
     * @param page     要分析的網頁（優先用內文，沒有時用摘要）
     * @param excluded 排除清單
     * @param freqMap  候選詞 → 累計分數
     */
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

        // 3. 擷取內文出現的其他相關電影書名號《片名》（過濾簡體中文片名避免與繁體重複）
        Matcher matcher = BOOK_TITLE_PATTERN.matcher(combined);
        while (matcher.find()) {
            String movieTitle = matcher.group(1).trim();
            if (movieTitle.length() >= 1
                && !excluded.contains(movieTitle.toLowerCase())
                && !SIMPLIFIED_CHAR_PATTERN.matcher(movieTitle).find()) {
                freqMap.merge("《" + movieTitle + "》", TITLE_WEIGHT, Integer::sum);
            }
        }

        // 4. 動態擷取引號「專有名詞」（過濾簡體字詞）
        Matcher quoteMatcher = QUOTED_ENTITY_PATTERN.matcher(combined);
        while (quoteMatcher.find()) {
            String entity = quoteMatcher.group(1).trim();
            if (entity.length() >= 2
                && !excluded.contains(entity.toLowerCase())
                && !SIMPLIFIED_CHAR_PATTERN.matcher(entity).find()) {
                freqMap.merge(entity, 2, Integer::sum);
            }
        }
    }

    /**
     * 取累計分數 &ge; 2 的候選詞，依分數由高到低取前 limit 個。
     * 分數相同時的先後順序不固定（HashMap 沒有順序）。
     *
     * <p>排序用 Stream.sorted（內部是 TimSort，O(n log n)）。候選詞通常只有幾十個，
     * 全部排序後取前 limit 個即可，成本可以忽略。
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
     * 把候選詞組成可直接搜尋的字串：
     * <ul>
     *   <li>書名號片名：單獨成為查詢（例如「咒怨」），因為它本身就是完整的搜尋目標；</li>
     *   <li>其他詞：前面加上使用者查詢的第一個詞當錨點（例如查「髮廊」→「髮廊 Netflix」），
     *       保持與原查詢的關聯；若候選詞剛好等於錨點則不重複。</li>
     * </ul>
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