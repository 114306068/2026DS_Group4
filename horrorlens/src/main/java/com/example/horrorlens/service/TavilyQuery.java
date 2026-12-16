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
 *
 * <p><b>做的事：</b>把搜尋字串送到 Tavily 的 /search API，把回傳的每筆結果包成 {@link WebPage}：
 * <table border="1">
 *   <tr><th>Tavily 欄位</th><th>存進 WebPage</th></tr>
 *   <tr><td>url</td><td>url</td></tr>
 *   <tr><td>title</td><td>title</td></tr>
 *   <tr><td>content（跟查詢最相關的一段摘要，不是整頁內文）</td><td>snippet</td></tr>
 *   <tr><td>score（0–1 語意相關度）</td><td>tavilyScore</td></tr>
 * </table>
 * 整頁內文 WebPage.content 不是這裡填的，而是之後由 HTMLHandler 抓網頁取得。
 *
 * <p><b>API Key 讀取順序：</b>使用者在網頁上填的 Key → 設定檔 tavily.api.key（或舊名稱 tavily.apiKey）
 * → 環境變數 TAVILY_API_KEY。都沒有就不搜尋，回傳空清單。
 *
 * <p><b>錯誤處理：</b>任何錯誤（Key 錯誤、額度用完、網路逾時、回傳格式不對）都回傳空清單，
 * 不印出錯誤訊息，所以搜尋沒有結果時，從畫面上看不出是哪一種原因。
 */
@Service
public class TavilyQuery {

<<<<<<< HEAD
    // Tavily AI 搜尋引擎的官方 REST API 網址
    private static final String TAVILY_SEARCH_ENDPOINT = "https://api.tavily.com/search";

    // 從 application.properties 讀取預設金鑰：
    // 支援兩種常見寫法（先找 tavily.api.key，找不到再找 tavily.apiKey），若都沒設定則預設為空字串 ""
    @Value("${tavily.api.key:${tavily.apiKey:}}")
    private String configuredApiKey;

    // Spring 內建的 HTTP 請求工具，用來對外發送 POST 請求給 Tavily 伺服器
    private final RestTemplate restTemplate = new RestTemplate();
    // Jackson JSON 解析工具，用來把 Tavily 回傳的 JSON 字串拆解成可讀取的節點樹
    private final ObjectMapper objectMapper = new ObjectMapper();

    // 方法多載（Overload）：當呼叫端沒有傳入自訂金鑰時，預設傳 null 使用系統設定的金鑰
=======
    /** Tavily 搜尋 API 網址 */
    private static final String TAVILY_SEARCH_ENDPOINT = "https://api.tavily.com/search";

    /**
     * 伺服器預設的 API Key：先讀 tavily.api.key，沒有就讀 tavily.apiKey，都沒有則為空字串。
     * （{@code ${a:${b:}}} 是 Spring 的巢狀預設值語法）
     */
    @Value("${tavily.api.key:${tavily.apiKey:}}")
    private String configuredApiKey;

