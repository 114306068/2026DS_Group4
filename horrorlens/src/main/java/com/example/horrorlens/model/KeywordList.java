package com.example.horrorlens.model;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 關鍵字權重表 (Singleton，由 Spring @Component 管理)
 * 收錄中英文與全球主要恐怖片大國語系（韓、日、泰、印尼、西、法、德、俄）的 FilmList 與 HorrorList
 *
 * <p><b>用途：</b>WebPage 計分時逐一檢查這裡的每個 {@link Keyword}，
 * 看它在網頁標題、內文各出現幾次，再乘上權重。RelativeKeywordExtractor 也會用它找出網頁裡的高頻實體詞。
 *
 * <p><b>五組關鍵字：</b>
 * <table border="1">
 *   <tr><th>組別</th><th>分類</th><th>權重</th><th>標題一次 / 內文一次</th></tr>
 *   <tr><td>影視基礎詞（電影、影評、netflix…）</td><td>FILM</td><td>1.0</td><td>5.0 / 2.0</td></tr>
 *   <tr><td>核心恐怖詞（恐怖、鬼片、驅魔…）</td><td>HORROR</td><td>1.5</td><td>7.5 / 3.0</td></tr>
 *   <tr><td>弱驚悚延伸詞（災難、生存、末日…）</td><td>HORROR</td><td>0.35</td><td>1.75 / 0.7</td></tr>
 *   <tr><td>經典片名、導演、片廠（咒、溫子仁、A24…）</td><td>HORROR</td><td>1.5</td><td>7.5 / 3.0</td></tr>
 *   <tr><td>負面雜訊詞（小鴨、博弈、購物網…）</td><td>NEGATIVE</td><td>-15.0</td><td>每次 -15</td></tr>
 * </table>
 *
 * <p>權重 &ge; 1 的恐怖詞算進 WebPage 的「核心恐怖分」，可以觸發第一層評分；
 * 權重 0.35 的弱驚悚詞只算「次要驚悚分」，不能單獨讓網頁進第一層。
 *
 * <p>Keyword 有 ENTITY 分類，但目前這裡沒有任何 ENTITY 關鍵字，片名與人名都歸在 HORROR。
 *
 * <p>Spring 啟動時只建立一個實例（單例），所有執行緒共用；建立後由 {@link #getKeywords} 以唯讀清單提供，
 * 所以多執行緒同時讀取是安全的。
 */
@Component
public class KeywordList {

    /** 所有關鍵字（建構時填好，之後只讀不寫） */
    private final List<Keyword> keywords = new ArrayList<>();

    /** 建構時載入預設的五組關鍵字 */
    public KeywordList() {
        initDefaultKeywords();
    }

    /**
     * 加入一個關鍵字。只在建構時由 {@link #initDefaultKeywords} 使用。
     *
     * @param keyword 關鍵字
     */
    public void add(Keyword keyword) {
        keywords.add(keyword);
    }

    /**
     * 取得所有關鍵字。
     *
     * @return 唯讀清單：外部不能新增或刪除，避免計分途中被改動
     */
    public List<Keyword> getKeywords() {
        return Collections.unmodifiableList(keywords);
    }

    /**
     * 載入預設關鍵字，分五組依序加入（各組權重見類別說明）。
     *
     * <p>注意事項：
     * <ul>
     *   <li>英文詞用整字比對（見 WebPage.countKeyword），所以 "it"、"us" 這類片名不會命中 "with"、"bus"，
     *       但仍可能命中一般句子裡的 it / us；</li>
     *   <li>單一中文字的片名（例如「咒」「牠」）會命中所有含這個字的文字，例如「詛咒」也會算到「咒」；</li>
     *   <li>「推薦」放在弱驚悚組（0.35），因為它常出現在一般網頁的側欄，權重太高會誤加分。</li>
     * </ul>
     */
    private void initDefaultKeywords() {
        // 1. FilmList (多語系電影語境基礎詞彙，基礎權重 1.0，搭配計分公式標題×5、內文×2)
        String[] filmWords = {
            // 繁中 & 英文（移除易在一般網頁側欄誤觸的「推薦」）
            "電影", "movie", "film", "影評", "劇情", "票房", "預告", "片單",
            "演員", "導演", "actor", "director", "review", "cinema", "thriller",
            "解析", "結局", "彩蛋", "無雷", "有雷", "觀後感", "上映", "影展",
            "金馬獎", "奧斯卡", "片長", "限制級", "線上看", "串流", "預告片", "票房榜",
            "netflix", "disney+", "hamivideo", "myvideo", "catchplay", "imdb",
            "cast", "trailer", "ending", "explained", "synopsis", "box office",
            // 韓、日、泰、印尼、西、法、德、俄電影核心詞
            "영화", "리뷰", "줄거리", "결말", "감독", "출연", "예고편", "박스오피스",
            "映画", "レビュー", "あらすじ", "ネタバレ", "監督", "キャスト", "予告編",
            "หนัง", "ภาพยนตร์", "รีวิว", "เรื่องย่อ", "ตัวอย่างหนัง",
            "sinopsis", "ulasan", "película", "pelicula", "reseña", "critique", "regie", "фильм"
        };
        for (String w : filmWords) {
            add(new Keyword(w, 1.0, Keyword.Category.FILM));
        }

        // 2. HorrorList - 多語系恐怖類型與核心意象詞彙 (基礎權重調為 1.5)
        String[] horrorGenres = {
            // 繁中 & 英文（高純度恐怖/靈異核心詞）
            "恐怖", "horror", "恐怖片", "鬼片", "驚悚片", "喪屍", "zombie",
            "心理恐怖", "psychological horror", "民俗恐怖", "folk horror",
            "偽紀錄片", "found footage", "靈異", "supernatural", "宗教", "民俗", "folklore",
            "殺人魔", "slasher", "惡魔", "demon", "巫術", "witchcraft", "降頭",
            "吸血鬼", "vampire", "殭屍", "活屍", "神怪", "邪教", "cult",
            "血腥", "gore", "虐殺", "獵奇", "超自然", "詛咒", "curse",
            "禁忌", "都市怪談", "都市傳說", "urban legend", "驅魔", "exorcism", "附身",
            "凶宅", "陰宅", "鬼屋", "招魂", "怨靈", "惡靈", "獻祭", "jump scare", "跳嚇",
            "病毒", "懸疑", "驚悚", "陰森", "恐慌", "詭異", "壓迫", "鬧鬼", "haunted", "屍體",
            // 韓文恐怖／靈異／巫俗核心詞（如《破墓》《哭聲》《鬼怪》）
            "공포", "스릴러", "오컬트", "무당", "귀신", "저주", "악령", "좀비", "퇴마", "심령", "미스터리", "공포영화",
            // 日文恐怖／怪談／怨靈核心詞
            "ホラー", "怪談", "心霊", "呪い", "悪霊", "幽霊", "ゾンビ", "オカルト", "ホラー映画",
            // 泰文恐怖／鬼片核心詞
            "สยองขวัญ", "ผี", "ลี้ลับ", "อาถรรพ์", "วิญญาณ", "หนังสยองขวัญ",
            // 印尼、西、法、德、俄恐怖核心詞
            "horor", "hantu", "setan", "mistis", "kesurupan",
            "terror", "miedo", "fantasma", "maldición",
            "horreur", "épouvante", "fantôme", "grusel", "ужасов", "ужасы", "призрак"
        };
        for (String w : horrorGenres) {
            add(new Keyword(w, 1.5, Keyword.Category.HORROR));
        }

        // 2.1 其他語系補充（越南、土耳其、阿拉伯、印地、希伯來、希臘、烏克蘭、波斯、他加祿、葡萄牙、義大利、波蘭、荷蘭）
        //     沒有這些詞時，這些語言的恐怖片網頁會因為「沒有影視或恐怖字眼」被 WebPage 判為 0 分而消失。
        //     權重與上面相同：影視詞 1.0、恐怖詞 1.5。
        String[] moreFilmWords = {
            "phim", "đạo diễn", "điện ảnh",               // 越南文
            "sinema", "yönetmen", "fragman",               // 土耳其文
            "فيلم", "أفلام", "سينما",                      // 阿拉伯文
            "फ़िल्म", "फिल्म", "निर्देशक",                   // 印地文
            "סרט", "במאי", "קולנוע",                       // 希伯來文
            "ταινία", "σκηνοθέτης", "κινηματογράφος",      // 希臘文
            "фільм", "режисер", "кіно",                    // 烏克蘭文
            "فیلم", "کارگردان", "سینما",                   // 波斯文
            "pelikula", "direktor",                        // 他加祿文
            "filme", "diretor", "regista", "pellicola",    // 葡萄牙文、義大利文
            "reżyser", "kino", "regisseur", "speelfilm"    // 波蘭文、荷蘭文
        };
        for (String w : moreFilmWords) {
            add(new Keyword(w, 1.0, Keyword.Category.FILM));
        }
        String[] moreHorrorWords = {
            "kinh dị", "ma quỷ", "rùng rợn",               // 越南文
            "korku", "gerilim",                            // 土耳其文
            "رعب", "مرعب",                                 // 阿拉伯文
            "हॉरर", "डरावनी", "भूत",                         // 印地文
            "אימה",                                        // 希伯來文
            "τρόμου", "τρόμος",                            // 希臘文
            "жахів", "жахи",                               // 烏克蘭文
            "ترسناک", "وحشت",                              // 波斯文
            "katatakutan", "multo",                        // 他加祿文
            "orrore", "grozy",                             // 義大利文、波蘭文
            // 德文、荷蘭文常把「恐怖片」寫成一個字，整字比對時 "horror" 不會命中 "horrorfilm"，所以另外列出
            "horrorfilm", "gruselfilm", "griezelfilm"
        };
        for (String w : moreHorrorWords) {
            add(new Keyword(w, 1.5, Keyword.Category.HORROR));
        }

        // 2.5 Tier-2 弱驚悚／災難／生存延伸詞 (基礎權重極低 0.35，僅作為第二層次要加分，不會單獨觸發第一層純恐怖加權)
        String[] secondaryHorrorSignals = {
            "災難", "生存", "精神", "感染", "末日", "異變", "失蹤", "目擊", "禁忌傳說", "推薦"
        };
        for (String w : secondaryHorrorSignals) {
            add(new Keyword(w, 0.35, Keyword.Category.HORROR));
        }

        // 3. HorrorList - 經典恐怖片名、導演、片廠與人物 (基礎權重 1.5)
        String[] titlesAndPeople = {
            "咒", "incantation", "大黑佛母", "逃出絕命鎮", "get out", "噤界", "a quiet place",
            "陰兒房", "insidious", "仲夏魘", "midsommar", "宿怨", "hereditary",
            "薩滿", "the medium", "厲陰宅", "the conjuring", "安娜貝爾", "annabelle", "鬼修女", "the nun",
            "鬼影實錄", "paranormal activity", "鬼店", "the shining",
            "咒怨", "ju-on", "伽椰子", "七夜怪談", "ringu", "貞子",
            "粽邪", "返校", "detention", "紅衣小女孩", "女鬼橋",
            "牠", "it", "我們", "us", "men", "不！", "nope",
            "屍速列車", "train to busan", "破墓", "exhuma", "파묘", "哭聲", "곡성", "the wailing",
            "鬼影", "shutter", "鬼聲泣", "ธี่หยด", "death whisperer",
            "pengabdi setan", "鬼搖靈", "el orfanato", "靈異孤兒院",
            "大法師", "the exorcist", "奪魂鋸", "saw", "絕命終結站", "final destination",
            "驚聲尖叫", "scream", "沉默的羔羊", "微笑", "smile", "窒友梅根", "m3gan",
            "懼裂", "the substance", "長腿", "longlegs", "異形", "alien",
            "a24", "blumhouse", "布倫屋",
            "柯孟融", "廖士涵", "john krasinski", "emily blunt", "溫子仁", "james wan",
            "ari aster", "艾瑞艾斯特", "jordan peele", "喬登皮爾",
            "stanley kubrick", "stephen king", "史蒂芬金", "徐漢強", "王淨", "장재현"
        };
        for (String w : titlesAndPeople) {
            add(new Keyword(w, 1.5, Keyword.Category.HORROR));
        }

        // 4. Negative Keywords - 壓低盜版、博弈或無關廣告網頁分數
        String[] negativeWords = {
            "線上看小鴨", "免費高清線上看", "gimy", "劇迷", "楓林網", "小鴨影音",
            "bd高清", "hd中字", "線上看完整版", "娛樂城", "博弈", "下注", "色情", "av",
            "다시보기", "무료보기", "購物網", "優惠券", "折扣碼", "蝦皮購物", "momo購物",
            "房地產", "食譜", "補習班", "徵才", "氣象預報"
        };
        for (String w : negativeWords) {
            add(new Keyword(w, -15.0, Keyword.Category.NEGATIVE));
        }
    }
}