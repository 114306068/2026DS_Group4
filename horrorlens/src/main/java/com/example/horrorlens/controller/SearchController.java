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
import java.util.Set;

/**
 * 展示層控制器 (SearchController)：
 * 協調 SearchEngine 與 RelativeKeywordExtractor，並將 Lingua 語系辨識結果傳遞至前端展示。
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
            QueryExpander.DetectedQuery detected = searchEngine.analyzeQuery(trimmedQuery);
            List<WebTree> trees = searchEngine.search(trimmedQuery, apiKey);
            List<String> relativeKeywords = relativeKeywordExtractor.extract(trees, trimmedQuery, 8);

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