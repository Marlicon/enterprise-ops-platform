<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { api } from '@/api/modules'
import { ApiError } from '@/types/api'
import type { AnomalyDetectionStatus, RuntimeAnomaly } from '@/types/query'

const loading = ref(false)
const errorText = ref('')
const actionError = ref('')
const rows = ref<RuntimeAnomaly[]>([])
const status = ref<AnomalyDetectionStatus | null>(null)
const detecting = ref(false)

const keyword = ref('')
const metricFilter = ref('all')
const directionFilter = ref<'all' | 'high' | 'low'>('all')
const sortMode = ref<'deviation' | 'recent'>('deviation')
const visibleCount = ref(12)

const METRIC_LABELS: Record<string, string> = {
  sales_order_count: '销售订单数',
  sales_amount_by_product: '产品订单金额',
  ticket_count: '服务工单数',
  active_contract_amount: '有效合同金额',
  ticket_backlog_count: '工单积压数',
  ticket_sla_breach_rate: 'SLA超期率',
  ticket_satisfaction_avg: '工单满意度均分',
  contract_expiring_amount: '到期合同金额',
  renewal_rate: '续约率',
  satisfaction_avg: '平均满意度',
  revenue_achievement: '收入达成率',
  churn_risk_count: '流失风险客户数',
  campaign_conversion_rate: '活动转化率',
}

const SCOPE_LABELS: Record<string, string> = {
  region: '区域',
  industry: '行业',
  category: '类别',
  product: '产品',
  priority: '优先级',
  assignee_id: '处理人',
  enterprise_id: '企业',
  campaign_id: '活动',
  customer_type: '客户类型',
}

interface AnomalyMeta extends RuntimeAnomaly {
  ratioClass: 'high' | 'low' | 'flat'
  metricLabel: string
}

const items = computed<AnomalyMeta[]>(() => rows.value.map((row) => {
  const ratio = Number(row.deviation_ratio ?? 0)
  return {
    ...row,
    ratioClass: ratio > 0.0001 ? 'high' : (ratio < -0.0001 ? 'low' : 'flat'),
    // 以冻结数据里的 metric_name 为准；本地映射只作兜底。
    metricLabel: row.metric_name || METRIC_LABELS[row.metric_id] || row.metric_id,
  }
}))

const metricOptions = computed(() => {
  const seen = new Map<string, string>()
  for (const item of items.value) seen.set(item.metric_id, item.metricLabel)
  return [...seen.entries()].map(([value, label]) => ({ value, label }))
})

const filtered = computed(() => {
  const q = keyword.value.trim().toLowerCase()
  return items.value
    .filter((item) => metricFilter.value === 'all' || item.metric_id === metricFilter.value)
    .filter((item) => directionFilter.value === 'all' || item.ratioClass === directionFilter.value)
    .filter((item) => {
      if (!q) return true
      return [item.case_id, item.metric_name, item.metric_id, item.symptom_text, item.scope && JSON.stringify(item.scope)]
        .filter(Boolean)
        .some((text) => String(text).toLowerCase().includes(q))
    })
    .sort((a, b) => sortMode.value === 'recent'
      ? (String(b.window_end).localeCompare(String(a.window_end)) || Math.abs(b.deviation_ratio) - Math.abs(a.deviation_ratio))
      : Math.abs(b.deviation_ratio) - Math.abs(a.deviation_ratio))
})

const visible = computed(() => filtered.value.slice(0, visibleCount.value))
const summary = computed(() => {
  const high = items.value.filter((item) => item.ratioClass === 'high').length
  const low = items.value.filter((item) => item.ratioClass === 'low').length
  return { total: items.value.length, high, low }
})

const statusLine = computed(() => {
  const current = status.value
  if (!current) return ''
  if (!current.enabled) return '自动检测未开启'
  if (current.lastStatus === 'NEVER') return `每 ${current.intervalSeconds} 秒自动检测 · 等待首次检测`
  if (current.lastStatus === 'FAILED') {
    return `自动检测失败${current.lastFinishedAt ? ` · 上次成功 ${shortMoment(current.lastFinishedAt)}` : ''}`
  }
  return `每 ${current.intervalSeconds} 秒自动检测 · 最近 ${shortMoment(current.lastFinishedAt)}`
})
const statusBad = computed(() => !!status.value && (!status.value.enabled
  || status.value.lastStatus === 'FAILED' || status.value.lastStatus === 'NEVER'))
