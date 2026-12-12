package com.example.horrorlens.service;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 原生多語系查詢擴充模組 (QueryExpander)：
 * 自動透過 Unicode 字元區段偵測使用者輸入的語言（繁體中文 / 英文 / 日文 / 韓文），
 * 免維護翻譯字典，直接以對應語言補上恐怖電影語境詞進行原生檢索。
 */
@Service
public class QueryExpander {

    public enum DetectedLang {
        ZH("ZH", "繁體中文", "恐怖電影"),
        EN("EN", "English", "horror movie"),
        JA("JA", "日本語", "ホラー映画"),
        KO("KO", "한국어", "공포 영화");

        private final String code;
        private final String label;
        private final String suffix;

        DetectedLang(String code, String label, String suffix) {
            this.code = code;
            this.label = label;
            this.suffix = suffix;
        }

        public String getCode() { return code; }
        public String getLabel() { return label; }
        public String getSuffix() { return suffix; }
    }

    /**
     * 自動偵測查詢字串的原生語言（韓文諺文 -> 日文假名 -> 中文漢字 -> 預設英文）
     */
    public DetectedLang detectLanguage(String input) {
        String clean = sanitize(input);
        boolean hasCjk = false;

        for (int i = 0; i < clean.length(); i++) {
            char ch = clean.charAt(i);
            Character.UnicodeBlock block = Character.UnicodeBlock.of(ch);

            // 1. 偵測韓文諺文 (Hangul)
            if (block == Character.UnicodeBlock.HANGUL_SYLLABLES
                || block == Character.UnicodeBlock.HANGUL_JAMO
                || block == Character.UnicodeBlock.HANGUL_COMPATIBILITY_JAMO) {
                return DetectedLang.KO;
            }

            // 2. 偵測日文平假名 / 片假名 (Hiragana / Katakana)
            if (block == Character.UnicodeBlock.HIRAGANA
                || block == Character.UnicodeBlock.KATAKANA
                || block == Character.UnicodeBlock.KATAKANA_PHONETIC_EXTENSIONS) {
                return DetectedLang.JA;
            }

            // 3. 記錄是否包含中文漢字
            if (block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A) {
                hasCjk = true;
            }
        }

        return hasCjk ? DetectedLang.ZH : DetectedLang.EN;
    }

    /**
     * 依偵測到的語言直接組裝原生檢索字串（不再硬塞翻譯詞）
     */
    public String expandNative(String input) {
        String clean = sanitize(input);
        if (clean.isEmpty()) return "";

        DetectedLang lang = detectLanguage(clean);
        String lower = clean.toLowerCase();

        return switch (lang) {
            case ZH -> (lower.contains("恐怖") || lower.contains("鬼片")) ? clean + " 電影" : clean + " " + lang.getSuffix();
            case JA -> (lower.contains("ホラー") || lower.contains("怖い")) ? clean + " 映画" : clean + " " + lang.getSuffix();
            case KO -> (lower.contains("공포") || lower.contains("호러")) ? clean + " 영화" : clean + " " + lang.getSuffix();
            case EN -> (lower.contains("horror") || lower.contains("scary")) ? clean + " movie" : clean + " " + lang.getSuffix();
        };
    }

    /**
     * 擷取用於計分 (QueryScore) 的原生核心查詢詞
     */
    public List<String> extractScoringTerms(String input) {
        Set<String> terms = new LinkedHashSet<>();
        String clean = sanitize(input);
        if (!clean.isEmpty()) {
            terms.add(clean);
            for (String part : clean.split("\\s+")) {
                if (!part.isEmpty()) {
                    terms.add(part);
                }
            }
        }
        return new ArrayList<>(terms);
    }

    private String sanitize(String input) {
        if (input == null) return "";
        return input.replace("《", " ").replace("》", " ").trim().replaceAll("\\s+", " ");
    }
}