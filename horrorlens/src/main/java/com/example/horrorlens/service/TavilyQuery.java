package com.example.horrorlens.service;

import com.example.horrorlens.model.WebPage;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Tavily Search API 檢索服務 (TavilyQuery)：
 * 完整保留 Tavily 回傳的原生語意相關度分數 (score)，
 * 避免高相關報導因標題使用外文片名（如《The Golden Fork》）而被純字面計分埋沒。
 */
@Service
public class TavilyQuery {

    private static final String TAVILY_SEARCH_ENDPOINT = "https://api.tavily.com/search";

    @Value("${tavily.api.key:${tavily.apiKey:}}")
    private String configuredApiKey;

    private final RestTemplate restTemplate = new RestTemplate();
    private final ObjectMapper objectMapper = new ObjectMapper();

    public List<WebPage> query(String searchQuery, int maxResults) {
        return query(searchQuery, maxResults, null);
    }

    public List<WebPage> query(String searchQuery, int maxResults, String customApiKey) {
        if (searchQuery == null || searchQuery.trim().isEmpty()) {
            return List.of();
        }

        String effectiveKey = resolveApiKey(customApiKey);
        if (effectiveKey.isEmpty()) {
            return List.of();
        }

        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);

            Map<String, Object> payload = new HashMap<>();
            payload.put("api_key", effectiveKey);
            payload.put("query", searchQuery.trim());
            payload.put("search_depth", "basic");
            payload.put("max_results", Math.max(1, Math.min(20, maxResults)));
            payload.put("include_answer", false);

            HttpEntity<Map<String, Object>> request = new HttpEntity<>(payload, headers);
            ResponseEntity<String> response = restTemplate.postForEntity(
                TAVILY_SEARCH_ENDPOINT, request, String.class
            );

            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
                return List.of();
            }

            JsonNode root = objectMapper.readTree(response.getBody());
            JsonNode resultsNode = root.path("results");
            if (!resultsNode.isArray()) {
                return List.of();
            }

            List<WebPage> pages = new ArrayList<>();
            for (JsonNode item : resultsNode) {
                String url = item.path("url").asText("").trim();
                String title = item.path("title").asText("").trim();
                String content = item.path("content").asText("").trim();
                double tavilyScore = item.path("score").asDouble(0.0);

                if (url.isEmpty()) continue;

                WebPage page = new WebPage(url, title, content);
                page.setTavilyScore(tavilyScore);
                pages.add(page);
            }
            return pages;
        } catch (Exception e) {
            return List.of();
        }
    }

    private String resolveApiKey(String customApiKey) {
        if (customApiKey != null && !customApiKey.trim().isEmpty()) {
            return customApiKey.trim();
        }
        if (configuredApiKey != null && !configuredApiKey.trim().isEmpty()) {
            return configuredApiKey.trim();
        }
        String envKey = System.getenv("TAVILY_API_KEY");
        return envKey != null ? envKey.trim() : "";
    }
}