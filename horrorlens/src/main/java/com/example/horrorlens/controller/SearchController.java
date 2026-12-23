package com.example.horrorlens.controller;

import com.example.horrorlens.model.WebTree;
import com.example.horrorlens.service.AiReranker;
import com.example.horrorlens.service.EmojiInterpreter;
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
 *
 * <p>提供兩個端點：
 * <ul>
 *   <li>{@code GET /}：首頁與搜尋結果頁，以 Thymeleaf 樣板 templates/index.html 呈現；</li>
 *   <li>{@code GET /api/suggest}：搜尋框的自動補全，回傳 JSON 字串陣列。</li>
 * </ul>
 *
 * <p>記憶池與快取都存在記憶體中，重新啟動就會清空，也沒有數量上限（長時間執行會持續累積）。
 */
@Controller
public class SearchController {

    /** 從 Google 自動補全的 JSON 回應中擷取每個雙引號字串 */
    private static final Pattern SUGGEST_ITEM_PATTERN = Pattern.compile("\"([^\"]+)\"");
    /** 記憶池：有搜到結果的查詢與其相關關鍵字，優先用於自動補全（執行緒安全的 Set） */
    private final Set<String> learnedQueries = ConcurrentHashMap.newKeySet();
    /** 自動補全快取（key = 小寫輸入），同樣的輸入不重複呼叫外部服務 */
    private final Map<String, List<String>> suggestCache = new ConcurrentHashMap<>();
    /** 呼叫外部自動補全服務的 HTTP 用戶端 */
    private final RestTemplate restTemplate = new RestTemplate();

    /** 搜尋核心 */
    private final SearchEngine searchEngine;
    /** 相關關鍵字萃取 */
    private final RelativeKeywordExtractor relativeKeywordExtractor;
    /** AI 重新排序（這裡只用來讀取 AI 狀態給畫面顯示） */
    private final AiReranker aiReranker;

    /** 由 Spring 注入依賴的模組 */
    public SearchController(
        SearchEngine searchEngine,
        RelativeKeywordExtractor relativeKeywordExtractor,
        AiReranker aiReranker
    ) {
        this.searchEngine = searchEngine;
        this.relativeKeywordExtractor = relativeKeywordExtractor;
        this.aiReranker = aiReranker;
    }

    /**
     * 首頁與搜尋結果頁。
     *
     * <p>沒有 query 參數時只顯示首頁；有 query 時：
     * <ol>
     *   <li>偵測語言並執行搜尋；</li>
     *   <li>從結果萃取最多 8 個相關關鍵字；</li>
     *   <li>有結果時，把查詢與相關關鍵字加入自動補全記憶池；</li>
     *   <li>把結果、關鍵字、語言資訊與 AI 狀態放進 Model 給樣板使用。</li>
     * </ol>
     *
     * <p>放進 Model 的屬性：query、trees、relativeKeywords、detectedLangCode、detectedLangLabel、
     * nativeQuery（實際送出的主要搜尋字串）、aiStatusMessage、aiActive。
     *
     * @param query  使用者輸入的搜尋字串（可省略）
     * @param apiKey 使用者自訂的 Tavily 金鑰（可省略）。注意它是 GET 參數，會出現在網址與伺服器紀錄中
     * @param model  Spring MVC 的 Model
     * @return 樣板名稱 "index"
     */
    @GetMapping("/")
    public String index(
        @RequestParam(value = "query", required = false) String query,
        @RequestParam(value = "apiKey", required = false) String apiKey,
        Model model
    ) {
        model.addAttribute("query", query);

        // 有輸入查詢才搜尋；沒有的話只顯示首頁
        if (query != null && !query.trim().isEmpty()) {
            String trimmedQuery = query.trim();
            // 1. 偵測語言（只用來顯示在畫面上；search 內部會自己再分析一次）
            QueryExpander.DetectedQuery detected = searchEngine.analyzeQuery(trimmedQuery);
            // 2. 執行搜尋，3. 從結果萃取最多 8 個相關關鍵字
            List<WebTree> trees = searchEngine.search(trimmedQuery, apiKey);
            // 有 emoji 時用翻譯後的文字萃取，並把翻譯結果顯示在畫面上（沒有 emoji 時兩者相同，不顯示）
            String interpretedQuery = EmojiInterpreter.interpret(trimmedQuery);
            List<String> relativeKeywords = relativeKeywordExtractor.extract(trees, interpretedQuery, 8);
            if (!interpretedQuery.equals(trimmedQuery)) {
                model.addAttribute("emojiMeaning", interpretedQuery);
            }

            // 4. 有搜到東西才記進自動補全記憶池，避免把打錯字的查詢也推薦給別人
            if (!trees.isEmpty()) {
                learnedQueries.add(trimmedQuery);
                learnedQueries.addAll(relativeKeywords);
            }

            // 5. 把資料交給 Thymeleaf 樣板 index.html 顯示
            model.addAttribute("trees", trees);
            model.addAttribute("relativeKeywords", relativeKeywords);
            model.addAttribute("detectedLangCode", detected.langCode());
            model.addAttribute("detectedLangLabel", detected.langLabel());
            model.addAttribute("nativeQuery", detected.expandedQuery());
            model.addAttribute("aiStatusMessage", aiReranker.getLastStatusMessage());
            // 這次結果真的有 AI 評分才顯示為啟用；AI 沒回應而退回規則排序時顯示警示色
            model.addAttribute("aiActive", trees.stream().anyMatch(t -> t.getAiScore() != null));
        }

        return "index";
    }