const statusError = computed(() => status.value?.lastStatus === 'FAILED' ? (status.value.lastError ?? '') : '')

watch([keyword, metricFilter, directionFilter, sortMode], () => {
  visibleCount.value = 12
})

function scopeLabel(scope: Record<string, unknown> | null | undefined): string {
  if (!scope) return '全局'
  const pairs = Object.entries(scope)
    .filter(([, value]) => value !== null && value !== undefined && String(value) !== '')
    .map(([key, value]) => `${SCOPE_LABELS[key] ?? key} ${value}`)
  return pairs.length ? pairs.join(' · ') : '全局'
}

function formatNumber(value: number | null | undefined): string {
  if (value === null || value === undefined) return '—'
  const num = Number(value)
  // 观测/基线是通用数值列：合同金额这类大数用“亿/万”缩写，避免把右侧的偏离、z-score 挤出去。
  if (Math.abs(num) >= 1e8) return `${(num / 1e8).toFixed(2)} 亿`
  if (Math.abs(num) >= 1e4) return `${(num / 1e4).toFixed(1)} 万`
  return num.toLocaleString('zh-CN', { maximumFractionDigits: 2 })
}

function fullNumber(value: number | null | undefined): string {
  if (value === null || value === undefined) return ''
  return Number(value).toLocaleString('zh-CN', { maximumFractionDigits: 2 })
}

function formatRatio(ratio: number | null | undefined): string {
  if (ratio === null || ratio === undefined) return '—'
  const pct = Number(ratio) * 100
  if (Math.abs(pct) < 0.05) return '0%'
  return `${pct > 0 ? '+' : '−'}${Math.abs(pct).toFixed(0)}%`
}

function shortDate(value: string | null | undefined): string {
  return String(value ?? '').slice(0, 10)
}

function shortDateTime(value: string | null | undefined): string {
  const text = String(value ?? '')
  return text ? text.replace('T', ' ').slice(0, 16) : '—'
}

function shortMoment(value: string | null | undefined): string {
  const text = String(value ?? '')
  return text ? text.replace('T', ' ').slice(5, 19) : '—'
}

function reset(): void {
  keyword.value = ''
  metricFilter.value = 'all'
  directionFilter.value = 'all'
  sortMode.value = 'deviation'
}

async function loadStatus(): Promise<void> {
  try {
    status.value = await api.runtimeAnomaliesStatus()
  } catch {
    // 状态只是辅助信息；拿不到时页面仍展示已加载的异常列表。
  }
}

async function load(): Promise<void> {
  loading.value = true
  errorText.value = ''
  try {
    rows.value = await api.runtimeAnomalies()
  } catch (caught) {
    errorText.value = caught instanceof ApiError
      ? caught.message
      : (caught instanceof Error ? caught.message : '异常列表加载失败')
  } finally {
    loading.value = false
  }
  await loadStatus()
}

/** OPS 点“立即检测”：不依赖 20 秒周期，强制重算一次并刷新列表。 */
async function detectNow(): Promise<void> {
  if (detecting.value) return
  detecting.value = true
  actionError.value = ''
  try {
    const next = await api.triggerAnomalyDetection()
    status.value = next
    if (next.lastStatus === 'FAILED') {
      actionError.value = next.lastError || '检测失败，请稍后重试'
    }
    rows.value = await api.runtimeAnomalies()
  } catch (caught) {
    actionError.value = caught instanceof ApiError
      ? caught.message
      : (caught instanceof Error ? caught.message : '立即检测失败')
  } finally {
    detecting.value = false
  }
}

// 页面开着时每 5 秒看一次检测状态：后台自动检测产生了新 run，就静默刷新列表，不用手动点。
let pollTimer: number | undefined
let polling = false

async function pollStatus(): Promise<void> {
  if (polling || document.hidden || detecting.value) return
  polling = true
  try {
    const previousRun = status.value?.latestRunId ?? null
    const next = await api.runtimeAnomaliesStatus()
    status.value = next
    if (next.latestRunId && next.latestRunId !== previousRun) {
      rows.value = await api.runtimeAnomalies()
    }
  } catch {
    // 轮询失败不打断页面；下一次周期再试。
  } finally {
    polling = false
  }
}

onMounted(() => {
  void load()
  pollTimer = window.setInterval(() => { void pollStatus() }, 5000)
})

