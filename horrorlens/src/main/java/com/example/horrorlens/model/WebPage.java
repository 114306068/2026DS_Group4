package com.example.horrorlens.model;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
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
    private static final Pattern GENERIC_GENRE_OVERVIEW_TITLE = Pattern.compile(
        "^(恐怖電影|恐怖片|鬼片|驚悚片|靈異電影|恐怖電影列表|恐怖片推薦|恐怖電影推薦|horror\\s*films?|horror\\s*movies?|list\\s+of\\s+horror\\s+films?)$",
        Pattern.CASE_INSENSITIVE
    );
    // 偵測網址是否為標籤頁、分類目錄或站內搜尋結果頁（這類頁面通常是大雜燴，不是單篇深度文章）
    private static final Pattern AGGREGATOR_URL_PATTERN = Pattern.compile(
        "(/(tag|tags|category|categories|topic|topics|label|search|archive|archives)/|[?&](q|s|keyword|keywords|tag|search)=)",
        Pattern.CASE_INSENSITIVE
    );
    // 英文無意義停用詞（在比對使用者查詢詞時忽略，避免因為出現 "the" 或 "movie" 就誤判高度相關）
    private static final java.util.Set<String> QUERY_STOPWORDS =
        java.util.Set.of("the", "and", "for", "with", "from", "movie", "film", "horror");

    // 正版串流平台白名單（命中會大幅加分，讓合法片源優先排在前面）
    private static final List<String> LEGAL_STREAMING_DOMAINS = List.of(
        "netflix.com", "disneyplus.com", "hamivideo.hinet.net", "myvideo.net.tw",
        "video.friday.tw", "catchplay.com", "primevideo.com", "tv.apple.com",
        "max.com", "hbogoasia.tw", "linetv.tw", "ani.gamer.com.tw", "iq.com", "wetv.vip"
    );

    // 權威影視資料庫與專業影評網站白名單（如 IMDb、爛番茄、維基百科、開眼電影網等）
    private static final List<String> AUTHORITY_MOVIE_DOMAINS = List.of(
        "imdb.com", "rottentomatoes.com", "letterboxd.com", "wikipedia.org",
        "atmovies.com.tw", "movies.yahoo.com.tw", "vocus.cc", "themoviedb.org",
        "namu.wiki", "kinolights.com", "watcha.com", "douban.com"
    );

    // 內容農場、自動搬運百科與電商購物網黑名單（命中會大幅扣分，防止洗版）
    private static final List<String> CONTENT_FARM_DOMAINS = List.of(
        "kknews.cc", "read01.com", "iter01.com", "twgreatdaily.com", "daydaynews.cc",
        "inf.news", "sohu.com", "163.com", "toutiao.com", "sina.com.cn",
        "jendow.com.tw", "newton.com.tw", "twwiki.org", "baike.baidu.com",
        "hudong.com", "xuehua.us", "peekme.cc", "coco01.net", "bomb01.com",
        "buzzhand.com", "teepr.com", "360doc.com", "zhidao.baidu.com",
        "laoziliao.net", "shopee.tw", "momoshop.com.tw", "pchome.com.tw", "ruten.com.tw"
    );

    // 盜版影音網站與非法片源特徵詞（一旦命中，該網頁分數會直接歸零淘汰）
    private static final List<String> PIRACY_SIGNALS = List.of(
        "gimy", "xiaoya", "xiaoyakankan", "小鴨", "小鴨看看", "劇迷", "楓林網", "imaple",
        "94i", "泥巴影院", "努努影院", "movieffm", "olevod", "duboku", "獨播庫", "人人影視",
        "bd高清", "hd中字", "hd1080p", "720p", "1080p", "线路", "免費線上看", "線上看小鴨", "無刪減版"
    );

    // 偵測使用者「想看片／找串流平台」的查詢意圖詞
    private static final List<String> WATCH_INTENT_SIGNALS = List.of(
        "線上看", "哪裡看", "哪里看", "串流", "正版", "片源", "觀看", "播放",
        "watch", "streaming", "stream", "netflix", "disney", "hami", "myvideo", "friday"
    );

    // 偵測使用者「想查資料／看劇情解析或影評」的查詢意圖詞
    private static final List<String> INFO_INTENT_SIGNALS = List.of(
        "介紹", "劇情", "解析", "結局", "彩蛋", "影評", "心得", "演員", "百科", "評價",
        "wiki", "review", "explained", "plot", "cast", "ending", "synopsis"
    );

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
    public WebPage(String url, String title, String snippet) {
        this.url = url;
        this.title = title != null ? title : "";
        this.snippet = snippet != null ? snippet : "";
        this.content = "";
        this.tavilyScore = 0.0;
        this.score = 0.0;
    }

    // =========================================================================
    // 關鍵字出現次數計算器（區分英文單字邊界 vs. 中日韓連續文字）
    // =========================================================================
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

    // =========================================================================
    // 核心計分引擎：計算主搜尋結果網頁的綜合得分
    // =========================================================================
    public double computeScore(KeywordList keywordList, List<String> userQueryTerms) {
        String safeTitle = this.title != null ? this.title : "";
        String safeSnippet = this.snippet != null ? this.snippet : "";
        // 永遠保留 Tavily 萃取的高相關摘要 snippet，並合併爬蟲內文避免側邊欄雜訊或反爬蟲遺失主題詞
        String safeBody = (this.content != null && !this.content.isEmpty())
            ? (safeSnippet + " " + this.content).trim()
            : safeSnippet;

        // 初始化各項維度的累加分數
        double filmScore = 0.0;         // 電影語境總分（標題+內文）
        double filmTitleScore = 0.0;    // 電影語境標題分
        double coreHorrorScore = 0.0;   // 第一層核心恐怖分（權重 >= 1.0 的強恐怖詞）
        double tier2HorrorScore = 0.0;  // 第二層次要驚悚分（權重 < 1.0 的弱延伸詞）
        double horrorTitleScore = 0.0;  // 恐怖詞標題分
        double negativeScore = 0.0;     // 負向扣分總計

        // 1. 遍歷整份關鍵字權重表，統計標題與內文命中情況
        for (Keyword kw : keywordList.getKeywords()) {
            int rawTitleMatches = countKeyword(safeTitle, kw.getName());
            int rawBodyMatches = countKeyword(safeBody, kw.getName());
            int rawTotalMatches = rawTitleMatches + rawBodyMatches;

            if (rawTotalMatches == 0) continue;

            // 如果是負向詞（賭博、色情等），無上限直接累加扣分
            if (kw.getCategory() == Keyword.Category.NEGATIVE) {
                negativeScore += rawTotalMatches * kw.getWeight();
                continue;
            }

            boolean isUserInputKeyword = isMatchingUserQueryTerm(kw.getName(), userQueryTerms);

            // 反關鍵字堆砌機制：如果某個詞在網頁裡出現超過 20 次（且不是使用者主動搜的片名），視為 SEO 惡意灌水直接跳過
            if (rawTotalMatches > 20 && !isUserInputKeyword) {
                continue;
            }

            // 單一關鍵字上限封頂（標題 + 內文最多只採計 6 次），防止長篇文章靠次數取勝
            int effectiveTitleMatches = rawTitleMatches;
            int remainingCap = Math.max(0, 6 - effectiveTitleMatches);
            int effectiveBodyMatches = Math.min(rawBodyMatches, remainingCap);

            // 依照關鍵字分類與位置（標題 ×5 倍、內文 ×2 倍）計算得分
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

        // 3. 檢查網域信譽：若偵測到盜版站（domainAdjustment <= -25），直接判 0 分淘汰出局
        double domainAdjustment = computeDomainAndSourceAdjustment(safeTitle);
        if (domainAdjustment <= -25.0) {
            this.score = 0.0;
            return 0.0;
        }

        // 4. 計算各項情境加分與低質網頁懲罰
        double intentAdjustment = computeIntentBoost(userQueryTerms, safeTitle);
        double mediaCompensation = computeMediaSparseContentCompensation(safeTitle, safeBody, matchedDistinctTerms);
        double genericOverviewPenalty = computeGenericOverviewPenalty(safeTitle, userQueryTerms);
        double spamPenalty = computeLowQualityAndSpamPenalty(safeTitle);

        // 判斷該網頁是否具備紮實的「電影語境」
        boolean isVerifiedMovieDomain = domainAdjustment >= 10.0;
        boolean hasSolidFilmContext = isVerifiedMovieDomain || filmTitleScore > 0.0 || filmScore >= 2.0;

        // 泛用恐怖／電影背景詞只作為領域入場券，上限壓低至 16.0
        double cappedDomainPurity = Math.min(16.0, filmScore + horrorScore);

        // 5. 計算「主題相關度 (topicRelevanceScore)」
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

        // 彙整所有正面權威/意圖/語意加分，以及所有負面懲罰扣分
        double effectiveAuthorityBonus = domainAdjustment + intentAdjustment + mediaCompensation + tavilySemanticBonus;
        double totalPenalties = negativeScore + genericOverviewPenalty + spamPenalty;

        // 7. 三層分級結算（確保純恐怖片相關網頁排最前，次要驚悚居次，擦邊球墊底）
        // 【第一層：純恐怖／驚悚電影主力層】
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
        boolean hasTitleCinemaOrHorrorSignal = filmTitleScore > 0.0 || horrorTitleScore > 0.0 || isVerifiedMovieDomain;
        if (topicRelevanceScore > 0.0 && hasTitleCinemaOrHorrorSignal && hasSolidFilmContext && horrorScore > 0.0) {
            double tier2Total = (cappedDomainPurity * 0.5) + (topicRelevanceScore * 0.9) + effectiveAuthorityBonus + totalPenalties;
            this.score = Math.max(0.0, Math.round(tier2Total * 10.0) / 10.0);
            return this.score;
        }

        // 【第三層：通用影視／恐怖語意候選保留層】
        if (filmScore > 0.0 || horrorScore > 0.0) {
            double baseCandidateScore = 14.0 + Math.min(8.0, cappedDomainPurity * 0.5) + (topicRelevanceScore * 0.4) + effectiveAuthorityBonus + totalPenalties;
            this.score = Math.max(0.0, Math.round(baseCandidateScore * 10.0) / 10.0);
            return this.score;
        }

        // 完全無關的網頁（既無電影詞也無恐怖詞），直接給 0 分
        this.score = 0.0;
        return 0.0;
    }

    /**
- 懲罰「免洗網頁」：包含內容農場搬運站、標籤/搜尋聚合列表頁、以及 SEO 關鍵字模板拼接標題。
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

    // 懲罰「空泛總覽頁」：如果使用者在查特定電影，但網頁標題只是泛泛的「恐怖片推薦」，扣 55 分將其壓到後面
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

    // 檢查字典裡的某個關鍵字，是否剛好就是使用者這次輸入的查詢詞（若是，則免除 20 次上限的懲罰）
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

    // 中文模糊比對輔助：將使用者查詢詞拆成單一中文字（排除「電影、恐怖、線上看」等常見泛用字），
    // 計算有多少核心字元出現在標題（+2分）或內文（+1分）中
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

    // =========================================================================
    // 子網頁（延伸連結）專用簡化計分法：不比對使用者查詢詞，只評估該子網頁本身的恐怖/影視純度
    // =========================================================================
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

    // 影音/串流平台字數補償：因為 Netflix、Disney+ 或 YouTube 頁面通常只有簡短簡介（內文少於 400 字），
    // 若不補償會吃虧，因此只要標題有命中片名，就額外給予 16 ~ 38 分的補償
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

    // 搜尋意圖精準加分（Intent Boost）：
    // - 使用者搜「XX 線上看」且網頁是正版串流平台 -> 重賞 +110 分，直接推上第一名
    // - 使用者搜「XX 影評/劇情解析」且網頁是權威影評/百科/YouTube -> 獎勵 +75 分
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

    // 中文語系親和力加分：只要網頁標題或摘要含有中文字，額外 +10 分，讓中文使用者優先看到中文結果
    public void applyChineseAffinityBoost() {
        if (this.score <= 0.0) return;
        String combined = (this.title != null ? this.title : "") + " " + (this.snippet != null ? this.snippet : "");
        if (HAS_CJK.matcher(combined).find()) {
            this.score = Math.round((this.score + 10.0) * 10.0) / 10.0;
        }
    }

    // 網域與來源信譽評估：盜版重罰 -28 分、正版串流 +22 分、權威影視網站 +14 分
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

    // 判斷一個查詢詞是否具有實質意義：
    // 過濾掉英文停用詞（如 the, film）以及單一英文字母，但保留「單一中日韓文字」（例如國片《咒》只有一個字，必須保留）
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

    // =========================================================================
    // 以下為各欄位的 Getter 與 Setter（讀取與設定網頁屬性）
    // =========================================================================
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