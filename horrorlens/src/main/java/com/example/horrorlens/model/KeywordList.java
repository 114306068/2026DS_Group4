package com.example.horrorlens.model;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 關鍵字權重表 (Singleton，由 Spring @Component 管理)
 * 收錄中英文與全球主要恐怖片大國語系（韓、日、泰、印尼、西、法、德、俄）的 FilmList 與 HorrorList
 */
@Component
public class KeywordList {

    private final List<Keyword> keywords = new ArrayList<>();

    public KeywordList() {
        initDefaultKeywords();
    }

    public void add(Keyword keyword) {
        keywords.add(keyword);
    }

    public List<Keyword> getKeywords() {
        return Collections.unmodifiableList(keywords);
    }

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
        String[] titlesAndPeople = {
            "咒", "incantation", "大黑佛母", "逃出絕命鎮", "get out", "噤界", "a quiet place",
            "陰兒房", "insidious", "仲夏魘", "midsommar", "宿怨", "hereditary",
            "薩滿", "the medium", "厲陰宅", "the conjuring", "安娜貝爾", "annabelle", "鬼修女", "the nun",
            "鬼影實錄", "paranormal activity", "鬼店", "the shining",
            "咒怨", "ju-on", "伽椰子", "七夜怪談", "ringu", "貞子",
            "粽邪", "返校", "detention", "紅衣小女孩", "女鬼橋",
            "牠", "it", "我們", "us", "們", "men", "不！", "nope",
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