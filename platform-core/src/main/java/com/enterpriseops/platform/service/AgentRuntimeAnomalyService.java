package com.enterpriseops.platform.service;

import com.enterpriseops.platform.entity.RuntimeAnomaly;
import com.enterpriseops.platform.security.Roles;
import com.enterpriseops.platform.security.TenantContext;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 运行异常只读接口：返回运行时检测服务最新冻结的一组案例（anomaly_detection_case）。
 *
 * <p>不再读数据基线自带的 agent_runtime_anomaly 预置表；自动检测结果由
 * {@link RuntimeAnomalyDetectionService} 周期性写入 gateway_db，接口只读最新 run。
 * 本轮检测均为平台级（enterprise_id=0），因此仅平台角色可见；经理/企业管理员返回空。</p>
 */
@Service
public class AgentRuntimeAnomalyService {

    private final RuntimeAnomalyDetectionStore store;
    private final ObjectMapper objectMapper;

    public AgentRuntimeAnomalyService(RuntimeAnomalyDetectionStore store, ObjectMapper objectMapper) {
        this.store = store;
        this.objectMapper = objectMapper;
    }

    public List<Map<String, Object>> list(TenantContext context) {
        String scopeRole = context.scopeRole();
        if (!Roles.OPS_ADMIN.equals(scopeRole) && !Roles.SERVICE_AGENT.equals(scopeRole)) {
            return List.of();
        }
        List<RuntimeAnomaly> rows = store.loadLatestCases();
        return rows.stream().map(this::view).toList();
    }

    private Map<String, Object> view(RuntimeAnomaly row) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("case_id", row.getCaseId());
        item.put("detected_at", row.getDetectedAt());
        item.put("window_start", row.getWindowStart());
        item.put("window_end", row.getWindowEnd());
        item.put("metric_id", row.getMetricId());
        item.put("metric_name", row.getMetricName());
        item.put("scope", readScope(row.getScopeJson()));
        item.put("observed_value", row.getObservedValue());
        item.put("baseline_value", row.getBaselineValue());
        item.put("deviation_ratio", row.getDeviationRatio());
        item.put("zscore", row.getZscore());
        item.put("symptom_text", row.getSymptomText());
        return item;
    }

    private Map<String, Object> readScope(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, Object>>() { });
        } catch (Exception exception) {
            return Map.of();
        }
    }
}
