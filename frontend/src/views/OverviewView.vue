<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '@/api/modules'
import { ApiError } from '@/types/api'
import { DATA_AS_OF, formatMoney, shiftDate } from '@/config/data'
import TrendChart from '@/components/TrendChart.vue'
import BarList from '@/components/BarList.vue'
import StatusTag from '@/components/StatusTag.vue'
import type { QueryAudit, RuntimeAnomaly } from '@/types/query'

const router = useRouter()
const loading = ref(false)
const loaded = ref(false)
const errorText = ref('')

const windowEnd = DATA_AS_OF
const windowStart = shiftDate(DATA_AS_OF, -29)
const prevWindowEnd = shiftDate(windowStart, -1)
const prevWindowStart = shiftDate(windowStart, -30)

const state = reactive({
  orders30: 0,
  ordersPrev: 0,
  tickets30: 0,
  ticketsPrev: 0,
  active10: 0,
  activePrev10: 0,
  backlog: 0,
  backlogPrev: 0,
  trend: [] as { label: string; value: number }[],
  region: [] as { label: string; value: number }[],
  industry: [] as { label: string; value: number }[],
  pendingOrders: 0,
  openTickets: 0,
  inProgressTickets: 0,
  activeContracts: 0,
  anomalies: [] as RuntimeAnomaly[],
  audits: [] as QueryAudit[],
})
const distributionMode = ref<'region' | 'industry'>('region')

interface KpiCard {
  label: string
  value: string
  unit: string
  note: string
  delta: string
  direction: 'up' | 'down' | 'flat'
}

let ridSeq = 0
function rid(prefix: string): string {
  ridSeq += 1
  return `ov-${prefix}-${Date.now().toString(36)}-${ridSeq}`.slice(0, 60)
}

async function queryRows(metricId: string, groupBy: string[], start: string, end: string,
  filters: { field: string; op: string; value: string }[] = []): Promise<Record<string, unknown>[]> {
  const response = await api.runQuery({
    requestId: rid(metricId.slice(0, 12)),
    metricId,
    groupBy,
    filters,
    timeRange: { start, end },
    limit: 100,
  })
  return response.data.rows
}

function totalOf(rows: Record<string, unknown>[]): number {
  return rows.length ? Number(rows[0].total ?? 0) : 0
}

function compare(current: number, previous: number): { text: string; direction: 'up' | 'down' | 'flat' } {
  if (!previous) return { text: '无可比数据', direction: 'flat' }
  const pct = ((current - previous) / previous) * 100
  if (Math.abs(pct) < 0.05) return { text: '持平', direction: 'flat' }
  return {
    text: `${pct > 0 ? '+' : '−'}${Math.abs(pct).toFixed(1)}%`,
    direction: pct > 0 ? 'up' : 'down',
  }
}

const kpis = computed<KpiCard[]>(() => {
  const orderDelta = compare(state.orders30, state.ordersPrev)
  const ticketDelta = compare(state.tickets30, state.ticketsPrev)
  const activeDelta = compare(state.active10, state.activePrev10)
  const backlogDelta = compare(state.backlog, state.backlogPrev)
  const money = formatMoney(state.active10)
  return [
    {
      label: '销售订单',
      value: String(Math.round(state.orders30)),
      unit: '笔',
      note: '近 30 天',
      delta: `较前 30 天 ${orderDelta.text}`,
      direction: orderDelta.direction,
    },
    {
      label: '活跃合同金额',
      value: money.value,
      unit: money.unit,
      note: '近 10 天合计',
      delta: `较前 10 天 ${activeDelta.text}`,
      direction: activeDelta.direction,
    },
    {
      label: '服务工单',
      value: String(Math.round(state.tickets30)),
      unit: '单',
      note: '近 30 天',
      delta: `较前 30 天 ${ticketDelta.text}`,
      direction: ticketDelta.direction,
    },
    {
      label: '工单积压',
      value: String(Math.round(state.backlog)),
      unit: '单',
      note: `${DATA_AS_OF} 当日`,
      delta: `较 7 天前 ${backlogDelta.text}`,
      direction: backlogDelta.direction,
    },
  ]
})

