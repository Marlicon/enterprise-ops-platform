package com.enterpriseops.platform.entity;

import java.time.LocalDateTime;

/** 项目一持有的运行态异常事件（不含评测标注）。 */
public class RuntimeAnomaly {

    private String caseId;
    private Long enterpriseId;
    private LocalDateTime detectedAt;
    private LocalDateTime windowStart;
    private LocalDateTime windowEnd;
    private String metricId;
    private String metricName;
    private String scopeJson;
    private Double observedValue;
    private Double baselineValue;
    private Double deviationRatio;
    private Double zscore;
    private String symptomText;

    public String getCaseId() { return caseId; }
    public void setCaseId(String caseId) { this.caseId = caseId; }
    public Long getEnterpriseId() { return enterpriseId; }
    public void setEnterpriseId(Long enterpriseId) { this.enterpriseId = enterpriseId; }
    public LocalDateTime getDetectedAt() { return detectedAt; }
    public void setDetectedAt(LocalDateTime detectedAt) { this.detectedAt = detectedAt; }
    public LocalDateTime getWindowStart() { return windowStart; }
    public void setWindowStart(LocalDateTime windowStart) { this.windowStart = windowStart; }
    public LocalDateTime getWindowEnd() { return windowEnd; }
    public void setWindowEnd(LocalDateTime windowEnd) { this.windowEnd = windowEnd; }
    public String getMetricId() { return metricId; }
    public void setMetricId(String metricId) { this.metricId = metricId; }
    public String getMetricName() { return metricName; }
    public void setMetricName(String metricName) { this.metricName = metricName; }
    public String getScopeJson() { return scopeJson; }
    public void setScopeJson(String scopeJson) { this.scopeJson = scopeJson; }
    public Double getObservedValue() { return observedValue; }
    public void setObservedValue(Double observedValue) { this.observedValue = observedValue; }
    public Double getBaselineValue() { return baselineValue; }
    public void setBaselineValue(Double baselineValue) { this.baselineValue = baselineValue; }
    public Double getDeviationRatio() { return deviationRatio; }
    public void setDeviationRatio(Double deviationRatio) { this.deviationRatio = deviationRatio; }
    public Double getZscore() { return zscore; }
    public void setZscore(Double zscore) { this.zscore = zscore; }
    public String getSymptomText() { return symptomText; }
    public void setSymptomText(String symptomText) { this.symptomText = symptomText; }
}
