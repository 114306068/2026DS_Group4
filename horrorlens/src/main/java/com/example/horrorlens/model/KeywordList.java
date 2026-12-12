package com.example.horrorlens.model;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 關鍵字權重表 (Singleton，由 Spring @Component 管理)
 * 完整收錄第四組期末報告中的 FilmList、HorrorList 與負向過濾詞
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
        // 1. FilmList (電影相關基礎詞彙，基礎權重 1.0，搭配計分公式標題×5、內文×2)
        String[] filmWords = {
            "電影", "movie", "film", "影評", "劇情", "票房", "預告", "片單", "推薦",
            "演員", "導演", "actor", "director", "review", "cinema", "thriller"
        };
        for (String w : filmWords) {
            add(new Keyword(w, 1.0, Keyword.Category.FILM));
        }

        // 2. HorrorList - 類型詞彙 (報告 p.2)
        String[] horrorGenres = {
            "恐怖", "horror", "喪屍", "zombie", "心理恐怖", "psychological horror",
            "靈異", "supernatural", "宗教", "民俗", "folklore", "殺人魔", "slasher",
            "惡魔", "demon", "巫術", "witchcraft", "吸血鬼", "vampire", "精神",
            "殭屍", "神怪", "邪教", "cult", "血腥", "gore", "生存", "超自然",
            "詛咒", "curse", "禁忌", "都市怪談", "urban legend", "驅魔", "exorcism",
            "災難", "病毒", "懸疑", "驚悚", "陰森", "恐慌", "詭異", "壓迫", "鬧鬼", "haunted", "屍體"
        };
        for (String w : horrorGenres) {
            add(new Keyword(w, 1.2, Keyword.Category.HORROR));
        }

        // 3. HorrorList - 經典恐怖片名與人物 (報告 p.2-3)
        String[] titlesAndPeople = {
            "咒", "incantation", "逃出絕命鎮", "get out", "噤界", "a quiet place",
            "陰兒房", "insidious", "仲夏魘", "midsommar", "薩滿", "the medium",
            "厲陰宅", "the conjuring", "鬼影實錄", "paranormal activity",
            "鬼店", "the shining", "感染", "咒怨", "ju-on", "七夜怪談", "ringu",
            "粽邪", "返校", "detention", "牠", "屍速列車", "train to busan",
            "柯孟融", "廖士涵", "john krasinski", "emily blunt", "溫子仁", "james wan",
            "ari aster", "stanley kubrick", "stephen king", "徐漢強", "王淨"
        };
        for (String w : titlesAndPeople) {
            add(new Keyword(w, 1.5, Keyword.Category.ENTITY));
        }

        // 4. Negative Keywords - 壓低盜版、博弈或無關廣告網頁分數
        String[] negativeWords = {
            "線上看小鴨", "免費高清線上看", "gimy", "劇迷", "楓林網", "小鴨影音",
            "bd高清", "hd中字", "線上看完整版", "娛樂城", "博弈", "下注", "色情", "av"
        };
        for (String w : negativeWords) {
            add(new Keyword(w, -15.0, Keyword.Category.NEGATIVE));
        }
    }
}