package com.enterpriseops.platform.config;

import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskDecorator;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.Semaphore;

/**
 * 受控查询的独立线程池 + 信号量舱壁。
 *
 * <p>与 Web 容器线程池隔离后，慢查询最多占满 query-pool，不会连带拖死登录/业务接口；
 * 信号量限制真正进入 SQL 执行的并发数，避免 Hikari 连接池被打爆后全线排队。</p>
 */
@Configuration
public class QueryExecutorConfig {

    @Bean(name = "queryTaskExecutor")
    public Executor queryTaskExecutor(
            @Value("${query.isolation.pool-size:16}") int poolSize,
            @Value("${query.isolation.queue-capacity:64}") int queueCapacity) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(poolSize);
        executor.setMaxPoolSize(poolSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("query-pool-");
        executor.setTaskDecorator(new MdcTaskDecorator());
        executor.setRejectedExecutionHandler((task, rejected) ->
                new java.util.concurrent.ThreadPoolExecutor.AbortPolicy().rejectedExecution(task, rejected));
        executor.initialize();
        return executor;
    }

    @Bean(name = "queryBulkhead")
    public Semaphore queryBulkhead(@Value("${query.isolation.max-concurrent:12}") int maxConcurrent) {
        return new Semaphore(Math.max(1, maxConcurrent), true);
    }

    /** 线程池切换后保留 requestId / traceId，否则跨线程日志无法串联。 */
    private static final class MdcTaskDecorator implements TaskDecorator {
        @Override
        public Runnable decorate(Runnable runnable) {
            Map<String, String> context = MDC.getCopyOfContextMap();
            return () -> {
                if (context != null) {
                    MDC.setContextMap(context);
                }
                try {
                    runnable.run();
                } finally {
                    MDC.clear();
                }
            };
        }
    }
}
