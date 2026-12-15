package com.example.horrorlens.controller;

import com.example.horrorlens.model.WebTree;
import com.example.horrorlens.service.AiReranker;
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
    private final AiReranker aiReranker;

    public SearchController(
        SearchEngine searchEngine,
        RelativeKeywordExtractor relativeKeywordExtractor,
        AiReranker aiReranker
    ) {
        this.searchEngine = searchEngine;
        this.relativeKeywordExtractor = relativeKeywordExtractor;
        this.aiReranker = aiReranker;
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
            model.addAttribute("aiStatusMessage", aiReranker.getLastStatusMessage());
            model.addAttribute("aiActive", aiReranker.isAiActive());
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
                if (results.size() >= 3) break;
            }
        }

        // 2. 串接真實公開網路自動補全，並過濾保留影視/恐怖/靈異關聯詞
        if (results.size() < 6) {
            List<String> webSuggestions = fetchPublicAutocomplete(clean);
            for (String sug : webSuggestions) {
                if (!sug.equalsIgnoreCase(clean) && isRelevantToCinemaOrHorror(sug)) {
                    results.add(sug);
                    if (results.size() >= 6) break;
                }
            }
        }

        // 3. 若外部自動補全連線受限或回傳不足 6 筆，以多維度自然檢索延伸補滿 6 筆（不假設它是片名或地點）
        if (results.size() < 6) {
            boolean isLatin = clean.matches("^[A-Za-z0-9\\s:'-]+$");
            List<String> naturalExtensions = isLatin
                ? List.of(
                    clean + " horror movie",
                    clean + " thriller film",
                    clean + " review",
                    clean + " explained",
                    clean + " streaming",
                    clean + " true story"
                )
                : List.of(
                    clean + " 恐怖電影",
                    clean + " 恐怖片推薦",
                    clean + " 靈異怪談",
                    clean + " 影評與解析",
                    clean + " 真實事件",
                    clean + " 電影"
                );
            for (String ext : naturalExtensions) {
                if (results.size() >= 6) break;
                results.add(ext);
            }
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