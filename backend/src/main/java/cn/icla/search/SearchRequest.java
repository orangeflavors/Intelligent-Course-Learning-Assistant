package cn.icla.search;

import java.util.List;

/** Validated F1 request. Lists are de-duplicated (first occurrence wins) and canonical lower-case UUIDs. */
public record SearchRequest(
        String query,
        List<String> kbIds,
        List<String> materialIds,
        List<String> fileTypes,
        int page,
        int pageSize
) {}
