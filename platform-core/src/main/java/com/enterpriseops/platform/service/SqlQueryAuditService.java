package com.enterpriseops.platform.service;

import com.enterpriseops.platform.audit.SqlQueryAuditEvent;
import com.enterpriseops.platform.gateway.mapper.SqlQueryAuditMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * sql-query 审计入口：与既有 QueryAudit 一样同步直写 gateway_db；写失败不拖垮主链路，
 * 记 error 日志 + {@code audit.lost} 计数（与既有审计同一指标）。
 */
@Service
public class SqlQueryAuditService {

    private static final Logger log = LoggerFactory.getLogger(SqlQueryAuditService.class);

    private final SqlQueryAuditMapper mapper;
    private final Counter lostCounter;

    public SqlQueryAuditService(SqlQueryAuditMapper mapper) {
        this(mapper, null);
    }

    @Autowired
    public SqlQueryAuditService(SqlQueryAuditMapper mapper, MeterRegistry meterRegistry) {
        this.mapper = mapper;
        this.lostCounter = meterRegistry == null ? null
                : Counter.builder("audit.lost").description("audit events that failed to persist")
                        .register(meterRegistry);
    }

    public void record(SqlQueryAuditEvent event) {
        try {
            mapper.insert(event);
        } catch (Exception exception) {
            log.error("sql-query audit persistence failed, queryId={}", event.queryId(), exception);
            if (lostCounter != null) {
                lostCounter.increment();
            }
        }
    }
}
