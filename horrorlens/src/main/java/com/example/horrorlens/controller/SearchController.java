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
import org.springframework.web.client.RestTemplate;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 展示層控制器 (SearchController)：
 * 捨棄寫死詞庫！直接串接真實網路搜尋建議 (Autocomplete API) 並融合恐怖電影領域語境，
 * 同時具備查詢結果記憶池，無論輸入任何冷門地點、題材或新片名皆能動態產生精準建議。
 */
@Controller
public class SearchController {

    private static final Pattern SUGGEST_ITEM_PATTERN = Pattern.compile("\"([^\"]+)\"");
    private final Set<String> learnedQueries = ConcurrentHashMap.newKeySet();
    private final Map<String, List<String>> suggestCache = new ConcurrentHashMap<>();
    private final RestTemplate restTemplate = new RestTemplate();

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

        String cacheKey = clean.toLowerCase();
        if (suggestCache.containsKey(cacheKey)) {
            return suggestCache.get(cacheKey);
        }

        Set<String> results = new LinkedHashSet<>();

        // 1. 優先從真實搜尋過的歷史記憶池提取高關聯詞
        for (String item : learnedQueries) {
            if (item.toLowerCase().contains(cacheKey) && !item.equalsIgnoreCase(clean)) {
                results.add(item);
            }
        }

        // 2. 向公開搜尋自動補全 API 取得「全網真實長尾搜尋詞」（帶入恐怖電影領域語境 + 原詞雙軌探測）
        List<String> domainLiveSuggestions = fetchPublicAutocomplete(clean + " 恐怖");
        List<String> rawLiveSuggestions = fetchPublicAutocomplete(clean);

        for (String s : domainLiveSuggestions) {
            if (!s.equalsIgnoreCase(clean)) results.add(s);
        }

        // 3. 從真實網路補全結果中，篩選出與影視/娛樂/靈異相關的自然長尾詞（自動排除訂房、旅遊、價格等生活詞）
        for (String s : rawLiveSuggestions) {
            if (s.equalsIgnoreCase(clean)) continue;
            if (isRelevantToCinemaOrHorror(s)) {
                results.add(s);
            }
        }

        // 4. 若網路補全回傳不足，僅補上最通用的領域探索後綴（不假設它是片名或地點）
        if (results.size() < 4) {
            boolean isLatin = clean.matches("^[A-Za-z0-9\\s:'-]+$");
            results.add(isLatin ? clean + " horror movie" : clean + " 恐怖電影");
            results.add(isLatin ? clean + " review" : clean + " 影評與解析");
        }

        List<String> finalList = new ArrayList<>(results).subList(0, Math.min(results.size(), 6));
        suggestCache.put(cacheKey, finalList);
        return finalList;
    }

    /**
     * 呼叫公開自動補全端點取得真實使用者搜尋趨勢，完全免除寫死字典
     */
    private List<String> fetchPublicAutocomplete(String query) {
        List<String> list = new ArrayList<>();
        try {
            String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8);
            String url = "https://suggestqueries.google.com/complete/search?client=firefox&hl=zh-TW&q=" + encoded;
            String rawJson = restTemplate.getForObject(url, String.class);
            if (rawJson != null && rawJson.contains("[")) {
                int secondBracket = rawJson.indexOf('[', rawJson.indexOf('[') + 1);
                if (secondBracket != -1) {
                    String arrayPart = rawJson.substring(secondBracket);
                    Matcher m = SUGGEST_ITEM_PATTERN.matcher(arrayPart);
                    while (m.find() && list.size() < 6) {
                        String candidate = m.group(1).trim();
                        if (!candidate.isEmpty()) {
                            list.add(candidate);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            // 若外部端點連線受限，靜默退回本地動態記憶池，不影響正常使用
        }
        return list;
    }

    /**
     * 過濾純生活消費詞（如訂房、優惠、交通），保留影視、串流、靈異與劇情相關詞
     */
    private boolean isRelevantToCinemaOrHorror(String suggestion) {
        String lower = suggestion.toLowerCase();
        if (lower.matches(".*(訂房|優惠|住宿|門票|營業時間|天氣|交通|股價|價格|ptt美食).*")) {
            return false;
        }
        return lower.matches(".*(電影|恐怖|驚悚|鬼|靈異|怪談|線上看|影評|劇情|結局|預告|演員|導演|netflix|disney|hami|movie|horror|review).*");
    }
}