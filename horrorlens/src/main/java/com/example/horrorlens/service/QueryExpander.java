package com.example.horrorlens.service;

import com.github.pemistahl.lingua.api.Language;
import com.github.pemistahl.lingua.api.LanguageDetector;
import com.github.pemistahl.lingua.api.LanguageDetectorBuilder;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;

/**
 * Lingua 全語系自動偵測與原生檢索擴充模組 (QueryExpander)：
 * 透過 N-gram 統計語言模型毫秒級辨識全球 15 個主要恐怖片大國語系
 * （含同為拉丁字母的英文、印尼文、西班牙文、法文、德文、義大利文、越南文，以及繁中、日、韓、泰、俄等），
 * 搭配信心門檻保護機制，避免極短外來單字誤判。
 */
@Service
public class QueryExpander {

    private static final double CONFIDENCE_THRESHOLD = 0.55;

    public record DetectedQuery(
        String langCode,
        String langLabel,
        String expandedQuery
    ) {}

    private static final Map<Language, String> LANG_LABELS = Map.ofEntries(
        Map.entry(Language.CHINESE,    "繁體中文 / 華語"),
        Map.entry(Language.ENGLISH,    "English"),
        Map.entry(Language.JAPANESE,   "日本語"),
        Map.entry(Language.KOREAN,     "한국어"),
        Map.entry(Language.THAI,       "ภาษาไทย"),
        Map.entry(Language.INDONESIAN, "Bahasa Indonesia"),
        Map.entry(Language.VIETNAMESE, "Tiếng Việt"),
        Map.entry(Language.SPANISH,    "Español"),
        Map.entry(Language.FRENCH,     "Français"),
        Map.entry(Language.GERMAN,     "Deutsch"),
        Map.entry(Language.ITALIAN,    "Italiano"),
        Map.entry(Language.RUSSIAN,    "Русский"),
        Map.entry(Language.PORTUGUESE, "Português"),
        Map.entry(Language.TURKISH,    "Türkçe"),
        Map.entry(Language.ARABIC,     "العربية")
    );

    private static final Map<Language, String> HORROR_SUFFIX = Map.ofEntries(
        Map.entry(Language.CHINESE,    "恐怖電影"),
        Map.entry(Language.ENGLISH,    "horror movie"),
        Map.entry(Language.JAPANESE,   "ホラー映画"),
        Map.entry(Language.KOREAN,     "공포 영화"),
        Map.entry(Language.THAI,       "หนังสยองขวัญ"),
        Map.entry(Language.INDONESIAN, "film horor"),
        Map.entry(Language.VIETNAMESE, "phim kinh dị"),
        Map.entry(Language.SPANISH,    "película de terror"),
        Map.entry(Language.FRENCH,     "film d'horreur"),
        Map.entry(Language.GERMAN,     "Horrorfilm"),
        Map.entry(Language.ITALIAN,    "film horror"),
        Map.entry(Language.RUSSIAN,    "фильм ужасов"),
        Map.entry(Language.PORTUGUESE, "filme de terror"),
        Map.entry(Language.TURKISH,    "korku filmi"),
        Map.entry(Language.ARABIC,     "فيلم رعب")
    );

    private LanguageDetector detector;

    @PostConstruct
    public void initDetector() {
        // 載入 15 個主要恐怖片語系並啟用低記憶體模式（僅佔約 30MB RAM，適合 Render 免費方案）
        this.detector = LanguageDetectorBuilder.fromLanguages(
                Language.CHINESE, Language.ENGLISH, Language.JAPANESE, Language.KOREAN,
                Language.THAI, Language.INDONESIAN, Language.VIETNAMESE, Language.SPANISH,
                Language.FRENCH, Language.GERMAN, Language.ITALIAN, Language.RUSSIAN,
                Language.PORTUGUESE, Language.TURKISH, Language.ARABIC
            )
            .withLowAccuracyMode()
            .build();
    }

    /**
     * 偵測輸入語系並產生對應的原生恐怖電影檢索字串
     */
    public DetectedQuery detectAndExpand(String input) {
        String clean = sanitize(input);
        if (clean.isEmpty()) {
            return new DetectedQuery("AUTO", "Universal", "");
        }

        // 先檢查非拉丁獨立文字（確保日文平片假名、韓文諺文、泰文在單詞下 100% 精準）
        Language scriptHint = detectUniqueScript(clean);
        if (scriptHint != null) {
            return buildDetectedResult(scriptHint, clean);
        }

        // 使用 Lingua 計算各語系信心機率分佈
        SortedMap<Language, Double> confidences = detector.computeLanguageConfidenceValues(clean);
        if (!confidences.isEmpty()) {
            Language topLang = confidences.firstKey();
            double topScore = confidences.get(topLang);

            // 若信心分數達標，套用該國恐怖電影語境詞；若信心不足（例如單一自造詞），保留原字不亂加後綴
            if (topScore >= CONFIDENCE_THRESHOLD && topLang != Language.UNKNOWN) {
                return buildDetectedResult(topLang, clean);
            }
        }

        return new DetectedQuery("NATIVE", "原生片名直搜", clean);
    }

    public String expandNative(String input) {
        return detectAndExpand(input).expandedQuery();
    }

    /**
     * 擷取用於計分 (QueryScore) 的核心查詢詞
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

    private DetectedQuery buildDetectedResult(Language lang, String clean) {
        String code = lang.getIsoCode639_1().toString().toUpperCase();
        String label = LANG_LABELS.getOrDefault(lang, lang.name());
        String suffix = HORROR_SUFFIX.getOrDefault(lang, "");

        if (suffix.isEmpty() || alreadyHasHorrorContext(clean, suffix)) {
            return new DetectedQuery(code, label, clean);
        }
        return new DetectedQuery(code, label, clean + " " + suffix);
    }

    private Language detectUniqueScript(String text) {
        for (int i = 0; i < text.length(); i++) {
            Character.UnicodeBlock block = Character.UnicodeBlock.of(text.charAt(i));
            if (block == Character.UnicodeBlock.HANGUL_SYLLABLES
                || block == Character.UnicodeBlock.HANGUL_JAMO) {
                return Language.KOREAN;
            }
            if (block == Character.UnicodeBlock.HIRAGANA
                || block == Character.UnicodeBlock.KATAKANA) {
                return Language.JAPANESE;
            }
            if (block == Character.UnicodeBlock.THAI) {
                return Language.THAI;
            }
            if (block == Character.UnicodeBlock.CYRILLIC) {
                return Language.RUSSIAN;
            }
            if (block == Character.UnicodeBlock.ARABIC) {
                return Language.ARABIC;
            }
        }
        return null;
    }

    private boolean alreadyHasHorrorContext(String text, String suffix) {
        String lower = text.toLowerCase();
        return lower.contains(suffix.toLowerCase())
            || lower.contains("horror")
            || lower.contains("恐怖")
            || lower.contains("鬼片")
            || lower.contains("ホラー")
            || lower.contains("공포")
            || lower.contains("สยองขวัญ")
            || lower.contains("horor")
            || lower.contains("terror")
            || lower.contains("horreur");
    }

    private String sanitize(String input) {
        if (input == null) return "";
        return input.replace("《", " ").replace("》", " ").trim().replaceAll("\\s+", " ");
    }
}