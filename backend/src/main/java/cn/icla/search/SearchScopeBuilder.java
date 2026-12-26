package cn.icla.search;

import cn.icla.common.ApiException;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Builds the F1 current-effective allow-list.
 *
 * <p>Order: (1) every kbId must be a non-deleted knowledge base of this course; (2) every
 * materialId must be this course's PUBLISHED material with a PUBLISHED effective version and at
 * least one searchable chunk; (3) when kbIds are supplied, materialIds must fall inside them.
 * Any failure raises 422 SEARCH_FILTER_INVALID with only the category name, never the offending
 * id and never a reason that could be used for enumeration. A valid kbIds entry with no published
 * material is legal and simply contributes no results.</p>
 *
 * <p>A published effective version that has chunk rows but none on the version's current
 * index_build_id / embedding_space_id is treated as a systematic index inconsistency (503).
 * Versions with no chunk rows at all are ignored (an empty library is not an index fault).</p>
 */
@Component
public class SearchScopeBuilder {
    private final ChunkRepository repository;

    public SearchScopeBuilder(ChunkRepository repository) {
        this.repository = repository;
    }

    public record SearchScope(List<ChunkRepository.PublishedMaterial> versions, List<String> versionIds) {
        public boolean isEmpty() {
            return versionIds.isEmpty();
        }
    }

    public SearchScope build(String courseId, SearchRequest request) {
        Map<String, String> knowledgeBases = repository.nonDeletedKnowledgeBases(courseId);
        Set<String> kbFilter = new LinkedHashSet<>(request.kbIds());
        for (String kbId : kbFilter) {
            if (!knowledgeBases.containsKey(kbId)) throw filterInvalid("kbIds");
        }

        List<ChunkRepository.PublishedMaterial> all = repository.publishedEffectiveMaterials(courseId);
        Map<String, ChunkRepository.PublishedMaterial> byMaterial = new LinkedHashMap<>();
        List<String> allVersionIds = new ArrayList<>(all.size());
        for (ChunkRepository.PublishedMaterial pm : all) {
            byMaterial.put(pm.materialId(), pm);
            allVersionIds.add(pm.versionId());
        }
        Map<String, ChunkRepository.VersionStats> stats = new HashMap<>();
        for (ChunkRepository.VersionStats st : repository.versionStats(allVersionIds)) {
            stats.put(st.versionId(), st);
        }

        Set<String> materialFilter = new LinkedHashSet<>(request.materialIds());
        for (String materialId : materialFilter) {
            ChunkRepository.PublishedMaterial pm = byMaterial.get(materialId);
            if (pm == null) throw filterInvalid("materialIds");
            ChunkRepository.VersionStats st = stats.get(pm.versionId());
            if (st == null || st.consistent() <= 0) throw filterInvalid("materialIds");
            if (!kbFilter.isEmpty() && !kbFilter.contains(pm.kbId())) throw filterInvalid("materialIds");
        }

        Set<String> fileFilter = new LinkedHashSet<>(request.fileTypes());
        List<ChunkRepository.PublishedMaterial> selected = new ArrayList<>();
        List<String> versionIds = new ArrayList<>();
        for (ChunkRepository.PublishedMaterial pm : all) {
            if (!kbFilter.isEmpty() && !kbFilter.contains(pm.kbId())) continue;
            if (!materialFilter.isEmpty() && !materialFilter.contains(pm.materialId())) continue;
            if (!fileFilter.isEmpty() && !fileFilter.contains(pm.fileType())) continue;
            ChunkRepository.VersionStats st = stats.get(pm.versionId());
            int total = st == null ? 0 : st.total();
            int consistent = st == null ? 0 : st.consistent();
            if (consistent > 0) {
                selected.add(pm);
                versionIds.add(pm.versionId());
            } else if (total > 0) {
                throw SearchUnavailableException.indexInconsistent();
            }
        }
        return new SearchScope(List.copyOf(selected), List.copyOf(versionIds));
    }

    public static ApiException filterInvalid(String category) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("invalidFilters", List.of(category));
        return ApiException.unprocessable("SEARCH_FILTER_INVALID",
                "筛选条件无效，请刷新可选范围后重试。", details);
    }
}
