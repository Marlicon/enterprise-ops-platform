import { fetchData, request } from './client'
import { useSessionStore } from '@/stores/session'
import type { Result, PageResult } from '@/types/api'
import type {
  BusinessEntity,
  CreateEnterprisePayload,
  CreateOrderPayload,
  CreateProductPayload,
  CreateTicketPayload,
  EnterpriseCustomer,
  LoginRequest,
  LoginResponse,
  ProductPackage,
  SalesOrder,
  ServiceTicket,
} from '@/types/entities'
import type {
  AnomalyDetectionStatus,
  MetricDefinitionResponse,
  QueryAudit,
  QueryRequest,
  QueryResult,
  RuntimeAnomaly,
} from '@/types/query'

export type ResourceKey = 'enterprises' | 'products' | 'orders' | 'contracts' | 'tickets'

export interface AuditParams {
  tenantId?: string
  requestId?: string
  from?: string
  to?: string
  page?: number
  pageSize?: number
}

export const api = {
  login(payload: LoginRequest): Promise<LoginResponse> {
    return fetchData<LoginResponse>({ method: 'post', url: '/auth/login', data: payload })
  },

  health(): Promise<Record<string, unknown>> {
    return fetchData<Record<string, unknown>>({ url: '/health' })
  },

  metrics(domain?: string, status?: string): Promise<MetricDefinitionResponse[]> {
    return fetchData<MetricDefinitionResponse[]>({
      url: '/metrics',
      params: { domain: domain || undefined, status: status || undefined },
    })
  },

  // 管理员专用：列表接口不返回 sqlTemplate，编辑回显需单独取完整定义。
  metricAdmin(name: string): Promise<MetricDefinitionResponse> {
    return fetchData<MetricDefinitionResponse>({
      url: `/metrics/admin/${encodeURIComponent(name)}`,
    })
  },

  registerMetric(payload: Record<string, unknown>): Promise<MetricDefinitionResponse> {
    return fetchData<MetricDefinitionResponse>({ method: 'post', url: '/metrics', data: payload })
  },

  updateMetric(name: string, payload: Record<string, unknown>): Promise<MetricDefinitionResponse> {
    return fetchData<MetricDefinitionResponse>({
      method: 'put', url: `/metrics/${encodeURIComponent(name)}`, data: payload,
    })
  },

  runQuery(payload: QueryRequest): Promise<Result<QueryResult>> {
    return request<QueryResult>({ method: 'post', url: '/queries', data: payload })
  },

  audits(params: AuditParams): Promise<PageResult<QueryAudit>> {
    return fetchData<PageResult<QueryAudit>>({ url: '/audits', params })
  },

  /** 运行异常只读明细；后端按当前会话角色做数据范围过滤（OPS 全量 / 经理名下 / 企业本企业）。 */
  runtimeAnomalies(): Promise<RuntimeAnomaly[]> {
    return fetchData<RuntimeAnomaly[]>({ url: '/agent/runtime-anomalies' })
  },

  /** 运行异常自动检测状态（仅 OPS）：周期、最近检测/检查时间、最近失败原因。 */
  runtimeAnomaliesStatus(): Promise<AnomalyDetectionStatus> {
    return fetchData<AnomalyDetectionStatus>({ url: '/agent/runtime-anomalies/status' })
  },

  /** OPS 立即触发一次运行异常检测（不依赖 20 秒自动周期）；返回最新状态。 */
  triggerAnomalyDetection(): Promise<AnomalyDetectionStatus> {
    return fetchData<AnomalyDetectionStatus>({ method: 'post', url: '/agent/runtime-anomalies/refresh' })
  },

  list(resource: ResourceKey, params: Record<string, unknown>): Promise<PageResult<BusinessEntity>> {
    const session = useSessionStore()
    return fetchData<PageResult<BusinessEntity>>({
      url: `/${resource}`,
      params: session.scopedParams(params),
    })
  },

  detail(resource: ResourceKey, id: number): Promise<BusinessEntity> {
    const session = useSessionStore()
    return fetchData<BusinessEntity>({
      url: `/${resource}/${id}`,
      params: session.scopedParams({}),
    })
  },

  approveOrder(id: number): Promise<SalesOrder> {
    return fetchData<SalesOrder>({ method: 'post', url: `/orders/${id}/approve` })
  },

  rejectOrder(id: number): Promise<SalesOrder> {
    return fetchData<SalesOrder>({ method: 'post', url: `/orders/${id}/reject` })
  },

  transitionTicket(id: number, targetStatus: string): Promise<ServiceTicket> {
    return fetchData<ServiceTicket>({
      method: 'post',
      url: `/tickets/${id}/transition`,
      params: { targetStatus },
    })
  },

  submitSatisfaction(id: number, score: number, comment?: string): Promise<void> {
    return fetchData<void>({
      method: 'post',
      url: `/tickets/${id}/satisfaction`,
      params: { score, comment: comment || undefined },
    })
  },

  createEnterprise(payload: CreateEnterprisePayload): Promise<EnterpriseCustomer> {
    return fetchData<EnterpriseCustomer>({ method: 'post', url: '/enterprises', data: payload })
  },

  createProduct(payload: CreateProductPayload): Promise<ProductPackage> {
    return fetchData<ProductPackage>({ method: 'post', url: '/products', data: payload })
  },

  createOrder(payload: CreateOrderPayload): Promise<SalesOrder> {
    const session = useSessionStore()
    return fetchData<SalesOrder>({
      method: 'post',
      url: '/orders',
      data: { ...payload, ...session.scopedParams({}) },
    })
  },

  createTicket(payload: CreateTicketPayload): Promise<ServiceTicket> {
    const session = useSessionStore()
    return fetchData<ServiceTicket>({
      method: 'post',
      url: '/tickets',
      data: { ...payload, ...session.scopedParams({}) },
    })
  },

  enrichedAudits(params: AuditParams): Promise<PageResult<QueryAudit>> {
    const session = useSessionStore()
    return fetchData<PageResult<QueryAudit>>({
      url: '/audit-views/enriched',
      params: { ...params, ...session.scopedParams({}) },
    })
  },

}
