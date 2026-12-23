package com.enterpriseops.platform.audit;

import com.enterpriseops.platform.common.PageResult;
import com.enterpriseops.platform.entity.QueryAudit;
import com.enterpriseops.platform.gateway.mapper.AuditMapper;
import com.enterpriseops.platform.service.GatewayException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 查询审计入口。
 *
 * <p>v4 单服务收口：去掉「本地消息表 + RabbitMQ」的异步落地与补偿链路，改为同步直写
 * {@code query_audit}（gateway_db）。写成功即可查、可据 queryId / requestId 对账；写失败
 * 不回滚查询主链路，但记录 error 日志并累加 {@code audit.lost} 指标（可观测、可告警）。</p>
 */
@Service
public class AuditService {

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);
    public static final Duration MAX_AUDIT_WINDOW = Duration.ofDays(30);

    private final AuditMapper auditMapper;
    private final Counter lostCounter;

    public AuditService(AuditMapper auditMapper) {
        this(auditMapper, null);
    }

    @Autowired
    public AuditService(AuditMapper auditMapper, MeterRegistry meterRegistry) {
        this.auditMapper = auditMapper;
        this.lostCounter = meterRegistry == null ? null
                : Counter.builder("audit.lost").description("audit events that failed to persist")
                        .register(meterRegistry);
    }

    /**
     * 同步直写一条审计记录；持久化失败不向调用方抛出，避免拖垮查询主链路。
     * 失败必须可观测：error 日志 + {@code audit.lost} 计数。
     */
    public void record(AuditEvent event) {
        try {
            auditMapper.insert(event);
        } catch (Exception exception) {
            log.error("query audit persistence failed, requestId={}", event.requestId(), exception);
            incrementLost();
        }
    }

    private void incrementLost() {
        if (lostCounter != null) {
            lostCounter.increment();
        }
    }

    public PageResult<QueryAudit> find(String tenantId, String requestId,
                                       LocalDateTime from, LocalDateTime to,
                                       int page, int pageSize) {
        LocalDateTime end = to == null ? LocalDateTime.now() : to;
        LocalDateTime start = from == null ? end.minus(Duration.ofDays(1)) : from;
        if (start.isAfter(end)) {
            throw new GatewayException(com.enterpriseops.platform.common.ErrorCode.VALIDATION_FAILED,
                    "audit from time must be before or equal to to time");
        }
        if (Duration.between(start, end).compareTo(MAX_AUDIT_WINDOW) > 0) {
            throw new GatewayException(com.enterpriseops.platform.common.ErrorCode.VALIDATION_FAILED,
                    "audit time window must not exceed 30 days");
        }
        int offset = (page - 1) * pageSize;
        return new PageResult<>(
                auditMapper.find(tenantId, requestId, start, end, pageSize, offset),
                auditMapper.count(tenantId, requestId, start, end), page, pageSize);
    }
}