const trendSummary = computed(() => {
  const values = state.trend.map((item) => item.value)
  if (!values.length) return null
  const total = values.reduce((sum, value) => sum + value, 0)
  const max = Math.max(...values)
  const peak = state.trend.find((item) => item.value === max)
  return {
    total,
    average: (total / values.length).toFixed(1),
    peak: max,
    peakDate: peak ? peak.label.slice(5) : '',
  }
})

const distribution = computed(() => distributionMode.value === 'region' ? state.region : state.industry)

const latestAnomalies = computed(() => {
  const sorted = [...state.anomalies]
    .sort((a, b) => String(b.detected_at).localeCompare(String(a.detected_at))
      || Math.abs(Number(b.deviation_ratio)) - Math.abs(Number(a.deviation_ratio)))
  // 总览只放 3 条摘要：优先每个指标取 1 条，避免全是同一个指标的极端值。
  const picked: RuntimeAnomaly[] = []
  const seenMetrics = new Set<string>()
  for (const item of sorted) {
    if (seenMetrics.has(item.metric_id)) continue
    picked.push(item)
    seenMetrics.add(item.metric_id)
    if (picked.length >= 3) break
  }
  if (picked.length < 3) {
    for (const item of sorted) {
      if (!picked.includes(item)) picked.push(item)
      if (picked.length >= 3) break
    }
  }
  return picked
})

const SCOPE_LABELS: Record<string, string> = {
  region: '区域',
  industry: '行业',
  category: '类别',
  product: '产品',
  priority: '优先级',
  assignee_id: '处理人',
  enterprise_id: '企业',
  campaign_id: '活动',
}

function scopeText(scope: Record<string, unknown> | null | undefined): string {
  if (!scope) return '全局'
  const pairs = Object.entries(scope)
    .filter(([, value]) => value !== null && value !== undefined && String(value) !== '')
    .map(([key, value]) => `${SCOPE_LABELS[key] ?? key} ${value}`)
  return pairs.length ? pairs.join(' · ') : '全局'
}

function shortId(id: string | null | undefined): string {
  if (!id) return '—'
  return id.length > 16 ? `${id.slice(0, 8)}…${id.slice(-4)}` : id
}

function shortTime(value: string | null | undefined): string {
  if (!value) return ''
  return value.replace('T', ' ').slice(5, 16)
}

