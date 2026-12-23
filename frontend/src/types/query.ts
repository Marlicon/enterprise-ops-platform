export interface MetricDefinitionResponse {
  id: number
  domain: string
  metricName: string
  businessDefinition: string
  grain: string
  timeDimension: string
  sqlTemplate: string
  allowedDimensions: string
  allowedFilters: string
  owner: string
  version: number
  status: string
}

export interface QueryFilter {
  field: string
  op: string
  value: string
}

export interface TimeRange {
  start: string
  end: string
}

export interface QueryRequest {
  requestId?: string
  metricId: string
  groupBy: string[]
  filters: QueryFilter[]
  timeRange: TimeRange
  limit: number
  candidateSql?: string
}

export interface QueryResult {
  requestId: string
  snapshotId: string
  metricVersion: number
  rows: Array<Record<string, unknown>>
  costMs: number
  equivalenceVerified: boolean
}

export interface QueryAudit {
  requestId: string
  tenantId: string
  caller: string
  metricId: number | null
  sqlExecuted: string
  candidateSql: string
  verdict: string
  blockedReason: string | null
  scanRows: number
  costMs: number
  snapshotId: string | null
  createdAt: string
}

/** /api/v1/agent/runtime-anomalies 的只读明细（字段名与后端一致，为 snake_case）。 */
export interface RuntimeAnomaly {
  case_id: string
  detected_at: string
  window_start: string
  window_end: string
  metric_id: string
  metric_name: string
  scope: Record<string, unknown>
  observed_value: number
  baseline_value: number
  deviation_ratio: number
  zscore: number
  symptom_text: string
}

/** 运行异常自动检测状态（GET /api/v1/agent/runtime-anomalies/status，仅 OPS）。 */
export interface AnomalyDetectionStatus {
  enabled: boolean
  intervalSeconds: number
  windowStart: string
  windowEnd: string
  lastStatus: 'NEVER' | 'SUCCESS' | 'FAILED' | string
  latestRunId: string | null
  lastCheckedAt: string | null
  lastStartedAt: string | null
  lastFinishedAt: string | null
  casesCount: number | null
  candidatesCount: number | null
  lastError: string | null
}
