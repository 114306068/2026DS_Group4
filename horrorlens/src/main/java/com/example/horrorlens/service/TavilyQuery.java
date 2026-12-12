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
 * 串接 Tavily Search API，保留 YouTube、Instagram、Threads、TikTok 等影音與社群平台結果，
 * 僅排除純圖片/PDF 二進位檔案。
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
     * 僅排除純圖片與 PDF 檔案；完整保留 YouTube、Instagram、Threads、TikTok 等社群與影音連結
     */
    private boolean isBinaryAsset(String url) {
        String lower = url.toLowerCase();
        return lower.endsWith(".pdf") || lower.endsWith(".jpg") || lower.endsWith(".png") || lower.endsWith(".gif");
    }
}