function anomalyDate(value: string): string {
  return String(value || '').slice(0, 10)
}

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    const [orders30Rows, ordersPrevRows, tickets30Rows, ticketsPrevRows,
      activeRows, activePrevRows, backlogRows, backlogPrevRows,
      trendRows, regionRows, industryRows] = await Promise.all([
      queryRows('sales_order_count', [], windowStart, windowEnd),
      queryRows('sales_order_count', [], prevWindowStart, prevWindowEnd),
      queryRows('ticket_count', [], windowStart, windowEnd),
      queryRows('ticket_count', [], prevWindowStart, prevWindowEnd),
      queryRows('active_contract_amount', [], shiftDate(DATA_AS_OF, -9), DATA_AS_OF),
      queryRows('active_contract_amount', [], shiftDate(DATA_AS_OF, -19), shiftDate(DATA_AS_OF, -10)),
      queryRows('ticket_backlog_count', [], '2025-07-01', DATA_AS_OF,
        [{ field: 'stat_date', op: 'EQ', value: DATA_AS_OF }]),
      queryRows('ticket_backlog_count', [], '2025-07-01', DATA_AS_OF,
        [{ field: 'stat_date', op: 'EQ', value: shiftDate(DATA_AS_OF, -7) }]),
      queryRows('sales_order_count', ['stat_date'], windowStart, windowEnd),
      queryRows('sales_order_count', ['region'], windowStart, windowEnd),
      queryRows('sales_order_count', ['industry'], windowStart, windowEnd),
    ])

    state.orders30 = totalOf(orders30Rows)
    state.ordersPrev = totalOf(ordersPrevRows)
    state.tickets30 = totalOf(tickets30Rows)
    state.ticketsPrev = totalOf(ticketsPrevRows)
    state.active10 = totalOf(activeRows)
    state.activePrev10 = totalOf(activePrevRows)
    state.backlog = totalOf(backlogRows)
    state.backlogPrev = totalOf(backlogPrevRows)

    const trendMap = new Map(trendRows.map((row) => [String(row.stat_date), Number(row.total ?? 0)]))
    const trend: { label: string; value: number }[] = []
    for (let i = 0; i < 30; i += 1) {
      const date = shiftDate(windowStart, i)
      trend.push({ label: date, value: trendMap.get(date) ?? 0 })
    }
    state.trend = trend
    state.region = regionRows
      .map((row) => ({ label: String(row.region ?? '未分类'), value: Number(row.total ?? 0) }))
      .sort((a, b) => b.value - a.value)
    state.industry = industryRows
      .map((row) => ({ label: String(row.industry ?? '未分类'), value: Number(row.total ?? 0) }))
      .sort((a, b) => b.value - a.value)
    loaded.value = true
  } catch (caught) {
    errorText.value = caught instanceof ApiError ? caught.message : (caught instanceof Error ? caught.message : '汇总数据加载失败')
  } finally {
    loading.value = false
  }

  // 待办、异常和最近查询互不阻塞；失败只影响对应小块。
  const tasks = await Promise.allSettled([
    api.list('orders', { status: 'PENDING_APPROVAL', page: 1, pageSize: 1 }),
    api.list('tickets', { status: 'OPEN', page: 1, pageSize: 1 }),
    api.list('tickets', { status: 'IN_PROGRESS', page: 1, pageSize: 1 }),
    api.list('contracts', { status: 'ACTIVE', page: 1, pageSize: 1 }),
    api.runtimeAnomalies(),
    api.audits({ page: 1, pageSize: 5 }),
  ])
  const valueAt = <T,>(index: number): T | null =>
    tasks[index]?.status === 'fulfilled' ? (tasks[index] as PromiseFulfilledResult<T>).value : null
  const ordersPage = valueAt<{ total: number }>(0)
  const openPage = valueAt<{ total: number }>(1)
  const progressPage = valueAt<{ total: number }>(2)
  const contractPage = valueAt<{ total: number }>(3)
  if (ordersPage) state.pendingOrders = ordersPage.total
  if (openPage) state.openTickets = openPage.total
  if (progressPage) state.inProgressTickets = progressPage.total
  if (contractPage) state.activeContracts = contractPage.total
  const anomalies = valueAt<RuntimeAnomaly[]>(4)
  if (anomalies) state.anomalies = anomalies
  const audits = valueAt<{ items: QueryAudit[] }>(5)
  if (audits) state.audits = audits.items
}

onMounted(load)
</script>

