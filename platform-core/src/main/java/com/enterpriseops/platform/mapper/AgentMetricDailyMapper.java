package com.enterpriseops.platform.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface AgentMetricDailyMapper {

    @Select("SELECT DATE_FORMAT(MAX(stat_date), '%Y-%m-%d') FROM agent_metric_daily")
    String latestStatDate();
}
