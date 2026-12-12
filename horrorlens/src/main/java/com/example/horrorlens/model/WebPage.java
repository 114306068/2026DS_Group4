package com.example.horrorlens.model;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 存放單一網頁的網址、標題、摘要、內文與加權分數
 */
public class WebPage {

    private final String url;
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

    // 英文關鍵字的正規表示式快取（多執行緒同時計分，使用 ConcurrentHashMap）
    private static final Map<String, Pattern> WORD_PATTERNS = new ConcurrentHashMap<>();
    private static final Pattern HAS_LATIN = Pattern.compile("[A-Za-z0-9]");
    // 判斷片名相關性時忽略的英文虛詞（避免查詢 "The Shining" 讓所有 "the ..." 片名都被視為相關）
    private static final java.util.Set<String> QUERY_STOPWORDS =
        java.util.Set.of("the", "and", "for", "with", "from", "movie", "film", "horror");

    // 正版合法串流平台網域清單（優先推升至搜尋結果前排）
    private static final List<String> LEGAL_STREAMING_DOMAINS = List.of(
        "netflix.com", "disneyplus.com", "hamivideo.hinet.net", "myvideo.net.tw",
        "video.friday.tw", "catchplay.com", "primevideo.com", "tv.apple.com",
        "max.com", "hbogoasia.tw", "linetv.tw", "ani.gamer.com.tw", "iq.com", "wetv.vip"
    );

    // 權威影視資料庫與專業影評網域
    private static final List<String> AUTHORITY_MOVIE_DOMAINS = List.of(
        "imdb.com", "rottentomatoes.com", "letterboxd.com", "wikipedia.org",
        "atmovies.com.tw", "movies.yahoo.com.tw", "vocus.cc", "themoviedb.org"
    );

    // 常見盜版線上看網域或標題關鍵字（溫和降權，不完全封殺）
    private static final List<String> PIRACY_SIGNALS = List.of(
        "gimy", "xiaoya", "小鴨", "劇迷", "楓林網", "imaple", "94i", "泥巴影院",
        "努努影院", "movieffm", "olevod", "duboku", "獨播庫", "人人影視",
        "bd高清", "hd中字", "hd1080p", "免費線上看", "線上看完整版", "搶先版"
    );

    /**
     * 為英文關鍵字建立「完整單字」比對樣式：
     * 前後不可緊鄰英數字（避免 have→av、difficult→cult、category→gore、filmography→film），
     * 允許結尾接複數 s / es（zombies、films、demons 仍算命中）。
     * 中文字不是英數字，因此「AV女優」這類中英夾雜仍可正確比對。
     */
    private static Pattern wordPattern(String wordLower) {
        return WORD_PATTERNS.computeIfAbsent(wordLower, w -> {
            String body = Pattern.quote(w);
            boolean endsWithLetter = Character.isLetter(w.charAt(w.length() - 1));
            String suffix = endsWithLetter ? "(?:e?s)?" : "";
            return Pattern.compile("(?<![a-z0-9])" + body + suffix + "(?![a-z0-9])");
        });
    }

    /**
     * 計算關鍵字在目標文字中出現的次數（不分大小寫）：
     * - 含英數字的關鍵字：以完整單字比對
     * - 純中文關鍵字：以子字串比對（中文沒有空白斷詞）
     */
    public int countKeyword(String targetText, String word) {
        if (targetText == null || word == null || word.isEmpty()) {
            return 0;
        }
        String textLower = targetText.toLowerCase();
        String wordLower = word.toLowerCase();
        int count = 0;
        if (HAS_LATIN.matcher(wordLower).find()) {
            Matcher m = wordPattern(wordLower).matcher(textLower);
            while (m.find()) {
                count++;
            }
            return count;
        }
        int idx = 0;
        while ((idx = textLower.indexOf(wordLower, idx)) != -1) {
            count++;
            idx += wordLower.length();
        }
        return count;
    }