<template>
  <div
    class="page overview"
    v-loading="loading"
    element-loading-background="rgba(242, 238, 228, 0.72)"
  >
    <div class="page-head">
      <div>
        <span class="kicker">平台运营 · {{ DATA_AS_OF }}</span>
        <h1 class="page-title">运营总览</h1>
        <p class="page-desc">订单、合同与工单的近期走势，以及需要处理的事项。</p>
      </div>
      <div class="head-actions">
        <el-button @click="load">刷新</el-button>
        <el-button type="primary" @click="router.push('/query')">打开指标分析 →</el-button>
      </div>
    </div>

    <div v-if="errorText" class="card error-card">
      <h2 class="card-title">总览数据没有加载出来</h2>
      <p>{{ errorText }}</p>
      <el-button type="primary" @click="load">重新加载</el-button>
    </div>

    <template v-else>
      <section class="kpi-board" aria-label="关键指标">
        <div v-for="(item, index) in kpis" :key="item.label" class="kpi-cell">
          <div class="kpi-head">
            <span class="kpi-name">{{ item.label }}</span>
            <span class="kpi-note">{{ item.note }}</span>
          </div>
          <div class="kpi-number">
            <span class="kpi-val">{{ item.value }}</span>
            <span class="kpi-unit">{{ item.unit }}</span>
          </div>
          <div class="kpi-foot">
            <span class="delta" :class="item.direction">{{ item.delta }}</span>
            <span class="kpi-index">{{ ['01', '02', '03', '04'][index] }}</span>
          </div>
        </div>
      </section>

      <div class="overview-grid">
        <section class="card chart-card">
          <div class="section-head">
            <div>
              <h2 class="card-title">销售订单走势</h2>
              <div class="card-sub">按业务日期 · {{ windowStart }} 至 {{ windowEnd }}</div>
            </div>
            <div v-if="trendSummary" class="chart-stats">
              <span>合计 <b>{{ trendSummary.total }}</b> 笔</span>
              <span>日均 <b>{{ trendSummary.average }}</b> 笔</span>
              <span>峰值 <b>{{ trendSummary.peak }}</b> 笔（{{ trendSummary.peakDate }}）</span>
            </div>
          </div>
          <TrendChart :points="state.trend" unit="笔" />
        </section>

        <section class="card mix-card">
          <div class="section-head">
            <div>
              <h2 class="card-title">业务构成</h2>
              <div class="card-sub">近 30 天销售订单数 · 按{{ distributionMode === 'region' ? '区域' : '行业' }}</div>
            </div>
            <div class="switch" role="tablist" aria-label="业务构成维度">
              <button type="button" :class="{ on: distributionMode === 'region' }" role="tab" @click="distributionMode = 'region'">区域</button>
              <button type="button" :class="{ on: distributionMode === 'industry' }" role="tab" @click="distributionMode = 'industry'">行业</button>
            </div>
          </div>
          <BarList :items="distribution" unit="笔" />
          <p class="mix-foot">合计 {{ state.orders30 }} 笔</p>
        </section>
      </div>

      <div class="overview-lower">
        <section class="card todo-card">
          <div class="section-head">
            <h2 class="card-title">待办</h2>
            <span class="card-sub">截至 {{ DATA_AS_OF }}</span>
          </div>
          <div class="todo-list">
            <button type="button" class="todo-row" @click="router.push('/entities/orders')">
              <span class="todo-num">{{ state.pendingOrders }}</span>
              <span class="todo-body">
                <strong>待审批销售订单</strong>
                <small>审批通过后自动生成服务合同</small>
              </span>
              <span class="todo-go">去处理 →</span>
            </button>
            <button type="button" class="todo-row" @click="router.push('/entities/tickets')">
              <span class="todo-num">{{ state.openTickets }}</span>
              <span class="todo-body">
                <strong>待受理工单</strong>
                <small>客服尚未接单的报障</small>
              </span>
              <span class="todo-go">去处理 →</span>
            </button>
            <button type="button" class="todo-row" @click="router.push('/entities/tickets')">
              <span class="todo-num">{{ state.inProgressTickets }}</span>
              <span class="todo-body">
                <strong>处理中工单</strong>
                <small>已受理、尚未解决</small>
              </span>
              <span class="todo-go">去查看 →</span>
            </button>
            <button type="button" class="todo-row" @click="router.push('/entities/contracts')">
              <span class="todo-num">{{ state.activeContracts }}</span>
              <span class="todo-body">
                <strong>生效中服务合同</strong>
                <small>合同主数据当前状态为 ACTIVE</small>
              </span>
              <span class="todo-go">去查看 →</span>
            </button>
          </div>
        </section>

        <section class="card anomaly-card">
          <div class="section-head">
            <div>
              <h2 class="card-title">运行异常</h2>
              <div class="card-sub">自动检测 · 共 {{ state.anomalies.length }} 条</div>
            </div>
            <button type="button" class="text-link" @click="router.push('/anomalies')">全部异常 →</button>
          </div>
          <div v-if="latestAnomalies.length" class="anomaly-list">
            <article v-for="item in latestAnomalies" :key="item.case_id" class="anomaly-item">
              <div class="anomaly-line">
                <span class="anomaly-metric">{{ item.metric_name }}</span>
                <span class="anomaly-date mono">{{ anomalyDate(item.detected_at) }}</span>
              </div>
              <div class="anomaly-meta">
                <span>{{ scopeText(item.scope) }}</span>
                <span>偏离 {{ item.deviation_ratio > 0 ? '+' : '' }}{{ (item.deviation_ratio * 100).toFixed(0) }}%</span>
              </div>
            </article>
          </div>
          <p v-else class="empty-line">当前没有运行异常记录。</p>
        </section>

        <section class="card audit-card">
          <div class="section-head">
            <div>
              <h2 class="card-title">最近查询</h2>
              <div class="card-sub">最近 5 条查询审计</div>
            </div>
            <button type="button" class="text-link" @click="router.push('/audits')">审计中心 →</button>
          </div>
          <div v-if="state.audits.length" class="audit-list">
            <div v-for="audit in state.audits" :key="audit.requestId" class="audit-row">
              <StatusTag :value="audit.verdict" />
              <div class="audit-main">
                <span class="audit-metric">{{ audit.metricId != null ? `指标 #${audit.metricId}` : '指标查询' }}</span>
                <span class="audit-id mono" :title="audit.requestId">{{ shortId(audit.requestId) }}</span>
              </div>
              <span class="audit-time mono">{{ shortTime(audit.createdAt) }}</span>
            </div>
          </div>
          <p v-else class="empty-line">还没有查询记录。去“指标分析”跑一条就会出现在这里。</p>
        </section>
      </div>

      <p class="overview-foot">
        数据截至 {{ DATA_AS_OF }}；近 30 天与环比均以此为基准。
      </p>
    </template>
  </div>