onUnmounted(() => {
  if (pollTimer) window.clearInterval(pollTimer)
})
</script>

<template>
  <div class="page anomalies">
    <div class="page-head">
      <div>
        <span class="kicker">业务台账 · 自动检测</span>
        <h1 class="page-title">运行异常</h1>
        <p class="page-desc">系统定时从原始业务数据里检测异常，结果按次冻结。</p>
      </div>
      <div class="head-actions">
        <el-button type="primary" :loading="detecting" @click="detectNow">立即检测</el-button>
        <el-button :loading="loading" @click="load">刷新</el-button>
      </div>
    </div>

    <div v-if="errorText" class="card error-card">
      <h2 class="card-title">异常记录没有加载出来</h2>
      <p>{{ errorText }}</p>
      <el-button type="primary" @click="load">重新加载</el-button>
    </div>

    <template v-else>
      <div class="summary-line">
        <span>共 <b>{{ summary.total }}</b> 条</span>
        <span class="sep">/</span>
        <span>偏高 <b>{{ summary.high }}</b> 条</span>
        <span class="sep">/</span>
        <span>偏低 <b>{{ summary.low }}</b> 条</span>
      </div>
      <div class="detect-line">
        <span class="detect-dot" :class="{ warn: statusBad }"></span>
        <span>{{ statusLine || '自动检测状态读取中…' }}</span>
        <span v-if="statusError" class="detect-error">· {{ statusError }}</span>
        <span v-if="actionError" class="detect-error">· {{ actionError }}</span>
      </div>

      <div class="filter-bar">
        <el-input v-model="keyword" placeholder="搜编号或指标" clearable class="kw" />
        <el-select v-model="metricFilter" class="sel">
          <el-option label="全部指标" value="all" />
          <el-option v-for="option in metricOptions" :key="option.value" :label="option.label" :value="option.value" />
        </el-select>
        <el-select v-model="directionFilter" class="sel narrow">
          <el-option label="全部方向" value="all" />
          <el-option label="偏高" value="high" />
          <el-option label="偏低" value="low" />
        </el-select>
        <el-select v-model="sortMode" class="sel narrow">
          <el-option label="偏离从大到小" value="deviation" />
          <el-option label="最近窗口在前" value="recent" />
        </el-select>
        <button type="button" class="reset-link" @click="reset">重置</button>
        <span class="result-count">筛出 {{ filtered.length }} 条</span>
      </div>

      <div v-if="loading && !rows.length" class="card empty-state">
        <h2>正在读取异常记录…</h2>
      </div>
      <div v-else-if="!filtered.length" class="card empty-state">
        <h2>{{ rows.length ? '没有符合条件的异常' : (status?.lastStatus === 'NEVER' ? '等待第一次自动检测…' : '当前没有检测到异常') }}</h2>
        <template v-if="rows.length">
          <p class="muted">换个关键词，或者把筛选条件放宽一点。</p>
          <el-button @click="reset">重置筛选</el-button>
        </template>
      </div>
      <div v-else class="card list-card">
        <article v-for="item in visible" :key="item.case_id" class="anom-row">
          <div class="anom-side">
            <span class="case-id mono">{{ item.case_id }}</span>
            <span class="window mono">{{ shortDate(item.window_start) }} → {{ shortDate(item.window_end) }}</span>
            <span class="detected">检出 {{ shortDateTime(item.detected_at) }}</span>
          </div>

          <div class="anom-body" :title="item.symptom_text">
            <div class="anom-top">
              <span class="metric-name">{{ item.metricLabel }}</span>
              <span class="scope-text">{{ scopeLabel(item.scope) }}</span>
            </div>
          </div>

          <div class="anom-figures">
            <div class="figure">
              <span>观测值</span>
              <b class="num" :title="fullNumber(item.observed_value)">{{ formatNumber(item.observed_value) }}</b>
            </div>
            <div class="figure">
              <span title="同一指标、同一范围，观察窗口之前一个等长窗口的值">基线值</span>
              <b class="num" :title="fullNumber(item.baseline_value)">{{ formatNumber(item.baseline_value) }}</b>
            </div>
            <div class="figure">
              <span>偏离</span>
              <b class="num" :class="`ratio-${item.ratioClass}`">{{ formatRatio(item.deviation_ratio) }}</b>
            </div>
          </div>
        </article>

        <div v-if="visibleCount < filtered.length" class="more-row">
          <el-button @click="visibleCount += 12">继续看 {{ Math.min(12, filtered.length - visibleCount) }} 条</el-button>
          <span class="muted">已显示 {{ visible.length }} / {{ filtered.length }} 条</span>
        </div>
      </div>

      <p class="page-foot">
        观测值 / 基线值：同一指标、同一范围，在观察窗口和它前一个等长窗口上的聚合值；偏离 =（观测 − 基线）/ 基线。
      </p>
    </template>
  </div>
