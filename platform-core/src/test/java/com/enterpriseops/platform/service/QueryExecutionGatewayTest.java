package com.enterpriseops.platform.service;

import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.dto.QueryRequest;
import com.enterpriseops.platform.security.TenantContext;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.TaskRejectedException;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 查询隔离：缓存命中不占舱壁/线程池；舱壁拒绝；队列满快速拒绝并释放许可；
 * 排队超时取消后任务跳过执行且许可不泄漏；取消未知请求。
 */
class QueryExecutionGatewayTest {

    private final QueryService queryService = mock(QueryService.class);
    private final TenantContext context = new TenantContext("platform", "OPS_ADMIN", "1");
    private final QueryRequest request = new QueryRequest("req-1", "1", List.of("status"),
            List.of(), new QueryRequest.TimeRange(LocalDate.parse("2026-01-01"), LocalDate.parse("2026-12-31")), 100, null);
    private final QueryService.QueryResult expected = new QueryService.QueryResult(
            "req-1", "snap-1", 1, List.of(Map.of("status", "ACTIVE")), 5);

    private QueryExecutionGateway gateway(Semaphore semaphore) {
        return new QueryExecutionGateway(queryService, Runnable::run, semaphore, 1000,
                new SimpleMeterRegistry());
    }

    @Test
    void submitsThroughIsolatedExecutor() {
        when(queryService.execute(any(), any())).thenReturn(expected);

        assertEquals(expected, gateway(new Semaphore(1)).submit(request, context));
    }

    @Test
    void cacheHitBypassesBulkheadAndExecutor() {
        when(queryService.tryServeCacheHit(any(), any())).thenReturn(Optional.of(expected));
        Semaphore exhausted = new Semaphore(1);
        exhausted.acquireUninterruptibly();
        Executor mustNotRun = task -> {
            throw new AssertionError("cache hit must not enter the query executor");
        };
        QueryExecutionGateway gateway = new QueryExecutionGateway(queryService, mustNotRun, exhausted, 1000,
                new SimpleMeterRegistry());

        QueryService.QueryResult result = gateway.submit(request, context);

        assertEquals(expected, result);
        assertEquals(0, exhausted.availablePermits(), "缓存命中不得动舱壁许可");
        verify(queryService, times(0)).execute(any(), any());
    }

    @Test
    void bulkheadRejectionIsQuotaExceeded() {
        Semaphore exhausted = new Semaphore(1);
        exhausted.acquireUninterruptibly();
        GatewayException exception = assertThrows(GatewayException.class,
                () -> gateway(exhausted).submit(request, context));

        assertEquals(ErrorCode.QUOTA_EXCEEDED, exception.errorCode());
    }

    @Test
    void fullQueueRejectsFastAndReleasesBulkheadPermit() {
        Semaphore semaphore = new Semaphore(2);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        Executor rejecting = task -> {
            throw new TaskRejectedException("queue is full");
        };
        QueryExecutionGateway gateway = new QueryExecutionGateway(queryService, rejecting, semaphore, 1000, registry);

        GatewayException exception = assertThrows(GatewayException.class,
                () -> gateway.submit(request, context));

        assertEquals(ErrorCode.QUOTA_EXCEEDED, exception.errorCode());
        assertTrue(exception.getMessage().contains("queue is full"));
        assertEquals(2, semaphore.availablePermits(), "队列满拒绝后舱壁许可必须释放，不能泄漏");
        assertEquals(1.0, registry.get("query.isolation.rejected").counter().count());
        assertEquals(0.0, registry.get("query.isolation.admitted").counter().count(),
                "队列满被拒的请求没有进入隔离池，不计 admitted");
    }

    @Test
    void queuedTaskCancelledAfterTimeoutSkipsExecutionAndReleasesPermit() throws Exception {
        ExecutorService singleThread = Executors.newSingleThreadExecutor();
        Semaphore semaphore = new Semaphore(1);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        CountDownLatch blockerStarted = new CountDownLatch(1);
        CountDownLatch releaseBlocker = new CountDownLatch(1);
        when(queryService.tryServeCacheHit(any(), any())).thenReturn(Optional.empty());
        // 用普通任务占住唯一工作线程，制造“慢查询堆积 / 队列排不上”的场景。
        singleThread.execute(() -> {
            blockerStarted.countDown();
            try {
                releaseBlocker.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(blockerStarted.await(3, TimeUnit.SECONDS), "阻塞任务应先占住唯一工作线程");
        QueryExecutionGateway gateway = new QueryExecutionGateway(queryService, singleThread, semaphore, 80, registry);

        GatewayException timeout = assertThrows(GatewayException.class,
                () -> gateway.submit(request, context));
        assertEquals(ErrorCode.QUERY_TIMEOUT, timeout.errorCode(), "排队超时应返回 QUERY_TIMEOUT");
        assertTrue(timeout.getMessage().contains("isolation queue"));
        assertEquals(0, semaphore.availablePermits(), "排队中仍持有许可");
        assertEquals(1.0, registry.get("query.isolation.cancelled").counter().count());

        releaseBlocker.countDown();
        long deadline = System.currentTimeMillis() + 5000;
        while (semaphore.availablePermits() < 1 && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertEquals(1, semaphore.availablePermits(), "被取消的排队任务被跳过但仍须释放舱壁许可");
        verify(queryService, never()).execute(any(), any()); // 排队超时被取消的请求没有真正执行
        singleThread.shutdownNow();
    }

    @Test
    void cancellingUnknownRequestReturnsFalse() {
        assertFalse(gateway(new Semaphore(1)).cancel("never-submitted"));
    }
}
