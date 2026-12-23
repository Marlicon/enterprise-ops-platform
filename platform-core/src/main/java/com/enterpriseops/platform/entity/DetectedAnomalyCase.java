package com.enterpriseops.platform.entity;

import java.time.LocalDateTime;

/** 运行时检测得到的一条异常案例（写入 gateway_db.anomaly_detection_case，冻结在对应 run 下）。 */
public record DetectedAnomalyCase(
        String caseId,
        String family,
        long enterpriseId,
        String metricId,
        String metricName,
        LocalDateTime detectedAt,
        LocalDateTime windowStart,
        LocalDateTime windowEnd,
        String scopeJson,
        double observedValue,
        double baselineValue,
        double deviationRatio,
        double zscore,
        String symptomText
) {
}
