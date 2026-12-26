package cn.icla.common;

import java.util.List;

public record PageResult<T>(List<T> items, int page, int pageSize, long total, int totalPages) {
    public static <T> PageResult<T> of(List<T> items, int page, int pageSize, long total) {
        int totalPages = pageSize <= 0 ? 0 : (int) ((total + pageSize - 1) / pageSize);
        return new PageResult<>(items, page, pageSize, total, totalPages);
    }

    public static <T> PageResult<T> empty(int page, int pageSize, long total) {
        return of(List.of(), page, pageSize, total);
    }
}
