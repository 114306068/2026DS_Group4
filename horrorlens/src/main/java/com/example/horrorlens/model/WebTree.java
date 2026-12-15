package com.example.horrorlens.model;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * 一筆搜尋結果建成一棵樹：
 * 根節點為搜尋結果主網頁，子節點從前 5 個候選子連結中，用 PriorityQueue 取出分數最高的 2 個
 */
public class WebTree {

    private final WebNode root;
    private final Set<String> visited;
    // 抓取前 3 個最相關候選子連結並挑最高 2 個，兼顧速度與深度
    private static final int CANDIDATE_LIMIT = 3;
    private static final int KEEP_LIMIT = 2;

    public WebTree(WebPage rootPage) {
        this.root = new WebNode(rootPage);
        this.visited = new HashSet<>();
        if (rootPage != null && rootPage.getUrl() != null) {
            this.visited.add(rootPage.getUrl());
        }
    }

    /**
     * 從候選子節點清單中，利用 PriorityQueue 選出分數最高的 2 個加入樹中
     */
    public void selectTopChildren(List<WebNode> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return;
        }
        // 最大堆積 (Max-Heap)，依網頁自身分數由高到低排序
        PriorityQueue<WebNode> maxHeap = new PriorityQueue<>(
            Comparator.comparingDouble((WebNode n) -> n.getPage().getScore()).reversed()
        );
        for (WebNode candidate : candidates) {
            if (candidate.getPage().getScore() > 0) {
                maxHeap.offer(candidate);
            }
        }
        int added = 0;
        while (!maxHeap.isEmpty() && added < KEEP_LIMIT) {
            root.addChild(maxHeap.poll());
            added++;
        }
    }

    /**
     * 計算整棵樹的總分 (TreeScore)
     */
    public void computeScore(KeywordList keywordList, List<String> queryTerms) {
        root.computeNodeScore(keywordList, queryTerms);
    }

    public double getScore() {
        return root.getNodeScore();
    }

    // ===== AI 重新排序與午夜策展人導讀結果（未啟用 AI 時皆為 null） =====
    private Integer aiScore;
    private String aiReason;
    private Double blendedScore;
    private String aiCuratorSummary;
    private List<String> aiSuggestedRefinements = new ArrayList<>();

    /** 規則計分 (TreeScore)，與 getScore() 相同，供 AI 混合排序時明確取用 */
    public double getRuleScore() {
        return root.getNodeScore();
    }

    public void setAiResult(Integer aiScore, String aiReason, double blendedScore) {
        this.aiScore = aiScore;
        this.aiReason = aiReason;
        this.blendedScore = blendedScore;
    }

    /** AI 相關度 0–10；未評分時為 null */
    public Integer getAiScore() {
        return aiScore;
    }

    public String getAiReason() {
        return aiReason;
    }

    /** 混合排序分數 0–1；未經 AI 排序時退回規則分數 */
    public double getBlendedScore() {
        return blendedScore != null ? blendedScore : getRuleScore();
    }

    public String getAiCuratorSummary() {
        return aiCuratorSummary;
    }

    public void setAiCuratorSummary(String aiCuratorSummary) {
        this.aiCuratorSummary = aiCuratorSummary;
    }

    public List<String> getAiSuggestedRefinements() {
        return aiSuggestedRefinements;
    }

    public void setAiSuggestedRefinements(List<String> aiSuggestedRefinements) {
        this.aiSuggestedRefinements = aiSuggestedRefinements != null ? aiSuggestedRefinements : new ArrayList<>();
    }

    public WebNode getRoot() {
        return root;
    }

    public Set<String> getVisited() {
        return visited;
    }

    public static int getCandidateLimit() {
        return CANDIDATE_LIMIT;
    }
}