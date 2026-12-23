package com.enterpriseops.platform.service;

import com.enterpriseops.platform.entity.AnomalyDetectionRun;
import com.enterpriseops.platform.entity.AnomalyDetectionState;
import com.enterpriseops.platform.entity.DetectedAnomalyCase;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 运行异常自动检测（M8 增量，2026-12-21）。
 *
 * <p>与 v1 数据基线里“生成数据时预计算好的 agent_runtime_anomaly”不同，这里是应用运行时
 * 从原始业务表（工单、满意度、订单、合同、企业）现场算出日度序列并扫描异常窗口：</p>
 *
 * <ul>
 *   <li>每次周期检查先对原始表做 CHECKSUM，拼成 SHA-256 指纹；指纹没变就不重算，
 *       只更新“最近检查时间”；原始数据一改，指纹变，下一周期自动重新检测并替换快照。</li>
 *   <li>检测算法与数据侧基线同架构：5 个根因族、每族按 |z|/|偏离| 取前 10；
 *       观察窗口 = L 天，基线 = 紧邻其前的同样长 L 天窗口；偏离 =(观测−基线)/基线；
 *       z = 窗口日聚合均值相对前 28 天日值标准差的倍数（封顶 ±99）。</li>
 *   <li>结果写入 gateway_db.anomaly_detection_case 并冻结在本次 run 下；
 *       接口只读最新 run；旧 run 保留最近 keep-runs 次。</li>
 *   <li>调度周期、窗口、是否启用由 application.yml 的 anomaly.detect.* 配置（环境变量可覆盖）。</li>
 * </ul>
 */
@Service
public class RuntimeAnomalyDetectionService {

    private static final Logger log = LoggerFactory.getLogger(RuntimeAnomalyDetectionService.class);

    static final String F_FIRMWARE = "FIRMWARE_ONBOARDING";
    static final String F_SLA = "SLA_BREACH";
    static final String F_SATISFACTION = "SATISFACTION_DROP";
    static final String F_CAMPAIGN = "CAMPAIGN_EXPIRY";
    static final String F_CONTRACT = "CONTRACT_RISK";

    private static final DateTimeFormatter RUN_STAMP = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");
    private static final DateTimeFormatter DATE_STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private final JdbcTemplate anomalyJdbcTemplate;
    private final RuntimeAnomalyDetectionStore store;
    private final ObjectMapper objectMapper;
    private final boolean enabled;
    private final long intervalMs;
    private final LocalDate windowStart;
    private final LocalDate asOf;
    private final ZoneId zoneId;
    private final int keepRuns;
    private final Object detectLock = new Object();
    private final Random random = new Random();

    public RuntimeAnomalyDetectionService(
            @Qualifier("anomalyJdbcTemplate") JdbcTemplate anomalyJdbcTemplate,
            RuntimeAnomalyDetectionStore store,
            ObjectMapper objectMapper,
            @Value("${anomaly.detect.enabled:true}") boolean enabled,
            @Value("${anomaly.detect.interval-ms:20000}") long intervalMs,
            @Value("${anomaly.detect.window-start:2025-07-01}") String windowStartText,
            @Value("${anomaly.detect.as-of:2026-09-30}") String asOfText,
            @Value("${anomaly.detect.zone:Asia/Shanghai}") String zoneText,
            @Value("${anomaly.detect.keep-runs:20}") int keepRuns) {
        this.anomalyJdbcTemplate = anomalyJdbcTemplate;
        this.store = store;
        this.objectMapper = objectMapper;
        this.enabled = enabled;
        this.intervalMs = intervalMs;
        this.windowStart = LocalDate.parse(windowStartText);
        this.asOf = LocalDate.parse(asOfText);
        this.zoneId = ZoneId.of(zoneText);
        this.keepRuns = keepRuns;
    }

    // ------------------------------------------------------------------ 对外入口

    /** 调度周期调用：原始表指纹没变就跳过检测；变了才重算并冻结新快照。 */
    public Map<String, Object> detectIfChanged() {
        synchronized (detectLock) {
            LocalDateTime started = now();
            try {
                String fingerprint = fingerprint();
                AnomalyDetectionState state = store.loadState();
                if (fingerprint.equals(state.lastFingerprint())
                        && state.latestRunId() != null
                        && "SUCCESS".equals(state.lastStatus())) {
                    store.touchChecked(now());
                    return status();
                }
                return runDetection("SCHEDULED", fingerprint, started);
            } catch (Exception exception) {
                return fail(started, exception);
            }
        }
    }

