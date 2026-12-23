# 2026DS_Group4
直接點這個連結：https://horrorlens.onrender.com/

# HorrorLens | 恐怖透視鏡 — 恐怖電影垂直搜尋引擎

> **「燈光漸暗，膠卷開始轉動......輸入關鍵字，喚醒內心深處的恐懼。」**
>
> **HorrorLens** 是一套專為恐怖、驚悚與靈異電影打造的垂直搜尋引擎（Vertical Search Engine）。系統結合 **多路影視恐怖召回**、**Lingua 15 國語系自動辨識**、**樹狀網頁結構 (`WebTree`) 與最大堆積 (`PriorityQueue`) 關聯排序**、**多維度領域權重矩陣** 以及 **AI 語意混合重排**，過濾廣告與無關雜訊，精準篩選出高關聯恐怖電影資訊、正版串流片源與深度影評解析。

## 目錄

1. [專案核心特色](#1-專案核心特色)
2. [系統架構與完整執行流程](#2-系統架構與完整執行流程)
3. [核心資料結構與演算法設計](#3-核心資料結構與演算法設計)
4. [專案目錄結構](#4-專案目錄結構)
5. [環境需求與快速啟動](#5-環境需求與快速啟動)
6. [環境變數與 API 設定](#6-環境變數與-api-設定)
7. [自動化測試與紅隊壓力測試](#7-自動化測試與紅隊壓力測試)

---

## 1. 專案核心特色

* **三路影視恐怖互補召回 (`QueryExpander` + `SearchEngine`)**
  * 針對中文關鍵詞自動並行展開 **「`關鍵詞 + 恐怖電影` ＋ `關鍵詞 + 恐怖片` ＋ `關鍵詞 + 電影`」** 三路檢索（刻意剔除易抓進社會治安新聞的單獨「恐怖」後綴），去重合併後交由自家權重演算法統一洗牌排序。
  * 支援觀看意圖偵測（如輸入「線上看 / 哪裡看 / 串流」），自動將 Netflix、Disney+、HamiVideo、MyVideo 等正版串流平台推上最前排。
* **Lingua 全語系自動辨識（15 國語系支援）**
  * 內建 `Lingua` N-gram 語言模型與 Unicode 字元區塊偵測，能自動辨識繁體中文、英文、韓文（如 `파묘`）、日文（如 `呪怨`）、泰文（如 `ธี่หยด`）、印尼文（如 `Pengabdi Setan`）、西班牙文（如 `El Orfanato`）等 15 種語系，自動搭配對應語系的恐怖電影後綴；針對英文片名啟動「華語優先 + 國際英文」雙軌檢索。
* **樹狀網頁模型與最大堆積子頁面篩選 (`WebTree` + `PriorityQueue`)**
  * 每個搜尋結果皆建構為一棵 `WebTree`（主網頁為根節點 `root`），透過 DOM 解析與同網域站內索引 (`site:host`) 雙軌擷取該網站內部的延伸文章，並利用 `PriorityQueue`（最大堆積）從候選子頁面中精選出關聯度最高的 **2 篇** 掛載為子節點，將子網頁權重計入總分。
* **多維度恐怖權重矩陣 (`WebPage` + `KeywordList`)**
  * 內建涵蓋全球主要恐怖片語系的 `FILM`（影視語境）、`HORROR`（恐怖類型與經典片名實體）、`NEGATIVE`（盜版站點與無關廣告）權重表。
  * 具備 **標題 ×5 / 內文 ×2** 加權、**核心詞命中門檻**、**稀疏內文平台補償**（避免 Netflix / YouTube 等 SPA 頁面因內文較少被長篇部落格碾壓）與 **盜版網站零容忍淘汰機制**。
* **AI 語意混合重排 (`AiReranker`) & 動態關聯推薦 (`RelativeKeywordExtractor`)**
  * Claude 與 Gemini 同時對前 25 名候選獨立給 0–10 分並交叉比對：意見相近取平均，相差 4 分以上往較低分靠攏；再以 **`0.6 × AI分數 + 0.4 × 規則分數`** 算出 0–100 的恐怖指數。
  * 只設定其中一個金鑰也能運作；AI 逾時或出錯時自動退回純規則排序，並暫停使用該 AI 60 秒，避免後續搜尋繼續等待。
  * 自動從高分結果中動態萃取書名號《片名》、引號「專有名詞」與延伸觀影意圖，生成底部「其他人也搜尋了以下項目」推薦卡片。
* **沉浸式 35mm 午夜影院前端介面 (`index.html`)**
  * 具備放映機光影特效、智慧來源分類篩選標籤（全部檔案、正版串流、影音社群、深度影評、電影百科、片單情報）、關鍵字螢光標記、Google 風格即時自動補全下拉選單，以及支援自訂 Tavily API Key 的本地儲存視窗。

---

## 2. 系統架構與完整執行流程

```text
使用者輸入關鍵字 (SearchController)
        │
        ▼
[1] 查詢清洗與 Lingua 15 國語系偵測 (QueryExpander)
    ├── 中文輸入 ──► 「關鍵詞 + 恐怖電影」 ∥ 「關鍵詞 + 恐怖片」 ∥ 「關鍵詞 + 電影」
    ├── 英文片名 ──► 「片名 + 恐怖電影」 ∥ 「片名 + horror movie」
    └── 外語片名 ──► 自動匹配該語系恐怖電影後綴 (공포 영화 / ホラー映画 / film horor...)
        │
        ▼
[2] 極速並行檢索與 URL 去重合併 (TavilyQuery + SearchEngine)
        │
        ▼
[3] 執行緒池平行建樹與子網頁延伸抓取 (HTMLHandler + WebTree)
    ├── 抓取主網頁 DOM 補全內文與站內超連結
    ├── 遇防火牆擋爬蟲時自動切換同網域站內索引 (site:host) 補齊真實文章
    └── PriorityQueue (Max-Heap) 選出分數最高的 2 篇作為子節點
        │
        ▼
[4] 多維度恐怖權重矩陣計分 (WebPage + KeywordList)
    ├── FILM / HORROR / NEGATIVE 關鍵字加權
    ├── 核心詞門檻過濾離題雜訊 & 盜版網站歸零淘汰
    └── TreeScore = RootScore + 0.5 × Σ ChildScore
        │
        ▼
[5] 規則排序 (Ranker) ──► AI 語意混合重排 (AiReranker) ──► 動態萃取關聯詞 (RelativeKeywordExtractor)
        │
        ▼
[6] Thymeleaf 渲染 35mm 膠卷卡片、可展開子頁面與智慧分類篩選列
```

---

## 3. 核心資料結構與演算法設計

| 類別 / 模組 | 資料結構 / 演算法 | 職責說明 |
| :--- | :--- | :--- |
| **`WebTree` / `WebNode`** | 多元樹 (General Tree) | 以主網頁為根節點 (`root`)，掛載最高關聯的子網頁節點 (`children`)，遞迴加總整棵網頁樹的綜合恐怖指數。 |
| **`WebTree.selectTopChildren`** | 最大堆積 (`PriorityQueue`) | 依子網頁獨立關聯分數由高到低排序，在 $O(N \log K)$ 時間內精選出前 2 名高價值延伸閱讀子頁面。 |
| **`KeywordList`** | 權重字典表 (`List<Keyword>`) | 維護多語系電影詞 (`FILM = 1.0`)、恐怖類型 (`HORROR = 1.2`)、經典片名人物 (`1.5`) 與負向過濾詞 (`NEGATIVE = -15.0`)。 |
| **`WebPage`** | 邊界正規表達式計數 + 啟發式評分模型 | 針對英文詞彙採用單字邊界 `(?<![A-Za-z0-9])` 精準匹配，中文採用子字串掃描，結合意圖加成與平台補償計算總分。 |
| **`SearchEngine`** | `CachedThreadPool` 並行爬取 + LRU快取 (`LinkedHashMap`) | 並行處理多路查詢與多棵 `WebTree` 建構，並以 15 分鐘 TTL LRU 快取加速重複查詢。 |
| **`RelativeKeywordExtractor`** | 詞頻統計 (`HashMap`) + 簡繁過濾 | 從排名前 5 名高分網頁動態統計書名號《片名》與實體詞頻，產出關聯推薦搜尋詞。 |

---

## 4. 專案目錄結構

```text
2026DS_Group4/
└── horrorlens/
    ├── pom.xml                                      # Maven 相依套件設定 (Spring Boot, Jsoup, Lingua, Anthropic SDK)
    └── src/
        ├── main/
        │   ├── java/com/example/horrorlens/
        │   │   ├── HorrorlensApplication.java       # Spring Boot 應用程式進入點
        │   │   ├── controller/
        │   │   │   └── SearchController.java        # 首頁檢索路由與 /api/suggest 即時自動補全端點
        │   │   ├── model/
        │   │   │   ├── Keyword.java                 # 關鍵字實體與類別列舉 (FILM, HORROR, ENTITY, NEGATIVE)
        │   │   │   ├── KeywordList.java             # 多語系領域關鍵字權重庫
        │   │   │   ├── WebPage.java                 # 網頁資料模型與多維度計分公式
        │   │   │   ├── WebNode.java                 # 網頁樹節點與子節點管理
        │   │   │   └── WebTree.java                 # 網頁樹與 PriorityQueue 子頁面篩選
        │   │   └── service/
        │   │       ├── QueryExpander.java           # Lingua 15 國語系偵測與三路查詢擴充
        │   │       ├── TavilyQuery.java             # Tavily Search API 檢索客戶端
        │   │       ├── HTMLHandler.java             # Jsoup 網頁抓取與 DOM 解析器
        │   │       ├── SearchEngine.java            # 並行召回、建樹、同站子網頁提取與快取協調中心
        │   │       ├── Ranker.java                  # 規則分數排序與零分過濾器
        │   │       ├── AiReranker.java              # Claude 語意混合重排模組
        │   │       └── RelativeKeywordExtractor.java# 動態關聯推薦詞萃取器
        │   └── resources/
        │       ├── application.properties           # 系統組態與 API Key 環境變數對應
        │       └── templates/
        │           └── index.html                   # 35mm 午夜影院前端介面 (Thymeleaf + Tailwind CSS)
        └── test/
            └── java/com/example/horrorlens/
                └── HorrorlensApplicationTests.java  # 單元與整合測試套件
```

---

## 5. 環境需求與快速啟動

### 環境需求

* **Java Development Kit (JDK)**：17 或以上（建議 JDK 21）
* **Maven**：3.9+（或直接使用專案內建 `./mvnw`）
* **Tavily API Key**：用於即時網路檢索（可透過環境變數設定，或直接在網頁右上角「預設金鑰 (點此自訂 API)」輸入）

### 本機啟動步驟

1. **複製專案並進入專案目錄**：
   ```bash
   git clone <your-repository-url>
   cd 2026DS_Group4/horrorlens
   ```

2. **設定環境變數（Windows PowerShell 範例）**：
   ```powershell
   $env:TAVILY_API_KEY="tvly-你的API金鑰"
   # 若需啟用 AI 語意混合重排（選填）：
   $env:ANTHROPIC_API_KEY="sk-ant-你的API金鑰"
   $env:GEMINI_API_KEY="你的Gemini金鑰"
   ```

3. **啟動 Spring Boot 伺服器**：
   ```bash
   ./mvnw spring-boot:run
   ```

4. **開啟瀏覽器體驗**：
   前往 `http://localhost:8080` 即可開始使用 HorrorLens。

---

## 6. 環境變數與 API 設定

`horrorlens/src/main/resources/application.properties` 支援以下環境變數設定：

| 環境變數名稱 | 預設值 | 說明 |
| :--- | :--- | :--- |
| `TAVILY_ENABLED` | `true` | 是否啟用 Tavily 搜尋引擎檢索 |
| `TAVILY_API_KEY` | *(空)* | Tavily Search API 金鑰（亦可由前端介面動態傳入） |
| `ANTHROPIC_ENABLED` | `true` | 是否啟用 Claude AI 語意混合重排 |
| `ANTHROPIC_API_KEY` | *(空)* | Anthropic API 金鑰（未設定時自動採用純規則排序） |
| `ANTHROPIC_MODEL` | `claude-haiku-4-5` | 語意評審所使用的模型名稱 |
| `GEMINI_ENABLED` | `true` | 是否啟用 Gemini 評審 |
| `GEMINI_API_KEY` | *(空)* | Google Gemini API 金鑰 |
| `GEMINI_MODEL` | `gemini-3.5-flash-lite` | Gemini 評審所使用的模型名稱 |
| `AI_WEIGHT` | `0.6` | AI 在恐怖指數中的比重（0–1） |
| `AI_TIMEOUTSECONDS` | `12` | 整體最多等待 AI 幾秒 |
| `AI_GRACESECONDS` | `3` | 其中一個 AI 答完後，最多再等另一個幾秒 |

---

## 7. 自動化測試與紅隊壓力測試

執行 Maven 測試套件驗證各模組計分與語系辨識邏輯：

```bash
cd horrorlens
./mvnw test
```

系統亦通過多項邊界與紅隊壓力測試（詳見 `red_team_test_cases.md`），涵蓋：

* **符號雜訊與拆分字元清洗**（如 `飛----機`、`屍===速===列===車`）
* **XSS 腳本與程式碼貼上防禦**
* **英文常見代名詞雙關片名檢索**（如 `It`、《牠》，`Us`、《我們》）
* **15 國非英語系片名精準辨識**（如 `파묘`、`Pengabdi Setan`、`El Orfanato`、`ธี่หยด`）
* **無關日常詞淘汰與盜版關鍵字負向過濾**