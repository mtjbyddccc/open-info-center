package cn.infocenter.common.api;

import java.util.List;

/**
 * 统一分页结果。
 *
 * @param records 当前页数据
 * @param total   总条数
 * @param page    页码，从 1 开始
 * @param size    每页条数
 * @param <T>     行数据类型
 */
public record PageResult<T>(List<T> records, long total, int page, int size) {

    public static <T> PageResult<T> of(List<T> records, long total, int page, int size) {
        return new PageResult<>(records, total, page, size);
    }

    public static <T> PageResult<T> empty(int page, int size) {
        return new PageResult<>(List.of(), 0L, page, size);
    }
}