    /** 手动“立即检测”（OPS 在前端点按钮时调用）；不依赖指纹是否变化，强制重算一次。 */
    public Map<String, Object> detectNow() {
        synchronized (detectLock) {
            LocalDateTime started = now();
            try {
                return runDetection("MANUAL", fingerprint(), started);
            } catch (Exception exception) {
                return fail(started, exception);
            }
        }
    }

    /** 页面展示检测状态：最近一次检测/检查时间、周期、是否开启、失败原因等。 */
    public Map<String, Object> status() {
        AnomalyDetectionState state = store.loadState();
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("enabled", enabled);
        item.put("intervalSeconds", Math.max(1, intervalMs / 1000));
        item.put("windowStart", windowStart.format(DATE_STAMP));
        item.put("windowEnd", asOf.format(DATE_STAMP));
        item.put("lastStatus", state.lastStatus());
        item.put("latestRunId", state.latestRunId());
        item.put("lastCheckedAt", state.lastCheckedAt());
        item.put("lastStartedAt", state.lastStartedAt());
        item.put("lastFinishedAt", state.lastFinishedAt());
        item.put("casesCount", state.lastCasesCount());
        item.put("candidatesCount", state.lastCandidatesCount());
        item.put("lastError", state.lastError());
        return item;
    }

    // ------------------------------------------------------------------ 检测主流程

    private Map<String, Object> runDetection(String trigger, String dataFingerprint, LocalDateTime started) throws Exception {
        long t0 = System.nanoTime();
        int days = (int) ChronoUnit.DAYS.between(windowStart, asOf) + 1;
        if (days < 120) {
            throw new IllegalStateException("detection window is too short: " + windowStart + " .. " + asOf);
        }
        Map<String, List<RawRow>> raw = loadRawData();
        ScanOutcome outcome = scan(raw, days);
        LocalDateTime detectedAt = started.withNano(0);
        List<DetectedAnomalyCase> cases = buildCases(outcome.selected(), detectedAt);
        LocalDateTime finished = now();
        long durationMs = Math.max(0, (System.nanoTime() - t0) / 1_000_000);
        String runId = "ad-" + started.format(RUN_STAMP) + "-" + String.format("%04x", random.nextInt(0x10000));
        String message = String.format(Locale.ROOT,
                "auto scan %s..%s; %d candidate(s), %d selected", windowStart, asOf, outcome.candidates(), cases.size());
        AnomalyDetectionRun run = new AnomalyDetectionRun(runId, trigger, dataFingerprint, asOf,
                windowStart, asOf, started, finished, durationMs, cases.size(), outcome.candidates(), message);
        store.persistSuccess(run, cases, keepRuns);
        log.info("runtime anomaly detection ok: runId={} trigger={} cases={} candidates={} durationMs={} fingerprint={}",
                runId, trigger, cases.size(), outcome.candidates(), durationMs, dataFingerprint.substring(0, 12));
        return status();
    }

    private Map<String, Object> fail(LocalDateTime started, Exception exception) {
        String message = exception.getMessage() == null ? exception.getClass().getSimpleName() : exception.getMessage();
        log.warn("runtime anomaly detection failed: {}", message, exception);
        try {
            store.recordFailure(now(), started, message);
        } catch (Exception nested) {
            log.warn("runtime anomaly detection failure could not be recorded: {}", nested.getMessage());
        }
        return status();
    }

    private LocalDateTime now() {
        return LocalDateTime.now(zoneId);
    }

    // ------------------------------------------------------------------ 原始数据读取

