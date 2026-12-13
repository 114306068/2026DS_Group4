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
        "gimy", "xiaoya", "小鴨", "劇迷", "楓林網", "imaple", "94i", "泥巴影院",
        "努努影院", "movieffm", "olevod", "duboku", "獨播庫", "人人影視",
        "bd高清", "hd中字", "hd1080p", "免費線上看", "線上看小鴨", "無刪減版"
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
        double horrorScore = 0.0;
        double negativeScore = 0.0;

        for (Keyword kw : keywordList.getKeywords()) {
            int titleMatches = Math.min(countKeyword(safeTitle, kw.getName()), 3);
            int bodyMatches = Math.min(countKeyword(safeBody, kw.getName()), 6);

            if (titleMatches == 0 && bodyMatches == 0) continue;

            switch (kw.getCategory()) {
                case FILM -> filmScore += (titleMatches * 5.0 + bodyMatches * 2.0) * kw.getWeight();
                case HORROR, ENTITY -> horrorScore += (titleMatches * 4.0 + bodyMatches * 2.0) * kw.getWeight();
                case NEGATIVE -> negativeScore += (titleMatches + bodyMatches) * kw.getWeight();
            }
        }

        double queryScore = 0.0;
        int matchedDistinctTerms = 0;
        if (userQueryTerms != null && !userQueryTerms.isEmpty()) {
            for (String qTerm : userQueryTerms) {
                int qTitle = Math.min(countKeyword(safeTitle, qTerm), 3);
                int qBody = Math.min(countKeyword(safeBody, qTerm), 6);
                if (qTitle > 0 || qBody > 0) {
                    queryScore += (qTitle * 10.0 + qBody * 4.5);
                    if (isMeaningfulTerm(qTerm)) {
                        matchedDistinctTerms++;
                    }
                }
            }
            if (matchedDistinctTerms >= 2) {
                queryScore *= (1.0 + 0.15 * (matchedDistinctTerms - 1));
            }
        }

        double domainAdjustment = computeDomainAndSourceAdjustment(safeTitle);
        double intentAdjustment = computeIntentBoost(userQueryTerms, safeTitle);
        double rawTotal = filmScore + horrorScore + queryScore + negativeScore + domainAdjustment + intentAdjustment;

        // 門檻 1：完全沒有命中使用者輸入的核心詞，直接淘汰
        if (userQueryTerms != null && !userQueryTerms.isEmpty() && matchedDistinctTerms == 0) {
            this.score = 0.0;
            return 0.0;
        }

        // 門檻 2：必須具備「恐怖語境 (horrorScore > 0)」，或是明確屬於正版串流/權威影視網域
        boolean isVerifiedMovieDomain = domainAdjustment >= 14.0;
        if (horrorScore <= 0.0 && !isVerifiedMovieDomain) {
            this.score = 0.0;
            return 0.0;
        }

        this.score = Math.max(0.0, Math.round(rawTotal * 10.0) / 10.0);
        return this.score;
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

        if (wantsToWatch && isStreamingSite) {
            return 110.0; // 查「線上看 / 哪裡看」時，壓倒性將正版串流平台推上 FILM #01
        }
        if (wantsInfo && isWikiOrReviewSite) {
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