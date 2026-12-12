package com.example.horrorlens.model;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 網頁節點資料與計分模型 (WebPage)：
 * 1. 正版串流平台與權威影視百科享有正向加分，穩居搜尋結果前排。
 * 2. 社群與影音平台（YouTube、Instagram、Threads、TikTok）適度節制權重，避免 hashtag 洗版。
 * 3. 支援「華語圈親和加分 (applyChineseAffinityBoost)」，當使用者以英文專有名詞查詢時，
 *    優先將繁體中文影評與片源推升至前排。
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
        double rawTotal = filmScore + horrorScore + queryScore + negativeScore + domainAdjustment;

        // 若完全沒有命中使用者輸入的任何核心關鍵字，直接歸零淘汰，絕不讓「恐怖電影維基百科」等泛用詞充數
        if (userQueryTerms != null && !userQueryTerms.isEmpty() && matchedDistinctTerms == 0) {
            this.score = 0.0;
            return 0.0;
        }
        // 若網頁完全不具備任何「電影/影視」或「恐怖/驚悚」語境（如高中數學微積分教學、早餐食譜），直接歸零淘汰
        if ((filmScore + horrorScore) <= 0.0) {
            this.score = 0.0;
            return 0.0;
        }

        this.score = Math.max(0.0, Math.round(rawTotal * 10.0) / 10.0);
        return this.score;
    }

    /**
     * 當使用者以英文專有名詞查詢時，若網頁標題或摘要含有中文字元，給予華語圈親和加分，
     * 讓台灣／繁體中文影評與片源自然排在大部分前排位置。
     */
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