    /** 發送 HTTP 請求用（注意：沒有設定逾時時間，Tavily 很慢時會一直等） */
    private final RestTemplate restTemplate = new RestTemplate();
    /** 解析 JSON 回應用 */
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 用伺服器預設的 Key 搜尋。
     *
     * @param searchQuery 搜尋字串
     * @param maxResults  最多幾筆
     * @return 搜尋結果
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    public List<WebPage> query(String searchQuery, int maxResults) {
        return query(searchQuery, maxResults, null);
    }

<<<<<<< HEAD
    // =========================================================================
    // 核心檢索方法：向 Tavily API 發送搜尋請求，並將回傳結果轉換成 WebPage 物件清單
    // =========================================================================
=======
    /**
     * 呼叫 Tavily 搜尋。
     *
     * <p>請求內容：搜尋字串、search_depth = basic（較快、較便宜的模式）、
     * max_results 限制在 1–20、不要 Tavily 自動產生的答案（include_answer = false）。
     *
     * @param searchQuery  搜尋字串
     * @param maxResults   最多幾筆（會被限制在 1–20）
     * @param customApiKey 使用者提供的 Key；null 或空字串時用預設 Key
     * @return 搜尋結果；沒有 Key、查詢為空或發生任何錯誤時回傳空清單
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    public List<WebPage> query(String searchQuery, int maxResults, String customApiKey) {
        // 防呆檢查 1：若搜尋字串為空，直接回傳空清單，不浪費網路請求
        if (searchQuery == null || searchQuery.trim().isEmpty()) {
            return List.of();
        }

        // 防呆檢查 2：依優先順序取得可用的 API 金鑰，若完全沒有金鑰則直接回傳空清單
        String effectiveKey = resolveApiKey(customApiKey);
        if (effectiveKey.isEmpty()) {
            return List.of();
        }

        try {
            // 1. 設定 HTTP 請求標頭（Header），宣告我們送出的資料格式為 JSON
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);

            // 2. 組裝要傳送給 Tavily 的 JSON 請求內容（Payload）
            Map<String, Object> payload = new HashMap<>();
            payload.put("api_key", effectiveKey);
            payload.put("query", searchQuery.trim());
            payload.put("search_depth", "basic"); // 使用基本搜尋深度（速度較快且只消耗 1 點 API 額度）
            // 限制回傳筆數必須落在 1 ~ 20 筆之間（Tavily basic 模式的單次上限為 20 筆）
            payload.put("max_results", Math.max(1, Math.min(20, maxResults)));
            // 關閉 Tavily 內建的 AI 總結答案（因為本系統後續有自己的 Claude AI 策展人，可省下時間與額度）
            payload.put("include_answer", false);

            // 3. 將標頭與資料本體打包成 HttpEntity，並發送 POST 請求取得回應
            HttpEntity<Map<String, Object>> request = new HttpEntity<>(payload, headers);
            ResponseEntity<String> response = restTemplate.postForEntity(
                TAVILY_SEARCH_ENDPOINT, request, String.class
            );

            // 確認 HTTP 狀態碼為 2xx 成功（如 200 OK）且回應內容不是空的
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
                return List.of();
            }

            // 4. 解析 JSON 回應，取出 "results" 陣列節點
            JsonNode root = objectMapper.readTree(response.getBody());
            JsonNode resultsNode = root.path("results");
            if (!resultsNode.isArray()) {
                return List.of();
            }

            // 5. 逐一讀取每筆搜尋結果，包裝成系統內部的 WebPage 物件
            List<WebPage> pages = new ArrayList<>();
            // 每筆結果建成 WebPage；沒有網址的跳過
            for (JsonNode item : resultsNode) {
                String url = item.path("url").asText("").trim();
                String title = item.path("title").asText("").trim();
                // Tavily 回傳的 "content" 是該網頁最相關的精華片段，這裡當作 WebPage 的摘要（snippet）存入
                String content = item.path("content").asText("").trim();
                // 讀取 Tavily 計算的語意相關度分數（0.0 ~ 1.0）
                double tavilyScore = item.path("score").asDouble(0.0);

                // 沒有網址的無效資料直接跳過
                if (url.isEmpty()) continue;

                WebPage page = new WebPage(url, title, content);
                page.setTavilyScore(tavilyScore);
                pages.add(page);
            }
            return pages;
        } catch (Exception e) {
            // 若金鑰錯誤、額度用盡或網路連線失敗，靜默捕捉例外並回傳空清單，避免整個網站報錯當機
            return List.of();
        }
    }

<<<<<<< HEAD

    // =========================================================================
    // API 金鑰三層解析器（Fallback Chain）：
    // 1. 最優先：使用者在前端網頁輸入框自訂的 apiKey
    // 2. 其次：Spring 設定檔 (application.properties) 裡寫的預設金鑰
    // 3. 最後：作業系統環境變數 TAVILY_API_KEY
    // =========================================================================
=======
    /**
     * 決定要用哪一把 API Key（順序見類別說明）。
     *
     * @param customApiKey 使用者提供的 Key
     * @return 要使用的 Key；都沒有時回傳空字串
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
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