</template>

<style scoped>
.overview {
  min-height: 70vh;
}

.head-actions {
  display: flex;
  gap: 10px;
  flex: none;
}

/* KPI —— 一份纸面表格，而不是四张悬浮卡片 */
.kpi-board {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  border: 1px solid var(--ops-border);
  border-radius: var(--ops-radius);
  background: var(--ops-card);
  overflow: hidden;
}

.kpi-cell {
  position: relative;
  padding: 18px 22px 15px;
  border-left: 1px solid var(--ops-border-soft);
}

.kpi-cell:first-child {
  border-left: 0;
}

.kpi-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
}

.kpi-name {
  color: var(--ops-text);
  font-size: 13px;
  font-weight: 500;
  letter-spacing: 0.02em;
}

.kpi-note {
  color: var(--ops-text-faint);
  font-size: 11px;
  white-space: nowrap;
}

.kpi-number {
  display: flex;
  align-items: baseline;
  gap: 6px;
  margin: 10px 0 9px;
}

.kpi-val {
  font-family: var(--ops-font-serif);
  font-size: 34px;
  font-weight: 600;
  line-height: 1.1;
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.01em;
}

.kpi-unit {
  color: var(--ops-text-soft);
  font-size: 12px;
}

.kpi-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.delta {
  font-size: 11.5px;
  color: var(--ops-text-soft);
  font-variant-numeric: tabular-nums;
}

.delta.up { color: var(--ops-success); }
.delta.down { color: var(--ops-copper); }

.kpi-index {
  color: #c8c0ae;
  font-family: var(--ops-font-mono);
  font-size: 10px;
}

/* 中段图表 */
.overview-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.7fr) minmax(300px, 1fr);
  gap: 16px;
  margin-top: 16px;
}

.overview-grid .card + .card {
  margin-top: 0;
}

.chart-card,
.mix-card {
  display: flex;
  flex-direction: column;
  min-height: 0;
}

.chart-stats {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 4px 14px;
  color: var(--ops-text-soft);
  font-size: 11.5px;
  white-space: nowrap;
}

.chart-stats b {
  color: var(--ops-text);
  font-weight: 500;
  font-variant-numeric: tabular-nums;
}

.switch {
  display: inline-flex;
  flex: none;
  padding: 2px;
  border: 1px solid var(--ops-border);
  border-radius: 4px;
  background: #f7f3ea;
}

.switch button {
  padding: 3px 11px;
  border: 0;
  border-radius: 3px;
  background: transparent;
  color: var(--ops-text-soft);
  font-family: inherit;
  font-size: 12px;
  cursor: pointer;
}

