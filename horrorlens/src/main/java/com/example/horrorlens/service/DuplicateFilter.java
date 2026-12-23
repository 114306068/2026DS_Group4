package com.example.horrorlens.service;

import com.example.horrorlens.model.WebPage;
import com.example.horrorlens.model.WebTree;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 排除「不同網站、相同內容」的結果，例如原文和轉載站。
 *
 * <p>SearchEngine 合併搜尋結果時只擋網址相同或標題完全相同的網頁；這裡在規則排序後再檢查一次，
 * 符合任一條件就視為同一篇，只留排名較前面的：
 * <ol>
 *   <li><b>主標題相同：</b>去掉「| 網站名稱」這類後綴後相同，而且標題夠長（短片名常常剛好一樣，不算）；</li>
 *   <li><b>摘要大量重複：</b>較短的那份摘要，有六成以上的連續三字片段也出現在另一份。</li>
 * </ol>
 * 簡體字會先換成繁體再比，所以同一篇的繁簡版本也能比對。
 * 正版平台的播放頁不檢查：同一部片在不同平台的簡介常常一樣，但對使用者是不同的選擇。
 */
final class DuplicateFilter {

    /** 摘要重複比例達到這個值就視為同一篇 */
    private static final double SNIPPET_OVERLAP = 0.6;
    /** 摘要的三字片段少於這個數量就不比，太短容易剛好相同 */
    private static final int MIN_SNIPPET_GRAMS = 40;
    /** 主標題至少要有這麼多個中日韓文字才比 */
    private static final int MIN_CJK_TITLE = 10;
    /** 沒有足夠中日韓文字時（例如英文標題），主標題至少要這麼長才比 */
    private static final int MIN_OTHER_TITLE = 30;

    private DuplicateFilter() {
    }

    /**
     * @param ranked 已由高到低排序的結果
     * @return 去除重複內容後的新清單，順序不變
     */
    static List<WebTree> removeDuplicates(List<WebTree> ranked) {
        List<WebTree> kept = new ArrayList<>();
        List<Fingerprint> seen = new ArrayList<>();
        for (WebTree tree : ranked) {
            WebPage page = tree.getRoot().getPage();
            if (page.isDirectlyPlayable()) {
                kept.add(tree);
                continue;
            }
            Fingerprint current = new Fingerprint(titleKey(page.getTitle()), grams(normalize(page.getSnippet())));
            if (seen.stream().noneMatch(current::sameContentAs)) {
                kept.add(tree);
                seen.add(current);
            }
        }
        return kept;
    }

    /** 用來比對的主標題與摘要片段；標題太短時 titleKey 為空字串 */
    private record Fingerprint(String titleKey, Set<String> snippetGrams) {

        boolean sameContentAs(Fingerprint other) {
            if (!titleKey.isEmpty() && titleKey.equals(other.titleKey)) return true;

            Set<String> small = snippetGrams.size() <= other.snippetGrams.size() ? snippetGrams : other.snippetGrams;
            Set<String> large = small == snippetGrams ? other.snippetGrams : snippetGrams;
            if (small.size() < MIN_SNIPPET_GRAMS) return false;
            long shared = small.stream().filter(large::contains).count();
            return shared >= small.size() * SNIPPET_OVERLAP;
        }
    }

    /** 取第一個分隔符號前的主標題；不夠長就回傳空字串，表示不用標題比對 */
    private static String titleKey(String title) {
        if (title == null) return "";
        String key = normalize(title.split("\\s*[|｜_]\\s*|\\s+[-–—]\\s+")[0]);
        long cjk = key.codePoints().filter(Character::isIdeographic).count();
        return cjk >= MIN_CJK_TITLE || key.length() >= MIN_OTHER_TITLE ? key : "";
    }

    /** 換成繁體、小寫，並去掉空白與標點 */
    private static String normalize(String text) {
        return text == null ? "" : WebPage.toTraditional(text).toLowerCase().replaceAll("[^\\p{L}\\p{M}\\p{N}]+", "");
    }

    /** 切成連續三字的片段 */
    private static Set<String> grams(String text) {
        Set<String> result = new HashSet<>();
        for (int i = 0; i + 3 <= text.length(); i++) {
            result.add(text.substring(i, i + 3));
        }
        return result;
    }
}
