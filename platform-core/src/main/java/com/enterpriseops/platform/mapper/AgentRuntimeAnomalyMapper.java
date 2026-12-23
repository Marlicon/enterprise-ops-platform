package com.enterpriseops.platform.mapper;

import com.enterpriseops.platform.entity.RuntimeAnomaly;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface AgentRuntimeAnomalyMapper {

    @Select("""
            SELECT case_id, enterprise_id, detected_at, window_start, window_end, metric_id,
                   metric_name, scope_json, observed_value, baseline_value, deviation_ratio,
                   zscore, symptom_text
            FROM agent_runtime_anomaly
            ORDER BY detected_at
            """)
    List<RuntimeAnomaly> findAll();

    @Select("""
            SELECT case_id, enterprise_id, detected_at, window_start, window_end, metric_id,
                   metric_name, scope_json, observed_value, baseline_value, deviation_ratio,
                   zscore, symptom_text
            FROM agent_runtime_anomaly
            WHERE enterprise_id = #{enterpriseId}
            ORDER BY detected_at
            """)
    List<RuntimeAnomaly> findByEnterprise(Long enterpriseId);

    @Select("""
            <script>
            SELECT case_id, enterprise_id, detected_at, window_start, window_end, metric_id,
                   metric_name, scope_json, observed_value, baseline_value, deviation_ratio,
                   zscore, symptom_text
            FROM agent_runtime_anomaly
            WHERE enterprise_id IN
            <foreach collection="enterpriseIds" item="id" open="(" separator="," close=")">
                #{id}
            </foreach>
            ORDER BY detected_at
            </script>
            """)
    List<RuntimeAnomaly> findByEnterprises(@Param("enterpriseIds") List<Long> enterpriseIds);

    @Select("SELECT enterprise_id FROM customer_manager_assignment WHERE manager_id = #{managerId}")
    List<Long> findAssignedEnterpriseIds(@Param("managerId") Long managerId);
}
