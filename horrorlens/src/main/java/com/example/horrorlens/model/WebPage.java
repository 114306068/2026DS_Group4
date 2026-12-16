package com.example.horrorlens.model;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 網頁節點資料與計分模型 (WebPage)：
 * 1. 具備「主題關聯主導 × 背景詞飽和上限」正交權重分配模型：
 *    - 泛用背景詞（恐怖、電影）設定飽和上限（32.0），防止維基總覽或大雜燴片單靠重複出現背景詞灌水霸榜；
 *    - 若使用者有輸入查詢詞，網頁必須具備「字面命中」或「核心實詞字根關聯」才予以計分，
 *      零主題關聯的純背景網頁直接歸零淘汰，確保無 AI 時純規則也絕不拿無關恐怖片充數。
 * 2. 具備「搜尋意圖動態加權 (Intent-Aware Boost)」與盜版網站零容忍淘汰。
 *
 * <p>主網頁計分 {@link #computeScore} 的整體流程：
 * <ol>
 *   <li>關鍵字掃描：逐一比對 KeywordList，分別累加「影視分」「核心恐怖分 (權重 &ge; 1.0)」
 *       「第二層恐怖分 (權重 &lt; 1.0)」「負向分」，標題命中倍率高於內文；</li>
 *   <li>查詢詞命中：使用者輸入拆出的詞在標題 / 內文出現幾次（有上限），得到 queryScore；</li>
 *   <li>網域調整：盜版站直接 0 分；正版串流 +22、權威影視站 +14、社群平台 -3；</li>
 *   <li>意圖加權：查「線上看」且是正版串流的該片頁面 +110；查「介紹 / 影評」且是百科影評的該片頁面 +75；</li>
 *   <li>影音補償：串流 / YouTube 頁面內文少但標題命中時補分，避免被長篇文章壓過；</li>
 *   <li>分層判定：
 *     <ul>
 *       <li>第一層（純恐怖電影主力層）：核心恐怖分 &ge; 2.4 且有影視語境 → 有主題關聯就給滿分 +15；</li>
 *       <li>第二層（一般電影 / 次要驚悚）：有主題關聯、標題或網域有影視訊號、且有恐怖分 → 打折計分；</li>
 *       <li>其餘一律 0 分（會被 Ranker 過濾掉）。</li>
 *     </ul>
 *   </li>
 * </ol>
 *
 * <p>本類別同時也是資料容器：保存網址、標題、摘要（Tavily 給的）、內文（Jsoup 抓的）與最新分數。
 * 注意：同一個 WebPage 物件可能在多個執行緒中被讀寫（例如 AI 排序與子網頁補抓並行），本類別沒有做同步。
 */
public class WebPage {

    /** 英文關鍵字的邊界比對正規表示式快取（key = 小寫關鍵字），避免每次重新編譯 */
    private static final Map<String, Pattern> WORD_PATTERNS = new ConcurrentHashMap<>();
    /** 判斷關鍵字是否含英數字：含的話要用「單字邊界」比對，否則直接子字串比對 */
    private static final Pattern HAS_LATIN = Pattern.compile("[A-Za-z0-9]");
    /** 判斷文字是否含中日韓漢字，用於英文查詢時的華語偏好加分 */
    private static final Pattern HAS_CJK = Pattern.compile("[\\u4E00-\\u9FFF]");
    /** 查詢詞停用字：這些詞太泛用，不算「命中使用者查詢」 */
    private static final java.util.Set<String> QUERY_STOPWORDS =
        java.util.Set.of("the", "and", "for", "with", "from", "movie", "film", "horror");

    /** 合法串流平台網域：網域加分 +22，且符合「想觀看」意圖時可再加 +110 */
    private static final List<String> LEGAL_STREAMING_DOMAINS = List.of(
        "netflix.com", "disneyplus.com", "hamivideo.hinet.net", "myvideo.net.tw",
        "video.friday.tw", "catchplay.com", "primevideo.com", "tv.apple.com",
        "max.com", "hbogoasia.tw", "linetv.tw", "ani.gamer.com.tw", "iq.com", "wetv.vip"
    );

    /** 權威影視資料網域（IMDb、維基、開眼等）：網域加分 +14，且符合「想看介紹」意圖時可再加 +75 */
    private static final List<String> AUTHORITY_MOVIE_DOMAINS = List.of(
        "imdb.com", "rottentomatoes.com", "letterboxd.com", "wikipedia.org",
        "atmovies.com.tw", "movies.yahoo.com.tw", "vocus.cc", "themoviedb.org",
        "namu.wiki", "kinolights.com", "watcha.com"
    );

    /** 社群平台網域：內容品質不穩定，網域調整 -3 */
    private static final List<String> SOCIAL_MEDIA_DOMAINS = List.of(
        "instagram.com", "tiktok.com", "threads.net", "threads.com", "twitter.com", "x.com"
    );

    /**
     * 盜版訊號：網址或標題含任一字串即判定為盜版站，網域調整 -28，
     * 主網頁與子網頁計分都會因此直接歸零（門檻為 &le; -25）。
     * 注意 "720p"、"1080p" 這類字串也會讓正常的預告片頁面被誤判。
     */
    private static final List<String> PIRACY_SIGNALS = List.of(
        "gimy", "xiaoya", "xiaoyakankan", "小鴨", "小鴨看看", "劇迷", "楓林網", "imaple",
        "94i", "泥巴影院", "努努影院", "movieffm", "olevod", "duboku", "獨播庫", "人人影視",
        "bd高清", "hd中字", "hd1080p", "720p", "1080p", "线路", "免費線上看", "線上看小鴨", "無刪減版"
    );

    /** 「想觀看」意圖詞：查詢中含這些詞時，正版串流平台的該片頁面會大幅加分 */
    private static final List<String> WATCH_INTENT_SIGNALS = List.of(
        "線上看", "哪裡看", "哪里看", "串流", "正版", "片源", "觀看", "播放",
        "watch", "streaming", "stream", "netflix", "disney", "hami", "myvideo", "friday"
    );

    /** 「想看介紹」意圖詞：查詢中含這些詞時，百科與影評網站的該片頁面會大幅加分 */
    private static final List<String> INFO_INTENT_SIGNALS = List.of(
        "介紹", "劇情", "解析", "結局", "彩蛋", "影評", "心得", "演員", "百科", "評價",
        "wiki", "review", "explained", "plot", "cast", "ending", "synopsis"
    );

    /** 網頁網址 */
    private String url;
    /** 網頁標題（Tavily 回傳，抓到 HTML 後會改用 og:title 或 &lt;title&gt;） */
    private String title;
    /** 搜尋摘要（Tavily 回傳的 content 欄位，經過清洗），用於畫面顯示 */
    private String snippet;
    /** 網頁內文（Jsoup 抓回的 meta 描述 + 正文前 3500 字）；沒抓到時計分會改用 snippet */
    private String content;
    /** 最近一次計算出的分數 */
    private double score;

    /**
     * 建立網頁資料；title 與 snippet 傳入 null 時會轉成空字串，內文與分數初始為空與 0。
     *
     * @param url     網址
     * @param title   標題
     * @param snippet 摘要
     */
    public WebPage(String url, String title, String snippet) {
        this.url = url;
        this.title = title != null ? title : "";
        this.snippet = snippet != null ? snippet : "";
        this.content = "";
        this.score = 0.0;
    }

    /**
     * 計算關鍵字在文字中出現的次數（不分大小寫）。
     * <ul>
     *   <li>關鍵字含英數字：用「前後不是英數字」的邊界比對，避免 "it" 命中 "with" 或 "saw" 命中 "sawdust"；</li>
     *   <li>純中日韓泰等文字：直接子字串比對，每次命中後跳過整個關鍵字長度（不重疊計算）。</li>
     * </ul>
     * 為 public 是因為 RelativeKeywordExtractor 也會借用這個比對邏輯。
     *
     * @param text    要搜尋的文字
     * @param keyword 關鍵字
     * @return 出現次數；任一參數為 null 或空字串時回傳 0
     */
    public int countKeyword(String text, String keyword) {
        if (text == null || text.isEmpty() || keyword == null || keyword.isEmpty()) {
            return 0;
        }
        String lowerText = text.toLowerCase();
        String lowerKey = keyword.toLowerCase();

        if (HAS_LATIN.matcher(lowerKey).find()) {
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

        int count = 0;
        int idx = 0;
        while ((idx = lowerText.indexOf(lowerKey, idx)) != -1) {
            count++;
            idx += lowerKey.length();
        }
        return count;
    }

    /**
     * 主網頁計分（整體流程見類別說明）。結果會寫回 {@link #score} 並回傳。
     *
     * <p>主要門檻與數值：
     * <ul>
     *   <li>每個關鍵字在標題最多算 3 次、內文最多算 6 次，避免同一個詞洗版；</li>
     *   <li>每個查詢詞在標題最多算 2 次（×10 分）、內文最多 5 次（×4.5 分）；</li>
     *   <li>「影視分 + 恐怖分」合計最多 32 分（背景詞飽和上限）；</li>
     *   <li>主題關聯分 = queryScore × 1.65；沒直接命中查詢詞時，若核心恐怖分 &ge; 4.5，
     *       可改用中文單字比對 {@link #countSharedCoreCharacters} 補 34–52 分；</li>
     *   <li>使用者有輸入查詢詞、但網頁完全沒有主題關聯 → 直接 0 分。</li>
     * </ul>
     *
     * @param keywordList    關鍵字權重表
     * @param userQueryTerms 使用者查詢拆出的計分詞（完整查詢 + 以空白切開的各段），可為 null
     * @return 計算後的分數（&ge; 0，四捨五入到小數第一位）
     */
    public double computeScore(KeywordList keywordList, List<String> userQueryTerms) {
        // 有 Jsoup 抓到的內文就用內文，否則退回 Tavily 摘要
        String safeTitle = this.title != null ? this.title : "";
        String safeBody = (this.content != null && !this.content.isEmpty())
            ? this.content
            : (this.snippet != null ? this.snippet : "");

        double filmScore = 0.0;         // 影視分（標題 + 內文）
        double filmTitleScore = 0.0;    // 影視分中只來自標題的部分，用來判斷「標題是否明確在談電影」
        double coreHorrorScore = 0.0;   // 核心恐怖分：權重 >= 1.0 的恐怖詞
        double tier2HorrorScore = 0.0;  // 第二層恐怖分：權重 < 1.0 的弱訊號詞
        double horrorTitleScore = 0.0;  // 恐怖分中只來自標題的部分
        double negativeScore = 0.0;     // 負向分（為負數）

        // 步驟 1：掃描所有關鍵字，依分類累加各項分數
        for (Keyword kw : keywordList.getKeywords()) {
            int titleMatches = Math.min(countKeyword(safeTitle, kw.getName()), 3);
            int bodyMatches = Math.min(countKeyword(safeBody, kw.getName()), 6);

            if (titleMatches == 0 && bodyMatches == 0) continue;

            switch (kw.getCategory()) {
                case FILM -> {
                    filmTitleScore += (titleMatches * 5.0) * kw.getWeight();
                    filmScore += (titleMatches * 5.0 + bodyMatches * 2.0) * kw.getWeight();
                }
                case HORROR, ENTITY -> {
                    horrorTitleScore += (titleMatches * 4.0) * kw.getWeight();
                    double pts = (titleMatches * 4.0 + bodyMatches * 2.0) * kw.getWeight();
                    if (kw.getWeight() >= 1.0) {
                        coreHorrorScore += pts;
                    } else {
                        tier2HorrorScore += pts;
                    }
                }
                case NEGATIVE -> negativeScore += (titleMatches + bodyMatches) * kw.getWeight();
            }
        }

        double horrorScore = coreHorrorScore + tier2HorrorScore;
        double queryScore = 0.0;
        int matchedDistinctTerms = 0;   // 有命中的「不同」查詢詞數量

        // 步驟 2：計算使用者查詢詞的命中分數（略過長度 < 2 或停用字的詞）
        if (userQueryTerms != null) {
            for (String term : userQueryTerms) {
                if (!isMeaningfulTerm(term)) continue;
                int qTitle = Math.min(countKeyword(safeTitle, term), 2);
                int qBody = Math.min(countKeyword(safeBody, term), 5);
                if (qTitle > 0 || qBody > 0) {
                    matchedDistinctTerms++;
                    queryScore += (qTitle * 10.0 + qBody * 4.5);
                }
            }
        }

        // 步驟 3：網域調整；盜版站 (-28) 直接淘汰
        double domainAdjustment = computeDomainAndSourceAdjustment(safeTitle);
        if (domainAdjustment <= -25.0) {
            this.score = 0.0;
            return 0.0;
        }

        // 步驟 4、5：搜尋意圖加權與影音平台稀疏內文補償
        double intentAdjustment = computeIntentBoost(userQueryTerms, safeTitle);
        double mediaCompensation = computeMediaSparseContentCompensation(safeTitle, safeBody, matchedDistinctTerms, userQueryTerms);

        // 是否為權威影視站或正版串流站（網域加分 >= 14）
        boolean isVerifiedMovieDomain = domainAdjustment >= 14.0;
        // 是否具備「確實在談電影」的語境：權威網域、標題有影視詞，或內文影視分夠高
        boolean hasSolidFilmContext = isVerifiedMovieDomain || filmTitleScore > 0.0 || filmScore >= 4.0;

        // 1. 背景領域純度分（設定飽和上限 32.0，防止「恐怖電影」四個字在維基或片單中重複出現導致分數無限灌水）
        double cappedDomainPurity = Math.min(32.0, filmScore + horrorScore);

        // 2. 主題關聯度分（佔總分核心主導地位！）
        double topicRelevanceScore = 0.0;
        if (matchedDistinctTerms > 0) {
            topicRelevanceScore = queryScore * 1.65;
        } else if (userQueryTerms != null && !userQueryTerms.isEmpty() && coreHorrorScore >= 4.5) {
            int sharedRootHits = countSharedCoreCharacters(safeTitle, safeBody, userQueryTerms);
            if (sharedRootHits > 0) {
                topicRelevanceScore = 34.0 + Math.min(sharedRootHits, 3) * 6.0;
            }
        }

        // 3. 權威、意圖與影音補償的總加分
        double effectiveAuthorityBonus = domainAdjustment + intentAdjustment + mediaCompensation;

        // 步驟 6：分層判定
        // 【第一層：純恐怖電影主力層】必須具備實質核心恐怖語境 + 影視語境 + 主題關聯（零關聯網頁直接歸零，不拿無關片充數）
        if (coreHorrorScore >= 2.4 && hasSolidFilmContext) {
            if (topicRelevanceScore > 0.0) {
                // 有主題關聯：全額計分，並給純恐怖片 +15 的類型純度加分
                double total = cappedDomainPurity + topicRelevanceScore + effectiveAuthorityBonus + negativeScore + 15.0;
                this.score = Math.max(0.0, Math.round(total * 10.0) / 10.0);
                return this.score;
            } else if (userQueryTerms == null || userQueryTerms.isEmpty()) {
                // 沒有查詢詞：只看背景純度與權威加分（目前搜尋流程一定會帶查詢詞，此分支幾乎不會走到）
                double total = cappedDomainPurity + effectiveAuthorityBonus + negativeScore;
                this.score = Math.max(0.0, Math.round(total * 10.0) / 10.0);
                return this.score;
            } else {
                // 有查詢詞但完全無關：淘汰，不拿無關恐怖片充數
                this.score = 0.0;
                return 0.0;
            }
        }

        // 【第二層：一般電影／次要驚悚降級層】必須具備主題關聯且標題/網域有明確影視訊號
        boolean hasTitleCinemaOrHorrorSignal = filmTitleScore > 0.0 || horrorTitleScore > 0.0 || isVerifiedMovieDomain;
        if (topicRelevanceScore > 0.0 && hasTitleCinemaOrHorrorSignal && hasSolidFilmContext && horrorScore > 0.0) {
            // 背景純度打 6 折、主題關聯打 85 折，且沒有 +15 純度加分，讓它排在純恐怖片之後
            double tier2Total = (cappedDomainPurity * 0.6) + (topicRelevanceScore * 0.85) + effectiveAuthorityBonus + negativeScore;
            this.score = Math.max(0.0, Math.round(tier2Total * 10.0) / 10.0);
            return this.score;
        }

        // 兩層都不符合：淘汰
        this.score = 0.0;
        return 0.0;
    }

    /**
     * 計算網頁標題與前 120 字核心導言中，與使用者查詢詞共享的非停用實詞中文字根命中次數。
     *
     * <p>用途：查詢詞沒有原封不動出現在網頁裡時（例如查「髮廊」，網頁寫「理髮店」），
     * 用「逐字比對」找出部分關聯。
     * <ul>
     *   <li>只比對 CJK 漢字，且略過「電影、恐怖、推薦、劇情…」等泛用字；</li>
     *   <li>字出現在標題 +2，只出現在內文前 120 字 +1；</li>
     *   <li>同一個字在多個查詢詞中出現會重複計算（查詢詞清單包含完整查詢與切開的各段）。</li>
     * </ul>
     *
     * @return 命中次數加權總和
     */
    private int countSharedCoreCharacters(String safeTitle, String safeBody, List<String> userQueryTerms) {
        String titleZone = safeTitle != null ? safeTitle : "";
        String bodyZone = (safeBody != null && safeBody.length() > 120) ? safeBody.substring(0, 120) : (safeBody != null ? safeBody : "");
        String stopChars = "電影恐怖驚悚鬼片推薦線上看解析劇情結局介紹哪裡串流類型歷史發展";
        int hits = 0;

        for (String term : userQueryTerms) {
            if (term == null) continue;
            for (int i = 0; i < term.length(); i++) {
                char ch = term.charAt(i);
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

    /**
     * 計算子網頁獨立關聯分數（供 WebTree.selectTopChildren 的 PriorityQueue 排序）。
     *
     * <p>與主網頁計分不同，這裡不看使用者查詢詞、沒有分層門檻，公式較寬鬆：
     * <ul>
     *   <li>基礎分 12 + 網域加分（只取正值）；</li>
     *   <li>影視詞：標題 ×4、內文 ×1.5；恐怖詞：標題 ×5、內文 ×2；負向詞：每次命中扣權重；</li>
     *   <li>盜版站直接 0 分。</li>
     * </ul>
     * 由於有 12 分基礎分，只要不是盜版或大量負向詞，子網頁通常都會大於 0。
     * DOM 抓到的子連結只有連結文字當標題、沒有內文，所以分數主要取決於連結文字。
     *
     * @param keywordList 關鍵字權重表
     * @return 計算後的分數（&ge; 0）
     */
    public double computeSubPageScore(KeywordList keywordList) {
        String safeTitle = this.title != null ? this.title : "";
        String safeBody = (this.content != null && !this.content.isEmpty())
            ? this.content
            : (this.snippet != null ? this.snippet : "");

        double domainAdj = computeDomainAndSourceAdjustment(safeTitle);
        if (domainAdj <= -25.0) {
            this.score = 0.0;
            return 0.0;
        }

        double subTotal = 12.0 + Math.max(0.0, domainAdj);
        for (Keyword kw : keywordList.getKeywords()) {
            int titleMatches = Math.min(countKeyword(safeTitle, kw.getName()), 3);
            int bodyMatches = Math.min(countKeyword(safeBody, kw.getName()), 5);
            if (titleMatches == 0 && bodyMatches == 0) continue;

            switch (kw.getCategory()) {
                case FILM -> subTotal += (titleMatches * 4.0 + bodyMatches * 1.5) * kw.getWeight();
                case HORROR, ENTITY -> subTotal += (titleMatches * 5.0 + bodyMatches * 2.0) * kw.getWeight();
                case NEGATIVE -> subTotal += (titleMatches + bodyMatches) * kw.getWeight();
            }
        }

        this.score = Math.max(0.0, Math.round(subTotal * 10.0) / 10.0);
        return this.score;
    }

    /**
     * 影音與串流平台稀疏內文補償：
     * Netflix、YouTube 等頁面多為前端渲染，爬蟲抓不到長篇內文，
     * 在「字數次數」上會被三千字的部落格影評碾壓，所以給予結構補償分。
     *
     * <ul>
     *   <li>沒有命中任何查詢詞 → 0；</li>
     *   <li>正版串流：內文 &lt; 400 字補 38，否則補 22；</li>
     *   <li>YouTube：內文 &lt; 400 字補 28，否則補 16。</li>
     * </ul>
     *
     * <p>只有「標題」含有查詢中的片名或主題詞時才給補償，避免只是頁尾推薦或內文順帶提到的頁面也被加分
     * （例如搜《咒》時，推薦區出現「咒」的《牛首村》Netflix 頁面不補分）。
     * 比對時略過長度不足 2 的詞、停用字，以及「線上看」「影評」這類意圖詞（它們常出現在任何串流或影評頁的標題中）。
     *
     * @param safeTitle            網頁標題
     * @param safeBody             網頁內文（沒有時為摘要）
     * @param matchedDistinctTerms 標題或內文命中的不同查詢詞數量
     * @param userQueryTerms       使用者查詢拆出的計分詞
     * @return 補償分數
     */
    private double computeMediaSparseContentCompensation(
        String safeTitle, String safeBody, int matchedDistinctTerms, List<String> userQueryTerms
    ) {
        if (matchedDistinctTerms == 0) return 0.0;

        String lowerUrl = this.url != null ? this.url.toLowerCase() : "";
        boolean isStreaming = LEGAL_STREAMING_DOMAINS.stream().anyMatch(lowerUrl::contains);
        boolean isVideoPlatform = lowerUrl.contains("youtube.com") || lowerUrl.contains("youtu.be");

        if (!isStreaming && !isVideoPlatform) {
            return 0.0;
        }

        // 標題必須含有至少一個有意義、且不是意圖詞的查詢詞
        boolean titleHit = userQueryTerms != null && userQueryTerms.stream()
            .filter(this::isMeaningfulTerm)
            .filter(t -> !WATCH_INTENT_SIGNALS.contains(t.trim().toLowerCase())
                && !INFO_INTENT_SIGNALS.contains(t.trim().toLowerCase()))
            .anyMatch(t -> countKeyword(safeTitle, t) > 0);
        boolean isSparseBody = safeBody == null || safeBody.length() < 400;

        double bonus = 0.0;
        if (isStreaming) {
            bonus += isSparseBody ? 38.0 : 22.0;
        } else if (isVideoPlatform) {
            bonus += isSparseBody ? 28.0 : 16.0;
        }
        return titleHit ? bonus : 0.0;
    }

    /**
     * 搜尋意圖動態加權 (Intent-Aware Boost)：依使用者「想做什麼」把最合適的網站推到最前面。
     *
     * <ul>
     *   <li>查詢含「線上看 / 哪裡看 / 串流…」，且本頁是正版串流平台、標題含片名 → +110（穩居第一）；</li>
     *   <li>查詢含「介紹 / 劇情 / 影評…」，且本頁是百科、影評站或 YouTube（或標題含影評、解析等字）、
     *       標題含片名 → +75；</li>
     *   <li>其他情況 → 0。</li>
     * </ul>
     * 「標題含片名」是指：查詢詞中去掉意圖詞之後，至少有一個詞出現在標題裡，
     * 用來避免搜《咒》卻把其他片的串流頁推上第一。
     *
     * @return 意圖加權分數
     */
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

    /**
     * 華語偏好加分：使用者輸入英文時，網站主要服務繁中使用者，
     * 所以標題或摘要含中文的網頁再 +10 分。分數為 0 的網頁不加分（不會被救回來）。
     *
     * <p>注意：本方法直接修改 {@link #score}；若之後又呼叫 computeScore，加分會被覆蓋，
     * 所以 SearchEngine 會在重新計分後再呼叫一次。
     */
    public void applyChineseAffinityBoost() {
        if (this.score <= 0.0) return;
        String combined = (this.title != null ? this.title : "") + " " + (this.snippet != null ? this.snippet : "");
        if (HAS_CJK.matcher(combined).find()) {
            this.score = Math.round((this.score + 10.0) * 10.0) / 10.0;
        }
    }

    /**
     * 依網址與標題判斷網站來源並給予調整分數，依序檢查、命中即回傳：
     * <ol>
     *   <li>盜版訊號（網址或標題）→ -28（呼叫端會據此直接淘汰）；</li>
     *   <li>社群平台 → -3；</li>
     *   <li>正版串流平台 → +22；</li>
     *   <li>權威影視網站 → +14；</li>
     *   <li>其他 → 0。</li>
     * </ol>
     * 比對方式是「網址包含網域字串」，不是嚴格比對主機名稱。
     *
     * @return 網域調整分數
     */
    private double computeDomainAndSourceAdjustment(String safeTitle) {
        String lowerUrl = this.url != null ? this.url.toLowerCase() : "";
        String lowerTitle = safeTitle.toLowerCase();

        for (String signal : PIRACY_SIGNALS) {
            if (lowerUrl.contains(signal) || lowerTitle.contains(signal)) {
                return -28.0;
            }
        }

        for (String domain : SOCIAL_MEDIA_DOMAINS) {
            if (lowerUrl.contains(domain)) {
                return -3.0;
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

    /**
     * 判斷查詢詞是否值得計分：長度至少 2 個字元，且不是停用字。
     * 因此單一中文字的查詢（例如只輸入「咒」）不會被當成命中詞。
     */
    private boolean isMeaningfulTerm(String term) {
        if (term == null) return false;
        String t = term.trim().toLowerCase();
        return t.length() >= 2 && !QUERY_STOPWORDS.contains(t);
    }

    // ===== 一般 getter / setter =====

    public String getUrl() { return url; }
    public void setUrl(String url) { this.url = url; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public String getSnippet() { return snippet; }
    public void setSnippet(String snippet) { this.snippet = snippet; }
    public String getContent() { return content; }
    public void setContent(String content) { this.content = content; }
    public double getScore() { return score; }
    public void setScore(double score) { this.score = score; }
}