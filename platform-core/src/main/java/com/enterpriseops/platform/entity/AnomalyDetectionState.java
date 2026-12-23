package com.enterpriseops.platform.entity;

import java.time.LocalDateTime;

/** 运行异常自动检测的状态（gateway_db.anomaly_detection_state 单行 id=1）。 */
public record AnomalyDetectionState(
        String latestRunId,
        String lastStatus,
        String lastFingerprint,
        LocalDateTime lastCheckedAt,
        LocalDateTime lastStartedAt,
        LocalDateTime lastFinishedAt,
        Integer lastCasesCount,
        Integer lastCandidatesCount,
        String lastError
) {
}
