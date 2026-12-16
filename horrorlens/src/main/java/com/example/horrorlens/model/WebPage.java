package com.example.horrorlens.model;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
<<<<<<< HEAD
- 網頁節點資料與計分模型 (WebPage)：
- 1. 核心恐怖詞標題權重 5 倍，單一關鍵詞（標題＋內文合計）最高只計算 6 次，超過 20 次整詞歸零；
- 2. 融合 Tavily 原生語意相關度分數 (tavilyScore)，確保使用外文片名的相關報導（如《The Golden Fork》）不會被純字面計分埋沒；
- 3. 封頂查詢詞標題命中次數（最多 1 次）並懲罰免洗網頁（內容農場搬運站、標籤聚合頁、SEO 模板灌水標題）。
 */
public class WebPage {

    // =========================================================================
    // 靜態規則庫與正規表示式快取（所有 WebPage 物件共用，節省記憶體與重複編譯時間）
    // =========================================================================

    // 快取編譯好的英文單字正規表示式，避免每次算分都重新編譯 Pattern 拖慢速度
    private static final Map<String, Pattern> WORD_PATTERNS = new ConcurrentHashMap<>();
    // 判斷字串是否包含英文字母或數字
    private static final Pattern HAS_LATIN = Pattern.compile("[A-Za-z0-9]");
    // 判斷字串是否包含中日韓統一表意文字（漢字）
    private static final Pattern HAS_CJK = Pattern.compile("[\\u4E00-\\u9FFF]");
    // 偵測「純泛用片單標題」（例如標題只有「恐怖片推薦」或「Horror movies」，缺乏具體片名）
=======
 * 網頁節點資料與計分模型 (WebPage)：
 * 1. 核心恐怖詞標題權重 5 倍，單一關鍵詞（標題＋內文合計）最高只計算 6 次，超過 20 次整詞歸零；
 * 2. 融合 Tavily 原生語意相關度分數 (tavilyScore)，確保使用外文片名的相關報導（如《The Golden Fork》）不會被純字面計分埋沒；
 * 3. 封頂查詢詞標題命中次數（最多 1 次）並懲罰免洗網頁（內容農場搬運站、標籤聚合頁、SEO 模板灌水標題）。
 *
 * <p><b>這個類別存什麼：</b>一個網頁的基本資料。
 * <ul>
 *   <li>{@code url}、{@code title}、{@code snippet}、{@code tavilyScore}：由 TavilyQuery 從搜尋結果建立；</li>
 *   <li>{@code content}：由 SearchEngine 用 HTMLHandler 抓下整頁後填入（抓不到就維持空字串）；</li>
 *   <li>{@code score}：本類別計算出來的「這一頁自己」的分數。</li>
 * </ul>
 *
 * <p><b>和其他類別的關係：</b>每個 {@link WebNode} 裝一個 WebPage；
 * 計分時查 {@link KeywordList} 裡的 {@link Keyword} 權重；
 * 樹的總分由 WebNode 根據這裡的 {@code score} 往上加總。
 *
 * <p><b>兩種計分方法：</b>
 * <ul>
 *   <li>{@link #computeScore}：主網頁用，完整的三層評分（見方法說明）；</li>
 *   <li>{@link #computeSubPageScore}：子網頁用，只看標題、網域和關鍵字的簡化版。</li>
 * </ul>
 */
public class WebPage {

    /**
     * 英文關鍵字的「整字比對」正規式快取。
     * <p>英文要用單字邊界比對（避免 "it" 命中 "with"），每個關鍵字的 Pattern 編譯一次後存起來重複使用；
     * 用 ConcurrentHashMap 是因為多條爬蟲執行緒會同時計分。
     */
    private static final Map<String, Pattern> WORD_PATTERNS = new ConcurrentHashMap<>();
    /** 判斷字串是否含英文字母或數字；含的話 {@link #countKeyword} 改用整字比對 */
    private static final Pattern HAS_LATIN = Pattern.compile("[A-Za-z0-9]");
    /** 判斷字串是否含中文字（CJK 基本區 U+4E00–U+9FFF），用於華語親和加成 */
    private static final Pattern HAS_CJK = Pattern.compile("[\\u4E00-\\u9FFF]");
    /**
     * 「類型總覽頁」標題：整個標題（取第一個分隔符號前的部分）就只是「恐怖電影」「恐怖片推薦」
     * 「List of horror films」這類泛稱。這種頁面（例如維基百科的類型條目）恐怖詞很多，
     * 但不是使用者要找的某部片，所以會被 {@link #computeGenericOverviewPenalty} 重罰。
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    private static final Pattern GENERIC_GENRE_OVERVIEW_TITLE = Pattern.compile(
        "^(恐怖電影|恐怖片|鬼片|驚悚片|靈異電影|恐怖電影列表|恐怖片推薦|恐怖電影推薦|horror\\s*films?|horror\\s*movies?|list\\s+of\\s+horror\\s+films?)$",
        Pattern.CASE_INSENSITIVE
    );
<<<<<<< HEAD
    // 偵測網址是否為標籤頁、分類目錄或站內搜尋結果頁（這類頁面通常是大雜燴，不是單篇深度文章）
=======
    /**
     * 「聚合列表頁」網址特徵：路徑含 /tag/、/category/、/search/ 等，或網址參數含 ?q=、?s=、?tag= 等。
     * 這類頁面是一堆文章的清單，不是單篇內容，會在 {@link #computeLowQualityAndSpamPenalty} 扣分。
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    private static final Pattern AGGREGATOR_URL_PATTERN = Pattern.compile(
        "(/(tag|tags|category|categories|topic|topics|label|search|archive|archives)/|[?&](q|s|keyword|keywords|tag|search)=)",
        Pattern.CASE_INSENSITIVE
    );
<<<<<<< HEAD
    // 英文無意義停用詞（在比對使用者查詢詞時忽略，避免因為出現 "the" 或 "movie" 就誤判高度相關）
    private static final java.util.Set<String> QUERY_STOPWORDS =
        java.util.Set.of("the", "and", "for", "with", "from", "movie", "film", "horror");

    // 正版串流平台白名單（命中會大幅加分，讓合法片源優先排在前面）
=======
    /** 查詢詞停用字：太泛用、不能代表使用者要找的主題，計算查詢命中時略過 */
    private static final java.util.Set<String> QUERY_STOPWORDS =
        java.util.Set.of("the", "and", "for", "with", "from", "movie", "film", "horror");

    /**
     * 正版串流平台網域。命中時：
     * <ul>
     *   <li>網域調整 +22（{@link #computeDomainAndSourceAdjustment}）；</li>
     *   <li>使用者有「線上看」意圖且標題命中主題時，意圖加分 +110（{@link #computeIntentBoost}）；</li>
     *   <li>頁面文字少時有稀疏內文補償（{@link #computeMediaSparseContentCompensation}）。</li>
     * </ul>
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    private static final List<String> LEGAL_STREAMING_DOMAINS = List.of(
        "netflix.com", "disneyplus.com", "hamivideo.hinet.net", "myvideo.net.tw",
        "video.friday.tw", "catchplay.com", "primevideo.com", "tv.apple.com",
        "max.com", "hbogoasia.tw", "linetv.tw", "ani.gamer.com.tw", "iq.com", "wetv.vip"
    );

<<<<<<< HEAD
    // 權威影視資料庫與專業影評網站白名單（如 IMDb、爛番茄、維基百科、開眼電影網等）
=======
    /**
     * 權威影視資料庫與影評網站網域。命中時網域調整 +14，
     * 使用者想看影評、劇情解析時，意圖加分 +75。
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    private static final List<String> AUTHORITY_MOVIE_DOMAINS = List.of(
        "imdb.com", "rottentomatoes.com", "letterboxd.com", "wikipedia.org",
        "atmovies.com.tw", "movies.yahoo.com.tw", "vocus.cc", "themoviedb.org",
        "namu.wiki", "kinolights.com", "watcha.com", "douban.com"
    );

<<<<<<< HEAD
    // 內容農場、自動搬運百科與電商購物網黑名單（命中會大幅扣分，防止洗版）
=======
    /**
     * 內容農場、自動搬運百科、購物網站網域。命中時扣 36 分（{@link #computeLowQualityAndSpamPenalty}）。
     * 這些網站常把熱門片名塞進標題吸流量，但內容是搬運或與電影無關。
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    private static final List<String> CONTENT_FARM_DOMAINS = List.of(
        "kknews.cc", "read01.com", "iter01.com", "twgreatdaily.com", "daydaynews.cc",
        "inf.news", "sohu.com", "163.com", "toutiao.com", "sina.com.cn",
        "jendow.com.tw", "newton.com.tw", "twwiki.org", "baike.baidu.com",
        "hudong.com", "xuehua.us", "peekme.cc", "coco01.net", "bomb01.com",
        "buzzhand.com", "teepr.com", "360doc.com", "zhidao.baidu.com",
        "laoziliao.net", "shopee.tw", "momoshop.com.tw", "pchome.com.tw", "ruten.com.tw"
    );

<<<<<<< HEAD
    // 盜版影音網站與非法片源特徵詞（一旦命中，該網頁分數會直接歸零淘汰）
=======
    /**
     * 盜版站訊號：網址或標題出現任一個，網域調整就是 -28，
     * 低於熔斷門檻 -25，{@link #computeScore} 會直接給 0 分剔除。
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    private static final List<String> PIRACY_SIGNALS = List.of(
        "gimy", "xiaoya", "xiaoyakankan", "小鴨", "小鴨看看", "劇迷", "楓林網", "imaple",
        "94i", "泥巴影院", "努努影院", "movieffm", "olevod", "duboku", "獨播庫", "人人影視",
        "bd高清", "hd中字", "hd1080p", "720p", "1080p", "线路", "免費線上看", "線上看小鴨", "無刪減版"
    );

<<<<<<< HEAD
    // 偵測使用者「想看片／找串流平台」的查詢意圖詞
=======
    /** 「想觀看」意圖詞：查詢裡有這些詞，代表使用者想找能看片的地方 */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    private static final List<String> WATCH_INTENT_SIGNALS = List.of(
        "線上看", "哪裡看", "哪里看", "串流", "正版", "片源", "觀看", "播放",
        "watch", "streaming", "stream", "netflix", "disney", "hami", "myvideo", "friday"
    );

<<<<<<< HEAD
    // 偵測使用者「想查資料／看劇情解析或影評」的查詢意圖詞
=======
    /** 「想了解」意圖詞：查詢裡有這些詞，代表使用者想看介紹、影評、劇情解析 */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    private static final List<String> INFO_INTENT_SIGNALS = List.of(
        "介紹", "劇情", "解析", "結局", "彩蛋", "影評", "心得", "演員", "百科", "評價",
        "wiki", "review", "explained", "plot", "cast", "ending", "synopsis"
    );

<<<<<<< HEAD
    // =========================================================================
    // 網頁實體欄位與建構子
    // =========================================================================
    private String url;          // 網頁網址
    private String title;        // 網頁標題
    private String snippet;      // 搜尋引擎（Tavily）回傳的精華摘要
    private String content;      // 爬蟲實際抓下來的網頁全文
    private double tavilyScore;  // Tavily 搜尋引擎給的原始語意相關度分數（0.0 ~ 1.0）
    private double score;        // 經過本系統所有規則計算後的最終得分

    // 建構子：建立網頁物件並初始化預設值，避免字串出現 null
=======
    /** 網頁網址 */
    private String url;
    /** 網頁標題（先用 Tavily 的，抓到 HTML 後可能換成原始 &lt;title&gt;） */
    private String title;
    /** 摘要：Tavily 回傳的 content 欄位（跟查詢最相關的一小段，通常數百字） */
    private String snippet;
    /** 整頁內文：HTMLHandler 抓下的 meta 描述 + 內文；抓不到時為空字串 */
    private String content;
    /** Tavily 給的語意相關度（0–1），用來計算 Tavily 語意加分 */
    private double tavilyScore;
    /** 這一頁自己的分數（由 computeScore 或 computeSubPageScore 算出） */
    private double score;

    /**
     * 建立網頁。title、snippet 為 null 時改成空字串，避免後續計分出現 NullPointerException。
     *
     * @param url     網址
     * @param title   標題
     * @param snippet 摘要（Tavily 的 content 欄位）
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    public WebPage(String url, String title, String snippet) {
        this.url = url;
        this.title = title != null ? title : "";
        this.snippet = snippet != null ? snippet : "";
        this.content = "";
        this.tavilyScore = 0.0;
        this.score = 0.0;
    }

<<<<<<< HEAD
    // =========================================================================
    // 關鍵字出現次數計算器（區分英文單字邊界 vs. 中日韓連續文字）
    // =========================================================================
=======
    /**
     * 計算關鍵字在文字中出現幾次（不分大小寫）。
     *
     * <ul>
     *   <li><b>英文或含數字的關鍵字</b>：用正規式做整字比對，前後不能緊接英數字，
     *       例如 "saw" 不會命中 "sawdust"；</li>
     *   <li><b>中文關鍵字</b>：中文沒有空格分詞，直接用 indexOf 往後找子字串，
     *       每找到一次就跳過整個關鍵字長度，避免重疊重複計算。</li>
     * </ul>
     *
     * @param text    要搜尋的文字
     * @param keyword 關鍵字
     * @return 出現次數；任一參數為 null 或空字串時回傳 0
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    public int countKeyword(String text, String keyword) {
        if (text == null || text.isEmpty() || keyword == null || keyword.isEmpty()) {
            return 0;
        }
        String lowerText = text.toLowerCase();
        String lowerKey = keyword.toLowerCase();

        // 情況 A：如果關鍵字包含英文字母或數字（例如 "it" 或 "saw"）
        if (HAS_LATIN.matcher(lowerKey).find()) {
            // 使用前後瞻斷言 (?<![A-Za-z0-9]) 與 (?![A-Za-z0-9]) 確保匹配「完整單字」，
            // 避免搜尋片名 "It" 時把 "with"、"city" 也算進去，或搜尋 "Saw" 時誤算 "awesome"
            Pattern pattern = WORD_PATTERNS.computeIfAbsent(lowerKey, k ->
                Pattern.compile("(?<![A-Za-z0-9])" + Pattern.quote(k) + "(?![A-Za-z0-9])")
            );
            Matcher matcher = pattern.matcher(lowerText);
            int count = 0;
            while (matcher.find()) {
                count++;
            }
            return count;
        }

        // 情況 B：純中文/日文/韓文（字與字之間沒有空白分隔），直接用 indexOf 逐一掃描出現次數
        int count = 0;
        int idx = 0;
        while ((idx = lowerText.indexOf(lowerKey, idx)) != -1) {
            count++;
            idx += lowerKey.length();
        }
        return count;
    }

<<<<<<< HEAD
    // =========================================================================
    // 核心計分引擎：計算主搜尋結果網頁的綜合得分
    // =========================================================================
=======
    /**
     * 主網頁計分：算出這一頁的分數並存進 {@code score}。
     *
     * <p><b>步驟：</b>
     * <ol>
     *   <li><b>關鍵字分</b>：逐一檢查 KeywordList 的每個關鍵字。
     *       標題命中一次得「5 × 權重」、內文一次得「2 × 權重」；
     *       同一個詞標題＋內文最多算 6 次，超過 20 次（且不是使用者查的詞）視為堆砌，整個詞不計分。
     *       依分類累加成影視分 filmScore、核心恐怖分 coreHorrorScore（權重 ≥ 1）、
     *       次要驚悚分 tier2HorrorScore（權重 &lt; 1）與負面分 negativeScore。</li>
     *   <li><b>查詢命中分</b>：使用者的每個查詢詞，標題最多算 1 次（18 分）、內文最多 3 次（每次 7 分）。</li>
     *   <li><b>網域熔斷</b>：盜版站（網域調整 ≤ -25）直接 0 分。</li>
     *   <li><b>各種加減分</b>：意圖加分、影音平台補償、類型總覽頁懲罰、免洗網頁懲罰、Tavily 語意加分。</li>
     *   <li><b>三層評分</b>（只會落在其中一層）：
     *     <ul>
     *       <li>第一層 純恐怖主力：核心恐怖分 ≥ 1.5、有影視語境、和查詢相關 → 全額 + 15；</li>
     *       <li>第二層 次要驚悚：和查詢相關、標題或網域有影視訊號、有恐怖分 → 背景分打 5 折、主題分打 9 折；</li>
     *       <li>第三層 候選保留：只要有影視或恐怖字眼 → 基礎 14 分，其他項目權重較低；</li>
     *       <li>都不符合 → 0 分。</li>
     *     </ul>
     *   </li>
     * </ol>
     * 最後結果四捨五入到小數第一位，且不會低於 0。
     *
     * @param keywordList    關鍵字權重表
     * @param userQueryTerms 使用者查詢拆出的詞（QueryExpander.extractScoringTerms 產生），可為 null
     * @return 這一頁的分數
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    public double computeScore(KeywordList keywordList, List<String> userQueryTerms) {
        String safeTitle = this.title != null ? this.title : "";
        String safeSnippet = this.snippet != null ? this.snippet : "";
        // 永遠保留 Tavily 萃取的高相關摘要 snippet，並合併爬蟲內文避免側邊欄雜訊或反爬蟲遺失主題詞
        String safeBody = (this.content != null && !this.content.isEmpty())
            ? (safeSnippet + " " + this.content).trim()
            : safeSnippet;

<<<<<<< HEAD
        // 初始化各項維度的累加分數
        double filmScore = 0.0;         // 電影語境總分（標題+內文）
        double filmTitleScore = 0.0;    // 電影語境標題分
        double coreHorrorScore = 0.0;   // 第一層核心恐怖分（權重 >= 1.0 的強恐怖詞）
        double tier2HorrorScore = 0.0;  // 第二層次要驚悚分（權重 < 1.0 的弱延伸詞）
        double horrorTitleScore = 0.0;  // 恐怖詞標題分
        double negativeScore = 0.0;     // 負向扣分總計
=======
        // ---- 第 1 步：關鍵字分 ----
        // filmScore：影視詞總分；filmTitleScore：只算標題的影視分（判斷「標題有沒有影視訊號」）
        // coreHorrorScore：權重 >= 1 的恐怖詞分；tier2HorrorScore：權重 < 1 的弱驚悚詞分
        // horrorTitleScore：只算標題的恐怖分；negativeScore：負面詞扣分（權重是負數，所以累加後為負）
        double filmScore = 0.0;
        double filmTitleScore = 0.0;
        double coreHorrorScore = 0.0;
        double tier2HorrorScore = 0.0;
        double horrorTitleScore = 0.0;
        double negativeScore = 0.0;
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd

        // 1. 遍歷整份關鍵字權重表，統計標題與內文命中情況
        for (Keyword kw : keywordList.getKeywords()) {
            int rawTitleMatches = countKeyword(safeTitle, kw.getName());
            int rawBodyMatches = countKeyword(safeBody, kw.getName());
            int rawTotalMatches = rawTitleMatches + rawBodyMatches;

            // 完全沒出現的詞直接跳過
            if (rawTotalMatches == 0) continue;

            // 如果是負向詞（賭博、色情等），無上限直接累加扣分
            if (kw.getCategory() == Keyword.Category.NEGATIVE) {
                negativeScore += rawTotalMatches * kw.getWeight();
                continue;
            }

            // 負面詞不受次數上限限制：出現幾次就扣幾次（上面已處理並 continue）
            // 使用者自己查的詞，就算出現很多次也合理（例如片名），不套用「超過 20 次歸零」
            boolean isUserInputKeyword = isMatchingUserQueryTerm(kw.getName(), userQueryTerms);

            // 反關鍵字堆砌機制：如果某個詞在網頁裡出現超過 20 次（且不是使用者主動搜的片名），視為 SEO 惡意灌水直接跳過
            if (rawTotalMatches > 20 && !isUserInputKeyword) {
                continue;
            }

<<<<<<< HEAD
            // 單一關鍵字上限封頂（標題 + 內文最多只採計 6 次），防止長篇文章靠次數取勝
=======
            // 次數上限：標題命中全部算，內文只補到「標題 + 內文 = 6 次」為止
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
            int effectiveTitleMatches = rawTitleMatches;
            int remainingCap = Math.max(0, 6 - effectiveTitleMatches);
            int effectiveBodyMatches = Math.min(rawBodyMatches, remainingCap);

<<<<<<< HEAD
            // 依照關鍵字分類與位置（標題 ×5 倍、內文 ×2 倍）計算得分
=======
            // 標題一次 5 分、內文一次 2 分，再乘上關鍵字權重
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
            switch (kw.getCategory()) {
                case FILM -> {
                    filmTitleScore += (effectiveTitleMatches * 5.0) * kw.getWeight();
                    filmScore += (effectiveTitleMatches * 5.0 + effectiveBodyMatches * 2.0) * kw.getWeight();
                }
                case HORROR, ENTITY -> {
                    horrorTitleScore += (effectiveTitleMatches * 5.0) * kw.getWeight();
                    double pts = (effectiveTitleMatches * 5.0 + effectiveBodyMatches * 2.0) * kw.getWeight();
                    if (kw.getWeight() >= 1.0) {
                        coreHorrorScore += pts;
                    } else {
                        tier2HorrorScore += pts;
                    }
                }
                default -> {
                }
            }
        }

        // ---- 第 2 步：查詢命中分 ----
        // horrorScore：恐怖總分；queryScore：查詢詞命中分；matchedDistinctTerms：有命中的不同查詢詞數量
        double horrorScore = coreHorrorScore + tier2HorrorScore;
        double queryScore = 0.0;
        int matchedDistinctTerms = 0; // 記錄網頁一共命中了幾個「不重複的使用者查詢詞」

        // 2. 計算「使用者輸入的查詢詞」在網頁中的直接命中分數
        if (userQueryTerms != null) {
            for (String term : userQueryTerms) {
                if (!isMeaningfulTerm(term)) continue;
                int rawQTitle = countKeyword(safeTitle, term);
                int rawQBody = countKeyword(safeBody, term);
                if (rawQTitle > 0 || rawQBody > 0) {
                    matchedDistinctTerms++;
                    // 標題命中封頂 1 次、內文命中封頂 3 次，杜絕免洗站靠重複堆砌片名灌水
                    int qTitle = Math.min(rawQTitle, 1);
                    int qBody = Math.min(rawQBody, 3);
                    queryScore += (qTitle * 18.0 + qBody * 7.0);
                }
            }
        }

<<<<<<< HEAD
        // 3. 檢查網域信譽：若偵測到盜版站（domainAdjustment <= -25），直接判 0 分淘汰出局
=======
        // ---- 第 3 步：網域熔斷 ----
        // 盜版站的網域調整是 -28，低於 -25 就整頁 0 分，不再往下算
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
        double domainAdjustment = computeDomainAndSourceAdjustment(safeTitle);
        if (domainAdjustment <= -25.0) {
            this.score = 0.0;
            return 0.0;
        }

<<<<<<< HEAD
        // 4. 計算各項情境加分與低質網頁懲罰
=======
        // ---- 第 4 步：各種加減分 ----
        // intentAdjustment：使用者意圖和網站類型吻合時的加分（+110 / +75）
        // mediaCompensation：串流 / YouTube 頁面文字少時的補償分
        // genericOverviewPenalty：類型總覽頁 -55；spamPenalty：內容農場、標籤頁、SEO 標題的扣分
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
        double intentAdjustment = computeIntentBoost(userQueryTerms, safeTitle);
        double mediaCompensation = computeMediaSparseContentCompensation(safeTitle, safeBody, matchedDistinctTerms);
        double genericOverviewPenalty = computeGenericOverviewPenalty(safeTitle, userQueryTerms);
        double spamPenalty = computeLowQualityAndSpamPenalty(safeTitle);

<<<<<<< HEAD
        // 判斷該網頁是否具備紮實的「電影語境」
=======
        // 網域調整 >= 10 代表是正版串流（+22）或權威影視網站（+14）
        // 「影視語境」：權威網域、標題有影視詞、或內文影視分 >= 2，三者之一即可
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
        boolean isVerifiedMovieDomain = domainAdjustment >= 10.0;
        boolean hasSolidFilmContext = isVerifiedMovieDomain || filmTitleScore > 0.0 || filmScore >= 2.0;

        // 泛用恐怖／電影背景詞只作為領域入場券，上限壓低至 16.0
        double cappedDomainPurity = Math.min(16.0, filmScore + horrorScore);

<<<<<<< HEAD
        // 5. 計算「主題相關度 (topicRelevanceScore)」
=======
        // ---- 主題關聯分 topicRelevanceScore ----
        // 有直接命中查詢詞：查詢命中分 × 1.5
        // 沒直接命中但有恐怖或影視語境：改用「中文單字比對」，查詢詞裡的中文字出現在標題得 2、內文得 1，
        //   有命中就給 26 分起跳，每多一個（最多 3 個）+6
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
        double topicRelevanceScore = 0.0;
        int sharedRootHits = 0;
        if (matchedDistinctTerms > 0) {
            // 完整命中查詢詞時，給予 1.5 倍高權重
            topicRelevanceScore = queryScore * 1.5;
        } else if (userQueryTerms != null && !userQueryTerms.isEmpty() && (coreHorrorScore >= 1.5 || hasSolidFilmContext)) {
            // 若沒完整命中（例如簡繁或縮寫差異），退一步比對中文字元重疊度（拆字模糊比對）
            sharedRootHits = countSharedCoreCharacters(safeTitle, safeBody, userQueryTerms);
            if (sharedRootHits > 0) {
                topicRelevanceScore = 26.0 + Math.min(sharedRootHits, 3) * 6.0;
            }
        }

        // 6. 融合 Tavily 原生 AI 語意分數加成
        // 僅在網頁確實提及使用者查詢主題（matchedDistinctTerms > 0 或 sharedRootHits > 0）時才套用 Tavily 語意加成，
        // 避免完全沒提到查詢詞的「十大恐怖片單／劇本教學」靠查詢後綴「恐怖電影」拿滿 +34 分霸榜
        boolean hasQueryContext = (userQueryTerms == null || userQueryTerms.isEmpty())
            || matchedDistinctTerms > 0
            || sharedRootHits > 0;
        double tavilySemanticBonus = (hasQueryContext && (hasSolidFilmContext || horrorScore > 0.0))
            ? Math.min(34.0, Math.max(0.0, this.tavilyScore) * 38.0)
            : 0.0;

<<<<<<< HEAD
        // 彙整所有正面權威/意圖/語意加分，以及所有負面懲罰扣分
=======
        // 所有「加分」合成權威加分；所有「扣分」合成總懲罰
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
        double effectiveAuthorityBonus = domainAdjustment + intentAdjustment + mediaCompensation + tavilySemanticBonus;
        double totalPenalties = negativeScore + genericOverviewPenalty + spamPenalty;

        // 7. 三層分級結算（確保純恐怖片相關網頁排最前，次要驚悚居次，擦邊球墊底）
        // 【第一層：純恐怖／驚悚電影主力層】
        //   條件：核心恐怖分 >= 1.5 且有影視語境
        //   - 和查詢相關：全部加總，再額外 +15
        //   - 使用者沒有輸入查詢詞（理論上不會發生）：不加主題分也不加 15
        //   - 有查詢詞但不相關：不在這一層給分，往下一層判斷
        if (coreHorrorScore >= 1.5 && hasSolidFilmContext) {
            if (topicRelevanceScore > 0.0) {
                // 既有高純度恐怖詞、又有電影語境、且切合使用者查詢主題 -> 額外再給 +15 分王牌獎勵
                double total = cappedDomainPurity + topicRelevanceScore + effectiveAuthorityBonus + totalPenalties + 15.0;
                this.score = Math.max(0.0, Math.round(total * 10.0) / 10.0);
                return this.score;
            } else if (userQueryTerms == null || userQueryTerms.isEmpty()) {
                double total = cappedDomainPurity + effectiveAuthorityBonus + totalPenalties;
                this.score = Math.max(0.0, Math.round(total * 10.0) / 10.0);
                return this.score;
            }
        }

        // 【第二層：次要驚悚／官方影視降級層】
        //   條件：和查詢相關、標題有影視或恐怖詞（或是權威網域）、有影視語境、有恐怖分
        //   背景分打 5 折、主題分打 9 折，沒有 +15
        boolean hasTitleCinemaOrHorrorSignal = filmTitleScore > 0.0 || horrorTitleScore > 0.0 || isVerifiedMovieDomain;
        if (topicRelevanceScore > 0.0 && hasTitleCinemaOrHorrorSignal && hasSolidFilmContext && horrorScore > 0.0) {
            double tier2Total = (cappedDomainPurity * 0.5) + (topicRelevanceScore * 0.9) + effectiveAuthorityBonus + totalPenalties;
            this.score = Math.max(0.0, Math.round(tier2Total * 10.0) / 10.0);
            return this.score;
        }

        // 【第三層：通用影視／恐怖語意候選保留層】
        //   條件：只要有任何影視或恐怖字眼
        //   基礎 14 分 + 背景分一半（最多 8）+ 主題分 4 成 + 加分 + 扣分
        //   這一層讓「跟查詢關係較弱」的頁面也能留著當候補，交給 AI 和「待定檔案」區做最後判斷
        if (filmScore > 0.0 || horrorScore > 0.0) {
            double baseCandidateScore = 14.0 + Math.min(8.0, cappedDomainPurity * 0.5) + (topicRelevanceScore * 0.4) + effectiveAuthorityBonus + totalPenalties;
            this.score = Math.max(0.0, Math.round(baseCandidateScore * 10.0) / 10.0);
            return this.score;
        }

<<<<<<< HEAD
        // 完全無關的網頁（既無電影詞也無恐怖詞），直接給 0 分
=======
        // 完全沒有影視或恐怖字眼：0 分（會被 Ranker 過濾掉）
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
        this.score = 0.0;
        return 0.0;
    }

    /**
<<<<<<< HEAD
- 懲罰「免洗網頁」：包含內容農場搬運站、標籤/搜尋聚合列表頁、以及 SEO 關鍵字模板拼接標題。
=======
     * 懲罰「免洗網頁」：包含內容農場搬運站、標籤/搜尋聚合列表頁、以及 SEO 關鍵字模板拼接標題。
     *
     * <ul>
     *   <li>網址屬於內容農場 / 搬運百科 / 購物網站 → -36；</li>
     *   <li>網址是標籤、分類、站內搜尋列表頁 → -34；</li>
     *   <li>標題被分隔符號切成 4 段以上，且含「線上看、劇情介紹、演員表」等 SEO 字眼 → -30。</li>
     * </ul>
     * 三種扣分可以疊加，例如內容農場的標籤頁會同時扣 36 和 34。
     *
     * @param safeTitle 標題（非 null）
     * @return 扣分總和（0 或負數）
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
     */
    private double computeLowQualityAndSpamPenalty(String safeTitle) {
        String lowerUrl = this.url != null ? this.url.toLowerCase() : "";
        String lowerTitle = safeTitle != null ? safeTitle.toLowerCase() : "";
        double penalty = 0.0;

        // 1. 內容農場與自動搬運百科網域
        for (String farm : CONTENT_FARM_DOMAINS) {
            if (lowerUrl.contains(farm)) {
                penalty -= 36.0;
                break;
            }
        }

        // 2. 標籤/分類/站內搜尋結果列表頁（非單篇內容，而是無關片單大雜燴）
        if (AGGREGATOR_URL_PATTERN.matcher(lowerUrl).find()) {
            penalty -= 34.0;
        }

        // 3. SEO 模板拼接標題（例如：「《XX》線上看_劇情介紹_演員表_完整版」或分隔符高達 4 段以上）
        String[] segments = lowerTitle.split("\\s*[_|｜\\-–—]\\s*");
        if (segments.length >= 4 && lowerTitle.matches(".*(線上看|劇情介紹|演員表|完整版|高清|百度百科|中文百科).*")) {
            penalty -= 30.0;
        }

        return penalty;
    }

<<<<<<< HEAD
    // 懲罰「空泛總覽頁」：如果使用者在查特定電影，但網頁標題只是泛泛的「恐怖片推薦」，扣 55 分將其壓到後面
=======
    /**
     * 類型總覽頁懲罰。
     *
     * <p>先取標題第一個分隔符號（- | ｜ 等）前的部分，若它整段就是「恐怖電影」「恐怖片推薦」
     * 「List of horror films」這類泛稱，而且不含使用者的查詢詞 → 扣 55 分。
     * 例：搜「咒怨」時，維基百科的「恐怖電影 - 維基百科」會被扣分；
     * 但如果使用者就是搜「恐怖片推薦」，標題含查詢詞，就不扣。
     *
     * @param safeTitle      標題
     * @param userQueryTerms 查詢詞
     * @return 0 或 -55
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    private double computeGenericOverviewPenalty(String safeTitle, List<String> userQueryTerms) {
        if (safeTitle == null || safeTitle.isBlank() || userQueryTerms == null || userQueryTerms.isEmpty()) {
            return 0.0;
        }
        // 只取標題第一個分隔符號前面的主標題來檢查
        String coreTitle = safeTitle.split("\\s*[-–—|｜]\\s*")[0].trim();
        if (!GENERIC_GENRE_OVERVIEW_TITLE.matcher(coreTitle).matches()) {
            return 0.0;
        }
        boolean titleContainsUserTopic = userQueryTerms.stream()
            .filter(this::isMeaningfulTerm)
            .anyMatch(term -> countKeyword(coreTitle, term) > 0);

        return titleContainsUserTopic ? 0.0 : -55.0;
    }

<<<<<<< HEAD
    // 檢查字典裡的某個關鍵字，是否剛好就是使用者這次輸入的查詢詞（若是，則免除 20 次上限的懲罰）
=======
    /**
     * 判斷某個關鍵字是不是使用者自己查的詞（完全相同，或互相包含）。
     * 用來豁免「出現超過 20 次就歸零」的規則：使用者查的片名在專頁出現很多次是正常的。
     *
     * @param kwName         關鍵字
     * @param userQueryTerms 查詢詞
     * @return 是否屬於使用者查詢的詞
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    private boolean isMatchingUserQueryTerm(String kwName, List<String> userQueryTerms) {
        if (kwName == null || userQueryTerms == null || userQueryTerms.isEmpty()) {
            return false;
        }
        String lowerKw = kwName.trim().toLowerCase();
        for (String term : userQueryTerms) {
            if (term == null || term.isBlank()) continue;
            String lowerTerm = term.trim().toLowerCase();
            if (lowerTerm.equals(lowerKw) || lowerTerm.contains(lowerKw) || lowerKw.contains(lowerTerm)) {
                return true;
            }
        }
        return false;
    }

<<<<<<< HEAD
    // 中文模糊比對輔助：將使用者查詢詞拆成單一中文字（排除「電影、恐怖、線上看」等常見泛用字），
    // 計算有多少核心字元出現在標題（+2分）或內文（+1分）中
=======
    /**
     * 中文單字比對：處理「網頁沒有完整出現查詢詞，但有出現其中的字」的情況。
     *
     * <p>例：查詢「厲陰宅2」，網頁寫「厲陰宅第二集」，完整詞沒命中，但「厲」「陰」「宅」都有出現。
     * 做法是把查詢詞裡的每個中文字拿出來（略過 stopChars 裡「電影」「恐怖」這類泛用字），
     * 出現在標題得 2、只出現在內文得 1。
     *
     * @param safeTitle      標題
     * @param safeBody       內文（摘要 + 整頁內文）
     * @param userQueryTerms 查詢詞
     * @return 命中分數總和；0 代表完全沒有共同的字
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    private int countSharedCoreCharacters(String safeTitle, String safeBody, List<String> userQueryTerms) {
        String titleZone = safeTitle != null ? safeTitle : "";
        String bodyZone = safeBody != null ? safeBody : "";
        String stopChars = "電影恐怖驚悚鬼片推薦線上看解析劇情結局介紹哪裡串流類型歷史發展";
        int hits = 0;

        for (String term : userQueryTerms) {
            if (term == null) continue;
            for (int i = 0; i < term.length(); i++) {
                char ch = term.charAt(i);
                // 確認是中文字元且不在停用字清單內
                if (ch >= '\u4E00' && ch <= '\u9FFF' && stopChars.indexOf(ch) == -1) {
                    if (titleZone.indexOf(ch) != -1) {
                        hits += 2;
                    } else if (bodyZone.indexOf(ch) != -1) {
                        hits += 1;
                    }
                }
            }
        }
        return hits;
    }

<<<<<<< HEAD
    // =========================================================================
    // 子網頁（延伸連結）專用簡化計分法：不比對使用者查詢詞，只評估該子網頁本身的恐怖/影視純度
    // =========================================================================
=======
    /**
     * 子網頁計分（簡化版）。
     *
     * <p>子網頁通常只有連結文字當標題、沒有內文，所以不做查詢命中和三層評分，只算：
     * <ul>
     *   <li>基礎 12 分 + 網域加分（只取正值；盜版站一樣熔斷為 0）；</li>
     *   <li>影視詞：標題一次 4 分、內文一次 1.5 分（乘權重）；</li>
     *   <li>恐怖詞：標題一次 5 分、內文一次 2 分（乘權重）；</li>
     *   <li>負面詞照扣；次數上限規則和主網頁相同（合計 6 次、超過 20 次不計）。</li>
     * </ul>
     * 算完後由 {@link WebTree#selectTopChildren} 用 PriorityQueue 挑前 2 名。
     *
     * @param keywordList 關鍵字權重表
     * @return 子網頁分數
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    public double computeSubPageScore(KeywordList keywordList) {
        String safeTitle = this.title != null ? this.title : "";
        String safeBody = (this.content != null && !this.content.isEmpty())
            ? this.content
            : (this.snippet != null ? this.snippet : "");

        // 同樣先擋掉盜版網站
        double domainAdj = computeDomainAndSourceAdjustment(safeTitle);
        if (domainAdj <= -25.0) {
            this.score = 0.0;
            return 0.0;
        }

        // 給予 12.0 基礎分加上網域信譽分，再累加字典關鍵字得分
        double subTotal = 12.0 + Math.max(0.0, domainAdj);
        for (Keyword kw : keywordList.getKeywords()) {
            int rawTitleMatches = countKeyword(safeTitle, kw.getName());
            int rawBodyMatches = countKeyword(safeBody, kw.getName());
            int rawTotalMatches = rawTitleMatches + rawBodyMatches;
            if (rawTotalMatches == 0) continue;

            if (kw.getCategory() == Keyword.Category.NEGATIVE) {
                subTotal += rawTotalMatches * kw.getWeight();
                continue;
            }

            if (rawTotalMatches > 20) continue;

            int effectiveTitle = rawTitleMatches;
            int effectiveBody = Math.min(rawBodyMatches, Math.max(0, 6 - effectiveTitle));

            switch (kw.getCategory()) {
                case FILM -> subTotal += (effectiveTitle * 4.0 + effectiveBody * 1.5) * kw.getWeight();
                case HORROR, ENTITY -> subTotal += (effectiveTitle * 5.0 + effectiveBody * 2.0) * kw.getWeight();
                default -> {
                }
            }
        }

        this.score = Math.max(0.0, Math.round(subTotal * 10.0) / 10.0);
        return this.score;
    }

<<<<<<< HEAD
    // 影音/串流平台字數補償：因為 Netflix、Disney+ 或 YouTube 頁面通常只有簡短簡介（內文少於 400 字），
    // 若不補償會吃虧，因此只要標題有命中片名，就額外給予 16 ~ 38 分的補償
=======
    /**
     * 影音平台稀疏內文補償。
     *
     * <p>Netflix、YouTube 這類頁面文字很少（多半靠影片和圖片），用關鍵字計分會輸給長篇文章，所以補分：
     * <ul>
     *   <li>正版串流：內文 &lt; 400 字補 38，否則補 22；</li>
     *   <li>YouTube：內文 &lt; 400 字補 28，否則補 16；</li>
     *   <li>完全沒命中查詢詞（matchedDistinctTerms = 0）不補。</li>
     * </ul>
     *
     * <p><b>已知問題：</b>{@code titleHit} 是拿標題去比對標題自己，只要標題不是空的就一定成立，
     * 所以實際上沒有檢查「查詢詞是否出現在標題」，只要內文有命中就會補分。
     *
     * @param safeTitle            標題
     * @param safeBody             內文
     * @param matchedDistinctTerms 有命中的查詢詞數量
     * @return 補償分數
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    private double computeMediaSparseContentCompensation(String safeTitle, String safeBody, int matchedDistinctTerms) {
        if (matchedDistinctTerms == 0) return 0.0;

        String lowerUrl = this.url != null ? this.url.toLowerCase() : "";
        boolean isStreaming = LEGAL_STREAMING_DOMAINS.stream().anyMatch(lowerUrl::contains);
        boolean isVideoPlatform = lowerUrl.contains("youtube.com") || lowerUrl.contains("youtu.be");

        if (!isStreaming && !isVideoPlatform) {
            return 0.0;
        }

        boolean titleHit = countKeyword(safeTitle, safeTitle) > 0 && matchedDistinctTerms >= 1;
        boolean isSparseBody = safeBody == null || safeBody.length() < 400;

        double bonus = 0.0;
        if (isStreaming) {
            bonus += isSparseBody ? 38.0 : 22.0;
        } else if (isVideoPlatform) {
            bonus += isSparseBody ? 28.0 : 16.0;
        }
        return titleHit ? bonus : 0.0;
    }

<<<<<<< HEAD
    // 搜尋意圖精準加分（Intent Boost）：
    // - 使用者搜「XX 線上看」且網頁是正版串流平台 -> 重賞 +110 分，直接推上第一名
    // - 使用者搜「XX 影評/劇情解析」且網頁是權威影評/百科/YouTube -> 獎勵 +75 分
=======
    /**
     * 意圖加分：使用者想做的事和網站類型吻合時大幅加分。
     *
     * <ul>
     *   <li>查詢含「線上看 / 串流 / netflix」等 + 正版串流網站 + 標題含主題 → +110；</li>
     *   <li>查詢含「影評 / 解析 / 結局」等 + 權威影視網站、YouTube 或標題有影評字眼 + 標題含主題 → +75；</li>
     *   <li>都不符合 → 0。</li>
     * </ul>
     * 「標題含主題」指標題出現至少一個不是意圖詞的查詢詞，避免只因「線上看」三個字就加分。
     *
     * @param userQueryTerms 查詢詞
     * @param safeTitle      標題
     * @return 0、75 或 110
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    private double computeIntentBoost(List<String> userQueryTerms, String safeTitle) {
        if (userQueryTerms == null || userQueryTerms.isEmpty()) return 0.0;

        String joinedQuery = String.join(" ", userQueryTerms).toLowerCase();
        String lowerUrl = this.url != null ? this.url.toLowerCase() : "";
        String lowerTitle = safeTitle.toLowerCase();

        boolean wantsToWatch = WATCH_INTENT_SIGNALS.stream().anyMatch(joinedQuery::contains);
        boolean wantsInfo = INFO_INTENT_SIGNALS.stream().anyMatch(joinedQuery::contains);

        boolean isStreamingSite = LEGAL_STREAMING_DOMAINS.stream().anyMatch(lowerUrl::contains);
        boolean isWikiOrReviewSite = AUTHORITY_MOVIE_DOMAINS.stream().anyMatch(lowerUrl::contains)
            || lowerUrl.contains("youtube.com")
            || lowerTitle.contains("影評") || lowerTitle.contains("解析")
            || lowerTitle.contains("劇情") || lowerTitle.contains("維基");

        // 確認網頁標題確實包含「排除意圖詞之後的核心片名」
        boolean titleMatchesCoreSubject = userQueryTerms.stream()
            .filter(t -> !WATCH_INTENT_SIGNALS.contains(t.toLowerCase()) && !INFO_INTENT_SIGNALS.contains(t.toLowerCase()))
            .anyMatch(t -> countKeyword(safeTitle, t) > 0);

        if (wantsToWatch && isStreamingSite && titleMatchesCoreSubject) {
            return 110.0;
        }
        if (wantsInfo && isWikiOrReviewSite && titleMatchesCoreSubject) {
            return 75.0;
        }
        return 0.0;
    }

<<<<<<< HEAD
    // 中文語系親和力加分：只要網頁標題或摘要含有中文字，額外 +10 分，讓中文使用者優先看到中文結果
=======
    /**
     * 華語親和加成：英文查詢時，標題或摘要含中文的網頁 +10 分（分數 &gt; 0 才加）。
     *
     * <p>由 SearchEngine 在英文查詢時呼叫。注意：SearchEngine 是在算完樹的總分之後才呼叫這個方法，
     * 而排序看的是樹的總分（WebNode.nodeScore），所以這 10 分只改到這一頁的 {@code score}，
     * 實際上不會影響排名。
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    public void applyChineseAffinityBoost() {
        if (this.score <= 0.0) return;
        String combined = (this.title != null ? this.title : "") + " " + (this.snippet != null ? this.snippet : "");
        if (HAS_CJK.matcher(combined).find()) {
            this.score = Math.round((this.score + 10.0) * 10.0) / 10.0;
        }
    }

<<<<<<< HEAD
    // 網域與來源信譽評估：盜版重罰 -28 分、正版串流 +22 分、權威影視網站 +14 分
=======
    /**
     * 網域權威度調整（依序檢查，命中第一個就回傳）：
     * <ol>
     *   <li>盜版站訊號（網址或標題）→ -28（會觸發熔斷）；</li>
     *   <li>正版串流平台 → +22；</li>
     *   <li>權威影視資料庫 → +14；</li>
     *   <li>其他 → 0（社群平台、新聞、部落格都中性）。</li>
     * </ol>
     *
     * @param safeTitle 標題
     * @return 調整分數
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    private double computeDomainAndSourceAdjustment(String safeTitle) {
        String lowerUrl = this.url != null ? this.url.toLowerCase() : "";
        String lowerTitle = safeTitle.toLowerCase();

        for (String signal : PIRACY_SIGNALS) {
            if (lowerUrl.contains(signal) || lowerTitle.contains(signal)) {
                return -28.0;
            }
        }

        for (String domain : LEGAL_STREAMING_DOMAINS) {
            if (lowerUrl.contains(domain)) {
                return 22.0;
            }
        }

        for (String domain : AUTHORITY_MOVIE_DOMAINS) {
            if (lowerUrl.contains(domain)) {
                return 14.0;
            }
        }

        return 0.0;
    }

<<<<<<< HEAD
    // 判斷一個查詢詞是否具有實質意義：
    // 過濾掉英文停用詞（如 the, film）以及單一英文字母，但保留「單一中日韓文字」（例如國片《咒》只有一個字，必須保留）
=======
    /**
     * 判斷查詢詞是否有意義、值得拿來計分。
     *
     * <ul>
     *   <li>空字串或停用字（the、movie、horror…）→ 否；</li>
     *   <li>只有一個字：中文、韓文或日文假名 → 是（例如單字片名「咒」）；英文字母或符號 → 否；</li>
     *   <li>其他 → 是。</li>
     * </ul>
     *
     * @param term 查詢詞
     * @return 是否有意義
     */
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    private boolean isMeaningfulTerm(String term) {
        if (term == null) return false;
        String t = term.trim().toLowerCase();
        if (t.isEmpty() || QUERY_STOPWORDS.contains(t)) {
            return false;
        }
        if (t.length() == 1) {
            char ch = t.charAt(0);
            return (ch >= '\u4E00' && ch <= '\u9FFF')
                || (ch >= '\uAC00' && ch <= '\uD7AF')
                || (ch >= '\u3040' && ch <= '\u30FF');
        }
        return true;
    }

<<<<<<< HEAD
    // =========================================================================
    // 以下為各欄位的 Getter 與 Setter（讀取與設定網頁屬性）
    // =========================================================================
=======
    // ---- getter / setter ----
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
    public String getUrl() { return url; }
    public void setUrl(String url) { this.url = url; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getSnippet() { return snippet; }
    public void setSnippet(String snippet) { this.snippet = snippet; }
    public String getContent() { return content; }
    public void setContent(String content) { this.content = content; }
    public double getTavilyScore() { return tavilyScore; }
    public void setTavilyScore(double tavilyScore) { this.tavilyScore = tavilyScore; }
    public double getScore() { return score; }
    public void setScore(double score) { this.score = score; }
}