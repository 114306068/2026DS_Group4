package com.example.horrorlens.service;

import com.example.horrorlens.model.KeywordList;
import com.example.horrorlens.model.WebNode;
import com.example.horrorlens.model.WebPage;
import com.example.horrorlens.model.WebTree;
import jakarta.annotation.PreDestroy;
import org.jsoup.nodes.Document;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 搜尋引擎核心協調模組 (SearchEngine)：
 * 直接解析每個主網頁內部的真實超連結（優先使用 Tavily 抓回的主網頁完整原始內容內部連結，
 * 若無則由 Jsoup 補抓 DOM 內部連結），完全避開雲端機房遭 Cloudflare 擋掉的問題，
 * 並以 WebTree 的 PriorityQueue 選出每個主網頁內部最高分的 2 篇子頁面。
 */
@Service
public class SearchEngine {

    private static final double MIN_SATISFACTORY_SCORE = 35.0;
    private static final long CRAWL_DEADLINE_MS = 4500L;
    private static final long CACHE_TTL_MS = 15 * 60 * 1000L;

    // 從主網頁完整 Markdown 內容中提取內部超連結 [錨點文字](https://... 或 /相對路徑)
    private static final Pattern MARKDOWN_LINK_PATTERN =
        Pattern.compile("\\[([^\\]\\r\\n]{3,90})\\]\\(([^\\s)\\r\\n]+)\\)");

    // 從主網頁原始 HTML 片段中提取內部超連結 <a href="...">...</a>
    private static final Pattern HTML_ANCHOR_PATTERN =
        Pattern.compile("(?is)<a[^>]+href=[\"']([^\"'#\\s]+)[\"'][^>]*>(.*?)</a>");

    private static final Pattern NOISE_URL_PATTERN = Pattern.compile(
        "(?i)(/tag/|/tags/|/category/|/categories/|/author/|/page/\\d+|/search|/login|/signup|/register|/privacy|/terms|/about|/contact|/feed|\\.jpg$|\\.png$|\\.gif$|\\.svg$|\\.webp$|\\.pdf$)"
    );

    private record CachedSearch(long timestamp, List<WebTree> results) {}

