package com.example.horrorlens.controller;

import com.example.horrorlens.model.WebTree;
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
import java.util.Set;

/**
 * 展示層控制器 (SearchController)：
 * 協調 SearchEngine 與 RelativeKeywordExtractor，並提供即時預測查詢 API。
 */
@Controller
public class SearchController {

    private static final List<String> BASE_SUGGESTIONS = List.of(
        "咒 台灣 民俗 邪教", "咒 大黑佛母 劇情解析", "咒 柯孟融 偽紀錄片",
        "韓國 喪屍 屍速列車", "韓國 薩滿 破墓 風水", "厲陰宅 溫子仁 驅魔",
        "仲夏魘 邪教 心理恐怖", "宿怨 A24 家族詛咒", "返校 台灣 民俗靈異",
        "鬼店 史蒂芬金 經典恐怖", "七夜怪談 貞子 都市怪談", "逃出絕命鎮 心理驚悚"
    );

    private final SearchEngine searchEngine;
    private final RelativeKeywordExtractor relativeKeywordExtractor;

    public SearchController(SearchEngine searchEngine, RelativeKeywordExtractor relativeKeywordExtractor) {
        this.searchEngine = searchEngine;
        this.relativeKeywordExtractor = relativeKeywordExtractor;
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
            List<WebTree> trees = searchEngine.search(trimmedQuery, apiKey);
            List<String> relativeKeywords = relativeKeywordExtractor.extract(trees, trimmedQuery, 8);

            model.addAttribute("trees", trees);
            model.addAttribute("relativeKeywords", relativeKeywords);
            model.addAttribute("detectedLangCode", searchEngine.getDetectedLangCode(trimmedQuery));
            model.addAttribute("detectedLangLabel", searchEngine.getDetectedLangLabel(trimmedQuery));
            model.addAttribute("nativeQuery", searchEngine.getExpandedNative(trimmedQuery));
        }

        return "index";
    }

    /**
     * 即時預測查詢端點 (Autocomplete API)：
     * 結合跨語系擴充規則與熱門恐怖片詞庫，回傳給前端搜尋框下拉選單。
     */
    @GetMapping("/api/suggest")
    @ResponseBody
    public List<String> suggest(@RequestParam(value = "q", defaultValue = "") String q) {
        String clean = q.trim();
        if (clean.isEmpty()) {
            return List.of();
        }

        String lower = clean.toLowerCase();
        Set<String> results = new LinkedHashSet<>();

        for (String item : BASE_SUGGESTIONS) {
            if (item.toLowerCase().contains(lower) && !item.equalsIgnoreCase(clean)) {
                results.add(item);
            }
        }

        results.add(clean + " 恐怖電影推薦");
        results.add(clean + " 影評與劇情解析");
        results.add(clean + " 邪教 民俗");
        results.add(clean + " 真實事件改編");

        return new ArrayList<>(results).subList(0, Math.min(results.size(), 6));
    }
}