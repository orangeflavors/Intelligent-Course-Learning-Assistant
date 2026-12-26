package cn.icla.search;

import cn.icla.common.ApiException;
import cn.icla.common.AuthContext;
import cn.icla.common.Ids;
import cn.icla.common.RequestContext;
import cn.icla.common.Text;
import cn.icla.config.IclaProperties;
import cn.icla.security.RateLimiter;
import cn.icla.service.AccessService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * F1 independent search and F2 source-view orchestration (authorisation, rate limit, validation,
 * allow-list, hybrid retrieval, pagination, notices, snippets and source context).
 *
 * <p>F1/F2 never write audit, session or retrieval records; only read-only queries are issued.
 * Query text and chunk content are never logged.</p>
 */
@Service
public class SearchService {
    private static final Logger log = LoggerFactory.getLogger(SearchService.class);

    public static final String RATE_CATEGORY = "F1_SEARCH";
    public static final int RATE_LIMIT = 60;
    public static final int RATE_WINDOW_SECONDS = 60;

    public static final String VECTOR_UNAVAILABLE = "VECTOR_UNAVAILABLE";
    public static final String KEYWORD_UNAVAILABLE = "KEYWORD_UNAVAILABLE";

    public static final String DEGRADED_VECTOR_NOTICE = "仅使用关键词检索，结果可能不完整。";
    public static final String DEGRADED_KEYWORD_NOTICE = "仅使用语义向量检索，结果可能不完整。";
    public static final String NO_MATCH_NOTICE = "未找到匹配内容。可更换关键词、放宽知识库或资料筛选，并确认相关资料已发布。";
    public static final String OUT_OF_RANGE_NOTICE = "本页没有更多结果，请返回上一页或调整筛选条件。";
    public static final String TRUNCATED_NOTICE = "结果较多，仅展示前 100 条；请缩小筛选范围以查看更精确的结果。";
    public static final String SOURCE_NOTICE = "当前为文本定位视图，内容以解析文本为准；不提供原文件或下载。";

    private static final long RETRIEVAL_TIMEOUT_NANOS = 10_000_000_000L;

    private final AccessService access;
    private final RateLimiter rateLimiter;
    private final IclaProperties props;
    private final SearchScopeBuilder scopeBuilder;
    private final ChunkRepository repository;
    private final HybridRanker ranker;
    private final SnippetBuilder snippets;
    private final TextAnalyzer analyzer;

    public SearchService(AccessService access, RateLimiter rateLimiter, IclaProperties props,
                         SearchScopeBuilder scopeBuilder, ChunkRepository repository,
                         HybridRanker ranker, SnippetBuilder snippets, TextAnalyzer analyzer) {
        this.access = access;
        this.rateLimiter = rateLimiter;
        this.props = props;
        this.scopeBuilder = scopeBuilder;
        this.repository = repository;
        this.ranker = ranker;
        this.snippets = snippets;
        this.analyzer = analyzer;
    }

    /** F1: POST /api/v1/courses/{courseId}/search. */
    public SearchResponse search(String courseId, Map<String, Object> body, String contentType) {
        String key = canonicalCourseId(courseId);
        access.requireMember(key);
        AuthContext.AuthUser actor = AuthContext.require();
        rateLimiter.acquire(RATE_CATEGORY, actor.userId(), RATE_LIMIT, RATE_WINDOW_SECONDS);

        if (!isJsonContentType(contentType)) {
            throw ApiException.badRequest("BAD_REQUEST", "Content-Type 不符合接口要求。");
        }
        SearchRequest request = SearchRequestParser.parse(body);

        boolean vector = props.retrieval.vectorEnabled;
        boolean keyword = props.retrieval.keywordEnabled;
        int maxResults = Math.max(1, props.retrieval.maxResults);

        long started = System.nanoTime();
        SearchScopeBuilder.SearchScope scope;
        List<ChunkRecord> chunks;
        HybridRanker.HybridResult ranked;
        try {
            scope = scopeBuilder.build(key, request);
            if (!vector && !keyword) throw SearchUnavailableException.serviceUnavailable();

            // Deep-paging expansion (design DR-01): enlarge both topK lists for deeper pages so the
            // page*pageSize<=100 window can actually be reached. First-screen values stay configured.
            int pageTarget = Math.min(maxResults, Math.max(1, request.page() * request.pageSize()));
            int denseK = Math.max(props.retrieval.denseTopK, pageTarget);
            int keywordK = Math.max(props.retrieval.keywordTopK, pageTarget);

            chunks = scope.isEmpty() ? List.of() : repository.loadCourseChunks(
                    key,
                    scope.versionIds(),
                    new LinkedHashSet<>(request.kbIds()),
                    new LinkedHashSet<>(request.materialIds()),
                    new LinkedHashSet<>(request.fileTypes()));
            checkDeadline(started);
            ranked = ranker.rank(chunks, List.of(request.query()), denseK, keywordK, vector, keyword);
            checkDeadline(started);
        } catch (SearchUnavailableException ex) {
            throw toApiException(ex);
        } catch (DataAccessException ex) {
            log.error("Search dependency failure requestId={} type={}",
                    RequestContext.requestId(), ex.getClass().getSimpleName());
            throw searchUnavailableApi();
        }

        List<HybridRanker.Fused> pool = ranked.pool();
        boolean poolTruncated = pool.size() > maxResults;
        List<HybridRanker.Fused> capped = poolTruncated ? pool.subList(0, maxResults) : pool;

        int offset = (request.page() - 1) * request.pageSize();
        int end = Math.min(offset + request.pageSize(), capped.size());
        List<HybridRanker.Fused> slice = offset >= capped.size() ? List.of() : capped.subList(offset, end);
        boolean hasMore = offset < capped.size() && end < capped.size();

        int snippetLimit = props.retrieval.snippetChars > 0
                ? Math.min(SnippetBuilder.MAX_SNIPPET_CODE_POINTS, props.retrieval.snippetChars)
                : SnippetBuilder.MAX_SNIPPET_CODE_POINTS;
        List<String> highlightTerms = analyzer.queryTerms(request.query());

        List<SearchResponse.Item> items = new ArrayList<>(slice.size());
        for (HybridRanker.Fused fused : slice) {
            ChunkRecord c = fused.chunk();
            SnippetBuilder.Snippet snippet = snippets.build(
                    c.text() == null ? "" : c.text(), highlightTerms, snippetLimit);
            items.add(new SearchResponse.Item(
                    c.chunkId(),
                    c.materialId(),
                    c.materialTitle(),
                    c.versionId(),
                    c.versionNo(),
                    c.fileType(),
                    c.kbId(),
                    c.kbName(),
                    ChunkLocators.locator(c),
                    ChunkLocators.label(c),
                    snippet.text(),
                    snippet.highlights(),
                    snippet.truncated()
            ));
        }

        List<String> modes = new ArrayList<>();
        List<String> noticeParts = new ArrayList<>();
        if (!vector && keyword) {
            modes.add(VECTOR_UNAVAILABLE);
            noticeParts.add(DEGRADED_VECTOR_NOTICE);
        } else if (vector && !keyword) {
            modes.add(KEYWORD_UNAVAILABLE);
            noticeParts.add(DEGRADED_KEYWORD_NOTICE);
        }

        if (items.isEmpty()) {
            noticeParts.add(request.page() > 1 ? OUT_OF_RANGE_NOTICE : NO_MATCH_NOTICE);
        }
        if (poolTruncated) noticeParts.add(TRUNCATED_NOTICE);

        String notice = noticeParts.isEmpty() ? null : String.join(" ", noticeParts);
        boolean degraded = !modes.isEmpty();
        return new SearchResponse(
                request.query(), request.page(), request.pageSize(), hasMore, degraded,
                List.copyOf(modes), notice, List.copyOf(items));
    }