    private Map<String, List<RawRow>> loadRawData() {
        String from = windowStart + " 00:00:00";
        String toExclusive = asOf.plusDays(1) + " 00:00:00";
        Map<String, List<RawRow>> raw = new HashMap<>();

        raw.put("ticket_count", anomalyJdbcTemplate.query("""
                SELECT DATE(t.created_at) AS stat_date, e.region AS region, t.category AS category,
                       t.priority AS priority, COUNT(*) AS cnt
                FROM service_ticket t
                JOIN enterprise_customer e ON e.id = t.enterprise_id
                WHERE t.created_at >= ? AND t.created_at < ?
                GROUP BY DATE(t.created_at), e.region, t.category, t.priority
                """, (rs, rowNum) -> {
            Map<String, String> dims = dims(
                    "region", rs.getString("region"), "category", rs.getString("category"),
                    "priority", rs.getString("priority"));
            return new RawRow(rs.getDate("stat_date").toLocalDate(), dims, rs.getLong("cnt"), rs.getLong("cnt"));
        }, from, toExclusive));

        raw.put("ticket_sla_breach_rate", anomalyJdbcTemplate.query("""
                SELECT DATE(t.resolved_at) AS stat_date, e.region AS region, t.category AS category,
                       t.priority AS priority,
                       SUM(CASE WHEN t.resolved_at > t.sla_deadline THEN 1 ELSE 0 END) AS breached,
                       COUNT(*) AS total
                FROM service_ticket t
                JOIN enterprise_customer e ON e.id = t.enterprise_id
                WHERE t.status IN ('RESOLVED', 'CLOSED') AND t.resolved_at IS NOT NULL
                  AND t.resolved_at >= ? AND t.resolved_at < ?
                GROUP BY DATE(t.resolved_at), e.region, t.category, t.priority
                """, (rs, rowNum) -> {
            Map<String, String> dims = dims(
                    "region", rs.getString("region"), "category", rs.getString("category"),
                    "priority", rs.getString("priority"));
            return new RawRow(rs.getDate("stat_date").toLocalDate(), dims,
                    rs.getDouble("breached"), rs.getLong("total"));
        }, from, toExclusive));

        raw.put("ticket_satisfaction_avg", anomalyJdbcTemplate.query("""
                SELECT DATE(s.created_at) AS stat_date, e.region AS region, t.category AS category,
                       SUM(s.score) AS score_sum, COUNT(*) AS total
                FROM ticket_satisfaction s
                JOIN service_ticket t ON t.id = s.ticket_id
                JOIN enterprise_customer e ON e.id = t.enterprise_id
                WHERE t.status = 'CLOSED' AND s.created_at >= ? AND s.created_at < ?
                GROUP BY DATE(s.created_at), e.region, t.category
                """, (rs, rowNum) -> {
            Map<String, String> dims = dims(
                    "region", rs.getString("region"), "category", rs.getString("category"));
            return new RawRow(rs.getDate("stat_date").toLocalDate(), dims,
                    rs.getDouble("score_sum"), rs.getLong("total"));
        }, from, toExclusive));

        List<RawRow> orderCount = new ArrayList<>();
        List<RawRow> orderAmount = new ArrayList<>();
        anomalyJdbcTemplate.query("""
                SELECT DATE(o.ordered_at) AS stat_date, e.region AS region, e.industry AS industry,
                       p.product_code AS product, COUNT(*) AS cnt, COALESCE(SUM(o.total_amount), 0) AS amount
                FROM sales_order o
                JOIN enterprise_customer e ON e.id = o.enterprise_id
                LEFT JOIN product_package p ON p.id = o.product_id
                WHERE o.ordered_at >= ? AND o.ordered_at < ?
                GROUP BY DATE(o.ordered_at), e.region, e.industry, p.product_code
                """, rs -> {
            LocalDate day = rs.getDate("stat_date").toLocalDate();
            Map<String, String> dims = dims("region", rs.getString("region"),
                    "industry", rs.getString("industry"), "product", rs.getString("product"));
            long count = rs.getLong("cnt");
            orderCount.add(new RawRow(day, dims, count, count));
            orderAmount.add(new RawRow(day, dims, rs.getDouble("amount"), count));
        }, from, toExclusive);
        raw.put("sales_order_count", orderCount);
        raw.put("sales_amount_by_product", orderAmount);

        raw.put("contract_expiring_amount", anomalyJdbcTemplate.query("""
                WITH RECURSIVE dates(d) AS (
                    SELECT DATE(?) UNION ALL
                    SELECT DATE_ADD(d, INTERVAL 1 DAY) FROM dates WHERE d < DATE(?)
                )
                SELECT dates.d AS stat_date, e.region AS region, e.industry AS industry,
                       COALESCE(SUM(c.amount), 0) AS amount, COUNT(*) AS cnt
                FROM dates
                JOIN service_contract c
                  ON c.start_date <= dates.d AND dates.d < c.end_date
                 AND DATEDIFF(c.end_date, dates.d) BETWEEN 1 AND 30
                 AND c.status <> 'TERMINATED'
                JOIN enterprise_customer e ON e.id = c.enterprise_id
                GROUP BY dates.d, e.region, e.industry
                """, (rs, rowNum) -> {
            Map<String, String> dims = dims(
                    "region", rs.getString("region"), "industry", rs.getString("industry"));
            return new RawRow(rs.getDate("stat_date").toLocalDate(), dims,
                    rs.getDouble("amount"), rs.getLong("cnt"));
        }, windowStart.toString(), asOf.toString()));

        raw.put("active_contract_amount", anomalyJdbcTemplate.query("""
                WITH RECURSIVE dates(d) AS (
                    SELECT DATE(?) UNION ALL
                    SELECT DATE_ADD(d, INTERVAL 1 DAY) FROM dates WHERE d < DATE(?)
                )
                SELECT dates.d AS stat_date, e.region AS region, e.industry AS industry,
                       COALESCE(SUM(c.amount), 0) AS amount, COUNT(*) AS cnt
                FROM dates
                JOIN service_contract c
                  ON c.start_date <= dates.d AND dates.d <= c.end_date
                 AND c.status <> 'TERMINATED'
                JOIN enterprise_customer e ON e.id = c.enterprise_id
                GROUP BY dates.d, e.region, e.industry
                """, (rs, rowNum) -> {
            Map<String, String> dims = dims(
                    "region", rs.getString("region"), "industry", rs.getString("industry"));
            return new RawRow(rs.getDate("stat_date").toLocalDate(), dims,
                    rs.getDouble("amount"), rs.getLong("cnt"));
        }, windowStart.toString(), asOf.toString()));
        return raw;
    }

