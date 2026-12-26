package cn.icla.common;

public record PageArgs(int page, int pageSize) {
    public int offset() {
        return (page - 1) * pageSize;
    }
}
