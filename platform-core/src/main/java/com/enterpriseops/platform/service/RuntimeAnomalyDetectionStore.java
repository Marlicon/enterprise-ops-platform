package com.enterpriseops.platform.service;

import com.enterpriseops.platform.entity.AnomalyDetectionRun;
import com.enterpriseops.platform.entity.AnomalyDetectionState;
import com.enterpriseops.platform.entity.DetectedAnomalyCase;
import com.enterpriseops.platform.entity.RuntimeAnomaly;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 运行异常自动检测的落库读写（gateway_db.anomaly_detection_state / _run / _case）。
 *
 * <p>每次检测产生一个 run，案例挂在 run 下；state 指向最新 run，接口只读最新快照。
 * 旧 run 保留最近 N 次，方便回溯“什么时候检测过、当时几条”；数据基线自带的
 * agent_runtime_anomaly 表不改写（留给 QA / 项目二 ground truth 对照）。</p>
 */
@Service
public class RuntimeAnomalyDetectionStore {

    private final JdbcTemplate gatewayJdbcTemplate;

    public RuntimeAnomalyDetectionStore(
            @Qualifier("gatewayJdbcTemplate") JdbcTemplate gatewayJdbcTemplate) {
        this.gatewayJdbcTemplate = gatewayJdbcTemplate;
    }

    public AnomalyDetectionState loadState() {
        List<AnomalyDetectionState> rows = gatewayJdbcTemplate.query("""
                SELECT latest_run_id, last_status, last_fingerprint, last_checked_at, last_started_at,
                       last_finished_at, last_cases_count, last_candidates_count, last_error
                FROM anomaly_detection_state WHERE id = 1
                """, (rs, rowNum) -> new AnomalyDetectionState(
                rs.getString("latest_run_id"),
                rs.getString("last_status"),
                rs.getString("last_fingerprint"),
                toLocalDateTime(rs.getTimestamp("last_checked_at")),
                toLocalDateTime(rs.getTimestamp("last_started_at")),
                toLocalDateTime(rs.getTimestamp("last_finished_at")),
                nullableInt(rs, "last_cases_count"),
                nullableInt(rs, "last_candidates_count"),
                rs.getString("last_error")
        ));
        if (rows.isEmpty()) {
            return new AnomalyDetectionState(null, "NEVER", null, null, null, null, null, null, null);
        }
        return rows.get(0);
    }

    /** 最新一次检测冻结下来的案例；接口按最新 run 读，不看旧 run。 */
    public List<RuntimeAnomaly> loadLatestCases() {
        return gatewayJdbcTemplate.query("""
                SELECT c.case_id, c.enterprise_id, c.detected_at, c.window_start, c.window_end,
                       c.metric_id, c.metric_name, c.scope_json, c.observed_value,
                       c.baseline_value, c.deviation_ratio, c.zscore, c.symptom_text
                FROM anomaly_detection_case c
                JOIN anomaly_detection_state s ON c.run_id = s.latest_run_id
                ORDER BY c.detected_at DESC, ABS(c.deviation_ratio) DESC, c.case_id ASC
                """, (rs, rowNum) -> {
            RuntimeAnomaly row = new RuntimeAnomaly();
            row.setCaseId(rs.getString("case_id"));
            row.setEnterpriseId(rs.getLong("enterprise_id"));
            row.setDetectedAt(toLocalDateTime(rs.getTimestamp("detected_at")));
            row.setWindowStart(toLocalDateTime(rs.getTimestamp("window_start")));
            row.setWindowEnd(toLocalDateTime(rs.getTimestamp("window_end")));
            row.setMetricId(rs.getString("metric_id"));
            row.setMetricName(rs.getString("metric_name"));
            row.setScopeJson(rs.getString("scope_json"));
            row.setObservedValue(nullableDouble(rs, "observed_value"));
            row.setBaselineValue(nullableDouble(rs, "baseline_value"));
            row.setDeviationRatio(nullableDouble(rs, "deviation_ratio"));
            row.setZscore(nullableDouble(rs, "zscore"));
            row.setSymptomText(rs.getString("symptom_text"));
            return row;
        });
    }

    /** 周期检查时原始表指纹没变：只更新“最近检查时间”，不产生新 run。 */
    public void touchChecked(LocalDateTime checkedAt) {
        gatewayJdbcTemplate.update("UPDATE anomaly_detection_state SET last_checked_at = ? WHERE id = 1",
                Timestamp.valueOf(checkedAt));
    }

