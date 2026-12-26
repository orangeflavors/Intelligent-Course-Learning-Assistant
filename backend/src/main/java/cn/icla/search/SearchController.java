package cn.icla.search;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * F1/F2 HTTP entry points. Authentication and the admin boundary are handled by AuthFilter;
 * course membership, rate limiting and validation live in {@link SearchService}. F1/F2 write no
 * audit, session or retrieval records.
 */
@RestController
@RequestMapping("/api/v1/courses/{courseId}/search")
public class SearchController {
    private final SearchService searchService;

    public SearchController(SearchService searchService) {
        this.searchService = searchService;
    }

    /** F1 independent search. Closed JSON object; malformed JSON is handled globally as 400. */
    @PostMapping
    public ResponseEntity<SearchResponse> search(@PathVariable String courseId,
                                                 @RequestBody Map<String, Object> body,
                                                 HttpServletRequest request) {
        SearchResponse response = searchService.search(courseId, body, request.getContentType());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
    }

    /** F2 source text view: current effective version only, otherwise 404 RESOURCE_NOT_FOUND. */
    @GetMapping("/sources/{chunkId}")
    public ResponseEntity<SourceView> source(@PathVariable String courseId, @PathVariable String chunkId) {
        SourceView view = searchService.source(courseId, chunkId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(view);
    }
}
