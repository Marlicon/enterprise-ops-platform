package com.enterpriseops.platform.entity;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 一次运行时异常检测的元数据（gateway_db.anomaly_detection_run）。 */
public record AnomalyDetectionRun(
        String runId,
        String triggerType,
        String dataFingerprint,
        LocalDate dataAsOf,
        LocalDate windowStart,
        LocalDate windowEnd,
        LocalDateTime startedAt,
        LocalDateTime finishedAt,
        long durationMs,
        int casesCount,
        int candidatesCount,
        String message
) {
}