    /** F2: GET /api/v1/courses/{courseId}/search/sources/{chunkId}. */
    public SourceView source(String courseId, String chunkId) {
        String key = canonicalCourseId(courseId);
        access.requireMember(key);
        AuthContext.AuthUser actor = AuthContext.require();
        rateLimiter.acquire(RATE_CATEGORY, actor.userId(), RATE_LIMIT, RATE_WINDOW_SECONDS);

        // Malformed / unknown ids are indistinguishable: 404 RESOURCE_NOT_FOUND.
        String canonicalChunk = Ids.uuidOrNull(chunkId);
        if (canonicalChunk == null) throw ApiException.resourceNotFound();

        ChunkRecord current = repository.findCurrentSource(key, canonicalChunk);
        if (current == null) throw ApiException.resourceNotFound();

        ChunkRecord before = current.chunkNo() > 1
                ? repository.loadNeighbor(key, current.versionId(), current.chunkNo() - 1) : null;
        ChunkRecord after = repository.loadNeighbor(key, current.versionId(), current.chunkNo() + 1);

        List<SourceView.ContextBlock> beforeBlocks = before == null ? List.of() : List.of(block(before));
        List<SourceView.ContextBlock> afterBlocks = after == null ? List.of() : List.of(block(after));

        String content = current.text() == null ? "" : current.text();
        return new SourceView(
                current.chunkId(),
                current.materialId(),
                current.materialTitle(),
                current.fileType(),
                current.kbId(),
                current.kbName(),
                new SourceView.Version(current.versionId(), current.versionNo(), current.publishedAt()),
                ChunkLocators.locator(current),
                ChunkLocators.label(current),
                content,
                Text.cpLength(content),
                new SourceView.Context(beforeBlocks, afterBlocks),
                SOURCE_NOTICE
        );
    }

    private static SourceView.ContextBlock block(ChunkRecord c) {
        return new SourceView.ContextBlock(
                c.text() == null ? "" : c.text(),
                ChunkLocators.locator(c),
                ChunkLocators.label(c));
    }

    private static void checkDeadline(long startedNanos) {
        if (System.nanoTime() - startedNanos > RETRIEVAL_TIMEOUT_NANOS) {
            throw SearchUnavailableException.timeout();
        }
    }

    private ApiException toApiException(SearchUnavailableException ex) {
        log.warn("Search unavailable requestId={} reason={}", RequestContext.requestId(), ex.reason());
        return searchUnavailableApi();
    }

    private static ApiException searchUnavailableApi() {
        return ApiException.unavailable("SEARCH_SERVICE_UNAVAILABLE", "检索服务暂时不可用，请稍后重试。", 3);
    }

    private static String canonicalCourseId(String courseId) {
        if (courseId == null) return null;
        String canonical = Ids.uuidOrNull(courseId);
        return canonical != null ? canonical : courseId;
    }

    static boolean isJsonContentType(String contentType) {
        if (contentType == null) return false;
        String mime = contentType;
        int semi = mime.indexOf(';');
        if (semi >= 0) mime = mime.substring(0, semi);
        mime = mime.trim().toLowerCase(Locale.ROOT);
        return mime.equals("application/json")
                || (mime.startsWith("application/") && mime.endsWith("+json"));
    }
}
