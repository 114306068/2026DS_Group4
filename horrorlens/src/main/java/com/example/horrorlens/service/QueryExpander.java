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
 * <p><b>主要工作：</b>
 * <ol>
 *   <li>{@link #detectAndExpand}：清理輸入、判斷語言、產生要給 Tavily 的搜尋字串；</li>
 *   <li>{@link #extractScoringTerms}：把查詢拆成計分用的詞，交給 WebPage 判斷「網頁有沒有提到查詢」。</li>
 * </ol>
 *
 * <p><b>語言判斷順序（由快到慢）：</b>
 * <ol>
 *   <li>看文字系統：出現韓文、日文假名、泰文、西里爾字母、阿拉伯字母，直接判定該語言；</li>
 *   <li>只有英文字母、數字、連字號 → 英文；</li>
 *   <li>其他交給 Lingua（N-gram 統計模型）計算各語言的信心值，最高且 &ge; 0.55 才採用；</li>
 *   <li>都判斷不出來 → 「EN/ZH」：當成英文專有名詞，同時搜中英文。</li>
 * </ol>
 * 第 1、2 步可以避開 Lingua 對短字串容易判錯的問題（例如短英文片名被判成其他語言）。
 *
 * <p>注意：目前 SearchEngine 只用到 expandedQuery、horrorShortQuery、zhCompanionQuery；
 * movieFallbackQuery 與 intentTargetQuery 有產生但沒有被使用。
 */
@Service
public class QueryExpander {

    /** Lingua 信心值門檻：最高的語言信心值要 &ge; 0.55 才採用，否則當作 EN/ZH 處理 */
    private static final double CONFIDENCE_THRESHOLD = 0.55;

    /**
     * 查詢分析結果。
     *
     * @param langCode           語言代碼，例如 ZH、EN、JA；判斷不出來時為 EN/ZH；空查詢為 AUTO
     * @param langLabel          顯示在畫面上的語言名稱
     * @param expandedQuery      主要搜尋字串：「關鍵詞 + 該語言的恐怖電影」；查詢本身已有恐怖語境時就是關鍵詞本身
     * @param horrorShortQuery   中文專用第二組：「關鍵詞 恐怖片」；非中文或已有恐怖語境時為空字串
     * @param zhCompanionQuery   英文專用中文組：「關鍵詞 恐怖電影」，讓英文查詢也能找到中文網頁；非英文時為空字串
     * @param movieFallbackQuery 「關鍵詞 + 電影」（目前沒有被使用）
     * @param intentTargetQuery  觀看意圖查詢，例如「"《咒》" 線上看」（目前沒有被使用）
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

    /** 各語言在畫面上顯示的名稱 */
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

    /** 各語言的「恐怖電影」，接在關鍵詞後面組成 expandedQuery */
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

    /** 各語言的「電影」，組成 movieFallbackQuery */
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

    /** Lingua 語言偵測器，啟動時建立一次後重複使用 */
    private LanguageDetector detector;

    /**
     * Spring 建立這個元件後自動呼叫（{@code @PostConstruct}），初始化 Lingua。
     *
     * <p>只載入 15 種語言，並使用低精確度模式（withLowAccuracyMode）：
     * 少載入語言模型可以大幅減少記憶體和啟動時間，對短查詢的準確度影響不大。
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
     * 分析查詢並產生搜尋字串。
     *
     * <p>流程：清理輸入 → 短英文名稱加引號 → 依「語言判斷順序」（見類別說明）決定語言 → 組出各組搜尋字串。
     *
     * @param input 使用者輸入
     * @return 分析結果；輸入為空或被判定為注入字串時，回傳各欄位皆為空的結果（SearchEngine 會直接回傳無結果）
     */
    public DetectedQuery detectAndExpand(String input) {
        String clean = sanitize(input);
        if (clean.isEmpty()) {
            return new DetectedQuery("AUTO", "Universal", "", "", "", "", "");
        }

        // 短英文名稱加引號做精確搜尋，例如 Us → "Us"，避免搜到一般用法的 us
        String searchSubject = formatExactEntityIfShortLatin(clean);

        Language scriptHint = detectUniqueScript(clean);
        if (scriptHint != null) {
            return buildDetectedResult(scriptHint, clean, searchSubject);
        }

        if (clean.matches("^[A-Za-z0-9-]+$")) {
            return buildDetectedResult(Language.ENGLISH, clean, searchSubject);
        }

        // 交給 Lingua：回傳依信心值排序的各語言，取第一名
        SortedMap<Language, Double> confidences = detector.computeLanguageConfidenceValues(clean);
        if (!confidences.isEmpty()) {
            Language topLang = confidences.firstKey();
            double topScore = confidences.get(topLang);

            if (topScore >= CONFIDENCE_THRESHOLD && topLang != Language.UNKNOWN) {
                return buildDetectedResult(topLang, clean, searchSubject);
            }
        }

        // 判斷不出語言：當成英文專有名詞，同時準備英文與中文搜尋字串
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
     * 只取主要搜尋字串（目前專案中沒有被呼叫）。
     *
     * @param input 使用者輸入
     * @return expandedQuery
     */
    public String expandNative(String input) {
        return detectAndExpand(input).expandedQuery();
    }

    /**
     * 產生計分用的查詢詞：完整查詢 + 用空白切開的每個詞，去除重複並保留順序。
     *
     * <p>例：「咒怨 線上看」→ [咒怨 線上看, 咒怨, 線上看]。
     * 中文沒有空白時只會有完整查詢一個詞；單字比對等細節由 WebPage 處理。
     *
     * @param input 使用者輸入
     * @return 查詢詞清單；輸入為空時回傳空清單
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
     * 依語言組出各組搜尋字串。
     *
     * <p>「已有恐怖語境」（查詢本身含恐怖、horror、線上看、影評等字）時不再加後綴，
     * 避免變成「恐怖片 恐怖電影」這種重複的查詢。
     *
     * @param lang          判斷出的語言
     * @param rawClean      清理後的輸入
     * @param searchSubject 搜尋主題（短英文名稱已加引號）
     * @return 分析結果
     */
    private DetectedQuery buildDetectedResult(Language lang, String rawClean, String searchSubject) {
        String code = lang.getIsoCode639_1().toString().toUpperCase();
        String label = LANG_LABELS.getOrDefault(lang, lang.name());
        String horrorSuffix = HORROR_SUFFIX.getOrDefault(lang, "horror movie");
        String movieSuffix = MOVIE_ONLY_SUFFIX.getOrDefault(lang, "movie");

        boolean hasContext = alreadyHasHorrorContext(rawClean, horrorSuffix);
        // 統一將使用者輸入的核心主題詞置前（{主題詞} 恐怖電影），避免「恐怖電影」置前抓回類型總覽百科
        String horrorQuery = hasContext
            ? searchSubject
            : (searchSubject + " " + horrorSuffix);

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
     * 觀看意圖查詢：查詢含「線上看 / 哪裡看 / 串流 / watch」時，去掉這些字取出片名，
     * 組成「"《片名》" 線上看」或「"片名" streaming」。目前產生後沒有被 SearchEngine 使用。
     *
     * @param rawClean 清理後的輸入
     * @return 意圖查詢；沒有觀看意圖時回傳空字串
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
     * 2–10 個英數字的輸入加上雙引號，讓搜尋引擎做精確比對。
     *
     * @param text 輸入
     * @return 加引號或原樣的字串
     */
    private String formatExactEntityIfShortLatin(String text) {
        if (text.matches("^[A-Za-z0-9]{2,10}$")) {
            return "\"" + text + "\"";
        }
        return text;
    }

    /**
     * 用文字系統直接判斷語言：韓文、日文假名、泰文、西里爾字母（俄文）、阿拉伯字母都是該語言專用的，
     * 只要出現一個字就能確定，不需要 Lingua。
     * 中文漢字不在這裡判斷，因為日文也用漢字。
     *
     * @param text 輸入
     * @return 判斷出的語言；沒有專用文字時回傳 null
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
     * 查詢本身是否已經有恐怖或影視語境（含後綴本身、各語言的「恐怖」、或線上看、影評、wiki 等字）。
     * 有的話就不再加「恐怖電影」後綴。
     *
     * @param text   輸入
     * @param suffix 該語言的恐怖電影後綴
     * @return 是否已有語境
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
     * 清理輸入，防止注入攻擊並移除雜訊。
     *
     * <ol>
     *   <li>含程式碼特徵（大括號、分號、&lt;script&gt;、SQL 的 select ... from 等）→ 視為惡意輸入，回傳空字串；</li>
     *   <li>前後沒有英文字母的連字號換成空白（保留 ju-on 這類片名的連字號）；</li>
     *   <li>只保留各國文字、數字、空白和連字號，其他符號換成空白；</li>
     *   <li>合併連續空白，最多保留 50 個字。</li>
     * </ol>
     *
     * @param input 原始輸入
     * @return 清理後的字串；null 或惡意輸入時回傳空字串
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