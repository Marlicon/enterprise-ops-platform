package com.enterpriseops.platform.service;

import com.enterpriseops.platform.dto.QueryRequest;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 把查询请求的参数稳定序列化成指纹，纳入幂等 key。
 *
 * <p>没有指纹时，同一 requestId 换一组参数会命中上一次的快照，返回错误结果。
 * 指纹必须只包含"会改变查询结果"的字段，并且顺序稳定（过滤器排序后拼接）。</p>
 *
 * <p>candidateSql 不参与：它只做意图校验、不进入执行路径，不能让调用方通过改候选 SQL
 * 绕过幂等命中，也不该让语义相同的请求因候选 SQL 表述差异而失效。</p>
 */
@Component
public class RequestCanonicalizer {

    public String fingerprint(QueryRequest request, String scopeKey) {
        String groupBy = request.groupBy() == null ? "" : request.groupBy().stream()
                .sorted().collect(Collectors.joining(","));
        String filters = request.filters() == null ? "" : request.filters().stream()
                .map(filter -> filter.field() + "|" + filter.op() + "|" + filter.value())
                .sorted().collect(Collectors.joining(";"));
        String timeRange = request.timeRange() == null ? ""
                : request.timeRange().start() + ".." + request.timeRange().end();
        String canonical = String.join("\u001f",
                "v1",
                scopeKey == null ? "" : scopeKey,
                request.metricId() == null ? "" : request.metricId(),
                groupBy, filters, timeRange,
                Integer.toString(request.limit()));
        return sha256(canonical).substring(0, 16);
    }

    private String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
