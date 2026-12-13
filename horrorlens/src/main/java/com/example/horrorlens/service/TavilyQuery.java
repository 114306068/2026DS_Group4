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
 * 串接 Tavily Search API，並啟用 include_raw_content 取得主網頁真實完整內文與內部超連結，
 * 徹底避開雲端機房 IP 遭 Cloudflare/WAF 封鎖導致抓不到主網頁內部子連結的問題。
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
            body.put("include_raw_content", "markdown");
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
                        String rawContent = map.get("raw_content") != null ? map.get("raw_content").toString() : "";

                        if (!resultUrl.isEmpty() && !isBinaryAsset(resultUrl)) {
                            WebPage page = new WebPage(resultUrl, title, snippet);
                            if (!rawContent.isEmpty()) {
                                page.setContent(rawContent);
                            }
                            pages.add(page);
                        }
                    }
                }
            }
        } catch (Exception e) {
            System.err.println("[TavilyQuery] 搜尋發生錯誤 (" + searchQuery + "): " + e.getMessage());
        }

        return pages;
    }

    private boolean isBinaryAsset(String url) {
        String lower = url.toLowerCase();
        return lower.endsWith(".pdf") || lower.endsWith(".jpg") || lower.endsWith(".png") || lower.endsWith(".gif");
    }
}