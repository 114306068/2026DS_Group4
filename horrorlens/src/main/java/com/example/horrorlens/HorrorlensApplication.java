package com.example.horrorlens;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * HorrorLens 恐怖電影搜尋引擎的程式進入點。
 *
 * <p>{@code @SpringBootApplication} 會自動掃描本套件 (com.example.horrorlens) 底下的
 * controller、service、model 等元件並建立 Bean，同時啟動內建的網頁伺服器。
 *
 * <p>主要模組關係：
 * <pre>
 * SearchController ─▶ SearchEngine ─┬─▶ QueryExpander     （語言偵測與查詢擴充）
 *                                   ├─▶ TavilyQuery       （呼叫 Tavily 搜尋 API）
 *                                   ├─▶ HTMLHandler       （Jsoup 抓網頁與解析 DOM）
 *                                   ├─▶ WebTree / WebPage （建樹與規則計分，詞庫來自 KeywordList）
 *                                   ├─▶ Ranker            （PriorityQueue 規則排序）
 *                                   └─▶ AiReranker        （Claude AI 重新排序與策展導讀）
 *                  ─▶ RelativeKeywordExtractor            （萃取相關關鍵字）
 * </pre>
 *
 * <p>一次搜尋的順序：
 * <ol>
 *   <li>SearchController 收到 {@code GET /?query=...}；</li>
 *   <li>QueryExpander 判斷語言、產生搜尋字串；</li>
 *   <li>TavilyQuery 同時發 1–2 組搜尋，取得網頁清單（網址、標題、摘要、相關度）；</li>
 *   <li>HTMLHandler 平行抓每個網頁的整頁內文與子連結，建成 WebTree 並由 WebPage 計分；</li>
 *   <li>Ranker 依分數排序，取前 25 筆；</li>
 *   <li>AiReranker 請 Claude 評分，把 AI 分數乘進恐怖指數後重新排序（同時補抓同網站子網頁）；</li>
 *   <li>RelativeKeywordExtractor 從前 5 名萃取相關關鍵字；</li>
 *   <li>結果交給 templates/index.html 顯示。</li>
 * </ol>
 *
 * <p>排序演算法的分工：Ranker 與 WebTree 挑子網頁用 PriorityQueue（最大堆積）；
 * AiReranker 最後的完整排序用 List.sort（TimSort）。
 *
 * <p>設定檔：src/main/resources/application.properties（Tavily 與 Anthropic 的金鑰與開關）。
 * 預設網址為 http://localhost:8080。
 */
@SpringBootApplication
public class HorrorlensApplication {

	/**
	 * 啟動 Spring Boot 應用程式。
	 *
	 * @param args 命令列參數（可用來覆寫設定，例如 --server.port=9090）
	 */
	public static void main(String[] args) {
		SpringApplication.run(HorrorlensApplication.class, args);
	}

}