    private static Map<String, String> dims(String... pairs) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            String value = pairs[i + 1];
            if (value != null && !value.isBlank()) {
                map.put(pairs[i], value);
            }
        }
        return map;
    }

    private record RawRow(LocalDate day, Map<String, String> dims, double aggSum, long aggCount) {
    }

    // ------------------------------------------------------------------ 扫描与选择

    private record SourceSpec(
            String family, String metricId, String metricName,
            List<List<String>> dimsets, int[] lengths, int direction,
            int minRowsW, int minRowsB, int minSample, boolean avg
    ) {
    }

    private static final List<SourceSpec> SOURCES = List.of(
            new SourceSpec(F_FIRMWARE, "ticket_count", "服务工单数",
                    List.of(List.of("region"), List.of("region", "category"),
                            List.of("region", "priority"), List.of("category")),
                    new int[]{5, 7, 10}, 1, 4, 4, 0, false),
            new SourceSpec(F_SLA, "ticket_sla_breach_rate", "SLA超期率",
                    List.of(List.of("region"), List.of("region", "priority"),
                            List.of("region", "category"), List.of("category")),
                    new int[]{14, 21, 28}, 1, 0, 0, 8, true),
            new SourceSpec(F_SATISFACTION, "ticket_satisfaction_avg", "工单满意度均分",
                    List.of(List.of("region"), List.of("region", "category"), List.of("category")),
                    new int[]{30, 45, 60}, -1, 0, 0, 8, true),
            new SourceSpec(F_CAMPAIGN, "sales_order_count", "销售订单数",
                    List.of(List.of("region"), List.of("industry"),
                            List.of("region", "industry"), List.of("product")),
                    new int[]{14, 21, 28}, -1, 3, 3, 0, false),
            new SourceSpec(F_CAMPAIGN, "sales_amount_by_product", "产品订单金额",
                    List.of(List.of("region"), List.of("industry"),
                            List.of("region", "industry"), List.of("product")),
                    new int[]{14, 21, 28}, -1, 3, 3, 0, false),
            new SourceSpec(F_CONTRACT, "contract_expiring_amount", "到期合同金额",
                    List.of(List.of("region"), List.of("industry"), List.of("region", "industry")),
                    new int[]{7, 14, 21}, 1, 3, 3, 0, false),
            new SourceSpec(F_CONTRACT, "active_contract_amount", "有效合同金额",
                    List.of(List.of("region"), List.of("industry"), List.of("region", "industry")),
                    new int[]{7, 14, 21}, -1, 3, 3, 0, false)
    );

    private record Candidate(
            String family, String metricId, String metricName, LinkedHashMap<String, String> scope,
            int length, int startIdx, int endIdx, double observed, double baseline,
            double deviationRatio, double zscore
    ) {
    }

    private record ScanOutcome(List<Candidate> selected, int candidates) {
    }

    private ScanOutcome scan(Map<String, List<RawRow>> raw, int days) {
        Map<String, List<Candidate>> byFamily = new LinkedHashMap<>();
        int candidateCount = 0;
        for (SourceSpec spec : SOURCES) {
            List<RawRow> rows = raw.getOrDefault(spec.metricId(), List.of());
            List<Candidate> buckets = byFamily.computeIfAbsent(spec.family(), key -> new ArrayList<>());
            for (List<String> dimset : spec.dimsets()) {
                Map<String, ScopeSeries> seriesMap = buildSeries(rows, dimset, days);
                for (ScopeSeries series : seriesMap.values()) {
                    candidateCount += scanSeries(spec, series, days, buckets);
                }
            }
        }
        List<Candidate> selected = new ArrayList<>();
        for (Map.Entry<String, List<Candidate>> entry : byFamily.entrySet()) {
            List<Candidate> candidates = new ArrayList<>(entry.getValue());
            candidates.sort(Comparator
                    .comparingDouble((Candidate c) -> Math.abs(c.zscore())).reversed()
                    .thenComparing(Comparator.comparingDouble((Candidate c) -> Math.abs(c.deviationRatio())).reversed()));
            List<Candidate> chosen = new ArrayList<>();
            Map<String, Integer> scopeCount = new HashMap<>();
            for (Candidate candidate : candidates) {
                String scopeKey = candidate.metricId() + "|" + candidate.scope().entrySet().stream()
                        .sorted(Map.Entry.comparingByKey())
                        .map(e -> e.getKey() + "=" + e.getValue())
                        .collect(Collectors.joining("&"));
                if (scopeCount.getOrDefault(scopeKey, 0) >= 2) continue;
                boolean overlap = false;
                for (Candidate other : chosen) {
                    String otherKey = other.metricId() + "|" + other.scope().entrySet().stream()
                            .sorted(Map.Entry.comparingByKey())
                            .map(e -> e.getKey() + "=" + e.getValue())
                            .collect(Collectors.joining("&"));
                    if (scopeKey.equals(otherKey)
                            && !(candidate.endIdx() < other.startIdx() - 1 || candidate.startIdx() > other.endIdx() + 1)) {
                        overlap = true;
                        break;
                    }
                }
                if (overlap) continue;
                chosen.add(candidate);
                scopeCount.merge(scopeKey, 1, Integer::sum);
                if (chosen.size() >= 10) break;
            }
            selected.addAll(chosen);
        }
        return new ScanOutcome(selected, candidateCount);
    }

    private record ScopeSeries(String key, LinkedHashMap<String, String> scope, double[] sum, long[] count) {
    }

    private Map<String, ScopeSeries> buildSeries(List<RawRow> rows, List<String> dimset, int days) {
        Map<String, ScopeSeries> map = new LinkedHashMap<>();
        for (RawRow row : rows) {
            int dayIndex = (int) ChronoUnit.DAYS.between(windowStart, row.day());
            if (dayIndex < 0 || dayIndex >= days) continue;
            List<String> values = new ArrayList<>(dimset.size());
            boolean complete = true;
            for (String dim : dimset) {
                String value = row.dims().get(dim);
                if (value == null || value.isBlank()) {
                    complete = false;
                    break;
                }
                values.add(value);
            }
            if (!complete) continue;
            String key = String.join("\u0001", values);
            ScopeSeries series = map.get(key);
            if (series == null) {
                LinkedHashMap<String, String> scope = new LinkedHashMap<>();
                for (int i = 0; i < dimset.size(); i++) scope.put(dimset.get(i), values.get(i));
                series = new ScopeSeries(key, scope, new double[days], new long[days]);
                map.put(key, series);
            }
            series.sum()[dayIndex] += row.aggSum();
            series.count()[dayIndex] += row.aggCount();
        }
        return map;
    }

    private int scanSeries(SourceSpec spec, ScopeSeries series, int days, List<Candidate> out) {
        double[] sum = series.sum();
        long[] count = series.count();
        double[] prefixSum = new double[days + 1];
        long[] prefixCount = new long[days + 1];
        double[] daily = new double[days];
        for (int i = 0; i < days; i++) {
            prefixSum[i + 1] = prefixSum[i] + sum[i];
            prefixCount[i + 1] = prefixCount[i] + count[i];
            daily[i] = count[i] > 0 ? (spec.avg() ? sum[i] / count[i] : sum[i]) : Double.NaN;
        }
        int added = 0;
        for (int length : spec.lengths()) {
            // 基线窗口必须完整落在数据起点之后（baseStart >= 0），同时前 28 天也要有日值。
            for (int end = Math.max(28 + length, 2 * length - 1); end < days; end++) {
                int start = end - length + 1;
                int baseStart = start - length;
                int baseEnd = start - 1;
                double observed;
                double baseline;
                long nW;
                long nB;
                if (spec.avg()) {
                    double sumW = prefixSum[end + 1] - prefixSum[start];
                    double sumB = prefixSum[start] - prefixSum[baseStart];
                    nW = prefixCount[end + 1] - prefixCount[start];
                    nB = prefixCount[start] - prefixCount[baseStart];
                    if (nW < spec.minSample() || nB < spec.minSample() || nW <= 0 || nB <= 0) continue;
                    observed = sumW / nW;
                    baseline = sumB / nB;
                } else {
                    nW = prefixCount[end + 1] - prefixCount[start];
                    nB = prefixCount[start] - prefixCount[baseStart];
                    if (nW < spec.minRowsW() || nB < spec.minRowsB() || nW <= 0 || nB <= 0) continue;
                    observed = prefixSum[end + 1] - prefixSum[start];
                    baseline = prefixSum[start] - prefixSum[baseStart];
                }
                if (baseline <= 0 || observed <= 0) continue;
                double deviation = (observed - baseline) / baseline;
                if (spec.direction() > 0 && deviation <= 0) continue;
                if (spec.direction() < 0 && deviation >= 0) continue;

                double sumWv = 0;
                int nWv = 0;
                for (int i = start; i <= end; i++) {
                    if (!Double.isNaN(daily[i])) {
                        sumWv += daily[i];
                        nWv++;
                    }
                }
                double sumBv = 0;
                int nBv = 0;
                int baseWindowStart = Math.max(0, start - 28);
                for (int i = baseWindowStart; i < start; i++) {
                    if (!Double.isNaN(daily[i])) {
                        sumBv += daily[i];
                        nBv++;
                    }
                }
                if (nWv == 0 || nBv < 5) continue;
                double obsDay = sumWv / nWv;
                double baseDay = sumBv / nBv;
                double variance = 0;
                for (int i = baseWindowStart; i < start; i++) {
                    if (!Double.isNaN(daily[i])) {
                        double diff = daily[i] - baseDay;
                        variance += diff * diff;
                    }
                }
                double sd = nBv > 1 ? Math.sqrt(variance / nBv) : 0;
                double z;
                if (sd > 0) {
                    z = (obsDay - baseDay) / sd;
                } else {
                    z = Math.abs(obsDay - baseDay) < 1e-9 ? 0 : Math.copySign(99.0, obsDay - baseDay);
                }
                if (z * spec.direction() <= 0) continue;
                z = Math.max(-99.0, Math.min(99.0, z));

                out.add(new Candidate(spec.family(), spec.metricId(), spec.metricName(), series.scope(),
                        length, start, end, round(observed, 4), round(baseline, 4),
                        round(deviation, 4), round(z, 2)));
                added++;
            }
        }
        return added;
    }

    // ------------------------------------------------------------------ 组装冻结结果

    private List<DetectedAnomalyCase> buildCases(List<Candidate> selected, LocalDateTime detectedAt) {
        List<DetectedAnomalyCase> cases = new ArrayList<>();
        Map<String, Integer> seqByFamily = new HashMap<>();
        for (Candidate candidate : selected) {
            int seq = seqByFamily.merge(candidate.family(), 1, Integer::sum);
            String prefix = switch (candidate.family()) {
                case F_FIRMWARE -> "ONBOARD";
                case F_SLA -> "SLA";
                case F_SATISFACTION -> "SAT";
                case F_CAMPAIGN -> "CAMPAIGN";
                default -> "CONTRACT";
            };
            String caseId = String.format(Locale.ROOT, "RT-%s-%02d", prefix, seq);
            LocalDate startDate = windowStart.plusDays(candidate.startIdx());
            LocalDate endDate = windowStart.plusDays(candidate.endIdx());
            String scopeJson;
            try {
                scopeJson = objectMapper.writeValueAsString(candidate.scope());
            } catch (Exception exception) {
                throw new IllegalStateException("cannot serialize anomaly scope", exception);
            }
            cases.add(new DetectedAnomalyCase(
                    caseId,
                    candidate.family(),
                    0L,
                    candidate.metricId(),
                    candidate.metricName(),
                    detectedAt,
                    startDate.atStartOfDay(),
                    endDate.atTime(23, 59, 59),
                    scopeJson,
                    candidate.observed(),
                    candidate.baseline(),
                    candidate.deviationRatio(),
                    candidate.zscore(),
                    symptomText(candidate, startDate, endDate)));
        }
        return cases;
    }

    private String symptomText(Candidate candidate, LocalDate startDate, LocalDate endDate) {
        String scope = candidate.scope().values().stream().collect(Collectors.joining(" / "));
        if (scope.isBlank()) scope = "全平台";
        String period = startDate + "~" + endDate;
        double obs = candidate.observed();
        double base = candidate.baseline();
        double dev = candidate.deviationRatio();
        return switch (candidate.metricId()) {
            case "ticket_count" -> String.format(Locale.ROOT, "%s 工单创建量在 %s 共 %d 张，约为前一个等长窗口的 %.1f 倍。",
                    scope, period, Math.round(obs), base > 0 ? obs / base : 0);
            case "ticket_sla_breach_rate" -> String.format(Locale.ROOT,
                    "%s SLA 超期率在 %s 升至 %.2f%%，前一个等长窗口为 %.2f%%。", scope, period, obs * 100, base * 100);
            case "ticket_satisfaction_avg" -> String.format(Locale.ROOT,
                    "%s 工单满意度均分在 %s 降至 %.2f，前一个等长窗口为 %.2f。", scope, period, obs, base);
            case "sales_amount_by_product" -> String.format(Locale.ROOT,
                    "%s 产品订单金额在 %s 较前一个等长窗口下降 %.0f%%。", scope, period, Math.abs(dev) * 100);
            case "sales_order_count" -> String.format(Locale.ROOT,
                    "%s 销售订单数在 %s 较前一个等长窗口下降 %.0f%%。", scope, period, Math.abs(dev) * 100);
            case "contract_expiring_amount" -> String.format(Locale.ROOT,
                    "%s 未来 30 天内到期合同金额在 %s 较前一个等长窗口上升 %.0f%%。", scope, period, Math.abs(dev) * 100);
            case "active_contract_amount" -> String.format(Locale.ROOT,
                    "%s 有效合同金额在 %s 较前一个等长窗口下降 %.0f%%。", scope, period, Math.abs(dev) * 100);
            default -> String.format(Locale.ROOT, "%s %s 在 %s 偏离前一个等长窗口 %.0f%%。",
                    scope, candidate.metricName(), period, dev * 100);
        };
    }

    // ------------------------------------------------------------------ 原始表指纹

    /**
     * 对检测涉及的原始表做 CHECKSUM：任何一行新增/修改/删除都会改变指纹，从而触发下一周期重算。
     * 不依赖手工脚本，也不要求业务写入方额外发事件；周期轮询自带兜底。
     */
    String fingerprint() {
        String sql = "CHECKSUM TABLE service_ticket, ticket_satisfaction, sales_order, service_contract, "
                + "enterprise_customer, product_package";
        List<String> parts = anomalyJdbcTemplate.query(sql, (rs, rowNum) -> {
            String table = rs.getString(1);
            Object checksum = rs.getObject(2);
            return String.valueOf(table) + ":" + (checksum == null ? "null" : String.valueOf(checksum));
        });
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(String.join(";", parts).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (Exception exception) {
            throw new IllegalStateException("cannot compute data fingerprint", exception);
        }
    }

    private static double round(double value, int digits) {
        double factor = Math.pow(10, digits);
        double rounded = Math.round(value * factor) / factor;
        return rounded == 0.0 ? 0.0 : rounded;
    }

    // Visible for tests that want to verify window selection without a database.
    Set<String> supportedFamilies() {
        return new LinkedHashSet<>(List.of(F_FIRMWARE, F_SLA, F_SATISFACTION, F_CAMPAIGN, F_CONTRACT));
    }
}