.switch button.on {
  background: var(--ops-card-raised);
  color: var(--ops-text);
  font-weight: 500;
  box-shadow: 0 0 0 1px var(--ops-border);
}

.mix-foot {
  margin: auto 0 0;
  padding-top: 14px;
  color: var(--ops-text-faint);
  font-size: 11.5px;
  line-height: 1.6;
}

/* 下段：待办 / 异常 / 最近查询 */
.overview-lower {
  display: grid;
  grid-template-columns: minmax(0, 1.16fr) minmax(0, 1fr) minmax(0, 1fr);
  gap: 16px;
  margin-top: 16px;
}

.overview-lower .card + .card {
  margin-top: 0;
}

.todo-card,
.anomaly-card,
.audit-card {
  min-height: 258px;
}

.todo-list {
  display: grid;
  gap: 2px;
}

.todo-row {
  display: grid;
  grid-template-columns: 62px minmax(0, 1fr) auto;
  align-items: center;
  gap: 12px;
  width: 100%;
  padding: 9px 0;
  border: 0;
  border-bottom: 1px solid var(--ops-border-soft);
  background: transparent;
  color: var(--ops-text);
  font-family: inherit;
  text-align: left;
  cursor: pointer;
}

.todo-row:last-child {
  border-bottom: 0;
}

.todo-row:hover .todo-go {
  color: var(--ops-accent);
}

.todo-row:hover .todo-num {
  color: var(--ops-copper);
}

.todo-num {
  font-family: var(--ops-font-serif);
  font-size: 25px;
  font-weight: 600;
  line-height: 1;
  font-variant-numeric: tabular-nums;
  text-align: right;
}

.todo-body {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.todo-body strong {
  font-size: 13px;
  font-weight: 500;
}

.todo-body small {
  overflow: hidden;
  color: var(--ops-text-faint);
  font-size: 11.5px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.todo-go {
  color: var(--ops-text-faint);
  font-size: 11.5px;
  white-space: nowrap;
}

.text-link {
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--ops-text-soft);
  font-family: inherit;
  font-size: 12px;
  cursor: pointer;
  white-space: nowrap;
}

.text-link:hover {
  color: var(--ops-accent);
}

.anomaly-list {
  display: grid;
  gap: 0;
}

.anomaly-item {
  padding: 9px 0;
  border-bottom: 1px solid var(--ops-border-soft);
}

.anomaly-item:last-child {
  border-bottom: 0;
}

.anomaly-line {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 10px;
}

.anomaly-metric {
  font-size: 13.5px;
  font-weight: 500;
}

.anomaly-date {
  color: var(--ops-text-faint);
  font-size: 11.5px;
}

.anomaly-meta {
  display: flex;
  justify-content: space-between;
  gap: 10px;
  margin-top: 5px;
  color: var(--ops-text-faint);
  font-size: 12px;
}

.audit-list {
  display: grid;
  gap: 0;
}

.audit-row {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 9px 0;
  border-bottom: 1px solid var(--ops-border-soft);
}

.audit-row:last-child {
  border-bottom: 0;
}

.audit-main {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: 1px;
  min-width: 0;
}

.audit-metric {
  font-size: 12.5px;
}

.audit-id {
  overflow: hidden;
  color: var(--ops-text-faint);
  font-size: 10.5px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.audit-time {
  color: var(--ops-text-faint);
  font-size: 10.5px;
  white-space: nowrap;
}

.empty-line {
  margin: 22px 0;
  color: var(--ops-text-soft);
  font-size: 12.5px;
  line-height: 1.7;
}

.overview-foot {
  margin: 18px 0 0;
  color: var(--ops-text-faint);
  font-size: 11.5px;
  line-height: 1.7;
}

@media (max-width: 1180px) {
  .overview-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .overview-lower {
    grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  }

  .todo-card {
    grid-column: 1 / -1;
  }
}

@media (max-width: 900px) {
  .kpi-board {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .kpi-cell:nth-child(odd) {
    border-left: 0;
  }

  .kpi-cell:nth-child(n + 3) {
    border-top: 1px solid var(--ops-border-soft);
  }

  .overview-lower {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
