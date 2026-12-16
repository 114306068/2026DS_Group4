package com.example.horrorlens.model;

/**
 * 單一關鍵字資料類別 (Keyword)：
 * 記錄一個關鍵字的「文字」、「權重」與「分類」，是整個規則計分系統的最小單位。
 *
 * <p>使用方式：
 * <ul>
 *   <li>由 {@link KeywordList} 在啟動時建立所有預設關鍵字；</li>
 *   <li>{@link WebPage#computeScore} 會逐一比對每個關鍵字在網頁「標題」與「內文」中出現的次數，
 *       再依分類套用不同的倍率（例如 FILM 標題 ×5、內文 ×2），乘上本類別的權重後累加成分數。</li>
 * </ul>
 *
 * <p>權重說明：
 * <ul>
 *   <li>正權重：命中越多分數越高（如影視詞 1.0、「恐怖」與經典片名 1.5）；</li>
 *   <li>權重 &lt; 1.0 的 HORROR 詞：被 WebPage 視為「第二層弱訊號」，只能加分，不能單獨讓網頁進入純恐怖主力層；</li>
 *   <li>負權重：用來壓低盜版、博弈、購物等無關網頁（NEGATIVE 類別固定 -15.0）。</li>
 * </ul>
 *
 * <p>本類別為不可變物件 (immutable)，建立後欄位不會再改變，可安全地在多執行緒間共用。
 */
public class Keyword {

    /**
     * 關鍵字分類，決定 WebPage 計分時要把命中次數累加到哪一種分數。
     */
    public enum Category {
        /** 電影相關詞彙 (FilmList)：如「電影」「影評」「Netflix」，用來判斷網頁是否具備影視語境 */
        FILM,
        /** 恐怖類型、意象、片名與人物 (HorrorList)：如「恐怖」「驅魔」「咒怨」，用來判斷恐怖純度 */
        HORROR,
        /**
         * 實體（片名、人物）分類：計分時和 HORROR 完全相同處理。
         * 目前 KeywordList 沒有任何 ENTITY 關鍵字（片名與人名都歸在 HORROR），保留給日後擴充。
         */
        ENTITY,
        /** 負向過濾詞彙：如盜版站名、博弈、購物，命中即大幅扣分 */
        NEGATIVE
    }

    /** 關鍵字文字（比對時不分大小寫） */
    private final String name;
    /** 權重：命中次數 × 位置倍率 × 權重 = 該關鍵字貢獻的分數；可為負數 */
    private final double weight;
    /** 分類：決定分數累加到影視分、恐怖分或負向分 */
    private final Category category;

    /**
     * 建立一個關鍵字。
     *
     * @param name     關鍵字文字
     * @param weight   權重（正數加分、負數扣分）
     * @param category 分類
     */
    public Keyword(String name, double weight, Category category) {
        this.name = name;
        this.weight = weight;
        this.category = category;
    }

    /** @return 關鍵字文字 */
    public String getName() {
        return name;
    }

    /** @return 權重 */
    public double getWeight() {
        return weight;
    }

    /** @return 分類 */
    public Category getCategory() {
        return category;
    }
}
