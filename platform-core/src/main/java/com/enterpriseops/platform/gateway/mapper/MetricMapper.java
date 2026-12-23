package com.enterpriseops.platform.gateway.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import com.enterpriseops.platform.entity.MetricDefinition;

import java.util.List;

@Mapper
public interface MetricMapper extends BaseMapper<MetricDefinition> {

    @Select("""
            SELECT id, domain, metric_name, business_definition, grain, time_dimension, sql_template,
                   allowed_dimensions, allowed_filters, owner, version, status, created_at, updated_at
            FROM metric_definition
            WHERE metric_name = #{metricName} AND status = 'ENABLED'
            """)
    MetricDefinition findEnabledByName(String metricName);

    @Select("""
            SELECT id, domain, metric_name, business_definition, grain, time_dimension, sql_template,
                   allowed_dimensions, allowed_filters, owner, version, status, created_at, updated_at
            FROM metric_definition
            WHERE (#{domain} IS NULL OR domain = #{domain})
              AND (#{status} IS NULL OR status = #{status})
            ORDER BY id
            """)
    List<MetricDefinition> findByDomainAndStatus(String domain, String status);
}
