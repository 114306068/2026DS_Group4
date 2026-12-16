package com.example.horrorlens.model;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 關鍵字權重表 (KeywordList)：
 * 由 Spring {@code @Component} 管理的單例 (Singleton)，整個應用程式共用同一份。
 * 收錄中英文與全球主要恐怖片大國語系（韓、日、泰、印尼、西、法、德、俄）的詞彙。
 *
 * <p>共分五組，權重由小到大大致代表「這個詞有多能證明網頁是恐怖電影相關」：
 * <table border="1">
 *   <tr><th>組別</th><th>分類</th><th>權重</th><th>用途</th></tr>
 *   <tr><td>FilmList 影視詞</td><td>FILM</td><td>1.0</td><td>判斷網頁是否在談電影（影評、預告、串流平台等）</td></tr>
 *   <tr><td>HorrorList 核心恐怖詞</td><td>HORROR</td><td>1.2</td><td>恐怖類型與意象（鬼片、驅魔、凶宅等）</td></tr>
 *   <tr><td>第二層弱訊號詞</td><td>HORROR</td><td>0.35</td><td>災難、末日等邊緣詞，只加分、不能單獨讓網頁進入主力層</td></tr>
 *   <tr><td>經典片名與人物</td><td>HORROR</td><td>1.5</td><td>知名恐怖片、導演、片廠，命中代表高度相關</td></tr>
 *   <tr><td>負向詞</td><td>NEGATIVE</td><td>-15.0</td><td>盜版站、博弈、購物、食譜等，命中即大幅扣分</td></tr>
 * </table>
 *
 * <p>WebPage 會以權重是否 &ge; 1.0 來區分「核心恐怖分」與「第二層恐怖分」，
 * 所以新增恐怖詞時要注意權重落在哪一邊。
 *
 * <p>其他使用者：RelativeKeywordExtractor 也會掃描 HORROR 類別的詞，從高分網頁中找出熱門延伸詞。
 */
@Component
public class KeywordList {

    /** 所有關鍵字；只在建構時寫入，之後透過唯讀清單對外提供 */
    private final List<Keyword> keywords = new ArrayList<>();

    /** Spring 建立 Bean 時呼叫，載入全部預設關鍵字 */
    public KeywordList() {
        initDefaultKeywords();
    }

    /**
     * 新增一個關鍵字。
     * 注意：底層 ArrayList 不是執行緒安全的，只應在啟動階段呼叫。
     *
     * @param keyword 要加入的關鍵字
     */
    public void add(Keyword keyword) {
        keywords.add(keyword);
    }

    /**
     * @return 所有關鍵字的唯讀清單（呼叫端無法修改）
     */
    public List<Keyword> getKeywords() {
        return Collections.unmodifiableList(keywords);
    }

    /**
     * 載入預設的五組關鍵字。
     * 詞彙一律以小寫或原文書寫；比對時 WebPage 會先把網頁文字轉小寫，
     * 英文詞會以「前後不是英數字」的邊界比對（例如 "it" 不會命中 "with"），中日韓泰文則直接子字串比對。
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

        // 2. HorrorList - 多語系恐怖類型與核心意象詞彙 (基礎權重 1.2)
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
            add(new Keyword(w, 1.2, Keyword.Category.HORROR));
        }

        // 2.5 Tier-2 弱驚悚／災難／生存延伸詞 (基礎權重極低 0.35，僅作為第二層次要加分，不會單獨觸發第一層純恐怖加權)
        String[] secondaryHorrorSignals = {
            "災難", "生存", "精神", "感染", "末日", "異變", "失蹤", "目擊", "禁忌傳說", "推薦"
        };
        for (String w : secondaryHorrorSignals) {
            add(new Keyword(w, 0.35, Keyword.Category.HORROR));
        }

        // 3. HorrorList - 經典恐怖片名、導演、片廠與人物 (基礎權重 1.5)
        //    注意：部分片名是很短的常用字（如「咒」「牠」「我們」「微笑」、英文 "it" "us" "saw"），
        //    在一般文章中也可能命中，造成非恐怖網頁被加分；新增片名時請留意這類誤觸。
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
        //    計分方式與其他組不同：每命中一次（不分標題或內文）直接扣 15 分。
        //    盜版站的「整頁淘汰」則由 WebPage 的 PIRACY_SIGNALS 另外處理。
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