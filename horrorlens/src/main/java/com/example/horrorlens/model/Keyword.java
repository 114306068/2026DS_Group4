package com.example.horrorlens.model;

/**
 * 單一關鍵字與它的權重與分類
 * 支援負權重，用來壓低盜版、線上看廣告或無關頁面
 */
public class Keyword {

    public enum Category {
        FILM,     // 電影相關詞彙 (FilmList)
        HORROR,   // 恐怖類型、地區詞彙 (HorrorList)
        ENTITY,   // 經典片名與人物：與查詢相關時全額計分，無關時僅作弱恐怖背景訊號
        NEGATIVE  // 負向過濾詞彙 (如：線上看、賭博、廣告)
    }

    private final String name;
    private final double weight;
    private final Category category;

    public Keyword(String name, double weight, Category category) {
        this.name = name;
        this.weight = weight;
        this.category = category;
    }

    public String getName() {
        return name;
    }

    public double getWeight() {
        return weight;
    }

    public Category getCategory() {
        return category;
    }
}