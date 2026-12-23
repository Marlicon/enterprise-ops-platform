package com.enterpriseops.platform.service;

import com.enterpriseops.platform.mapper.AgentMetricDailyMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AgentAnalyticsServiceTest {

    @Test
    void returnsLatestAnalyticsDate() {
        AgentMetricDailyMapper mapper = mock(AgentMetricDailyMapper.class);
        when(mapper.latestStatDate()).thenReturn("2026-11-30");
        assertEquals("2026-11-30", new AgentAnalyticsService(mapper).latestStatDate());
    }
}
