package com.example.horrorlens.model;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 網頁節點資料與計分模型 (WebPage)：
 * 1. 核心恐怖詞標題權重 5 倍，單一關鍵詞（標題＋內文合計）最高只計算 6 次，超過 20 次整詞歸零；
 * 2. 融合 Tavily 原生語意相關度分數 (tavilyScore)，確保使用外文片名的相關報導（如《The Golden Fork》）不會被純字面計分埋沒；
 * 3. 封頂查詢詞標題命中次數（最多 1 次）並懲罰免洗網頁（內容農場搬運站、標籤聚合頁、SEO 模板灌水標題）。
 */
public class WebPage {

    private static final Map<String, Pattern> WORD_PATTERNS = new ConcurrentHashMap<>();
    private static final Pattern HAS_LATIN = Pattern.compile("[A-Za-z0-9]");
    private static final Pattern HAS_CJK = Pattern.compile("[\\u4E00-\\u9FFF]");
    private static final Pattern GENERIC_GENRE_OVERVIEW_TITLE = Pattern.compile(
        "^(恐怖電影|恐怖片|鬼片|驚悚片|靈異電影|恐怖電影列表|恐怖片推薦|恐怖電影推薦|horror\\s*films?|horror\\s*movies?|list\\s+of\\s+horror\\s+films?)$",
        Pattern.CASE_INSENSITIVE
    );
    private static final Pattern AGGREGATOR_URL_PATTERN = Pattern.compile(
        "(/(tag|tags|category|categories|topic|topics|label|search|archive|archives)/|[?&](q|s|keyword|keywords|tag|search)=)",
        Pattern.CASE_INSENSITIVE
    );
    private static final java.util.Set<String> QUERY_STOPWORDS =
        java.util.Set.of("the", "and", "for", "with", "from", "movie", "film", "horror");

    private static final List<String> LEGAL_STREAMING_DOMAINS = List.of(
        "netflix.com", "disneyplus.com", "hamivideo.hinet.net", "myvideo.net.tw",
        "video.friday.tw", "catchplay.com", "primevideo.com", "tv.apple.com",
        "max.com", "hbogoasia.tw", "linetv.tw", "ani.gamer.com.tw", "iq.com", "wetv.vip"
    );

    private static final List<String> AUTHORITY_MOVIE_DOMAINS = List.of(
        "imdb.com", "rottentomatoes.com", "letterboxd.com", "wikipedia.org",
        "atmovies.com.tw", "movies.yahoo.com.tw", "vocus.cc", "themoviedb.org",
        "namu.wiki", "kinolights.com", "watcha.com", "douban.com"
    );

    private static final List<String> CONTENT_FARM_DOMAINS = List.of(
        "kknews.cc", "read01.com", "iter01.com", "twgreatdaily.com", "daydaynews.cc",
        "inf.news", "sohu.com", "163.com", "toutiao.com", "sina.com.cn",
        "jendow.com.tw", "newton.com.tw", "twwiki.org", "baike.baidu.com",
        "hudong.com", "xuehua.us", "peekme.cc", "coco01.net", "bomb01.com",
        "buzzhand.com", "teepr.com", "360doc.com", "zhidao.baidu.com",
        "laoziliao.net", "shopee.tw", "momoshop.com.tw", "pchome.com.tw", "ruten.com.tw"
    );

    private static final List<String> PIRACY_SIGNALS = List.of(
        "gimy", "xiaoya", "xiaoyakankan", "小鴨", "小鴨看看", "劇迷", "楓林網", "imaple",
        "94i", "泥巴影院", "努努影院", "movieffm", "olevod", "duboku", "獨播庫", "人人影視",
        "bd高清", "hd中字", "hd1080p", "720p", "1080p", "线路", "免費線上看", "線上看小鴨", "無刪減版"
    );

    private static final List<String> WATCH_INTENT_SIGNALS = List.of(
        "線上看", "哪裡看", "哪里看", "串流", "正版", "片源", "觀看", "播放",
        "watch", "streaming", "stream", "netflix", "disney", "hami", "myvideo", "friday"
    );

    private static final List<String> INFO_INTENT_SIGNALS = List.of(
        "介紹", "劇情", "解析", "結局", "彩蛋", "影評", "心得", "演員", "百科", "評價",
        "wiki", "review", "explained", "plot", "cast", "ending", "synopsis"
    );

    private String url;
    private String title;
    private String snippet;
    private String content;
    private double tavilyScore;
    private double score;

    public WebPage(String url, String title, String snippet) {
        this.url = url;
        this.title = title != null ? title : "";
        this.snippet = snippet != null ? snippet : "";
        this.content = "";
        this.tavilyScore = 0.0;
        this.score = 0.0;
    }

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

