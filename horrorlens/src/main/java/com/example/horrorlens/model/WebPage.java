package com.example.horrorlens.model;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 網頁節點資料與計分模型 (WebPage)：
 * 1. 具備「搜尋意圖動態加權 (Intent-Aware Boost)」：
 *    - 查「線上看 / 哪裡看 / 串流」時，正版串流平台 (Netflix/HamiVideo/Disney+) 獲得大幅加成穩居第一；
 *    - 查「介紹 / 劇情 / 影評 / 解析」時，電影百科 (維基/IMDb) 與深度影評獲得大幅加成。
 * 2. 嚴格執行「核心查詢命中」與「恐怖/影視平台語境門檻」，過濾微積分、食譜等離題網頁。
 */
public class WebPage {

    private static final Map<String, Pattern> WORD_PATTERNS = new ConcurrentHashMap<>();
    private static final Pattern HAS_LATIN = Pattern.compile("[A-Za-z0-9]");
    private static final Pattern HAS_CJK = Pattern.compile("[\\u4E00-\\u9FFF]");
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
        "namu.wiki", "kinolights.com", "watcha.com"
    );

    private static final List<String> SOCIAL_MEDIA_DOMAINS = List.of(
        "instagram.com", "tiktok.com", "threads.net", "threads.com", "twitter.com", "x.com"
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
    private double score;

    public WebPage(String url, String title, String snippet) {
        this.url = url;
        this.title = title != null ? title : "";
        this.snippet = snippet != null ? snippet : "";
        this.content = "";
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
        String safeBody = (this.content != null && !this.content.isEmpty())
            ? this.content
            : (this.snippet != null ? this.snippet : "");

        double filmScore = 0.0;
        double filmTitleScore = 0.0;
        double coreHorrorScore = 0.0;
        double tier2HorrorScore = 0.0;
        double horrorTitleScore = 0.0;
        double negativeScore = 0.0;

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
        int matchedDistinctTerms = 0;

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

        double domainAdjustment = computeDomainAndSourceAdjustment(safeTitle);
        // 偵測到盜版線上看網域或線路標記，直接歸零淘汰，絕不顯示在搜尋結果中
        if (domainAdjustment <= -25.0) {
            this.score = 0.0;
            return 0.0;
        }

        double intentAdjustment = computeIntentBoost(userQueryTerms, safeTitle);
        double mediaCompensation = computeMediaSparseContentCompensation(safeTitle, safeBody, matchedDistinctTerms);
        double rawTotal = filmScore + horrorScore + queryScore + negativeScore + domainAdjustment + intentAdjustment + mediaCompensation;

        boolean isVerifiedMovieDomain = domainAdjustment >= 14.0;
        boolean hasSolidFilmContext = isVerifiedMovieDomain || filmTitleScore > 0.0 || filmScore >= 4.0;
        // 排除與查詢主題無關的「恐怖電影 - 維基百科」類型總覽百科頁（不誤殺包含具體片名或影評的文章）
        if (isGenericHorrorGenreOverview(safeTitle, userQueryTerms)) {
            this.score = 0.0;
            return 0.0;
        }

        // 門檻 1（語意同義詞救回機制）：
        // 當使用者搜「髮廊」，搜尋引擎抓回《恐怖理髮店》《美髮屍》《鬼髮》時，雖無完整「髮廊」二字，
        // 只要具備高純度恐怖 (coreHorrorScore >= 3.6) 與實質影視訊號 (hasSolidFilmContext) 即予以放行，
        // 若同時共享核心實詞字根（如「髮」）再額外給予 +18 分獎勵，其餘交由 AiReranker 語意把關！
        if (userQueryTerms != null && !userQueryTerms.isEmpty() && matchedDistinctTerms == 0) {
            if (coreHorrorScore >= 3.6 && hasSolidFilmContext) {
                double charBonus = hasSharedCoreCharacter(safeTitle, safeBody, userQueryTerms) ? 18.0 : 0.0;
                double semanticMatchScore = filmScore + coreHorrorScore + negativeScore + domainAdjustment + intentAdjustment + charBonus;
                this.score = Math.max(0.0, Math.round(semanticMatchScore * 10.0) / 10.0);
                return this.score;
            }
            this.score = 0.0;
            return 0.0;
        }

        boolean hasTitleCinemaOrHorrorSignal = filmTitleScore > 0.0 || horrorTitleScore > 0.0 || isVerifiedMovieDomain;

        // 雙層防護計分架構：
        // 【第一層：純恐怖電影主力層】同時具備實質核心恐怖語境 (coreHorrorScore >= 2.4) 與「實質影視語境 (hasSolidFilmContext)」
        if (coreHorrorScore >= 2.4 && hasSolidFilmContext && (hasTitleCinemaOrHorrorSignal || coreHorrorScore >= 6.0)) {
            rawTotal += 25.0;
            this.score = Math.max(0.0, Math.round(rawTotal * 10.0) / 10.0);
            return this.score;
        }

        // 【第二層：一般電影／次要驚悚降級層】必須「標題明確帶有電影/驚悚詞」或「來自權威影視網域」，才允許用次要驚悚詞降權入榜
        if (hasTitleCinemaOrHorrorSignal && hasSolidFilmContext && horrorScore > 0.0) {
            double tier2Total = (filmScore + horrorScore + queryScore * 0.5 + negativeScore + domainAdjustment + intentAdjustment + mediaCompensation) * 0.45;
            this.score = Math.max(0.0, Math.round(tier2Total * 10.0) / 10.0);
            return this.score;
        }

        // 非電影社會新聞／靈異八卦／食譜雜訊，直接歸零淘汰
        this.score = 0.0;
        return 0.0;
    }

    /**
     * 子網頁獨立計分（用於主網頁延伸抓回的同站相關文章）：
     * 依真實抓取的子網頁標題與內文計算影視/恐怖關聯度，供 WebTree 的 PriorityQueue 排序
     */
    public double computeSubPageScore(KeywordList keywordList) {
        String safeTitle = this.title != null ? this.title : "";
        String safeBody = (this.content != null && !this.content.isEmpty())
            ? this.content
            : (this.snippet != null ? this.snippet : "");

        if (safeTitle.isBlank()) {
            this.score = 0.0;
            return 0.0;
        }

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
     * 影音與串流平台稀疏內文補償 (Media Sparse-Content Compensation)：
     * Netflix、YouTube、Disney+、HamiVideo 等非文字型平台多為 SPA 動態渲染，
     * 爬蟲抓不到長篇內文，且標題極簡；只要標題精準命中查詢核心詞，即給予結構補償分，
     * 避免被動輒三千字的長篇部落格影評在「字數次數」上完全碾壓。
     */
    private double computeMediaSparseContentCompensation(String safeTitle, String safeBody, int matchedDistinctTerms) {
        if (matchedDistinctTerms == 0) return 0.0;

        String lowerUrl = this.url != null ? this.url.toLowerCase() : "";
        boolean isStreaming = LEGAL_STREAMING_DOMAINS.stream().anyMatch(lowerUrl::contains);
        boolean isVideoPlatform = lowerUrl.contains("youtube.com") || lowerUrl.contains("youtu.be");

        if (!isStreaming && !isVideoPlatform) {
            return 0.0;
        }

        // 檢查查詢核心詞是否直接出現在標題中
        boolean titleHit = countKeyword(safeTitle, safeTitle) > 0 && matchedDistinctTerms >= 1;
        boolean isSparseBody = safeBody == null || safeBody.length() < 400;

        double bonus = 0.0;
        if (isStreaming) {
            // 正版串流片單（Netflix / HamiVideo / MyVideo / Disney+）基礎可見度補償
            bonus += isSparseBody ? 38.0 : 22.0;
        } else if (isVideoPlatform) {
            // YouTube 預告、影評解說影片補償（沒有長篇文字內文但極具參考價值）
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

        // 確認標題確實包含使用者要找的核心片名（避免搜《咒》卻把《牛首村》串流頁推上第一）
        boolean titleMatchesCoreSubject = userQueryTerms.stream()
            .filter(t -> !WATCH_INTENT_SIGNALS.contains(t.toLowerCase()) && !INFO_INTENT_SIGNALS.contains(t.toLowerCase()))
            .anyMatch(t -> countKeyword(safeTitle, t) > 0);

        if (wantsToWatch && isStreamingSite && titleMatchesCoreSubject) {
            return 110.0; // 查「線上看 / 哪裡看」且標題確實是該片時，將正版串流平台推上 FILM #01
        }
        if (wantsInfo && isWikiOrReviewSite && titleMatchesCoreSubject) {
            return 75.0; // 查「介紹 / 劇情 / 影評」時，將維基、IMDb 與深度影評推上最前排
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

    private boolean isMeaningfulTerm(String term) {
        if (term == null) return false;
        String t = term.trim().toLowerCase();
        return t.length() >= 2 && !QUERY_STOPWORDS.contains(t);
    }

    /**
     * 檢查網頁標題或前 80 字核心導言是否與查詢詞共享至少 1 個非停用實詞中文字根（例如「髮廊」的「髮」命中「理髮店 / 美髮屍」）
     */
    private boolean hasSharedCoreCharacter(String safeTitle, String safeBody, List<String> userQueryTerms) {
        String searchZone = safeTitle + " " + (safeBody.length() > 80 ? safeBody.substring(0, 80) : safeBody);
        String stopChars = "電影恐怖驚悚鬼片推薦線上看解析劇情結局介紹哪裡串流類型歷史發展";
        for (String term : userQueryTerms) {
            if (term == null) continue;
            for (int i = 0; i < term.length(); i++) {
                char ch = term.charAt(i);
                if (ch >= '\u4E00' && ch <= '\u9FFF' && stopChars.indexOf(ch) == -1) {
                    if (searchZone.indexOf(ch) != -1) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * 僅精準過濾維基百科的「恐怖電影 / Horror film」總覽百科條目，
     * 避免誤殺標題開頭寫「恐怖電影｜《某片名》」的真實電影介紹與影評
     */
    private boolean isGenericHorrorGenreOverview(String safeTitle, List<String> userQueryTerms) {
        if (safeTitle == null || userQueryTerms == null || userQueryTerms.isEmpty()) return false;
        String lowerTitle = safeTitle.toLowerCase().trim();
        boolean userAskedGeneric = userQueryTerms.stream()
            .anyMatch(t -> t.equals("恐怖電影") || t.equals("恐怖片") || t.equals("推薦") || t.equals("片單")
                || t.equalsIgnoreCase("horror movie") || t.equalsIgnoreCase("horror film"));
        if (userAskedGeneric) return false;

        return lowerTitle.matches("^(恐怖電影|恐怖片|驚悚電影|horror film|horror movie)\\s*[-–—|｜]\\s*(維基百科|wikipedia).*");
    }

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