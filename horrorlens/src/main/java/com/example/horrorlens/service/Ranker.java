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
<<<<<<< HEAD
- <p>這是「規則排序」階段；之後 SearchEngine 會再把前幾名交給 AiReranker 做 AI 混合重排。
- 排序同時具有過濾作用：分數 &le; 0 的樹（被 WebPage 淘汰的網頁）不會出現在結果中。
=======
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
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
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

<<<<<<< HEAD
        // 建立「最大堆積 (Max-Heap)」：
        // 1. Comparator.comparingDouble(WebTree::getScore) 指定依照每棵樹的總分（double）來比較大小
        // 2. 因為 Java 的 PriorityQueue 預設是「最小堆積」（分數最低的排最前面），所以必須加上 .reversed() 反轉成「分數最高的排最前面」
=======
        // 比較器：依樹的總分「反向」排列，讓 PriorityQueue（預設最小堆積）變成最大堆積，poll 時先拿到最高分
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
        PriorityQueue<WebTree> maxHeap = new PriorityQueue<>(
            Comparator.comparingDouble(WebTree::getScore).reversed()
        );

<<<<<<< HEAD
        // 第一階段【過濾 + 入隊】：
        // 逐一檢查每棵樹，只把「有效且總分大於 0」的樹放進堆積中（offer）；
        // 藉此順便淘汰掉前面被 WebPage 判 0 分的盜版網站、垃圾廣告或完全無關的網頁
=======
        // 分數 <= 0 的樹不放進去，等於順便過濾掉被淘汰的網頁
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
        for (WebTree tree : trees) {
            if (tree != null && tree.getScore() > 0) {
                maxHeap.offer(tree);
            }
        }

<<<<<<< HEAD
        // 第二階段【依序出隊】：
        // 每次呼叫 poll() 都會從堆積頂端拿出目前分數最高的那棵樹並移除，
        // 重複執行直到堆積清空，就能得到一份嚴格「由高到低」排好序的清單
=======
        // 依序取出目前最高分的樹，得到由高到低的清單
>>>>>>> 7e79fe0097e97e5391d6ec278a54ef833609fefd
        while (!maxHeap.isEmpty()) {
            ranked.add(maxHeap.poll());
        }
        return ranked;
    }
}