    public double computeScore(KeywordList keywordList, List<String> userQueryTerms) {
        String safeTitle = this.title != null ? this.title : "";
        String safeSnippet = this.snippet != null ? this.snippet : "";
        // 永遠保留 Tavily 萃取的高相關摘要 snippet，並合併爬蟲內文避免側邊欄雜訊或反爬蟲遺失主題詞
        String safeBody = (this.content != null && !this.content.isEmpty())
            ? (safeSnippet + " " + this.content).trim()
            : safeSnippet;

        double filmScore = 0.0;
        double filmTitleScore = 0.0;
        double coreHorrorScore = 0.0;
        double tier2HorrorScore = 0.0;
        double horrorTitleScore = 0.0;
        double negativeScore = 0.0;

        for (Keyword kw : keywordList.getKeywords()) {
            int rawTitleMatches = countKeyword(safeTitle, kw.getName());
            int rawBodyMatches = countKeyword(safeBody, kw.getName());
            int rawTotalMatches = rawTitleMatches + rawBodyMatches;

            if (rawTotalMatches == 0) continue;

            if (kw.getCategory() == Keyword.Category.NEGATIVE) {
                negativeScore += rawTotalMatches * kw.getWeight();
                continue;
            }

            boolean isUserInputKeyword = isMatchingUserQueryTerm(kw.getName(), userQueryTerms);

            if (rawTotalMatches > 20 && !isUserInputKeyword) {
                continue;
            }

            int effectiveTitleMatches = rawTitleMatches;
            int remainingCap = Math.max(0, 6 - effectiveTitleMatches);
            int effectiveBodyMatches = Math.min(rawBodyMatches, remainingCap);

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
        int matchedDistinctTerms = 0;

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

        double domainAdjustment = computeDomainAndSourceAdjustment(safeTitle);
        if (domainAdjustment <= -25.0) {
            this.score = 0.0;
            return 0.0;
        }

        double intentAdjustment = computeIntentBoost(userQueryTerms, safeTitle);
        double mediaCompensation = computeMediaSparseContentCompensation(safeTitle, safeBody, matchedDistinctTerms);
        double genericOverviewPenalty = computeGenericOverviewPenalty(safeTitle, userQueryTerms);
        double spamPenalty = computeLowQualityAndSpamPenalty(safeTitle);

        boolean isVerifiedMovieDomain = domainAdjustment >= 10.0;
        boolean hasSolidFilmContext = isVerifiedMovieDomain || filmTitleScore > 0.0 || filmScore >= 2.0;

        // 泛用恐怖／電影背景詞只作為領域入場券，上限壓低至 16.0
        double cappedDomainPurity = Math.min(16.0, filmScore + horrorScore);

        double topicRelevanceScore = 0.0;
        int sharedRootHits = 0;
        if (matchedDistinctTerms > 0) {
            topicRelevanceScore = queryScore * 1.5;
        } else if (userQueryTerms != null && !userQueryTerms.isEmpty() && (coreHorrorScore >= 1.5 || hasSolidFilmContext)) {
            sharedRootHits = countSharedCoreCharacters(safeTitle, safeBody, userQueryTerms);
            if (sharedRootHits > 0) {
                topicRelevanceScore = 26.0 + Math.min(sharedRootHits, 3) * 6.0;
            }
        }

        // 僅在網頁確實提及使用者查詢主題（matchedDistinctTerms > 0 或 sharedRootHits > 0）時才套用 Tavily 語意加成，
        // 避免完全沒提到查詢詞的「十大恐怖片單／劇本教學」靠查詢後綴「恐怖電影」拿滿 +34 分霸榜
        boolean hasQueryContext = (userQueryTerms == null || userQueryTerms.isEmpty())
            || matchedDistinctTerms > 0
            || sharedRootHits > 0;
        double tavilySemanticBonus = (hasQueryContext && (hasSolidFilmContext || horrorScore > 0.0))
            ? Math.min(34.0, Math.max(0.0, this.tavilyScore) * 38.0)
            : 0.0;

        double effectiveAuthorityBonus = domainAdjustment + intentAdjustment + mediaCompensation + tavilySemanticBonus;
        double totalPenalties = negativeScore + genericOverviewPenalty + spamPenalty;

        // 【第一層：純恐怖／驚悚電影主力層】
        if (coreHorrorScore >= 1.5 && hasSolidFilmContext) {
            if (topicRelevanceScore > 0.0) {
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

        this.score = 0.0;
        return 0.0;
    }

    /**
     * 懲罰「免洗網頁」：包含內容農場搬運站、標籤/搜尋聚合列表頁、以及 SEO 關鍵字模板拼接標題。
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

    private double computeGenericOverviewPenalty(String safeTitle, List<String> userQueryTerms) {
        if (safeTitle == null || safeTitle.isBlank() || userQueryTerms == null || userQueryTerms.isEmpty()) {
            return 0.0;
        }
        String coreTitle = safeTitle.split("\\s*[-–—|｜]\\s*")[0].trim();
        if (!GENERIC_GENRE_OVERVIEW_TITLE.matcher(coreTitle).matches()) {
            return 0.0;
        }
        boolean titleContainsUserTopic = userQueryTerms.stream()
            .filter(this::isMeaningfulTerm)
            .anyMatch(term -> countKeyword(coreTitle, term) > 0);

        return titleContainsUserTopic ? 0.0 : -55.0;
    }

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

    private int countSharedCoreCharacters(String safeTitle, String safeBody, List<String> userQueryTerms) {
        String titleZone = safeTitle != null ? safeTitle : "";
        String bodyZone = safeBody != null ? safeBody : "";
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

    public void applyChineseAffinityBoost() {
        if (this.score <= 0.0) return;
        String combined = (this.title != null ? this.title : "") + " " + (this.snippet != null ? this.snippet : "");
        if (HAS_CJK.matcher(combined).find()) {
            this.score = Math.round((this.score + 10.0) * 10.0) / 10.0;
        }
    }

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