    /**
     * 依照報告第 5 頁計分公式計算單一網頁分數，並整合串流平台與網域權威權重：
     * - FilmScore   = 5 * 標題出現次數 + 2 * 內文出現次數
     * - HorrorScore = 4 * 標題出現次數 + 2 * 內文出現次數
     * - QueryScore  = 8 * 使用者關鍵字標題出現次數 + 4 * 使用者關鍵字內文出現次數
     * 條件：QueryScore != 0 且 (FilmScore + HorrorScore) > 0 才視為有效恐怖電影網頁
     */
    public void computeScore(KeywordList keywordList, List<String> queryTerms) {
        String safeTitle = this.title != null ? this.title : "";
        // 若爬蟲沒抓到完整內文，至少用摘要參與計算
        String safeBody = (this.content != null && !this.content.isEmpty()) ? this.content : this.snippet;

        double filmScore = 0.0;
        double horrorScore = 0.0;
        double negativeScore = 0.0;
        double contextEntityScore = 0.0; // 與查詢無關的經典片名/人物：只當「這是恐怖片網頁」的弱訊號

        for (Keyword kw : keywordList.getKeywords()) {
            int titleHits = countKeyword(safeTitle, kw.getName());
            int bodyHits = Math.min(countKeyword(safeBody, kw.getName()), 15); // 單詞內文上限 15 次防灌水

            if (titleHits == 0 && bodyHits == 0) {
                continue;
            }

            switch (kw.getCategory()) {
                case FILM:
                    filmScore += kw.getWeight() * (5.0 * titleHits + 2.0 * bodyHits);
                    break;
                case HORROR:
                    horrorScore += kw.getWeight() * (4.0 * titleHits + 2.0 * bodyHits);
                    break;
                case ENTITY:
                    if (isRelatedToQuery(kw.getName(), queryTerms)) {
                        // 正是使用者要找的片名/人物：全額計分
                        horrorScore += kw.getWeight() * (4.0 * titleHits + 2.0 * bodyHits);
                    } else {
                        // 無關片名：每個詞最多 1 分，避免表內片名的網頁永遠勝過表外新片
                        contextEntityScore += Math.min(1.0, 0.3 * (titleHits + bodyHits));
                    }
                    break;
                case NEGATIVE:
                    negativeScore += kw.getWeight() * (titleHits + bodyHits);
                    break;
            }
        }

        // 無關片名的背景分總和上限 5 分
        horrorScore += Math.min(contextEntityScore, 5.0);

        double queryScore = 0.0;
        if (queryTerms != null) {
            for (String term : queryTerms) {
                if (term == null || term.trim().isEmpty()) continue;
                String cleanTerm = term.trim();
                int qTitleHits = countKeyword(safeTitle, cleanTerm);
                int qBodyHits = Math.min(countKeyword(safeBody, cleanTerm), 15);

                // 防護單一中文字片名（如「咒」、「牠」）在內文被「詛咒」、「牠們」過度灌水
                if (cleanTerm.length() == 1 && cleanTerm.matches("[\\u4e00-\\u9fa5]")) {
                    int exactBookHits = countKeyword(safeTitle, "《" + cleanTerm + "》")
                                      + countKeyword(safeBody, "《" + cleanTerm + "》");
                    qBodyHits = Math.min(qBodyHits, 3);
                    queryScore += (8.0 * qTitleHits + 3.0 * qBodyHits + 10.0 * Math.min(exactBookHits, 3));
                } else {
                    queryScore += (8.0 * qTitleHits + 4.0 * qBodyHits);
                }
            }
        }

        // 報告核心過濾條件：必須同時命中查詢詞與恐怖/電影背景詞，並套用平台權威加權
        double platformAdjustment = computePlatformAdjustment(this.url, safeTitle, safeBody);
        if (queryScore == 0 || (filmScore + horrorScore) <= 0) {
            this.score = Math.max(0.0, (queryScore + filmScore + horrorScore) * 0.2 + negativeScore + platformAdjustment);
        } else {
            this.score = Math.max(0.0, filmScore + horrorScore + queryScore + negativeScore + platformAdjustment);
        }
    }

