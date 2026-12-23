package com.enterpriseops.platform.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 运行异常检测的自动周期（M8）：默认每 20 秒检查一次原始表指纹，变了就自动重新检测并替换快照。
 *
 * <p>不依赖外部脚本/消息队列；应用启动后 initial-delay 即开始。周期内只做一次原始表 CHECKSUM，
 * 指纹没变时很轻；检测本身在数据变化后才执行。也可以由 OPS 在页面上点“立即检测”强制触发。</p>
 */
@Component
public class RuntimeAnomalyDetectionScheduler {

    private static final Logger log = LoggerFactory.getLogger(RuntimeAnomalyDetectionScheduler.class);

    private final RuntimeAnomalyDetectionService detectionService;
    private final boolean enabled;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public RuntimeAnomalyDetectionScheduler(
            RuntimeAnomalyDetectionService detectionService,
            @Value("${anomaly.detect.enabled:true}") boolean enabled) {
        this.detectionService = detectionService;
        this.enabled = enabled;
    }

    @Scheduled(fixedDelayString = "${anomaly.detect.interval-ms:20000}",
            initialDelayString = "${anomaly.detect.initial-delay-ms:3000}")
    public void checkAndDetect() {
        if (!enabled || !running.compareAndSet(false, true)) return;
        try {
            Map<String, Object> status = detectionService.detectIfChanged();
            if ("FAILED".equals(status.get("lastStatus"))) {
                log.warn("runtime anomaly scheduled detection ended FAILED: {}", status.get("lastError"));
            }
        } catch (Exception exception) {
            // detectIfChanged 内部已记录失败；这里兜底，保证调度线程不会被一次异常打断。
            log.error("runtime anomaly scheduled detection crashed", exception);
        } finally {
            running.set(false);
        }
    }

    boolean isRunning() {
        return running.get();
    }
}