    /**
     * 搜尋框自動補全，最多回傳 6 筆建議，依序從三個來源補滿：
     * <ol>
     *   <li>記憶池中包含輸入字串的查詢（最多 3 筆）；</li>
     *   <li>Google 公開自動補全，只保留與影視、恐怖相關的建議；</li>
     *   <li>仍不足 6 筆時，用「輸入 + 恐怖電影 / 影評 / 真實事件…」等固定延伸詞補滿。</li>
     * </ol>
     * 結果會快取；注意之後記憶池新增的詞不會反映在已快取的輸入上。
     *
     * @param q 使用者目前輸入的文字
     * @return 建議清單（JSON 陣列）；輸入為空時回傳空陣列
     */
    @GetMapping("/api/suggest")
    @ResponseBody
    public List<String> suggest(@RequestParam(value = "q", defaultValue = "") String q) {
        String clean = EmojiInterpreter.interpret(q).trim();
        if (clean.isEmpty()) {
            return List.of();
        }

        // 同樣的輸入直接回傳上次的建議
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

        // LinkedHashSet 已去除重複並保留加入順序，最多取 6 筆存入快取
        List<String> finalList = new ArrayList<>(results).subList(0, Math.min(results.size(), 6));
        suggestCache.put(cacheKey, finalList);
        return finalList;
    }

    /**
     * 呼叫公開自動補全端點取得真實使用者搜尋趨勢，完全免除寫死字典。
     *
     * <p>使用 Google 的 suggestqueries 端點（firefox 格式、繁中），回應形如
     * {@code ["輸入", ["建議1", "建議2", ...]]}；程式從第二個 '[' 之後用正規表示式擷取各個字串，最多 6 筆。
     * 這是非官方端點，格式或可用性可能隨時改變；這裡的 RestTemplate 也沒有設定逾時。
     *
     * @param query 使用者輸入
     * @return 建議清單；連線失敗時回傳空清單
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
     * 過濾純生活消費詞（如訂房、優惠、交通），保留影視、串流、靈異與劇情相關詞。
     * 先檢查黑名單（命中即排除），再檢查白名單（必須含至少一個影視或恐怖相關詞）。
     *
     * @param suggestion 一筆自動補全建議
     * @return 與影視或恐怖相關時回傳 true
     */
    private boolean isRelevantToCinemaOrHorror(String suggestion) {
        String lower = suggestion.toLowerCase();
        if (lower.matches(".*(訂房|優惠|住宿|門票|營業時間|天氣|交通|股價|價格|ptt美食).*")) {
            return false;
        }
        return lower.matches(".*(電影|恐怖|驚悚|鬼|靈異|怪談|線上看|影評|劇情|結局|預告|演員|導演|netflix|disney|hami|movie|horror|review).*");
    }
}