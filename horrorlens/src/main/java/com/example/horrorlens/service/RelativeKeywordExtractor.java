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
- Stage 4 獨立模組 (RelativeKeywordExtractor)：
- 無需事先寫死電影字典！自動從高分網頁標題與內文中動態萃取：
- 1. 書名號《片名》與引號「專有名詞」（過濾簡體中文雜訊，統一繁體呈現）
- 2. 網頁內文高頻出現的觀眾延伸意圖（串流平台、真實事件、結局、續集等）
- 3. 領域關鍵字庫高頻實體
 *
- <p>產出結果顯示在畫面上的「相關關鍵字」區，使用者點擊即可再搜尋；
- SearchController 也會把它們記進自動補全的記憶池。
 *
- <p>流程：只分析排序後前 {@value #TOP_TREES_ANALYZED} 名的主網頁 →
- 依四種來源累加每個候選詞的分數 → 取分數 &ge; 2 的前 N 名 → 組成可直接搜尋的字串。
- 使用者查詢本身的詞與泛用停用字會被排除。
 */
// @Service 標記這是一個業務邏輯服務元件，由 Spring Boot 管理並提供給 SearchController 呼叫
@Service
public class RelativeKeywordExtractor {

    /** 只分析前幾名的網頁（排名越後越可能離題） */
    private static final int TOP_TREES_ANALYZED = 5;
    /** 出現在標題的權重 */
    private static final int TITLE_WEIGHT = 3;
    /** 出現在內文的權重 */
    private static final int BODY_WEIGHT = 1;
    /** 書名號片名，例如《咒怨》，內容 1–12 字 */
    // 正規表示式：([^》]{1,12}) 代表「抓取左書名號《之後、右書名號》之前」的 1 到 12 個字元（括號用來把片名抓出來）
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
- 從排序後的搜尋結果萃取相關關鍵字。
     *
- @param rankedTrees 已排序的搜尋結果
- @param rawQuery    使用者原始查詢（其中的詞會被排除，並用第一個詞當組合字串的錨點）
- @param limit       最多回傳幾個
- @return 可直接拿去搜尋的字串清單；沒有結果時為空清單
     */
    // =========================================================================
    // 主流程入口：從前幾名高分搜尋結果中，提煉出可供使用者點擊的相關推薦標籤
    // =========================================================================
    public List<String> extract(List<WebTree> rankedTrees, String rawQuery, int limit) {
        if (rankedTrees == null || rankedTrees.isEmpty()) {
            return List.of();
        }

<<<<<<< HEAD
        // 1. 準備「黑名單集合」，把通用停用字跟使用者剛剛打過的字排除掉
=======
        // 1. 建立排除清單（停用字 + 使用者自己查的詞）
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
        Set<String> excludedTokens = buildExcludedSet(rawQuery);
        // 2. 準備「候選詞計分板」：Key 是候選詞，Value 是累計的熱度分數
        Map<String, Integer> frequencyMap = new HashMap<>();

<<<<<<< HEAD
        // 3. 只挑排名前 5 名的主網頁來分析（確保資料來源精準，不被後排雜訊干擾）
=======
        // 2. 只看前幾名主網頁，累加每個候選詞的分數
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
        int inspectLimit = Math.min(TOP_TREES_ANALYZED, rankedTrees.size());
        for (int i = 0; i < inspectLimit; i++) {
            WebPage page = rankedTrees.get(i).getRoot().getPage();
            accumulatePageKeywords(page, excludedTokens, frequencyMap);
        }

<<<<<<< HEAD
        // 4. 依分數高低選出前 limit 名（例如前 8 名），並組裝成完整的搜尋建議詞
=======
        // 3. 取分數最高的前 limit 個，4. 組成可以直接點擊搜尋的字串
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
        List<String> topEntities = rankTopEntities(frequencyMap, limit);
        return formatAsSearchQueries(topEntities, rawQuery);
    }

    /**
- 建立排除清單：停用字 + 使用者查詢中以空白切開的每個詞（小寫），
- 避免把使用者已經搜過的詞再推薦回去。
     */
    private Set<String> buildExcludedSet(String rawQuery) {
        // 先複製一份通用停用字庫
        Set<String> excluded = new HashSet<>(STOP_WORDS);
        if (rawQuery != null) {
            // 把使用者輸入的書名號去掉並依空白切開，全部轉小寫放進排除清單（例如剛搜過「咒」，就不要再推薦「咒」）
            for (String token : rawQuery.replaceAll("[《》]", " ").trim().split("\\s+")) {
                if (!token.isEmpty()) {
                    excluded.add(token.toLowerCase());
                }
            }
        }
        return excluded;
    }

    /**
- 從單一網頁累加候選詞分數到 freqMap，共四種來源：
- <ol>
-   <li>延伸意圖詞：每次出現 +2，最多算 4 次；</li>
-   <li>KeywordList 的恐怖詞：標題每次 +3、內文每次 +1（內文最多 5 次）；</li>
-   <li>書名號《片名》：每次 +3，含簡體獨有字的片名略過；</li>
-   <li>引號「專有名詞」：每次 +2，含簡體獨有字的略過。</li>
- </ol>
     *
- @param page     要分析的網頁（優先用內文，沒有時用摘要）
- @param excluded 排除清單
- @param freqMap  候選詞 → 累計分數
     */
    // =========================================================================
    // 核心萃取邏輯：從單一網頁中透過 4 種管道挖掘潛在相關關鍵字並計分
    // =========================================================================
    private void accumulatePageKeywords(WebPage page, Set<String> excluded, Map<String, Integer> freqMap) {
        String title = page.getTitle() != null ? page.getTitle() : "";
        // 優先分析爬蟲抓到的完整內文（content）；若該網站防爬蟲抓不到內文，則退而求其次用摘要（snippet）
        String body = (page.getContent() != null && !page.getContent().isEmpty())
            ? page.getContent()
            : (page.getSnippet() != null ? page.getSnippet() : "");
        String combined = title + " " + body;

        // 1. 統計網頁實際提及的觀眾高頻延伸意圖（例如 Netflix、真實事件、結局、預告片）
        for (String intentTerm : INTENT_ENTITIES) {
            if (excluded.contains(intentTerm.toLowerCase())) continue;
            int count = page.countKeyword(combined, intentTerm);
            if (count > 0) {
                // freqMap.merge 是 Java 8+ 累加技巧：若 Map 裡還沒有這個詞就直接放進去；若已經有，就把新舊分數相加（Integer::sum）
                freqMap.merge(intentTerm, Math.min(count, 4) * 2, Integer::sum);
            }
        }

        // 2. 統計領域關鍵字庫高頻實體
        for (Keyword kw : keywordList.getKeywords()) {
            // 只挑 HORROR 分類的詞彙（如「驅魔」、「偽紀錄片」或「溫子仁」），且長度至少 2 個字
            if (kw.getCategory() != Keyword.Category.HORROR) continue;
            String term = kw.getName();
            if (term.length() < 2 || excluded.contains(term.toLowerCase())) continue;

            // 標題命中算 3 分、內文命中算 1 分（內文最多採計 5 次）
            int score = page.countKeyword(title, term) * TITLE_WEIGHT
                      + Math.min(page.countKeyword(body, term), 5) * BODY_WEIGHT;
            if (score > 0) {
                freqMap.merge(term, score, Integer::sum);
            }
        }

        // 3. 擷取內文出現的其他相關電影書名號《片名》（過濾簡體中文片名避免與繁體重複）
        Matcher matcher = BOOK_TITLE_PATTERN.matcher(combined);
        while (matcher.find()) {
            // matcher.group(1) 會取出正規表示式第一個括號 (...) 裡抓到的純片名文字
            String movieTitle = matcher.group(1).trim();
            if (movieTitle.length() >= 1
                && !excluded.contains(movieTitle.toLowerCase())
                && !SIMPLIFIED_CHAR_PATTERN.matcher(movieTitle).find()) {
                // 刻意保留「《》」符號存進 Map，讓最後一步 formatAsSearchQueries 能認出「這是一部獨立電影片名」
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
<<<<<<< HEAD
- 取累計分數 &ge; 2 的候選詞，依分數由高到低取前 limit 個。
- 分數相同時的先後順序不固定（HashMap 沒有順序）。
=======
     * 取累計分數 &ge; 2 的候選詞，依分數由高到低取前 limit 個。
     * 分數相同時的先後順序不固定（HashMap 沒有順序）。
     *
     * <p>排序用 Stream.sorted（內部是 TimSort，O(n log n)）。候選詞通常只有幾十個，
     * 全部排序後取前 limit 個即可，成本可以忽略。
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
     */
    // 使用 Java Stream 管線進行過濾與排序：只保留至少 2 分的詞，由高到低取前 N 名
    private List<String> rankTopEntities(Map<String, Integer> freqMap, int limit) {
        return freqMap.entrySet().stream()
            .filter(entry -> entry.getValue() >= 2)
            // Integer.compare(b, a) 把 b 放前面代表「降冪排序」（分數高的排前面）
            .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
            .limit(limit)
            .map(Map.Entry::getKey)
            .toList();
    }

    /**
- 把候選詞組成可直接搜尋的字串：
- <ul>
-   <li>書名號片名：單獨成為查詢（例如「咒怨」），因為它本身就是完整的搜尋目標；</li>
-   <li>其他詞：前面加上使用者查詢的第一個詞當錨點（例如查「髮廊」→「髮廊 Netflix」），
-       保持與原查詢的關聯；若候選詞剛好等於錨點則不重複。</li>
- </ul>
     */
    // =========================================================================
    // 查詢詞組裝器：根據候選詞的性質，決定要「單獨推薦」還是「接在原本搜尋詞後面」
    // =========================================================================
    private List<String> formatAsSearchQueries(List<String> entities, String rawQuery) {
        // 取出使用者原始搜尋的第一個字詞當作「錨點 (anchor)」（例如搜「咒 影評」，錨點就是「咒」）
        String anchor = (rawQuery != null && !rawQuery.isBlank())
            ? rawQuery.replaceAll("[《》]", " ").trim().split("\\s+")[0]
            : "";

        List<String> queries = new ArrayList<>();
        for (String entity : entities) {
            // 檢查這個候選詞是不是在前面刻意標記的《片名》
            boolean isBookTitle = entity.startsWith("《");
            // 去掉書名號，還原乾淨文字
            String cleanEntity = entity.replaceAll("[《》]", "").trim();
            // 如果不是獨立電影《片名》（例如它是 "Netflix" 或 "真實事件"），就幫它接在錨點後面變成「咒 Netflix」；
            // 如果它是另一部獨立電影《薩滿》，就直接推薦「薩滿」讓使用者跳轉探索相關電影
            if (!anchor.isEmpty() && !isBookTitle && !cleanEntity.equalsIgnoreCase(anchor)) {
                queries.add(anchor + " " + cleanEntity);
            } else {
                queries.add(cleanEntity);
            }
        }
        return queries;
    }
}