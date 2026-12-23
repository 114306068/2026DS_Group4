package com.example.horrorlens.model;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * 網頁樹 (WebTree)：一筆搜尋結果對應一棵樹。
 *
 * <p>結構：
 * <ul>
 *   <li>根節點：搜尋引擎回傳的主網頁；</li>
 *   <li>子節點：從主網頁延伸出的子網頁候選中，用 PriorityQueue（最大堆積）選出分數最高的 {@value #KEEP_LIMIT} 個。
 *       候選來源由 SearchEngine 決定（主網頁 DOM 內的超連結，或 Tavily 的 site:網域 同站搜尋）。</li>
 * </ul>
 *
 * <p>本類別也保存 AI 重新排序 ({@code AiReranker}) 的結果：AI 相關度、理由、混合分數、
 * 策展導讀與延伸搜尋詞。未啟用 AI 或 AI 呼叫失敗時，這些欄位都維持 null / 空清單。
 *
 * <p>{@link #visited} 記錄這棵樹已經看過的網址，避免同一個網址被重複加成子網頁。
 *
 * <p><b>資料放在哪裡：</b>
 * <pre>
 * WebTree
 *  ├─ getScore()        → root.nodeScore（樹的總分，畫面上的「恐怖指數」）
 *  ├─ aiScore、aiReason… → 本類別自己存的 AI 結果
 *  └─ root : WebNode
 *       ├─ page : WebPage        （主網頁的網址、標題、摘要、內文）
 *       └─ children : WebNode[]  （最多 2 個子網頁）
 * </pre>
 * 畫面上一張結果卡片就是一棵 WebTree。
 */
public class WebTree {

    /** 根節點（主網頁） */
    private final WebNode root;
    /** 已造訪過的網址集合；建立時就放入根網址，避免子網頁連回自己 */
    private final Set<String> visited;
    /** 候選子連結數量上限（目前僅供外部查詢，SearchEngine 實際使用自己的上限） */
    private static final int CANDIDATE_LIMIT = 3;
    /** 每棵樹最多保留的子節點數量 */
    private static final int KEEP_LIMIT = 2;

    /**
     * 以主網頁建立一棵只有根節點的樹。
     *
     * @param rootPage 主網頁
     */
    public WebTree(WebPage rootPage) {
        this.root = new WebNode(rootPage);
        this.visited = new HashSet<>();
        if (rootPage != null && rootPage.getUrl() != null) {
            this.visited.add(rootPage.getUrl());
        }
    }

    /**
     * 從候選子節點中選出分數最高的 {@value #KEEP_LIMIT} 個加入根節點底下。
     *
     * <p>做法：把所有分數 &gt; 0 的候選放進最大堆積 (Max-Heap)，依網頁自身分數由高到低排序，
     * 再依序 poll 出前 {@value #KEEP_LIMIT} 名。分數為 0 的候選直接忽略。
     *
     * <p><b>為什麼用 PriorityQueue：</b>這裡只需要「前 {@value #KEEP_LIMIT} 名」，不需要把所有候選完整排好。
     * 最大堆積每次 poll 都能取出目前最大值，取 k 次就停，不用像完整排序那樣把剩下的也排完；
     * 相對地，Ranker 那邊要把所有主網頁全部排好順序，適合用完整排序（例如 List.sort 的 TimSort）。
     *
     * <p>注意：本方法不會重新計算樹的總分，呼叫後若要讓子網頁影響總分需再呼叫 {@link #computeScore}。
     * 目前 SearchEngine 是先算總分、後加子網頁，所以子網頁只用於畫面顯示，不影響排名。
     *
     * @param candidates 已計好分數的候選子節點；null 或空清單時不做任何事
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
     * 計算整棵樹的總分 (TreeScore)：從根節點開始後序走訪，
     * 詳細公式見 {@link WebNode#computeNodeScore}。
     *
     * @param keywordList 關鍵字權重表
     * @param queryTerms  使用者查詢拆出的計分詞
     */
    public void computeScore(KeywordList keywordList, List<String> queryTerms) {
        root.computeNodeScore(keywordList, queryTerms);
    }

    /**
     * 樹的總分，也就是畫面上顯示的「恐怖指數」。
     *
     * <p>一開始是規則分數（{@link #computeScore} 算出）；有開 AI 時，
     * AiReranker 會用 {@code root.setNodeScore(...)} 把它改成 AI 與規則混合的 0–100 分，
     * 之後的排序與顯示都用改過的值。
     *
     * @return 根節點的 nodeScore
     */
    public double getScore() {
        return root.getNodeScore();
    }

    // ===== AI 重新排序與午夜策展人導讀結果（未啟用 AI 時皆為 null） =====

    /** AI 給的相關度 0–10 分；未評分時為 null */
    private Integer aiScore;
    /** AI 給的一句話點評；未評分時為 null */
    private String aiReason;
    /**
     * 混合分數 (0–1)：AI 比重 × AI 分數/10 + 規則比重 × 規則分數/最高規則分數；AI 判定無關時再乘 0.4。
     * 目前只在恐怖指數相同時當第二排序鍵。未經 AI 排序時為 null。
     */
    private Double blendedScore;
    /** 兩個 AI 的比對結果，例如「意見相近 · Claude 9 / Gemini 8」；未評分時為 null */
    private String aiVerdict;
    /** AI 策展導讀（只會設定在 AI 排序後的第一名上） */
    private String aiCuratorSummary;
    /** AI 建議的延伸搜尋詞（只會設定在 AI 排序後的第一名上） */
    private List<String> aiSuggestedRefinements = new ArrayList<>();

    /**
     * 規則計分 (TreeScore)，與 getScore() 讀的是同一個值（根節點 nodeScore）。
     * <p>注意：AiReranker 改寫 nodeScore 之後，這裡回傳的就是 AI 調整後的分數，不再是原始規則分。
     */
    public double getRuleScore() {
        return root.getNodeScore();
    }

    /**
     * 一次寫入 AI 評分結果。
     *
     * @param aiScore      AI 相關度 0–10；AI 漏評時傳 null
     * @param aiReason     AI 理由；AI 漏評時傳 null
     * @param blendedScore 混合分數，AiReranker 依此重新排序
     */
    public void setAiResult(Integer aiScore, String aiReason, double blendedScore) {
        this.aiScore = aiScore;
        this.aiReason = aiReason;
        this.blendedScore = blendedScore;
    }

    /** AI 相關度 0–10；未評分時為 null */
    public Integer getAiScore() {
        return aiScore;
    }

    /** @return AI 一句話理由；未評分時為 null */
    public String getAiReason() {
        return aiReason;
    }

    /** @return 兩個 AI 的比對結果；未評分時為 null */
    public String getAiVerdict() {
        return aiVerdict;
    }

    /** @param aiVerdict 兩個 AI 的比對結果 */
    public void setAiVerdict(String aiVerdict) {
        this.aiVerdict = aiVerdict;
    }

    /** 混合排序分數 0–1；未經 AI 排序時退回規則分數 */
    public double getBlendedScore() {
        return blendedScore != null ? blendedScore : getRuleScore();
    }

    /** @return AI 策展導讀；沒有時為 null */
    public String getAiCuratorSummary() {
        return aiCuratorSummary;
    }

    /** @param aiCuratorSummary AI 策展導讀 */
    public void setAiCuratorSummary(String aiCuratorSummary) {
        this.aiCuratorSummary = aiCuratorSummary;
    }

    /** @return AI 延伸搜尋詞；沒有時為空清單（不會是 null） */
    public List<String> getAiSuggestedRefinements() {
        return aiSuggestedRefinements;
    }

    /** @param aiSuggestedRefinements AI 延伸搜尋詞；傳入 null 會轉成空清單 */
    public void setAiSuggestedRefinements(List<String> aiSuggestedRefinements) {
        this.aiSuggestedRefinements = aiSuggestedRefinements != null ? aiSuggestedRefinements : new ArrayList<>();
    }

    /** @return 根節點（主網頁） */
    public WebNode getRoot() {
        return root;
    }

    /** @return 已造訪網址集合（可直接修改，SearchEngine 加子網頁時會寫入） */
    public Set<String> getVisited() {
        return visited;
    }

    /** @return 候選子連結數量上限（目前專案中沒有被呼叫） */
    public static int getCandidateLimit() {
        return CANDIDATE_LIMIT;
    }
}