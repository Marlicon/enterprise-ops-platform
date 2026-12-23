package com.enterpriseops.platform.entity;

import java.time.LocalDateTime;

public class QueryAudit {

    private String requestId;
    private String tenantId;
    private String caller;
    private Long metricId;
    private String sqlExecuted;
    private String candidateSql;
    private String verdict;
    private String blockedReason;
    private Long scanRows;
    private Long costMs;
    private String snapshotId;
    private LocalDateTime createdAt;

    public String getRequestId() { return requestId; }
    public void setRequestId(String requestId) { this.requestId = requestId; }
    public String getTenantId() { return tenantId; }
    public void setTenantId(String tenantId) { this.tenantId = tenantId; }
    public String getCaller() { return caller; }
    public void setCaller(String caller) { this.caller = caller; }
    public Long getMetricId() { return metricId; }
    public void setMetricId(Long metricId) { this.metricId = metricId; }
    public String getSqlExecuted() { return sqlExecuted; }
    public void setSqlExecuted(String sqlExecuted) { this.sqlExecuted = sqlExecuted; }
    public String getCandidateSql() { return candidateSql; }
    public void setCandidateSql(String candidateSql) { this.candidateSql = candidateSql; }
    public String getVerdict() { return verdict; }
    public void setVerdict(String verdict) { this.verdict = verdict; }
    public String getBlockedReason() { return blockedReason; }
    public void setBlockedReason(String blockedReason) { this.blockedReason = blockedReason; }
    public Long getScanRows() { return scanRows; }
    public void setScanRows(Long scanRows) { this.scanRows = scanRows; }
    public Long getCostMs() { return costMs; }
    public void setCostMs(Long costMs) { this.costMs = costMs; }
    public String getSnapshotId() { return snapshotId; }
    public void setSnapshotId(String snapshotId) { this.snapshotId = snapshotId; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
}