    private final Map<String, CachedSearch> searchCache = Collections.synchronizedMap(
        new LinkedHashMap<>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, CachedSearch> eldest) {
                return size() > 100;
            }
        }
    );

    private final QueryExpander queryExpander;
    private final TavilyQuery tavilyQuery;
    private final HTMLHandler htmlHandler;
    private final Ranker ranker;
    private final KeywordList keywordList;
    private final AiReranker aiReranker;

    private final ExecutorService crawlerPool = Executors.newCachedThreadPool();

    public SearchEngine(
        QueryExpander queryExpander,
        TavilyQuery tavilyQuery,
        HTMLHandler htmlHandler,
        Ranker ranker,
        KeywordList keywordList,
        AiReranker aiReranker
    ) {
        this.queryExpander = queryExpander;
        this.tavilyQuery = tavilyQuery;
        this.htmlHandler = htmlHandler;
        this.ranker = ranker;
        this.keywordList = keywordList;
        this.aiReranker = aiReranker;
    }

    @PreDestroy
    public void shutdownPool() {
        crawlerPool.shutdownNow();
    }

    public List<WebTree> search(String rawQuery) {
        return search(rawQuery, null);
    }

    public List<WebTree> search(String rawQuery, String customApiKey) {
        if (rawQuery == null || rawQuery.trim().isEmpty()) {
            return List.of();
        }

        String cacheKey = rawQuery.trim().toLowerCase();
        boolean usingDefaultKey = (customApiKey == null || customApiKey.trim().isEmpty());
        if (usingDefaultKey) {
            CachedSearch cached = searchCache.get(cacheKey);
            if (cached != null && (System.currentTimeMillis() - cached.timestamp()) < CACHE_TTL_MS) {
                return cached.results();
            }
        }

        QueryExpander.DetectedQuery detected = queryExpander.detectAndExpand(rawQuery);
        if (detected.expandedQuery() == null || detected.expandedQuery().isEmpty()) {
            return List.of();
        }

        List<String> scoringTerms = queryExpander.extractScoringTerms(rawQuery);
        boolean isEnglishInput = "EN".equals(detected.langCode()) || "EN/ZH".equals(detected.langCode());

        Map<String, WebPage> mergedPages = new LinkedHashMap<>();

        if (detected.zhCompanionQuery() != null && !detected.zhCompanionQuery().isEmpty()) {
            CompletableFuture<List<WebPage>> zhFuture = CompletableFuture.supplyAsync(
                () -> tavilyQuery.query(detected.zhCompanionQuery(), 8, customApiKey), crawlerPool
            );
            CompletableFuture<List<WebPage>> enFuture = CompletableFuture.supplyAsync(
                () -> tavilyQuery.query(detected.expandedQuery(), 5, customApiKey), crawlerPool
            );

            for (WebPage p : zhFuture.join()) mergedPages.putIfAbsent(p.getUrl(), p);
            for (WebPage p : enFuture.join()) mergedPages.putIfAbsent(p.getUrl(), p);
        } else if (detected.intentTargetQuery() != null && !detected.intentTargetQuery().isEmpty()) {
            CompletableFuture<List<WebPage>> mainFuture = CompletableFuture.supplyAsync(
                () -> tavilyQuery.query(detected.expandedQuery(), 10, customApiKey), crawlerPool
            );
            CompletableFuture<List<WebPage>> streamFuture = CompletableFuture.supplyAsync(
                () -> tavilyQuery.query(detected.intentTargetQuery(), 5, customApiKey), crawlerPool
            );

            for (WebPage p : streamFuture.join()) mergedPages.putIfAbsent(p.getUrl(), p);
            for (WebPage p : mainFuture.join()) mergedPages.putIfAbsent(p.getUrl(), p);
        } else {
            List<WebPage> primaryPages = tavilyQuery.query(detected.expandedQuery(), 20, customApiKey);
            for (WebPage p : primaryPages) mergedPages.putIfAbsent(p.getUrl(), p);
        }

        List<WebTree> trees = buildWebTreesParallel(new ArrayList<>(mergedPages.values()), scoringTerms, isEnglishInput);
        List<WebTree> ranked = ranker.rank(trees);

        boolean needsFallback = ranked.size() < 6 || ranked.get(0).getScore() < MIN_SATISFACTORY_SCORE;
        if (needsFallback && detected.movieFallbackQuery() != null && !detected.movieFallbackQuery().isEmpty()) {
            List<WebPage> fallbackPages = tavilyQuery.query(detected.movieFallbackQuery(), 15, customApiKey);
            List<WebPage> newlyAddedPages = new ArrayList<>();
            for (WebPage p : fallbackPages) {
                if (mergedPages.putIfAbsent(p.getUrl(), p) == null) {
                    newlyAddedPages.add(p);
                }
            }
            if (!newlyAddedPages.isEmpty()) {
                List<WebTree> mergedTrees = new ArrayList<>(trees);
                mergedTrees.addAll(buildWebTreesParallel(newlyAddedPages, scoringTerms, isEnglishInput));
                ranked = ranker.rank(mergedTrees);
            }
        }

        if (ranked.size() > 25) {
            ranked = ranked.subList(0, 25);
        }

        List<WebTree> finalResults = aiReranker.rerank(rawQuery, ranked);

        if (usingDefaultKey && !finalResults.isEmpty()) {
            searchCache.put(cacheKey, new CachedSearch(System.currentTimeMillis(), finalResults));
        }
        return finalResults;
    }

    public QueryExpander.DetectedQuery analyzeQuery(String rawQuery) {
        return queryExpander.detectAndExpand(rawQuery);
    }

    private List<WebTree> buildWebTreesParallel(
        List<WebPage> pages, List<String> scoringTerms, boolean preferChineseOnEnglishQuery
    ) {
        long deadline = System.currentTimeMillis() + CRAWL_DEADLINE_MS;
        List<CompletableFuture<WebTree>> futures = new ArrayList<>();

        for (WebPage rootPage : pages) {
            CompletableFuture<WebTree> task = CompletableFuture.supplyAsync(() -> {
                WebTree tree = new WebTree(rootPage);
                List<WebPage> candidateSubPages = new ArrayList<>();

                if (rootPage.getSnippet() != null) {
                    rootPage.setSnippet(cleanSnippetText(rootPage.getSnippet()));
                }

                // 1. 優先從 Tavily 回傳的主網頁完整原始內容 (raw_content) 提取該網頁內部的真實超連結
                String rawContent = rootPage.getContent();
                if (rawContent != null && !rawContent.isEmpty()) {
                    candidateSubPages.addAll(extractInternalLinksFromMarkdown(rawContent, rootPage.getUrl(), 5));
                    rootPage.setContent(cleanSnippetText(rawContent));
                }

                // 2. 若 raw_content 為空或不足，再透過 Jsoup 補抓主網頁 DOM 內部連結
                if (candidateSubPages.isEmpty()) {
                    Document rootDoc = htmlHandler.fetch(rootPage.getUrl(), 1800);
                    if (rootDoc != null) {
                        String fetchedTitle = htmlHandler.getTitle(rootDoc);
                        if (!fetchedTitle.isEmpty()) {
                            rootPage.setTitle(fetchedTitle);
                        }
                        String metaDesc = htmlHandler.getMetaDescription(rootDoc);
                        String bodyText = htmlHandler.getBodyText(rootDoc);
                        if (rootPage.getContent().isEmpty()) {
                            rootPage.setContent(metaDesc + " " + bodyText);
                        }
                        for (HTMLHandler.LinkItem item : htmlHandler.getSubLinkItems(rootDoc, rootPage.getUrl(), 5)) {
                            candidateSubPages.add(new WebPage(item.url(), item.title(), ""));
                        }
                    }
                }

                // 3. 完成主節點計分
                tree.computeScore(keywordList, scoringTerms);
                if (preferChineseOnEnglishQuery) {
                    rootPage.applyChineseAffinityBoost();
                    tree.computeScore(keywordList, scoringTerms);
                    rootPage.applyChineseAffinityBoost();
                }

                // 4. 對主網頁內部抓出的候選子頁面計分，並以 PriorityQueue 選出最高分的 2 篇
                if (tree.getScore() > 0 && !candidateSubPages.isEmpty()) {
                    List<WebNode> candidateNodes = new ArrayList<>();
                    for (WebPage rawChild : candidateSubPages) {
                        String subUrl = rawChild.getUrl();
                        if (subUrl == null || tree.getVisited().contains(subUrl)) continue;
                        tree.getVisited().add(subUrl);

                        // 嘗試快速補抓子網頁內文（若對方防爬蟲擋掉則保留主網頁內文裡已抓到的真實連結標題計分）
                        Document subDoc = htmlHandler.fetch(subUrl, 1200);
                        if (subDoc != null) {
                            String subTitle = htmlHandler.getTitle(subDoc);
                            if (!subTitle.isEmpty()) rawChild.setTitle(subTitle);
                            String subMeta = htmlHandler.getMetaDescription(subDoc);
                            String subBody = htmlHandler.getBodyText(subDoc);
                            rawChild.setContent(subMeta + " " + subBody);
                        }

                        rawChild.computeSubPageScore(keywordList);
                        if (preferChineseOnEnglishQuery) {
                            rawChild.applyChineseAffinityBoost();
                        }
                        if (rawChild.getScore() > 0) {
                            candidateNodes.add(new WebNode(rawChild));
                        }
                    }

                    tree.selectTopChildren(candidateNodes);
                }

                return tree;
            }, crawlerPool);

            futures.add(task);
        }

        List<WebTree> results = new ArrayList<>();
        for (int i = 0; i < futures.size(); i++) {
            try {
                long remain = Math.max(400L, deadline - System.currentTimeMillis());
                WebTree t = futures.get(i).get(remain, TimeUnit.MILLISECONDS);
                if (t != null) results.add(t);
            } catch (Exception e) {
                results.add(buildFallbackTree(pages.get(i), scoringTerms, preferChineseOnEnglishQuery));
            }
        }
        return results;
    }

    /**
     * 從主網頁完整原始內容 (raw_content) 中，提取該網頁內部的真實超連結（支援 Markdown 連結與 HTML 連結）
     */
    private List<WebPage> extractInternalLinksFromMarkdown(String rawContent, String rootUrl, int limit) {
        List<WebPage> sameHostLinks = new ArrayList<>();
        List<WebPage> otherLinks = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();

        String normalizedRoot = normalizeUrl(rootUrl);
        seen.add(normalizedRoot);
        String rootHost = extractHost(normalizedRoot);

        // 1. 提取 Markdown 格式超連結 [標題](URL 或 相對路徑)
        Matcher mdMatcher = MARKDOWN_LINK_PATTERN.matcher(rawContent);
        while (mdMatcher.find() && (sameHostLinks.size() + otherLinks.size()) < limit * 5) {
            addCandidateInternalLink(rootUrl, mdMatcher.group(2), mdMatcher.group(1), rootHost, seen, sameHostLinks, otherLinks);
        }

        // 2. 提取 HTML 格式超連結 <a href="URL 或 相對路徑">標題</a>
        if (sameHostLinks.size() < limit) {
            Matcher htmlMatcher = HTML_ANCHOR_PATTERN.matcher(rawContent);
            while (htmlMatcher.find() && (sameHostLinks.size() + otherLinks.size()) < limit * 5) {
                addCandidateInternalLink(rootUrl, htmlMatcher.group(1), htmlMatcher.group(2), rootHost, seen, sameHostLinks, otherLinks);
            }
        }

        List<WebPage> combined = new ArrayList<>(sameHostLinks);
        if (combined.size() < limit) {
            for (WebPage p : otherLinks) {
                if (combined.size() >= limit) break;
                combined.add(p);
            }
        }
        return combined.size() > limit ? combined.subList(0, limit) : combined;
    }

    private void addCandidateInternalLink(
        String rootUrl, String rawHref, String rawAnchor, String rootHost,
        Set<String> seen, List<WebPage> sameHostLinks, List<WebPage> otherLinks
    ) {
        if (rawHref == null || rawAnchor == null) return;
        String resolvedUrl = resolveAgainstRoot(rootUrl, rawHref.trim());
        if (resolvedUrl.isEmpty()) return;

        String href = normalizeUrl(resolvedUrl);
        String anchor = cleanSnippetText(rawAnchor);

        if (seen.contains(href) || NOISE_URL_PATTERN.matcher(href).find()) return;
        if (anchor.length() < 3 || anchor.startsWith("http") || anchor.startsWith("![")) return;
        if (anchor.matches("(?i)^(read\\s*more|more|next|prev|上一頁|下一頁|首頁|返回|留言|登入|註冊|分享|點此|這裡|連結|查看更多).*")) {
            return;
        }
        if (!hasArticlePath(href)) return;

        String linkHost = extractHost(href);
        seen.add(href);
        if (!rootHost.isEmpty() && rootHost.equals(linkHost)) {
            sameHostLinks.add(new WebPage(href, anchor, ""));
        } else if (!linkHost.isEmpty()) {
            otherLinks.add(new WebPage(href, anchor, ""));
        }
    }

    private String resolveAgainstRoot(String rootUrl, String rawHref) {
        try {
            if (rawHref.startsWith("javascript:") || rawHref.startsWith("mailto:") || rawHref.startsWith("tel:")) {
                return "";
            }
            URI resolved = URI.create(rootUrl).resolve(rawHref);
            String scheme = resolved.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                return "";
            }
            return resolved.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private boolean hasArticlePath(String url) {
        try {
            URI uri = URI.create(url);
            String path = uri.getPath();
            return path != null && path.length() > 2 && !"/".equals(path);
        } catch (Exception e) {
            return false;
        }
    }

    private String normalizeUrl(String url) {
        if (url == null) return "";
        int hashIdx = url.indexOf('#');
        String noHash = hashIdx != -1 ? url.substring(0, hashIdx) : url;
        return noHash.endsWith("/") && noHash.length() > 8
            ? noHash.substring(0, noHash.length() - 1)
            : noHash;
    }

    private String extractHost(String url) {
        try {
            String host = URI.create(url).getHost();
            return host != null ? host.toLowerCase() : "";
        } catch (Exception e) {
            return "";
        }
    }

    private WebTree buildFallbackTree(WebPage page, List<String> scoringTerms, boolean preferChineseOnEnglishQuery) {
        if (page.getSnippet() != null) {
            page.setSnippet(cleanSnippetText(page.getSnippet()));
        }
        if (page.getContent() != null && !page.getContent().isEmpty()) {
            page.setContent(cleanSnippetText(page.getContent()));
        }
        WebTree fallback = new WebTree(page);
        fallback.computeScore(keywordList, scoringTerms);
        if (preferChineseOnEnglishQuery) {
            page.applyChineseAffinityBoost();
            fallback.computeScore(keywordList, scoringTerms);
            page.applyChineseAffinityBoost();
        }
        return fallback;
    }

    private String cleanSnippetText(String raw) {
        if (raw == null) return "";
        return raw.replaceAll("!\\[[^\\]]*\\]\\([^)]*\\)", " ")
                  .replaceAll("\\[([^\\]]+)\\]\\([^)]*\\)", "$1")
                  .replaceAll("(?i)(read\\s*more\"?\\s*)?(property|name|content)\\s*=\\s*\"[^\"]*\"\\s*>?", " ")
                  .replaceAll("<[^>]+>", " ")
                  .replaceAll("跳至主要內容|Skip to (main )?content|內容目錄\\s*Toggle", " ")
                  .replaceAll("(^|\\s)#+\\s*", " ")
                  .replaceAll("\\s+", " ")
                  .trim();
    }
}