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
 *
 * <p><b>演算法（目前的寫法）：</b>把所有樹 offer 進 PriorityQueue，再全部 poll 出來。
 * 因為所有主網頁都要排出完整順序，每一筆都會參與比較，效果等同堆積排序 (Heap Sort)：
 * n 次 offer、n 次 poll，各 O(log n)，總計 O(n log n)。
 *
 * <p><b>和其他排序的比較：</b>
 * <ul>
 *   <li>要把「全部」排好時，PriorityQueue 和 Java 內建的 {@code List.sort}（TimSort，O(n log n)、穩定排序）
 *       複雜度相同，List.sort 寫法更簡單，且分數相同時會保留原本順序；</li>
 *   <li>PriorityQueue 的優勢在「只取前 k 名」：取 k 次就能停，例如
 *       {@link com.example.horrorlens.model.WebTree#selectTopChildren} 只挑子網頁前 2 名；</li>
 *   <li>有開 AI 時，最後畫面上的順序由 {@link AiReranker#rerank} 結尾的 List.sort（TimSort）決定，
 *       這裡的結果用來決定哪 25 筆送給 AI。</li>
 * </ul>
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

        // 比較器：依樹的總分「反向」排列，讓 PriorityQueue（預設最小堆積）變成最大堆積，poll 時先拿到最高分
        PriorityQueue<WebTree> maxHeap = new PriorityQueue<>(
            Comparator.comparingDouble(WebTree::getScore).reversed()
        );

        // 分數 <= 0 的樹不放進去，等於順便過濾掉被淘汰的網頁
        for (WebTree tree : trees) {
            if (tree != null && tree.getScore() > 0) {
                maxHeap.offer(tree);
            }
        }

        // 依序取出目前最高分的樹，得到由高到低的清單
        while (!maxHeap.isEmpty()) {
            ranked.add(maxHeap.poll());
        }
        return ranked;
    }
}