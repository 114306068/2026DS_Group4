package com.example.horrorlens.controller;

import com.example.horrorlens.model.WebTree;
import com.example.horrorlens.service.QueryExpander;
import com.example.horrorlens.service.RelativeKeywordExtractor;
import com.example.horrorlens.service.SearchEngine;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 展示層控制器 (SearchController)：
 * 具備「動態查詢記憶池」與「通用多語系意圖自動補全」，無論輸入任何已知或未知片名都能動態預測。
 */
@Controller
public class SearchController {

    private static final List<String> SEED_SUGGESTIONS = List.of(
        "咒 台灣 民俗 邪教", "破墓 韓國 薩滿 風水", "屍速列車 韓國 喪屍",
        "厲陰宅 溫子仁 真實事件", "仲夏魘 邪教 心理恐怖", "返校 台灣 民俗靈異",
        "鬼店 史蒂芬金 經典恐怖", "七夜怪談 貞子 都市怪談", "逃出絕命鎮 心理驚悚"
    );

    // 動態學習快取：自動記住每次搜尋從真實網頁萃取出的關聯長尾詞
    private final Set<String> learnedQueries = ConcurrentHashMap.newKeySet();

    // 通用後綴補全對照表（支援打一半的字詞自動補全）
    private static final Map<String, List<String>> PARTIAL_SUFFIX_COMPLETIONS = Map.of(
        "線上", List.of("線上看正版串流", "線上看 Netflix", "線上看 HamiVideo"),
        "哪裡", List.of("哪裡可以看", "哪裡看正版串流"),
        "劇情", List.of("劇情解析與結局", "劇情簡介與無雷影評"),
        "結局", List.of("結局解析與彩蛋", "結局完整說明"),
        "影評", List.of("影評與推薦指數", "無雷影評解析"),
        "介紹", List.of("電影介紹與演員陣容", "劇情簡介與評價"),
        "真實", List.of("真實事件原型", "真實故事改編"),
        "預告", List.of("官方預告片", "預告與上映情報")
    );

    private final SearchEngine searchEngine;
    private final RelativeKeywordExtractor relativeKeywordExtractor;

    public SearchController(SearchEngine searchEngine, RelativeKeywordExtractor relativeKeywordExtractor) {
        this.searchEngine = searchEngine;
        this.relativeKeywordExtractor = relativeKeywordExtractor;
        this.learnedQueries.addAll(SEED_SUGGESTIONS);
    }

    @GetMapping("/")
    public String index(
        @RequestParam(value = "query", required = false) String query,
        @RequestParam(value = "apiKey", required = false) String apiKey,
        Model model
    ) {
        model.addAttribute("query", query);

        if (query != null && !query.trim().isEmpty()) {
            String trimmedQuery = query.trim();
            QueryExpander.DetectedQuery detected = searchEngine.analyzeQuery(trimmedQuery);
            List<WebTree> trees = searchEngine.search(trimmedQuery, apiKey);
            List<String> relativeKeywords = relativeKeywordExtractor.extract(trees, trimmedQuery, 8);

            // 將本次真實搜尋與萃取出的高關聯長尾詞自動加入預測記憶池
            if (!trees.isEmpty()) {
                learnedQueries.add(trimmedQuery);
                learnedQueries.addAll(relativeKeywords);
            }

            model.addAttribute("trees", trees);
            model.addAttribute("relativeKeywords", relativeKeywords);
            model.addAttribute("detectedLangCode", detected.langCode());
            model.addAttribute("detectedLangLabel", detected.langLabel());
            model.addAttribute("nativeQuery", detected.expandedQuery());
        }

        return "index";
    }

    @GetMapping("/api/suggest")
    @ResponseBody
    public List<String> suggest(@RequestParam(value = "q", defaultValue = "") String q) {
        String clean = q.trim();
        if (clean.isEmpty()) {
            return List.of();
        }

        String lower = clean.toLowerCase();
        Set<String> results = new LinkedHashSet<>();

        // 1. 優先從「歷史與真實網頁學習庫」中匹配包含輸入詞的真實長尾詞
        for (String item : learnedQueries) {
            if (item.toLowerCase().contains(lower) && !item.equalsIgnoreCase(clean)) {
                results.add(item);
            }
        }

        // 2. 偵測是否為純拉丁/英文輸入（針對任何未知英文片名動態產生英文長尾建議）
        boolean isLatinQuery = clean.matches("^[A-Za-z0-9\\s:'-]+$");
        if (isLatinQuery) {
            String base = clean.replaceAll("(?i)(watch|streaming|review|explained|ending|plot|horror|movie)", "").trim();
            if (base.isEmpty()) base = clean;
            results.add(base + " streaming");
            results.add(base + " ending explained");
            results.add(base + " review");
            results.add(base + " horror movie");
            return new ArrayList<>(results).subList(0, Math.min(results.size(), 6));
        }

        // 3. 針對任何中文片名/複合詞，檢查是否打到一半的意圖後綴（例如「破墓 線上」->「破墓 線上看正版串流」）
        String[] parts = clean.split("\\s+");
        if (parts.length >= 2) {
            String coreSubject = parts[0];
            String lastToken = parts[parts.length - 1];
            for (Map.Entry<String, List<String>> entry : PARTIAL_SUFFIX_COMPLETIONS.entrySet()) {
                if (lastToken.startsWith(entry.getKey()) || entry.getKey().startsWith(lastToken)) {
                    for (String completedSuffix : entry.getValue()) {
                        results.add(coreSubject + " " + completedSuffix);
                    }
                }
            }
        }

        // 4. 通用片名探索擴充（無論輸入任何未知電影名稱，皆提供多維度探索方向）
        String coreTitle = clean.replaceAll("(?i)(線上看|哪裡看|串流|介紹|劇情|影評|解析|結局|真實|預告|恐怖電影|恐怖片)", "").trim();
        if (coreTitle.isEmpty()) coreTitle = clean;

        results.add(coreTitle + " 線上看正版串流");
        results.add(coreTitle + " 劇情解析與結局");
        results.add(coreTitle + " 影評與推薦指數");
        results.add(coreTitle + " 相似恐怖電影推薦");

        return new ArrayList<>(results).subList(0, Math.min(results.size(), 6));
    }
}