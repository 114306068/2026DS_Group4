package com.example.horrorlens.model;

import java.util.ArrayList;
import java.util.List;

/**
 * 樹中的一個節點，對應一個網頁
 * 支援後序走訪累加子節點分數 (衰減係數 0.5)
 */
public class WebNode {

    private final WebPage page;
    private WebNode parent;
    private final List<WebNode> children;
    private double nodeScore;

    public WebNode(WebPage page) {
        this.page = page;
        this.children = new ArrayList<>();
        this.nodeScore = 0.0;
    }

    public void addChild(WebNode child) {
        child.setParent(this);
        this.children.add(child);
    }

    /**
     * 後序走訪計算節點分數：
     * 葉節點：直接使用自身 WebPage 分數
     * 根節點：自身分數 + 0.5 * Σ 子節點分數
     */
    public void computeNodeScore(KeywordList keywordList, List<String> queryTerms) {
        double childrenSum = 0.0;
        for (WebNode child : children) {
            child.computeNodeScore(keywordList, queryTerms);
            childrenSum += child.getNodeScore();
        }
        page.computeScore(keywordList, queryTerms);
        this.nodeScore = page.getScore() + 0.5 * childrenSum;
    }

    public int getDepth() {
        int depth = 0;
        WebNode curr = this.parent;
        while (curr != null) {
            depth++;
            curr = curr.parent;
        }
        return depth;
    }

    public WebPage getPage() {
        return page;
    }

    public WebNode getParent() {
        return parent;
    }

    public void setParent(WebNode parent) {
        this.parent = parent;
    }

    public List<WebNode> getChildren() {
        return children;
    }

    public double getNodeScore() {
        return nodeScore;
    }
}
