package com.example.horrorlens.service;

import com.example.horrorlens.model.WebTree;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;

/**
 * 排序模組 (Ranker)：
 * 使用最大堆積 (PriorityQueue) 依每棵 WebTree 的總分 (TreeScore) 由高到低排序。
 *
 * <p>這是「規則排序」階段；之後 SearchEngine 會再把前幾名交給 AiReranker 做 AI 混合重排。
 * 排序同時具有過濾作用：分數 &le; 0 的樹（被 WebPage 淘汰的網頁）不會出現在結果中。
 */
@Service
public class Ranker {

    /**
     * 依總分由高到低排序，並過濾掉 null 與分數 &le; 0 的樹。
     *
     * <p>做法：全部放進最大堆積，再逐一 poll 出來，時間複雜度 O(n log n)。
     * 分數相同時的先後順序不保證。
     *
     * @param trees 已計分的網頁樹
     * @return 排序後的新清單；輸入為 null 或空時回傳空清單
     */
    public List<WebTree> rank(List<WebTree> trees) {
        List<WebTree> ranked = new ArrayList<>();
        if (trees == null || trees.isEmpty()) {
            return ranked;
        }

        PriorityQueue<WebTree> maxHeap = new PriorityQueue<>(
            Comparator.comparingDouble(WebTree::getScore).reversed()
        );

        for (WebTree tree : trees) {
            if (tree != null && tree.getScore() > 0) {
                maxHeap.offer(tree);
            }
        }

        while (!maxHeap.isEmpty()) {
            ranked.add(maxHeap.poll());
        }
        return ranked;
    }
}