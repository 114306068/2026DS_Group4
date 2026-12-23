package com.example.horrorlens.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Google Gemini API 用戶端：送出提示詞、取回文字。
 *
 * <p>只負責連線，不懂評分；評分標準、和 Claude 的比對都在 {@link AiReranker}。
 * 直接用 Java 內建的 HttpClient 呼叫 REST API（generateContent），不需要另外加套件。
 *
 * <p><b>設定（application.properties）：</b>
 * <ul>
 *   <li>{@code gemini.enabled}：是否啟用，預設 true；</li>
 *   <li>{@code gemini.apiKey}：API Key，沒填就讀環境變數 GEMINI_API_KEY；</li>
 *   <li>{@code gemini.model}：模型名稱，預設 gemini-3.5-flash-lite（延遲低、費用低）。</li>
 * </ul>
 */
@Service
public class GeminiClient {

    /** 是否啟用 */
    @Value("${gemini.enabled:true}")
    private boolean enabled;

    /** API Key；空字串時改讀環境變數 */
    @Value("${gemini.apiKey:}")
    private String configuredApiKey;

    /** 使用的模型 */
    @Value("${gemini.model:gemini-3.5-flash-lite}")
    private String modelName;

    /** API 網址，一般不用改（測試時可以指到假伺服器） */
    @Value("${gemini.baseUrl:https://generativelanguage.googleapis.com}")
    private String baseUrl;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    /** @return 有啟用而且有 API Key */
    public boolean isAvailable() {
        return enabled && !resolveApiKey().isEmpty();
    }

    /**
     * 呼叫 Gemini，要求以 JSON 格式回答。
     *
     * @param systemPrompt    系統提示
     * @param userPrompt      使用者提示
     * @param maxOutputTokens 回應長度上限
     * @param timeout         逾時時間
     * @return 回應文字
     * @throws IOException          連線失敗、逾時、HTTP 狀態不是 200，或沒有回傳文字
     * @throws InterruptedException 等待時執行緒被中斷
     */
    public String generateJson(String systemPrompt, String userPrompt, int maxOutputTokens, Duration timeout)
        throws IOException, InterruptedException {
        Map<String, Object> payload = Map.of(
            "systemInstruction", Map.of("parts", List.of(Map.of("text", systemPrompt))),
            "contents", List.of(Map.of("role", "user", "parts", List.of(Map.of("text", userPrompt)))),
            "generationConfig", Map.of(
                "responseMimeType", "application/json",
                "maxOutputTokens", maxOutputTokens
            )
        );
        // Key 放在標頭而不是網址，避免出現在錯誤訊息或連線紀錄裡
        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create(baseUrl + "/v1beta/models/" + modelName + ":generateContent"))
            .timeout(timeout)
            .header("Content-Type", "application/json")
            .header("x-goog-api-key", resolveApiKey())
            .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException("HTTP " + response.statusCode());
        }

        // 回應文字可能分成好幾段，全部接起來
        StringBuilder text = new StringBuilder();
        for (JsonNode part : objectMapper.readTree(response.body()).path("candidates").path(0).path("content").path("parts")) {
            text.append(part.path("text").asText(""));
        }
        if (text.isEmpty()) {
            throw new IOException("沒有回傳內容");
        }
        return text.toString();
    }

    private String resolveApiKey() {
        if (configuredApiKey != null && !configuredApiKey.isBlank()) return configuredApiKey.trim();
        String envKey = System.getenv("GEMINI_API_KEY");
        return envKey != null ? envKey.trim() : "";
    }
}