    /**
     * 計算串流平台與網域權威加成 / 盜版線看溫和降權：
     * - 正版合法串流平台（Netflix、Disney+、HamiVideo 等）：+26.0 分
     * - 權威電影資料庫與影評站（IMDb、維基、開眼等）：+12.0 分
     * - 盜版線上看站點與搶先版字樣：-18.0 分（仍可搜到，但排在正版與影評之後）
     */
    private double computePlatformAdjustment(String targetUrl, String titleText, String bodyText) {
        String lowerUrl = targetUrl != null ? targetUrl.toLowerCase() : "";
        String lowerTitle = titleText != null ? titleText.toLowerCase() : "";
        String combined = lowerUrl + " " + lowerTitle + " " + (bodyText != null ? bodyText.toLowerCase() : "");

        for (String domain : LEGAL_STREAMING_DOMAINS) {
            if (lowerUrl.contains(domain)) {
                return 26.0;
            }
        }
        for (String domain : AUTHORITY_MOVIE_DOMAINS) {
            if (lowerUrl.contains(domain)) {
                return 12.0;
            }
        }
        for (String signal : PIRACY_SIGNALS) {
            if (lowerUrl.contains(signal) || lowerTitle.contains(signal)) {
                return -18.0;
            }
            if (combined.contains(signal)) {
                return -10.0;
            }
        }
        return 0.0;
    }

    /**
     * 判斷經典片名/人物是否與本次查詢相關：
     * - 查詢詞與該詞相同，或該詞完整出現在查詢詞中（如查詢「屍速列車 影評」含「屍速列車」）
     * - 查詢詞（≥3 字元）完整出現在該詞中（如同義詞展開的「Busan」出現在「train to busan」）
     * 單字中文片名（咒、牠）只接受完全相同，避免「詛咒」被誤判為《咒》。
     */
    private boolean isRelatedToQuery(String entity, List<String> queryTerms) {
        if (queryTerms == null) return false;
        String e = entity.toLowerCase();
        for (String term : queryTerms) {
            if (term == null) continue;
            String t = term.trim().toLowerCase();
            if (t.isEmpty()) continue;
            if (t.equals(e)) return true;
            if (e.length() >= 2 && countKeyword(t, e) > 0) return true;
            if (t.length() >= 3 && !QUERY_STOPWORDS.contains(t) && countKeyword(e, t) > 0) return true;
        }
        return false;
    }

    /**
     * 若搜尋引擎與 meta description 都無摘要，從內文中擷取第一個包含關鍵字的段落
     */
    public String makeSnippet(String keyword) {
        if (this.snippet != null && !this.snippet.trim().isEmpty()) {
            return this.snippet;
        }
        if (this.content == null || this.content.trim().isEmpty()) {
            return "（此網頁未提供文字摘要，點擊標題前往查看完整恐怖電影資訊）";
        }
        String cleanContent = this.content.replaceAll("\\s+", " ").trim();
        if (keyword != null && !keyword.isEmpty()) {
            int idx = cleanContent.toLowerCase().indexOf(keyword.toLowerCase());
            if (idx != -1) {
                int start = Math.max(0, idx - 40);
                int end = Math.min(cleanContent.length(), idx + 120);
                return (start > 0 ? "..." : "") + cleanContent.substring(start, end) + (end < cleanContent.length() ? "..." : "");
            }
        }
        return cleanContent.length() > 140 ? cleanContent.substring(0, 140) + "..." : cleanContent;
    }

    public String getUrl() {
        return url;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getSnippet() {
        return snippet;
    }

    public void setSnippet(String snippet) {
        this.snippet = snippet;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public double getScore() {
        return score;
    }

    public void setScore(double score) {
        this.score = score;
    }
}