</template>

<style scoped>
.anomalies {
  min-height: 70vh;
}

.head-actions {
  display: flex;
  flex: none;
  gap: 10px;
}

.summary-line {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 8px;
  margin-bottom: 8px;
  color: var(--ops-text-soft);
  font-size: 12.5px;
}

.summary-line b {
  color: var(--ops-text);
  font-family: var(--ops-font-serif);
  font-size: 17px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}

.summary-line .sep {
  color: #c9c1b0;
}

.detect-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 7px;
  margin-bottom: 14px;
  color: var(--ops-text-soft);
  font-size: 12.5px;
  line-height: 1.7;
}

.detect-dot {
  flex: none;
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--ops-accent);
}

.detect-dot.warn {
  background: var(--ops-copper);
}

.detect-error {
  color: var(--ops-danger);
}

.filter-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  margin-bottom: 16px;
}

.kw {
  width: 260px;
}

.sel {
  width: 180px;
}

.sel.narrow {
  width: 150px;
}

.reset-link {
  padding: 4px 2px;
  border: 0;
  background: transparent;
  color: var(--ops-text-soft);
  font-family: inherit;
  font-size: 12.5px;
  cursor: pointer;
  text-decoration: underline;
  text-decoration-color: #c9c0ae;
  text-underline-offset: 4px;
}

.reset-link:hover {
  color: var(--ops-accent);
}

.result-count {
  margin-left: auto;
  color: var(--ops-text-faint);
  font-size: 12px;
}

.list-card {
  padding: 4px 22px;
}

.anom-row {
  display: grid;
  grid-template-columns: 176px minmax(0, 1fr) 300px;
  gap: 24px;
  padding: 18px 0;
  border-bottom: 1px solid var(--ops-border-soft);
}

.anom-row:last-of-type {
  border-bottom: 0;
}

.anom-side {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.case-id {
  color: var(--ops-text);
  font-size: 13px;
  font-weight: 500;
}

.window {
  color: var(--ops-text-soft);
  font-size: 12px;
}

.detected {
  margin-top: 2px;
  color: var(--ops-text-faint);
  font-size: 12px;
}

.anom-body {
  align-self: center;
  cursor: help;
}

.anom-top {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 8px 12px;
}

.metric-name {
  color: var(--ops-text);
  font-family: var(--ops-font-serif);
  font-size: 18px;
  font-weight: 600;
  letter-spacing: 0.01em;
}

.scope-text {
  padding: 2px 9px;
  border: 1px solid var(--ops-border);
  border-radius: 3px;
  color: var(--ops-text-soft);
  font-size: 13px;
  font-weight: 500;
  line-height: 1.65;
}

.anom-figures {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  align-self: center;
  gap: 8px;
  padding: 10px 10px 10px 16px;
  border-left: 1px solid var(--ops-border-soft);
}

.figure {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.figure span {
  color: var(--ops-text-faint);
  font-size: 12px;
  white-space: nowrap;
}

.figure b {
  color: var(--ops-text);
  font-family: var(--ops-font-serif);
  font-size: 18px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}

.figure b.ratio-high { color: var(--ops-copper); }
.figure b.ratio-low { color: var(--ops-accent); }

.more-row {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 14px;
  padding: 14px 0 16px;
  border-top: 1px solid var(--ops-border-soft);
  font-size: 12px;
}

.page-foot {
  margin: 16px 0 0;
  color: var(--ops-text-faint);
  font-size: 12px;
  line-height: 1.7;
}

@media (max-width: 1180px) {
  .anom-row {
    grid-template-columns: 150px minmax(0, 1fr);
  }

  .anom-figures {
    grid-column: 1 / -1;
    padding: 12px 0 0;
    border-top: 1px solid var(--ops-border-soft);
    border-left: 0;
  }
}
</style>
