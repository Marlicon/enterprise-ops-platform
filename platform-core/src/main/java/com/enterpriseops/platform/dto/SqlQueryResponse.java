package com.enterpriseops.platform.dto;

import java.util.List;

/**
 * sql-query 成功响应 data（契约见《项目二 Text2SQL 只读查询接口边界》§3.3）。
 * rows 为二维数组，按 columns 顺序；rowCount 为本次实际返回行数。
 */
public record SqlQueryResponse(
        String queryId,
        List<ColumnInfo> columns,
        List<List<Object>> rows,
        int rowCount,
        boolean truncated,
        long executionMs,
        String datasetVersion,
        String dataAsOf,
        String normalizedSql
) {
    public record ColumnInfo(String name, String type) {
    }
}
