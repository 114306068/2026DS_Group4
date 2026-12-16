package com.example.horrorlens.model;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 網頁節點資料與計分模型 (WebPage)：
 * 1. 核心恐怖詞標題權重 5 倍，不限制標題計算次數；
 * 2. 同一個詞（標題＋內文合計）計分最高只計算 6 次，不同詞可累加；
 * 3. 若某詞重複提到超過 20 次（> 20）整詞不予計分（除非是使用者輸入的關鍵詞）；
 * 4. 支援單一中文字片名（如「咒」「牠」）精準計分，不再因長度為 1 被跳過；
 * 5. 新增第三層「精準影視片名直擊層」，確保維基百科、Netflix、IMDb 等標題未含「恐怖」二字的官方專頁不被誤殺。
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
        "namu.wiki", "kinolights.com", "watcha.com", "douban.com"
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
            int rawTitleMatches = countKeyword(safeTitle, kw.getName());
            int rawBodyMatches = countKeyword(safeBody, kw.getName());
            int rawTotalMatches = rawTitleMatches + rawBodyMatches;

            if (rawTotalMatches == 0) continue;

            // NEGATIVE 負向詞全額扣分，不受次數上限豁免
            if (kw.getCategory() == Keyword.Category.NEGATIVE) {
                negativeScore += rawTotalMatches * kw.getWeight();
                continue;
            }

            // 檢查該詞是否為使用者輸入的關鍵詞
            boolean isUserInputKeyword = isMatchingUserQueryTerm(kw.getName(), userQueryTerms);

            // 某詞重複提到超過 20 次（> 20）不予計分（除非是使用者輸入的關鍵詞）
            if (rawTotalMatches > 20 && !isUserInputKeyword) {
                continue;
            }

            // 不限制標題的計算次數，但同一個詞（標題＋內文合計）計分最高只計算 6 次
            int effectiveTitleMatches = rawTitleMatches;
            int remainingCap = Math.max(0, 6 - effectiveTitleMatches);
            int effectiveBodyMatches = Math.min(rawBodyMatches, remainingCap);

            switch (kw.getCategory()) {
                case FILM -> {
                    filmTitleScore += (effectiveTitleMatches * 5.0) * kw.getWeight();
                    filmScore += (effectiveTitleMatches * 5.0 + effectiveBodyMatches * 2.0) * kw.getWeight();
                }
                case HORROR, ENTITY -> {
                    // 核心恐怖詞標題權重 5 倍，不限標題計算次數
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
        int queryTitleHits = 0;

        if (userQueryTerms != null) {
            for (String term : userQueryTerms) {
                if (!isMeaningfulTerm(term)) continue;
                int rawQTitle = countKeyword(safeTitle, term);
                int rawQBody = countKeyword(safeBody, term);
                if (rawQTitle > 0 || rawQBody > 0) {
                    matchedDistinctTerms++;
                    queryTitleHits += rawQTitle;
                    // 使用者輸入關鍵詞：標題不限次數，同一個詞最高計 6 次
                    int qTitle = rawQTitle;
                    int qBody = Math.min(rawQBody, Math.max(0, 6 - qTitle));
                    queryScore += (qTitle * 10.0 + qBody * 4.5);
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

        boolean isVerifiedMovieDomain = domainAdjustment >= 14.0;
        boolean hasSolidFilmContext = isVerifiedMovieDomain || filmTitleScore > 0.0 || filmScore >= 4.0;

        // 1. 背景領域純度分（飽和上限 32.0，防止維基總覽詞頻灌水）
        double cappedDomainPurity = Math.min(32.0, filmScore + horrorScore);

        // 2. 主題關聯度分（佔總分核心主導地位）
        double topicRelevanceScore = 0.0;
        if (matchedDistinctTerms > 0) {
            topicRelevanceScore = queryScore * 1.65;
        } else if (userQueryTerms != null && !userQueryTerms.isEmpty() && coreHorrorScore >= 4.5) {
            int sharedRootHits = countSharedCoreCharacters(safeTitle, safeBody, userQueryTerms);
            if (sharedRootHits > 0) {
                topicRelevanceScore = 34.0 + Math.min(sharedRootHits, 3) * 6.0;
            }
        }

        double effectiveAuthorityBonus = domainAdjustment + intentAdjustment + mediaCompensation;

        // 【第一層：純恐怖電影主力層】具備實質核心恐怖語境 + 影視語境 + 主題關聯
        if (coreHorrorScore >= 2.4 && hasSolidFilmContext) {
            if (topicRelevanceScore > 0.0) {
                double total = cappedDomainPurity + topicRelevanceScore + effectiveAuthorityBonus + negativeScore + 15.0;
                this.score = Math.max(0.0, Math.round(total * 10.0) / 10.0);
                return this.score;
            } else if (userQueryTerms == null || userQueryTerms.isEmpty()) {
                double total = cappedDomainPurity + effectiveAuthorityBonus + negativeScore;
                this.score = Math.max(0.0, Math.round(total * 10.0) / 10.0);
                return this.score;
            } else {
                this.score = 0.0;
                return 0.0;
            }
        }

        // 【第二層：一般電影／次要驚悚降級層】具備主題關聯且有影視或次要驚悚訊號
        boolean hasTitleCinemaOrHorrorSignal = filmTitleScore > 0.0 || horrorTitleScore > 0.0 || isVerifiedMovieDomain;
        if (topicRelevanceScore > 0.0 && hasTitleCinemaOrHorrorSignal && hasSolidFilmContext && horrorScore > 0.0) {
            double tier2Total = (cappedDomainPurity * 0.6) + (topicRelevanceScore * 0.85) + effectiveAuthorityBonus + negativeScore;
            this.score = Math.max(0.0, Math.round(tier2Total * 10.0) / 10.0);
            return this.score;
        }

        // 【第三層：精準影視實體／標題直接命中納入層】
        // 只要標題（或已知影視網域）直接命中使用者輸入的關鍵詞，先納入候選池參與計分排序，
        // 讓後續的權重矩陣與 AI 語意評審決定名次與是否淘汰，避免過早誤殺官方專頁與影評
        if (topicRelevanceScore > 0.0 && (queryTitleHits > 0 || isVerifiedMovieDomain)) {
            double filmBonus = hasSolidFilmContext ? 1.0 : 0.7;
            double tier3Total = ((cappedDomainPurity * 0.5) + (topicRelevanceScore * 0.75)) * filmBonus
                + effectiveAuthorityBonus + negativeScore;
            this.score = Math.max(0.0, Math.round(tier3Total * 10.0) / 10.0);
            return this.score;
        }

        this.score = 0.0;
        return 0.0;
    }

    /**
     * 判斷某關鍵字是否為使用者輸入的查詢詞（若是則豁免 20 次上限）
     */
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

    /**
     * 計算網頁標題與前 120 字核心導言中，與使用者查詢詞共享的非停用實詞中文字根命中次數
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
     * 計算子網頁獨立關聯分數（供 WebTree.selectTopChildren 的 PriorityQueue 排序）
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

        // 社群平台（Instagram / Threads / TikTok / X）不予扣分，維持中性 0.0
        return 0.0;
    }

    private boolean isMeaningfulTerm(String term) {
        if (term == null) return false;
        String t = term.trim().toLowerCase();
        if (t.isEmpty() || QUERY_STOPWORDS.contains(t)) {
            return false;
        }
        // 單一中/日/韓文片名（如「咒」「牠」）長度為 1 仍屬於有效核心詞，不可跳過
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
    public double getScore() { return score; }
    public void setScore(double score) { this.score = score; }
}