package com.enterpriseops.platform.service;

import com.enterpriseops.platform.common.ErrorCode;
import com.enterpriseops.platform.dto.QueryRequest;
import com.enterpriseops.platform.security.TenantContext;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 查询隔离入口：Web 线程只负责排队与取结果，真实 SQL 在独立线程池执行。
 *
 * <p>三层保护：舱壁信号量限制并发 SQL；线程池队列有界；排队超时后主动取消，
 * 避免调用方等到 HTTP 超时仍占用连接。</p>
 *
 * <p>M5 收口：</p>
 * <ul>
 *   <li><b>缓存命中快速路径</b>：先调 {@link QueryService#tryServeCacheHit}，命中（且校验通过）直接返回，
 *       不占舱壁、不进查询线程池/队列；未命中再进入隔离池。</li>
 *   <li><b>队列满快速拒绝</b>：线程池拒绝（队列满）不再抛裸 {@code TaskRejectedException}，
 *       统一释放舱壁许可 + 计 {@code query.isolation.rejected} + 返回 QUOTA_EXCEEDED(10016)。</li>
 *   <li><b>超时许可不泄漏</b>：用显式 {@code Runnable} 任务 + 独立 {@code CompletableFuture}；排队超时/取消后，
 *       任务真正被worker拿到时发现已取消则跳过执行，并在 finally 里释放一次舱壁许可
 *       （旧实现把许可释放写在 supplier 里，future 取消后 supplier 可能不执行 → 许可泄漏）。</li>
 * </ul>
 */
@Service
public class QueryExecutionGateway {

    private final QueryService queryService;
    private final Executor executor;
    private final Semaphore bulkhead;
    private final long queueTimeoutMs;
    private final ConcurrentHashMap<String, CompletableFuture<QueryService.QueryResult>> running =
            new ConcurrentHashMap<>();
    private final Counter admitted;
    private final Counter queueRejected;
    private final Counter cancelled;
    private final Counter executionTimeout;

    @Autowired
    public QueryExecutionGateway(QueryService queryService,
                                 @Qualifier("queryTaskExecutor") Executor executor,
                                 @Qualifier("queryBulkhead") Semaphore bulkhead,
                                 @Value("${query.isolation.queue-timeout-ms:3000}") long queueTimeoutMs,
                                 MeterRegistry meterRegistry) {
        this.queryService = queryService;
        this.executor = executor;
        this.bulkhead = bulkhead;
        this.queueTimeoutMs = queueTimeoutMs;
        this.admitted = Counter.builder("query.isolation.admitted")
                .description("queries admitted by bulkhead").register(meterRegistry);
        this.queueRejected = Counter.builder("query.isolation.rejected")
                .description("queries rejected by bulkhead / full queue").register(meterRegistry);
        this.cancelled = Counter.builder("query.isolation.cancelled")
                .description("queued queries cancelled by caller or queue timeout").register(meterRegistry);
        this.executionTimeout = Counter.builder("query.execution.timeout")
                .description("queries that timed out during SQL execution").register(meterRegistry);
    }

    public QueryService.QueryResult submit(QueryRequest request, TenantContext context) {
        // M5 缓存命中快速路径：命中即返回，不占用舱壁/查询线程池/队列；未命中/不适用返回 empty。
        Optional<QueryService.QueryResult> fastHit = queryService.tryServeCacheHit(request, context);
        if (fastHit.isPresent()) {
            return fastHit.get();
        }

        if (!bulkhead.tryAcquire()) {
            queueRejected.increment();
            throw new GatewayException(ErrorCode.QUOTA_EXCEEDED,
                    "query concurrency limit reached; retry later");
        }

        // 用显式任务 + 独立 future：排队超时/取消后，任务被 worker 拿到时若 future 已取消则跳过执行，
        // 但 finally 仍会释放舱壁许可一次（不会泄漏；也不会把已取消的请求真的跑一遍）。
        final AtomicBoolean permitReleased = new AtomicBoolean(false);
        Runnable releaseOnce = () -> {
            if (permitReleased.compareAndSet(false, true)) {
                bulkhead.release();
            }
        };
        CompletableFuture<QueryService.QueryResult> future = new CompletableFuture<>();
        Runnable task = () -> {
            try {
                if (future.isCancelled()) {
                    return;
                }
                future.complete(queryService.execute(request, context));
            } catch (Throwable throwable) {
                future.completeExceptionally(throwable);
            } finally {
                releaseOnce.run();
            }
        };
        try {
            executor.execute(task);
        } catch (RuntimeException rejected) {
            // 线程池队列已满（ThreadPoolTaskExecutor 抛 TaskRejectedException）等：立刻释放许可并快速拒绝。
            releaseOnce.run();
            queueRejected.increment();
            throw new GatewayException(ErrorCode.QUOTA_EXCEEDED,
                    "query queue is full; retry later");
        }
        // 真正进入隔离池（线程池/有界队列）才计 admitted；队列满/舱壁拒绝仅计 rejected，二者不重叠。
        admitted.increment();
        running.put(request.requestId(), future);
        try {
            return future.get(queueTimeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException exception) {
            future.cancel(true);
            cancelled.increment();
            throw new GatewayException(ErrorCode.QUERY_TIMEOUT,
                    "query waited too long in isolation queue");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            cancelled.increment();
            throw new GatewayException(ErrorCode.QUERY_TIMEOUT, "query was interrupted");
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof GatewayException gatewayException) {
                if (gatewayException.errorCode() == ErrorCode.QUERY_TIMEOUT) {
                    executionTimeout.increment();
                }
                throw gatewayException;
            }
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new GatewayException(ErrorCode.INTERNAL_ERROR, "query execution failed", cause);
        } finally {
            running.remove(request.requestId(), future);
        }
    }

    /** 主动取消入口；只能取消还在本实例排队/执行的请求（缓存命中快速路径已直接返回，不在 running 中）。 */
    public boolean cancel(String requestId) {
        CompletableFuture<QueryService.QueryResult> future = running.get(requestId);
        if (future == null) {
            return false;
        }
        boolean cancelledNow = future.cancel(true);
        if (cancelledNow) {
            cancelled.increment();
        }
        return cancelledNow;
    }
}
