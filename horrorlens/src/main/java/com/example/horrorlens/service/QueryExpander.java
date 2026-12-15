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
 * Lingua 全語系自動偵測與多路檢索擴充模組 (QueryExpander)：
 * 剔除易抓回社會新聞的單獨「恐怖」後綴，改為針對中文輸入產生：
 * 1. expandedQuery（關鍵詞 + 恐怖電影）
 * 2. horrorShortQuery（關鍵詞 + 恐怖片）
 * 3. movieFallbackQuery（關鍵詞 + 電影）
 * 三路互補召回後統一交由 WebPage 權重矩陣重新計分排序。
 */
@Service
public class QueryExpander {

    private static final double CONFIDENCE_THRESHOLD = 0.55;

    public record DetectedQuery(
        String langCode,
        String langLabel,
        String expandedQuery,
        String horrorShortQuery,
        String zhCompanionQuery,
        String movieFallbackQuery,
        String intentTargetQuery
    ) {}

    private static final Map<Language, String> LANG_LABELS = Map.ofEntries(
        Map.entry(Language.CHINESE,    "繁體中文 · 三路影視恐怖召回"),
        Map.entry(Language.ENGLISH,    "English · 華語優先雙軌"),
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

    private static final Map<Language, String> MOVIE_ONLY_SUFFIX = Map.ofEntries(
        Map.entry(Language.CHINESE,    "電影"),
        Map.entry(Language.ENGLISH,    "電影 movie"),
        Map.entry(Language.JAPANESE,   "映画"),
        Map.entry(Language.KOREAN,     "영화"),
        Map.entry(Language.THAI,       "ภาพยนตร์"),
        Map.entry(Language.INDONESIAN, "film"),
        Map.entry(Language.VIETNAMESE, "phim"),
        Map.entry(Language.SPANISH,    "película"),
        Map.entry(Language.FRENCH,     "film"),
        Map.entry(Language.GERMAN,     "Film"),
        Map.entry(Language.ITALIAN,    "film"),
        Map.entry(Language.RUSSIAN,    "фильм"),
        Map.entry(Language.PORTUGUESE, "filme"),
        Map.entry(Language.TURKISH,    "film"),
        Map.entry(Language.ARABIC,     "فيلم")
    );

    private LanguageDetector detector;

    @PostConstruct
    public void initDetector() {
        this.detector = LanguageDetectorBuilder.fromLanguages(
                Language.CHINESE, Language.ENGLISH, Language.JAPANESE, Language.KOREAN,
                Language.THAI, Language.INDONESIAN, Language.VIETNAMESE, Language.SPANISH,
                Language.FRENCH, Language.GERMAN, Language.ITALIAN, Language.RUSSIAN,
                Language.PORTUGUESE, Language.TURKISH, Language.ARABIC
            )
            .withLowAccuracyMode()
            .build();
    }

    public DetectedQuery detectAndExpand(String input) {
        String clean = sanitize(input);
        if (clean.isEmpty()) {
            return new DetectedQuery("AUTO", "Universal", "", "", "", "", "");
        }

        String searchSubject = formatExactEntityIfShortLatin(clean);

        Language scriptHint = detectUniqueScript(clean);
        if (scriptHint != null) {
            return buildDetectedResult(scriptHint, clean, searchSubject);
        }

        if (clean.matches("^[A-Za-z0-9-]+$")) {
            return buildDetectedResult(Language.ENGLISH, clean, searchSubject);
        }

        SortedMap<Language, Double> confidences = detector.computeLanguageConfidenceValues(clean);
        if (!confidences.isEmpty()) {
            Language topLang = confidences.firstKey();
            double topScore = confidences.get(topLang);

            if (topScore >= CONFIDENCE_THRESHOLD && topLang != Language.UNKNOWN) {
                return buildDetectedResult(topLang, clean, searchSubject);
            }
        }

        return new DetectedQuery(
            "EN/ZH",
            "英文專有名詞 · 華語優先",
            searchSubject + " horror movie",
            "",
            searchSubject + " 恐怖電影",
            searchSubject + " 電影",
            buildIntentTargetQuery(clean)
        );
    }

    public String expandNative(String input) {
        return detectAndExpand(input).expandedQuery();
    }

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

    private DetectedQuery buildDetectedResult(Language lang, String rawClean, String searchSubject) {
        String code = lang.getIsoCode639_1().toString().toUpperCase();
        String label = LANG_LABELS.getOrDefault(lang, lang.name());
        String horrorSuffix = HORROR_SUFFIX.getOrDefault(lang, "horror movie");
        String movieSuffix = MOVIE_ONLY_SUFFIX.getOrDefault(lang, "movie");

        boolean hasContext = alreadyHasHorrorContext(rawClean, horrorSuffix);
        // 中文輸入把「恐怖電影」置前鎖定領域語境，並搭配「關鍵詞 + 恐怖片」做雙向互補召回
        String horrorQuery = hasContext
            ? searchSubject
            : (lang == Language.CHINESE ? "恐怖電影 " + searchSubject : searchSubject + " " + horrorSuffix);

        String horrorShortQuery = (lang == Language.CHINESE && !hasContext)
            ? searchSubject + " 恐怖片"
            : "";

        String zhCompanion = (lang == Language.ENGLISH)
            ? (alreadyHasHorrorContext(rawClean, "恐怖") ? searchSubject : searchSubject + " 恐怖電影")
            : "";

        String intentTargetQuery = buildIntentTargetQuery(rawClean);
        String movieFallback = searchSubject + " " + movieSuffix;

        return new DetectedQuery(code, label, horrorQuery, horrorShortQuery, zhCompanion, movieFallback, intentTargetQuery);
    }

    private String buildIntentTargetQuery(String rawClean) {
        String lower = rawClean.toLowerCase();
        boolean isWatchIntent = lower.contains("線上看") || lower.contains("哪裡看")
            || lower.contains("串流") || lower.contains("watch");
        if (!isWatchIntent) {
            return "";
        }
        String coreTitle = rawClean.replaceAll("(?i)(線上看|哪裡看|哪里看|串流|正版|片源|watch|streaming)", "").trim();
        if (coreTitle.isEmpty()) return "";
        boolean hasCjk = coreTitle.matches(".*[\\u4E00-\\u9FFF].*");
        return hasCjk ? ("\"《" + coreTitle + "》\" 線上看") : ("\"" + coreTitle + "\" streaming");
    }

    private String formatExactEntityIfShortLatin(String text) {
        if (text.matches("^[A-Za-z0-9]{2,10}$")) {
            return "\"" + text + "\"";
        }
        return text;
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
            || lower.contains("horreur")
            || lower.contains("線上看")
            || lower.contains("哪裡看")
            || lower.contains("串流")
            || lower.contains("介紹")
            || lower.contains("劇情")
            || lower.contains("影評")
            || lower.contains("解析")
            || lower.contains("維基")
            || lower.contains("wiki")
            || lower.contains("netflix")
            || lower.contains("watch");
    }

    private String sanitize(String input) {
        if (input == null) return "";
        String trimmed = input.trim();
        if (trimmed.matches("(?i).*(\\{.*\\}|;|</?script|public\\s+static|void\\s+main|function\\s*\\(|select\\s+.+\\s+from).*")) {
            return "";
        }
        String cleaned = trimmed.replaceAll("(?<![A-Za-z])-|-(?![A-Za-z])", " ")
                                .replaceAll("[^\\p{L}\\p{N}\\s-]", " ")
                                .trim()
                                .replaceAll("\\s+", " ");
        if (cleaned.length() > 50) {
            cleaned = cleaned.substring(0, 50).trim();
        }
        return cleaned;
    }
}