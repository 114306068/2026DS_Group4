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
 * 依指定語言 (zh / en) 送出查詢並解析前 N 筆結果的標題、網址與摘要。
 * 底層串接 Tavily Search API，確保雲端環境穩定取得搜尋結果不被阻擋。
 */
@Service
public class TavilyQuery {

    @Value("${tavily.enabled:false}")
    private boolean tavilyEnabled;

    @Value("${tavily.apiKey:}")
    private String apiKey;

    private final RestTemplate restTemplate = new RestTemplate();

    public List<WebPage> query(String searchQuery, int maxResults) {
        return query(searchQuery, maxResults, null);
    }

    public List<WebPage> query(String searchQuery, int maxResults, String customApiKey) {
        List<WebPage> pages = new ArrayList<>();
        // 優先使用使用者自訂的 API Key，若未提供則退回使用伺服器環境變數預設金鑰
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

                        if (!resultUrl.isEmpty() && !isBlockedDomain(resultUrl)) {
                            pages.add(new WebPage(resultUrl, title, snippet));
                        }
                    }
                }
            }
        } catch (Exception e) {
            System.err.println("[GoogleQuery] 搜尋發生錯誤 (" + searchQuery + "): " + e.getMessage());
        }

        return pages;
    }

    /**
     * 排除純影片串流或無法解析文字的社群登入頁，提升爬蟲有效率
     */
    private boolean isBlockedDomain(String url) {
        String lower = url.toLowerCase();
        return lower.endsWith(".pdf") || lower.endsWith(".jpg") || lower.endsWith(".png")
            || lower.contains("instagram.com") || lower.contains("tiktok.com");
    }
}