    /** 检测失败：保留上一个成功快照，只记录失败状态与错误，下一周期重试。 */
    public void recordFailure(LocalDateTime checkedAt, LocalDateTime startedAt, String message) {
        gatewayJdbcTemplate.update("""
                UPDATE anomaly_detection_state
                SET last_status = 'FAILED', last_checked_at = ?, last_started_at = ?, last_error = ?
                WHERE id = 1
                """, Timestamp.valueOf(checkedAt), Timestamp.valueOf(startedAt), truncate(message, 500));
    }

    /**
     * 成功检测：run + cases + state 指向新 run 一起提交；随后清理过旧 run（保留最近 keepRuns 次）。
     * 全部在一个 gateway_db 事务里，接口不会读到半个快照。
     */
    @Transactional(transactionManager = "gatewayTransactionManager")
    public void persistSuccess(AnomalyDetectionRun run, List<DetectedAnomalyCase> cases, int keepRuns) {
        gatewayJdbcTemplate.update("""
                INSERT INTO anomaly_detection_run
                    (run_id, trigger_type, status, data_fingerprint, data_as_of, window_start, window_end,
                     started_at, finished_at, duration_ms, cases_count, candidates_count, message)
                VALUES (?, ?, 'SUCCESS', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, run.runId(), run.triggerType(), run.dataFingerprint(), run.dataAsOf(),
                run.windowStart(), run.windowEnd(), Timestamp.valueOf(run.startedAt()),
                Timestamp.valueOf(run.finishedAt()), run.durationMs(), run.casesCount(),
                run.candidatesCount(), truncate(run.message(), 500));

        if (!cases.isEmpty()) {
            gatewayJdbcTemplate.batchUpdate("""
                    INSERT INTO anomaly_detection_case
                        (run_id, case_id, family, enterprise_id, metric_id, metric_name, detected_at,
                         window_start, window_end, scope_json, observed_value, baseline_value,
                         deviation_ratio, zscore, symptom_text)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, new BatchPreparedStatementSetter() {
                @Override
                public void setValues(PreparedStatement ps, int i) throws SQLException {
                    DetectedAnomalyCase item = cases.get(i);
                    ps.setString(1, run.runId());
                    ps.setString(2, item.caseId());
                    ps.setString(3, item.family());
                    ps.setLong(4, item.enterpriseId());
                    ps.setString(5, item.metricId());
                    ps.setString(6, item.metricName());
                    ps.setTimestamp(7, Timestamp.valueOf(item.detectedAt()));
                    ps.setTimestamp(8, Timestamp.valueOf(item.windowStart()));
                    ps.setTimestamp(9, Timestamp.valueOf(item.windowEnd()));
                    ps.setString(10, item.scopeJson());
                    ps.setDouble(11, item.observedValue());
                    ps.setDouble(12, item.baselineValue());
                    ps.setDouble(13, item.deviationRatio());
                    ps.setDouble(14, item.zscore());
                    ps.setString(15, item.symptomText());
                }

                @Override
                public int getBatchSize() {
                    return cases.size();
                }
            });
        }

        gatewayJdbcTemplate.update("""
                UPDATE anomaly_detection_state
                SET latest_run_id = ?, last_status = 'SUCCESS', last_fingerprint = ?,
                    last_checked_at = ?, last_started_at = ?, last_finished_at = ?,
                    last_cases_count = ?, last_candidates_count = ?, last_error = NULL
                WHERE id = 1
                """, run.runId(), run.dataFingerprint(), Timestamp.valueOf(run.finishedAt()),
                Timestamp.valueOf(run.startedAt()), Timestamp.valueOf(run.finishedAt()),
                run.casesCount(), run.candidatesCount());

        int keep = Math.max(1, keepRuns);
        gatewayJdbcTemplate.update("""
                DELETE FROM anomaly_detection_case
                WHERE run_id NOT IN (
                    SELECT run_id FROM (
                        SELECT run_id FROM anomaly_detection_run
                        ORDER BY finished_at DESC, run_id DESC LIMIT ?
                    ) keep_runs
                )
                """, keep);
        gatewayJdbcTemplate.update("""
                DELETE FROM anomaly_detection_run
                WHERE run_id NOT IN (
                    SELECT run_id FROM (
                        SELECT run_id FROM anomaly_detection_run
                        ORDER BY finished_at DESC, run_id DESC LIMIT ?
                    ) keep_runs
                )
                """, keep);
    }

    private static LocalDateTime toLocalDateTime(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }

    private static Integer nullableInt(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private static Double nullableDouble(ResultSet rs, String column) throws SQLException {
        double value = rs.getDouble(column);
        return rs.wasNull() ? null : value;
    }

    private static String truncate(String value, int max) {
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max);
    }
}
