package com.example.horrorlens.service;

import com.example.horrorlens.model.WebTree;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;

/**
- 排序模組 (Ranker)：
- 使用最大堆積 (PriorityQueue) 依每棵 WebTree 的總分 (TreeScore) 由高到低排序。
 *
- <p>這是「規則排序」階段；之後 SearchEngine 會再把前幾名交給 AiReranker 做 AI 混合重排。
- 排序同時具有過濾作用：分數 &le; 0 的樹（被 WebPage 淘汰的網頁）不會出現在結果中。
 */
// @Service 標記這是一個業務邏輯服務元件，交由 Spring Boot 管理並注入給 SearchEngine 使用
@Service
public class Ranker {

    /**
- 依總分由高到低排序，並過濾掉 null 與分數 &le; 0 的樹。
     *
- <p>做法：全部放進最大堆積，再逐一 poll 出來，時間複雜度 O(n log n)。
- 分數相同時的先後順序不保證。
     *
- @param trees 已計分的網頁樹
- @return 排序後的新清單；輸入為 null 或空時回傳空清單
     */
    public List<WebTree> rank(List<WebTree> trees) {
        // 準備用來裝最終排序結果的新清單（不直接改動原本傳進來的清單，保持資料純淨）
        List<WebTree> ranked = new ArrayList<>();
        // 防呆檢查：如果傳入的清單是空的或 null，直接回傳空清單，避免後續迴圈報錯
        if (trees == null || trees.isEmpty()) {
            return ranked;
        }

        // 建立「最大堆積 (Max-Heap)」：
        // 1. Comparator.comparingDouble(WebTree::getScore) 指定依照每棵樹的總分（double）來比較大小
        // 2. 因為 Java 的 PriorityQueue 預設是「最小堆積」（分數最低的排最前面），所以必須加上 .reversed() 反轉成「分數最高的排最前面」
        PriorityQueue<WebTree> maxHeap = new PriorityQueue<>(
            Comparator.comparingDouble(WebTree::getScore).reversed()
        );

        // 第一階段【過濾 + 入隊】：
        // 逐一檢查每棵樹，只把「有效且總分大於 0」的樹放進堆積中（offer）；
        // 藉此順便淘汰掉前面被 WebPage 判 0 分的盜版網站、垃圾廣告或完全無關的網頁
        for (WebTree tree : trees) {
            if (tree != null && tree.getScore() > 0) {
                maxHeap.offer(tree);
            }
        }

        // 第二階段【依序出隊】：
        // 每次呼叫 poll() 都會從堆積頂端拿出目前分數最高的那棵樹並移除，
        // 重複執行直到堆積清空，就能得到一份嚴格「由高到低」排好序的清單
        while (!maxHeap.isEmpty()) {
            ranked.add(maxHeap.poll());
        }
        return ranked;
    }
}