package com.example.horrorlens.controller;

import com.example.horrorlens.model.WebTree;
import com.example.horrorlens.service.SearchEngine;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

/**
 * 展示層控制器 (SearchController)：
 * 接收前端搜尋表單關鍵字，呼叫 SearchEngine 取得排名後的 WebTree 並渲染至首頁。
 */
@Controller
public class SearchController {

    private final SearchEngine searchEngine;

    public SearchController(SearchEngine searchEngine) {
        this.searchEngine = searchEngine;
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
            List<String> relativeKeywords = searchEngine.deriveRelativeKeywords(trees, trimmedQuery, 6);

            model.addAttribute("trees", trees);
            model.addAttribute("relativeKeywords", relativeKeywords);
            model.addAttribute("zhQuery", searchEngine.getExpandedZh(trimmedQuery));
            model.addAttribute("enQuery", searchEngine.getExpandedEn(trimmedQuery));
        }

        return "index";
    }
}