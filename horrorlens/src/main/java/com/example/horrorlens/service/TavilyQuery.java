package com.example.horrorlens.service;

import com.example.horrorlens.model.WebPage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 搜尋結果取得模組 (TavilyQuery)：
 * 呼叫 Tavily 搜尋 API ({@code POST https://api.tavily.com/search}) 取回網頁清單，
 * 轉成 {@link WebPage}（網址、標題、摘要）。
 *
 * <p>採用 basic 搜尋深度，速度快、費用低，只回傳摘要不回傳完整內文；
 * 完整內文由 SearchEngine 另外用 Jsoup 抓取。
 *
 * <p>設定值（application.properties）：
 * <ul>
 *   <li>{@code tavily.enabled}：是否啟用，預設 false；</li>
 *   <li>{@code tavily.apiKey}：預設 API Key。</li>
 * </ul>
 * 使用者在網頁上自行輸入的 API Key（customApiKey）優先於設定檔，且即使 tavily.enabled=false 也會使用。
 *
 * <p>任何錯誤（網路、金鑰無效、額度用完）都只會印出錯誤訊息並回傳空清單，不會丟出例外。
 * 注意：這裡的 RestTemplate 沒有設定逾時，Tavily 回應很慢時會一直等待。
 */
@Service
public class TavilyQuery {

    /** 是否啟用 Tavily（設定檔 tavily.enabled） */
    @Value("${tavily.enabled:false}")
    private boolean tavilyEnabled;

    /** 預設 API Key（設定檔 tavily.apiKey） */
    @Value("${tavily.apiKey:}")
    private String apiKey;

    /** HTTP 用戶端（RestTemplate 本身是執行緒安全的，可共用） */
    private final RestTemplate restTemplate = new RestTemplate();

    /**
     * 使用設定檔中的預設 API Key 搜尋。
     *
     * @param searchQuery 搜尋字串
     * @param maxResults  最多回傳幾筆
     * @return 搜尋到的網頁；失敗時為空清單
     */
    public List<WebPage> query(String searchQuery, int maxResults) {
        return query(searchQuery, maxResults, null);
    }

    /**
     * 搜尋並回傳網頁清單。
     *
     * <p>以下情況直接回傳空清單、不發出請求：
     * <ul>
     *   <li>未啟用 Tavily 且沒有使用者自訂金鑰；</li>
     *   <li>找不到任何可用金鑰；</li>
     *   <li>搜尋字串為空。</li>
     * </ul>
     * 網址為 PDF 或圖片的結果會被略過；沒有標題的結果標題設為「未命名網頁」。
     *
     * @param searchQuery  搜尋字串（可包含 site: 等 Tavily 支援的語法）
     * @param maxResults   最多回傳幾筆
     * @param customApiKey 使用者自訂金鑰；null 或空白時改用設定檔金鑰
     * @return 搜尋到的網頁；失敗時為空清單
     */
    public List<WebPage> query(String searchQuery, int maxResults, String customApiKey) {
        List<WebPage> pages = new ArrayList<>();
        String effectiveKey = (customApiKey != null && !customApiKey.trim().isEmpty())
            ? customApiKey.trim()
            : (apiKey != null ? apiKey.trim() : "");

        boolean hasValidKey = !effectiveKey.isEmpty();
        if ((!tavilyEnabled && (customApiKey == null || customApiKey.trim().isEmpty()))
            || !hasValidKey || searchQuery == null || searchQuery.isEmpty()) {
            return pages;
        }

        try {
            String url = "https://api.tavily.com/search";

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.setBearerAuth(effectiveKey);

            Map<String, Object> body = new HashMap<>();
            body.put("query", searchQuery);
            body.put("search_depth", "basic");
            body.put("max_results", maxResults);

            HttpEntity<Map<String, Object>> request = new HttpEntity<>(body, headers);
            ResponseEntity<Map<String, Object>> response = restTemplate.exchange(
                url,
                HttpMethod.POST,
                request,
                new ParameterizedTypeReference<Map<String, Object>>() {}
            );

            Map<String, Object> responseBody = response.getBody();
            if (responseBody != null && responseBody.get("results") instanceof List<?> results) {
                for (Object item : results) {
                    if (item instanceof Map<?, ?> map) {
                        String resultUrl = map.get("url") != null ? map.get("url").toString() : "";
                        String title = map.get("title") != null ? map.get("title").toString() : "未命名網頁";
                        String snippet = map.get("content") != null ? map.get("content").toString() : "";

                        if (!resultUrl.isEmpty() && !isBinaryAsset(resultUrl)) {
                            pages.add(new WebPage(resultUrl, title, snippet));
                        }
                    }
                }
            }
        } catch (Exception e) {
            System.err.println("[TavilyQuery] 搜尋發生錯誤 (" + searchQuery + "): " + e.getMessage());
        }

        return pages;
    }

    /**
     * 判斷網址是否為 PDF 或圖片檔（這類檔案無法當成網頁解析計分）。
     * 只檢查網址結尾，帶有查詢參數的網址（如 a.pdf?x=1）不會被判定。
     */
    private boolean isBinaryAsset(String url) {
        String lower = url.toLowerCase();
        return lower.endsWith(".pdf") || lower.endsWith(".jpg") || lower.endsWith(".png") || lower.endsWith(".gif");
    }
}