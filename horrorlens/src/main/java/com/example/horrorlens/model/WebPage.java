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
     * 依照報告第 5 頁計分公式計算單一網頁分數：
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
                case NEGATIVE:
                    negativeScore += kw.getWeight() * (titleHits + bodyHits);
                    break;
            }
        }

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

        // 報告核心過濾條件：必須同時命中查詢詞與恐怖/電影背景詞
        if (queryScore == 0 || (filmScore + horrorScore) <= 0) {
            this.score = Math.max(0.0, (queryScore + filmScore + horrorScore) * 0.2 + negativeScore);
        } else {
            this.score = Math.max(0.0, filmScore + horrorScore + queryScore + negativeScore);
        }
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