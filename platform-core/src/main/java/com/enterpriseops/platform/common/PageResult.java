package com.enterpriseops.platform.common;

import java.util.List;

/**
 * 分页结果。
 *
 * <p>列表接口返回固定大小的数据页，避免数据量增长后一次性把整张表读入内存。</p>
 */
public record PageResult<T>(List<T> items, long total, int page, int pageSize) {
}
