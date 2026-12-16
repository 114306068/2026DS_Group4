package com.example.horrorlens.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 網頁樹節點 (WebNode)：
 * {@link WebTree} 中的一個節點，對應一個網頁 ({@link WebPage})。
 *
 * <p>樹狀結構：
 * <ul>
 *   <li>根節點 = 搜尋結果的主網頁；</li>
 *   <li>子節點 = 從主網頁延伸出的子網頁（目前最多 2 個，由 WebTree 的 PriorityQueue 選出），
 *       實務上樹的深度只有兩層。</li>
 * </ul>
 *
 * <p>節點分數 (nodeScore) 以「後序走訪」計算：先算完所有子節點，再算自己，
 * 公式為：<b>nodeScore = 自身網頁分數 + 0.5 × Σ 子節點 nodeScore</b>。
 * 子網頁分數乘上 0.5 的衰減係數，代表「延伸內容有加分，但不能比主網頁本身重要」。
 */
public class WebNode {

    /** 這個節點代表的網頁 */
    private final WebPage page;
    /** 父節點；根節點為 null */
    private WebNode parent;
    /** 子節點清單 */
    private final List<WebNode> children;
    /** 後序走訪計算出的節點總分（含子節點衰減加總） */
    private double nodeScore;

    /**
     * 以一個網頁建立節點，初始沒有子節點、分數為 0。
     *
     * @param page 節點對應的網頁
     */
    public WebNode(WebPage page) {
        this.page = page;
        this.children = new ArrayList<>();
        this.nodeScore = 0.0;
    }

    /**
     * 加入一個子節點，並同時設定子節點的父節點指向自己。
     *
     * @param child 要加入的子節點
     */
    public void addChild(WebNode child) {
        if (child != null) {
            child.setParent(this);
            this.children.add(child);
        }
    }

    /**
     * 後序走訪計算節點分數：
     * <ol>
     *   <li>先遞迴計算每個子節點的分數並加總；</li>
     *   <li>再用 {@link WebPage#computeScore} 計算自身網頁分數；</li>
     *   <li>葉節點：nodeScore = 自身分數；</li>
     *   <li>非葉節點：nodeScore = 自身分數 + 0.5 × Σ 子節點分數。</li>
     * </ol>
     * 結果四捨五入到小數第一位。
     *
     * <p>例：主網頁 60 分、兩個子網頁各 20 分 → 60 + 0.5 × (20 + 20) = 80。
     *
     * <p>注意：這個方法會重新呼叫每個節點的 {@code page.computeScore}，
     * 子網頁也會被當成主網頁用完整公式重算，而不是用 computeSubPageScore 的分數。
     * 目前 SearchEngine 是在加入子網頁「之前」呼叫，所以實際上只算到根節點自己。
     *
     * @param keywordList 關鍵字權重表
     * @param queryTerms  使用者查詢拆出的計分詞
     */
    public void computeNodeScore(KeywordList keywordList, List<String> queryTerms) {
        double childrenSum = 0.0;
        for (WebNode child : children) {
            child.computeNodeScore(keywordList, queryTerms);
            childrenSum += child.getNodeScore();
        }
        if (page != null) {
            page.computeScore(keywordList, queryTerms);
            this.nodeScore = Math.round((page.getScore() + 0.5 * childrenSum) * 10.0) / 10.0;
        } else {
            this.nodeScore = Math.round((0.5 * childrenSum) * 10.0) / 10.0;
        }
    }

    /**
     * 計算此節點在樹中的深度（根節點為 0），做法是一路往父節點走到根為止。
     * 目前專案中沒有被呼叫。
     *
     * @return 節點深度
     */
    public int getDepth() {
        int depth = 0;
        WebNode curr = this.parent;
        while (curr != null) {
            depth++;
            curr = curr.parent;
        }
        return depth;
    }

    /** @return 節點對應的網頁 */
    public WebPage getPage() {
        return page;
    }

    /** @return 父節點；根節點回傳 null */
    public WebNode getParent() {
        return parent;
    }

    /** @param parent 要設定的父節點（通常由 {@link #addChild} 自動設定） */
    public void setParent(WebNode parent) {
        this.parent = parent;
    }

    /** @return 子節點清單（可直接修改） */
    public List<WebNode> getChildren() {
        return children;
    }

    /** @return 最近一次 {@link #computeNodeScore} 或 AI 融合後設定的節點總分 */
    public double getNodeScore() {
        return nodeScore;
    }

    /**
     * 供 {@code AiReranker} 將 AI 相關度與規則分數融合後的最終恐怖指數寫回根節點。
     *
     * <p>寫入的值是「規則分 × AI 倍數」（AI 0–4 分乘 0.22、5 分以上乘 0.30 + 0.90 × AI/10、漏評乘 0.65）。
     * 寫入後 WebTree.getScore() 與 getRuleScore() 都會回傳這個新值。
     *
     * @param nodeScore 融合後的最終恐怖指數
     */
    public void setNodeScore(double nodeScore) {
        this.nodeScore = Math.round(nodeScore * 10.0) / 10.0;
    }
}