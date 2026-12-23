package com.enterpriseops.platform.service;

import com.enterpriseops.platform.mapper.AgentMetricDailyMapper;
import org.springframework.stereotype.Service;

@Service
public class AgentAnalyticsService {

    private final AgentMetricDailyMapper mapper;

    public AgentAnalyticsService(AgentMetricDailyMapper mapper) {
        this.mapper = mapper;
    }

    public String latestStatDate() {
        return mapper.latestStatDate();
    }
}
