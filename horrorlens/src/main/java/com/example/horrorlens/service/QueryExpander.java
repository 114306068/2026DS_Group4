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
- Lingua 全語系自動偵測與多路檢索擴充模組 (QueryExpander)：
- 剔除易抓回社會新聞的單獨「恐怖」後綴，改為針對中文輸入產生：
- 1. expandedQuery（關鍵詞 + 恐怖電影）
- 2. horrorShortQuery（關鍵詞 + 恐怖片）
- 3. movieFallbackQuery（關鍵詞 + 電影）
- 三路互補召回後統一交由 WebPage 權重矩陣重新計分排序。
=======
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
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
 */
// @Service 標記這是一個業務邏輯服務，由 Spring 管理並提供給 SearchEngine 進行查詢前處理
@Service
public class QueryExpander {

    // 封裝「語言偵測與查詢擴充結果」的不可變資料載體（Record）：
    // 一次打包語言代碼、畫面顯示標籤，以及最多 5 條不同角度的擴充搜尋字串，交給 SearchEngine 多路並發查詢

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
        String langCode,            // 語言代碼（如 ZH, EN, JA, KO）
        String langLabel,           // 顯示在前端介面上的語言狀態標籤
        String expandedQuery,       // 主力擴充查詢（例如：「咒 恐怖電影」）
        String horrorShortQuery,    // 中文專用短後綴查詢（例如：「咒 恐怖片」）
        String zhCompanionQuery,    // 英文輸入時的華語伴隨查詢（確保搜英文片名也能撈到中文影評）
        String movieFallbackQuery,  // 寬鬆影視保底查詢（例如：「咒 電影」，防止冷門片加了「恐怖」反而搜不到）
        String intentTargetQuery    // 意圖精準查詢（當偵測到「線上看」時，產生加引號的精確片源搜尋詞）
    ) {}


    // 各國語言在前端介面顯示的名稱對照表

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
        Map.entry(Language.ARABIC,     "العربية"),
        // 以下語言只靠文字系統判斷（不載入 Lingua 模型），見 detectUniqueScript
        Map.entry(Language.HINDI,      "हिन्दी"),
        Map.entry(Language.HEBREW,     "עברית"),
        Map.entry(Language.GREEK,      "Ελληνικά"),
        Map.entry(Language.UKRAINIAN,  "Українська"),
        Map.entry(Language.PERSIAN,    "فارسی")
    );


    // 各國語言對應的「恐怖電影」主力後綴詞表（把單純的片名或地點限定在恐怖電影領域內）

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
        Map.entry(Language.ARABIC,     "فيلم رعب"),
        Map.entry(Language.HINDI,      "हॉरर फ़िल्म"),
        Map.entry(Language.HEBREW,     "סרט אימה"),
        Map.entry(Language.GREEK,      "ταινία τρόμου"),
        Map.entry(Language.UKRAINIAN,  "фільм жахів"),
        Map.entry(Language.PERSIAN,    "فیلم ترسناک")
    );


    // 各國語言對應的「純電影」備援後綴詞表（用來撈取偏懸疑、驚悚或未被貼上「恐怖」標籤的作品）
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
        Map.entry(Language.ARABIC,     "فيلم"),
        Map.entry(Language.HINDI,      "फ़िल्म"),
        Map.entry(Language.HEBREW,     "סרט"),
        Map.entry(Language.GREEK,      "ταινία"),
        Map.entry(Language.UKRAINIAN,  "фільм"),
        Map.entry(Language.PERSIAN,    "فیلم")
    );

    // @PostConstruct 讓 Spring 啟動時自動載入語言模型（只建一次，重複使用）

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
            // 使用低記憶體／快速模式（LowAccuracyMode）：大幅減少啟動時間與 RAM 佔用，對短關鍵字已經足夠準確
            .withLowAccuracyMode()
            .build();
    }


    // =========================================================================
    // 核心入口方法：清洗輸入 -> 判斷語系 -> 產生多路擴充搜尋字串
    // =========================================================================
    /**
     * 分析查詢並產生搜尋字串。
     *
     * <p>流程：清理輸入 → 短英文名稱加引號 → 依「語言判斷順序」（見類別說明）決定語言 → 組出各組搜尋字串。
     *
     * @param input 使用者輸入
     * @return 分析結果；輸入為空或被判定為注入字串時，回傳各欄位皆為空的結果（SearchEngine 會直接回傳無結果）
     */
    public DetectedQuery detectAndExpand(String input) {
        // 1. 先清理特殊符號與惡意程式碼片段
        String clean = sanitize(input);
        if (clean.isEmpty()) {
            return new DetectedQuery("AUTO", "Universal", "", "", "", "", "");
        }


        // 2. 若是 2~10 字的純英文/數字短詞（如 "It", "Saw", "M3GAN"），自動加上雙引號做精確比對
        // 短英文名稱加引號做精確搜尋，例如 Us → "Us"，避免搜到一般用法的 us
        String searchSubject = formatExactEntityIfShortLatin(clean);

        // 3. 第一道快速判斷：透過 Unicode 字元區塊直接辨識獨特文字（韓文、日文假名、泰文、俄文、阿拉伯文）
        // （注意：因為中日文共用漢字，所以純漢字不會在這裡判定，會交給後面的 Lingua 統計模型區分）
        Language scriptHint = detectUniqueScript(clean);
        if (scriptHint != null) {
            return buildDetectedResult(scriptHint, clean, searchSubject);
        }

        // 4. 第二道快速判斷：純單一英文單字或數字（不含空白），直接視為英文查詢
        if (clean.matches("^[A-Za-z0-9-]+$")) {
            return buildDetectedResult(Language.ENGLISH, clean, searchSubject);
        }


        // 5. 第三道判斷：交給 Lingua 統計模型計算各語言信心分數（主要用來區分中文、西班牙文、法文、印尼文等）
        // 交給 Lingua：回傳依信心值排序的各語言，取第一名
        SortedMap<Language, Double> confidences = detector.computeLanguageConfidenceValues(clean);
        if (!confidences.isEmpty()) {
            Language topLang = confidences.firstKey();
            double topScore = confidences.get(topLang);

            // 信心度達標才採信該語言
            if (topScore >= CONFIDENCE_THRESHOLD && topLang != Language.UNKNOWN) {
                return buildDetectedResult(topLang, clean, searchSubject);
            }
        }


        // 6. 最終保底策略：當輸入太短或無法確定語言（例如專有名詞縮寫 "A24"），同時啟動「英文 + 繁體中文」雙軌查詢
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


    // 快捷方法：只取得擴充後的主要搜尋字串
    /**
     * 只取主要搜尋字串（目前專案中沒有被呼叫）。
     *
     * @param input 使用者輸入
     * @return expandedQuery
     */

    public String expandNative(String input) {
        return detectAndExpand(input).expandedQuery();
    }


    // 將使用者輸入拆解成「計分關鍵詞清單」（包含完整字串 + 空白分隔的各個子詞），供 WebPage 算分使用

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


    // =========================================================================
    // 依據偵測到的語言，組裝多路搜尋查詢字串
    // =========================================================================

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

        // 檢查使用者自己是不是已經打了「恐怖、影評、線上看」等語境詞；若已包含就不再重複疊加後綴
        boolean hasContext = alreadyHasHorrorContext(rawClean, horrorSuffix);
        // 統一將使用者輸入的核心主題詞置前（{主題詞} 恐怖電影），避免「恐怖電影」置前抓回類型總覽百科
        String horrorQuery = hasContext
            ? searchSubject
            : (searchSubject + " " + horrorSuffix);

        // 中文專屬第二路：補上口語常用的「恐怖片」（與「恐怖電影」互補，涵蓋不同部落格用詞）
        String horrorShortQuery = (lang == Language.CHINESE && !hasContext)
            ? searchSubject + " 恐怖片"
            : "";

        // 英文專屬伴隨路：當使用者搜英文片名時，同步發出一條「片名 + 恐怖電影」，優先撈回台灣/華語圈討論
        String zhCompanion = (lang == Language.ENGLISH)
            ? (alreadyHasHorrorContext(rawClean, "恐怖") ? searchSubject : searchSubject + " 恐怖電影")
            : "";

        // 意圖精準路（針對「線上看」需求）與寬鬆影視保底路（只加「電影」）
        String intentTargetQuery = buildIntentTargetQuery(rawClean);
        String movieFallback = searchSubject + " " + movieSuffix;

        return new DetectedQuery(code, label, horrorQuery, horrorShortQuery, zhCompanion, movieFallback, intentTargetQuery);
    }

    // 針對「找片源／線上看」意圖打造精準搜尋詞：
    // 把「線上看、哪裡看」等字眼剝離出純片名後，加上雙引號強制搜尋引擎精確匹配該片名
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
     * 組出「找可直接播放的正版頁面」用的搜尋字串，SearchEngine 會限定只在串流平台網域裡搜尋。
     *
     * <p>先拿掉使用者自己打的「線上看、哪裡看」等字，再統一補上「線上看」（英文等其他語言補 watch）。
     * 例：「咒怨 哪裡看」→「咒怨 線上看」。
     *
     * @param input 使用者輸入
     * @return 搜尋字串；輸入為空時回傳空字串
     */
    public String buildStreamingQuery(String input) {
        String clean = sanitize(input);
        if (clean.isEmpty()) return "";
        String core = clean.replaceAll("(?i)(線上看|哪裡看|哪里看|串流|正版|片源|\\bwatch( online)?\\b|\\bstreaming\\b)", " ")
                           .trim().replaceAll("\\s+", " ");
        if (core.isEmpty()) core = "恐怖片";
        boolean hasHan = core.codePoints().anyMatch(Character::isIdeographic);
        return core + (hasHan ? " 線上看" : " watch");
    }

    // 短英文實體精確化：
    // 若使用者輸入 2~10 個字元的純英數字（例如 "It"、"Us"、"Nope"、"M3GAN"），加上雙引號避免被當成一般英文介系詞或代名詞
    private String formatExactEntityIfShortLatin(String text) {
        if (text.matches("^[A-Za-z0-9]{2,10}$")) {
            return "\"" + text + "\"";
        }
        return text;
    }

    // 透過字元的 Unicode 編碼區段，零延遲辨識具有「排他性文字系統」的語言
    // 涵蓋：韓文、日文假名、泰文、天城文（印地文）、希伯來文、希臘文、西里爾字母（俄文 / 烏克蘭文）、阿拉伯字母（阿拉伯文 / 波斯文）
    // - 西里爾字母：出現烏克蘭文特有字母 і ї є ґ 就判為烏克蘭文，否則俄文
    // - 阿拉伯字母：出現波斯文特有字母 پ چ ژ گ ک ی 就判為波斯文，否則阿拉伯文
    // 印地、希伯來、希臘、烏克蘭、波斯文沒有載入 Lingua 模型，只靠這裡判斷，省記憶體
    private Language detectUniqueScript(String text) {
        for (int i = 0; i < text.length(); i++) {
            Character.UnicodeBlock block = Character.UnicodeBlock.of(text.charAt(i));
            // 韓文諺文音節或字母
            if (block == Character.UnicodeBlock.HANGUL_SYLLABLES
                || block == Character.UnicodeBlock.HANGUL_JAMO) {
                return Language.KOREAN;
            }
            // 日文平假名或片假名（只要出現假名就一定是日文）
            if (block == Character.UnicodeBlock.HIRAGANA
                || block == Character.UnicodeBlock.KATAKANA) {
                return Language.JAPANESE;
            }
            // 泰文字母
            if (block == Character.UnicodeBlock.THAI) {
                return Language.THAI;
            }
            // 天城文（印地文）
            if (block == Character.UnicodeBlock.DEVANAGARI) {
                return Language.HINDI;
            }
            // 希伯來字母
            if (block == Character.UnicodeBlock.HEBREW) {
                return Language.HEBREW;
            }
            // 希臘字母
            if (block == Character.UnicodeBlock.GREEK) {
                return Language.GREEK;
            }
            // 西里爾字母：有烏克蘭文特有字母時判為烏克蘭文，否則俄文
            if (block == Character.UnicodeBlock.CYRILLIC) {
                return text.matches(".*[іїєґІЇЄҐ].*") ? Language.UKRAINIAN : Language.RUSSIAN;
            }
            // 阿拉伯字母：有波斯文特有字母時判為波斯文，否則阿拉伯文
            if (block == Character.UnicodeBlock.ARABIC) {
                return text.matches(".*[پچژگکی].*") ? Language.PERSIAN : Language.ARABIC;
            }
        }
        return null;
    }

    // 判斷使用者輸入的字串是否已經包含「恐怖、鬼片、影評、線上看」等影視語境詞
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
            || lower.contains("kinh dị")
            || lower.contains("korku")
            || lower.contains("رعب")
            || lower.contains("ترسناک")
            || lower.contains("हॉरर")
            || lower.contains("אימה")
            || lower.contains("τρόμου")
            || lower.contains("жахів")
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

    // =========================================================================
    // 輸入清洗與安全防護（Sanitization）：過濾程式碼注入與干擾符號
    // =========================================================================
    private String sanitize(String input) {
        if (input == null) return "";
        // 0. 先把 emoji 翻成文字（👻 → 鬼），否則下面的符號清理會把它刪掉
        String trimmed = EmojiInterpreter.interpret(input).trim();
        // 1. 偵測是否夾帶 SQL 語法、HTML <script> 標籤或 Java/JS 程式碼片段，若是則直接清空拒絕處理
        if (trimmed.matches("(?i).*(\\{.*\\}|;|</?script|public\\s+static|void\\s+main|function\\s*\\(|select\\s+.+\\s+from).*")) {
            return "";
        }
        // 2. 符號清理：
        // - 先把「不是夾在兩個英文字母中間的連字號 -」轉成空白（保留像 Spider-Man 或 Ju-on 這種複合片名的連字號，但移除搜尋排除語法 -xxx）
        // - 再把所有非各國文字（\p{L}）、非附加符號（\p{M}）、非數字（\p{N}）、非空白與連字號的特殊符號替換成空白
        //   \p{M} 是泰文母音、印地文母音記號、阿拉伯文標音符號等「附加在字上的符號」，少了它們字會被拆壞
        String cleaned = trimmed.replaceAll("(?<![A-Za-z])-|-(?![A-Za-z])", " ")
                                .replaceAll("[^\\p{L}\\p{M}\\p{N}\\s-]", " ")
                                .trim()
                                .replaceAll("\\s+", " ");
        // 3. 限制最大長度為 50 個字元，防止超長貼文塞爆搜尋 API
        if (cleaned.length() > 50) {
            cleaned = cleaned.substring(0, 50).trim();
        }
        return cleaned;
    }
}