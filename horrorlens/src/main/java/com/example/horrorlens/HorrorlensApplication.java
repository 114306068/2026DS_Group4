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
 * <p>設定檔：src/main/resources/application.properties（Tavily 與 Anthropic 的金鑰與開關）。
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
