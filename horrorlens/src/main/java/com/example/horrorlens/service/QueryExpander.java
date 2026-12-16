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
 *
 * <p>語言判斷順序（{@link #detectAndExpand}）：
 * <ol>
 *   <li>先看是否含某語言獨有的文字（韓文、日文假名、泰文、西里爾字母、阿拉伯文），有就直接決定；</li>
 *   <li>純英數字與連字號 → 英文；</li>
 *   <li>其他交給 Lingua 語言偵測器，信心值 &ge; 0.55 才採用；</li>
 *   <li>都判斷不出來 → 當成「英文專有名詞」，同時產生英文與中文查詢。</li>
 * </ol>
 * 注意：純漢字查詢沒有獨有文字，會走 Lingua 判斷，通常判為中文；日文漢字詞也可能被判為中文。
 *
 * <p>各語言產生的查詢：
 * <ul>
 *   <li>中文：expandedQuery =「恐怖電影 關鍵詞」、horrorShortQuery =「關鍵詞 恐怖片」；</li>
 *   <li>英文：expandedQuery =「關鍵詞 horror movie」、zhCompanionQuery =「關鍵詞 恐怖電影」（華語優先）；</li>
 *   <li>其他語言：expandedQuery =「關鍵詞 + 該語言的恐怖電影」；</li>
 *   <li>所有語言：movieFallbackQuery =「關鍵詞 + 該語言的電影」，結果不足時才使用；</li>
 *   <li>查詢本身已含恐怖或意圖詞（見 {@link #alreadyHasHorrorContext}）時，不再加後綴。</li>
 * </ul>
 */
@Service
public class QueryExpander {

    /** Lingua 偵測信心值門檻，低於此值視為判斷不出語言 */
    private static final double CONFIDENCE_THRESHOLD = 0.55;

    /**
     * 語言偵測與查詢擴充的結果。不適用的欄位為空字串（不是 null）。
     *
     * @param langCode           語言代碼，如 "ZH"、"EN"；判斷不出時為 "EN/ZH"，空輸入為 "AUTO"
     * @param langLabel          顯示在畫面上的語言說明
     * @param expandedQuery      主要搜尋字串（一定會有，除非輸入為空）
     * @param horrorShortQuery   中文專用的第二路查詢「關鍵詞 恐怖片」
     * @param zhCompanionQuery   英文輸入專用的中文查詢「關鍵詞 恐怖電影」
     * @param movieFallbackQuery 結果不足時的補搜查詢「關鍵詞 電影」
     * @param intentTargetQuery  有「線上看」意圖時的精準片名查詢（目前 SearchEngine 已不再使用）
     */
    public record DetectedQuery(
        String langCode,
        String langLabel,
        String expandedQuery,
        String horrorShortQuery,
        String zhCompanionQuery,
        String movieFallbackQuery,
        String intentTargetQuery
    ) {}

    /** 各語言顯示在畫面上的名稱 */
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

    /** 各語言的「恐怖電影」說法，接在查詢詞後面組成主要查詢（中文例外，會放在前面） */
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

    /**
     * 各語言的「電影」說法，用於補搜查詢 movieFallbackQuery。
     * 英文刻意寫成「電影 movie」，讓補搜也能抓到中文網頁。
     */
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

    /** Lingua 語言偵測器；建立成本高，所以只在啟動時建立一次 */
    private LanguageDetector detector;

    /**
     * Spring 建立 Bean 後自動呼叫，建立只辨識 15 種語言的偵測器。
     * 使用低精確度模式：載入較快、記憶體較省，對短字串的準確度稍差。
     */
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

    /**
     * 偵測輸入語言並產生各路搜尋字串（判斷順序見類別說明）。
     *
     * @param input 使用者原始輸入
     * @return 偵測結果；輸入為空或被判定為程式碼注入時，所有查詢欄位皆為空字串
     */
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

        // 判斷不出語言：多半是英文片名或混合字串，英文主查詢 + 中文伴隨查詢雙軌搜尋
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

    /**
     * 只取主要搜尋字串的簡便版本（目前專案中沒有被呼叫）。
     */
    public String expandNative(String input) {
        return detectAndExpand(input).expandedQuery();
    }

    /**
     * 產生 WebPage 計分用的查詢詞清單：完整查詢字串 + 以空白切開的每一段（去重、保留順序）。
     * 例如「咒怨 結局」→ ["咒怨 結局", "咒怨", "結局"]。
     * 注意：中文沒有空白時不會再細分，整句只算一個詞。
     *
     * @param input 使用者原始輸入
     * @return 計分用查詢詞；輸入無效時為空清單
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

    /**
     * 依已確定的語言組出各路搜尋字串。
     *
     * @param lang          偵測到的語言
     * @param rawClean      清理後的原始輸入（用於判斷意圖與既有語境）
     * @param searchSubject 實際放進搜尋字串的主體（短英文詞會加上雙引號做精準比對）
     * @return 偵測結果
     */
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

    /**
     * 有「線上看 / 哪裡看 / 串流 / watch」意圖時，去掉意圖詞取出片名，
     * 組成精準查詢：中文為 {@code "《片名》" 線上看}，其他為 {@code "片名" streaming}。
     * 書名號與雙引號可避免串流平台頁尾推薦的其他片混進來。
     *
     * @return 精準查詢；沒有觀看意圖或去掉意圖詞後為空時回傳空字串
     */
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

    /**
     * 2–10 個字元的純英數字（如 "Smile"、"M3GAN"）加上雙引號，要求搜尋引擎精準比對，
     * 避免短英文詞被當成一般單字而抓回大量無關結果。
     */
    private String formatExactEntityIfShortLatin(String text) {
        if (text.matches("^[A-Za-z0-9]{2,10}$")) {
            return "\"" + text + "\"";
        }
        return text;
    }

    /**
     * 依「某語言獨有的文字」快速判斷語言，比 Lingua 更準也更快：
     * 韓文字母 → 韓文、平假名或片假名 → 日文、泰文字母 → 泰文、西里爾字母 → 俄文、阿拉伯字母 → 阿拉伯文。
     * 逐字掃描，遇到第一個符合的字就回傳。
     *
     * @return 判斷出的語言；沒有獨有文字時回傳 null
     */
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

    /**
     * 判斷查詢是否已經帶有恐怖語境或明確意圖，若是就不再加「恐怖電影」後綴，避免查詢變成
     * 「恐怖電影 咒怨 恐怖電影」或「恐怖電影 咒怨 線上看」這類干擾搜尋的字串。
     * 包含多語系的恐怖詞，以及線上看、介紹、影評、wiki 等意圖詞。
     *
     * @param text   清理後的輸入
     * @param suffix 該語言的恐怖電影後綴
     * @return 已有語境時回傳 true
     */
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

    /**
     * 清理使用者輸入：
     * <ol>
     *   <li>看起來像程式碼或注入攻擊（大括號、分號、script 標籤、SQL select…from 等）→ 整個丟棄回傳空字串；</li>
     *   <li>不在英文單字中間的連字號換成空白（保留 "ju-on" 這類片名）；</li>
     *   <li>標點符號換成空白（書名號《》也會被移除），只保留文字、數字、空白與連字號；</li>
     *   <li>合併連續空白，並截斷到最多 50 個字元。</li>
     * </ol>
     *
     * @param input 原始輸入
     * @return 清理後的字串；無效時回傳空字串
     */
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