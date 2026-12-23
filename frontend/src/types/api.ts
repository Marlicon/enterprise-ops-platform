export interface Result<T> {
  code: number
  message: string
  requestId: string
  snapshotId: string | null
  data: T
  costMs: number
  metricVersion: number | null
  traceId?: string | null
  retryable?: boolean | null
  reason?: string | null
}

export interface PageResult<T> {
  items: T[]
  total: number
  page: number
  pageSize: number
}

export class ApiError extends Error {
  readonly code: number
  readonly requestId?: string
  readonly reason?: string
  readonly retryable: boolean

  constructor(code: number, message: string, requestId?: string, reason?: string, retryable = false) {
    super(reason || message)
    this.name = 'ApiError'
    this.code = code
    this.requestId = requestId
    this.reason = reason
    this.retryable = retryable
  }
}
