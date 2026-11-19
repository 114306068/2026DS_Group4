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
 */
@Service
public class Ranker {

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