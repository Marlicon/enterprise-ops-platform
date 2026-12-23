package com.enterpriseops.platform.service;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.stereotype.Component;

import java.util.function.Supplier;

/**
 * 受控查询链路的分段耗时埋点。
 *
 * <p>口径说明：每个 Timer 只覆盖该阶段的代码执行，不含请求排队。
 * 各阶段相加 ≈ Service 内耗时；与 http.server.requests 的比值可算覆盖率，
 * 但两者是不同批次/不同口径，不能直接拿单批 p50 与阶段平均值做推断。</p>
 */
@Component
public class QueryStageTimers {

    public static final String PREFIX = "query.stage.";

    private final MeterRegistry registry;

    public QueryStageTimers(MeterRegistry registry) {
        this.registry = registry;
    }

    /** 测试用：独立 registry，不污染全局指标。 */
    public static QueryStageTimers forTest() {
        return new QueryStageTimers(new SimpleMeterRegistry());
    }

    public <T> T record(String stage, Supplier<T> action) {
        return Timer.builder(PREFIX + stage)
                .description("query gateway stage latency: " + stage)
                .register(registry)
                .record(action);
    }

    public void recordRunnable(String stage, Runnable action) {
        Timer.builder(PREFIX + stage)
                .description("query gateway stage latency: " + stage)
                .register(registry)
                .record(action);
    }
}
