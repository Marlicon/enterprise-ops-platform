<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api } from '@/api/modules'
import { ApiError } from '@/types/api'
import type { MetricDefinitionResponse, QueryFilter, QueryResult } from '@/types/query'
import { DATA_AS_OF, shiftDate } from '@/config/data'

const route = useRoute()
const router = useRouter()
const metrics = ref<MetricDefinitionResponse[]>([])
const selectedMetric = ref<MetricDefinitionResponse | null>(null)
const result = ref<QueryResult | null>(null)
const error = ref<ApiError | null>(null)
const lastRequestId = ref('')
const loading = ref(false)
const metricsLoading = ref(false)
const form = reactive({
  metricId: '',
  groupBy: [] as string[],
  filters: [] as QueryFilter[],
  start: shiftDate(DATA_AS_OF, -29),
  end: DATA_AS_OF,
  limit: 100,
  candidateSql: '',
})

const dimensions = computed(() => parseList(selectedMetric.value?.allowedDimensions))
const allowedFilters = computed(() => parseList(selectedMetric.value?.allowedFilters))
const columns = computed(() => (result.value?.rows.length ? Object.keys(result.value.rows[0]) : []))
const blocked = computed(() => [10003, 10004, 10005, 10006].includes(error.value?.code ?? 0))
const ERROR_MESSAGES: Record<number, string> = {
  10003: '没有权限查看该数据',
  10004: '查询条件不符合指标配置，请调整后重试',
  10005: '查询口径与指标定义不一致，请调整后重试',
  10006: '查询成本超出限制，请缩小范围后重试',
  10008: '查询超时，请缩小范围后重试',
}
const errorText = computed(() => error.value ? (ERROR_MESSAGES[error.value.code] ?? error.value.message) : '')

function parseList(value: string | undefined): string[] {
  if (!value) return []
  try {
    const parsed: unknown = JSON.parse(value)
    return Array.isArray(parsed) ? parsed.filter((item): item is string => typeof item === 'string') : []
  } catch {
    return []
  }
}

function selectMetric(name: string): void {
  selectedMetric.value = metrics.value.find((metric) => metric.metricName === name) ?? null
  form.groupBy = []
  form.filters = []
}

function addFilter(): void {
  const field = allowedFilters.value.find((candidate) => !form.filters.some((item) => item.field === candidate))
  if (field) form.filters.push({ field, op: 'EQ', value: '' })
}

function removeFilter(index: number): void {
  form.filters.splice(index, 1)
}

function requestId(): string {
  return `q-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`
}

function setPreset(preset: 'normal' | 'drift'): void {
  form.candidateSql = preset === 'drift'
    ? 'SELECT status, COUNT(*) AS wrong_alias FROM sales_order WHERE 1 = 1 GROUP BY status LIMIT 100'
    : ''
}

async function submit(): Promise<void> {
  if (!form.metricId) {
    ElMessage.warning('请选择指标')
    return
  }
  if (!form.groupBy.length && dimensions.value.length) {
    form.groupBy = [dimensions.value[0]]
  }
  if (!form.groupBy.length) {
    ElMessage.warning('该指标没有可用的分组维度')
    return
  }
  loading.value = true
  result.value = null
  error.value = null
  const id = requestId()
  lastRequestId.value = id
  try {
    const response = await api.runQuery({
      requestId: id,
      metricId: form.metricId,
      groupBy: form.groupBy,
      filters: form.filters.filter((filter) => filter.value.trim()),
      timeRange: { start: form.start, end: form.end },
      limit: form.limit,
      candidateSql: form.candidateSql.trim() || undefined,
    })
    result.value = response.data
  } catch (caught) {
    error.value = caught instanceof ApiError ? caught : new ApiError(15000, String(caught), id)
  } finally {
    loading.value = false
  }
}

async function loadMetrics(): Promise<void> {
  metricsLoading.value = true
  try {
    metrics.value = await api.metrics()
    if (metrics.value.length) {
      form.metricId = metrics.value.some((metric) => metric.metricName === 'sales_order_count')
        ? 'sales_order_count'
        : metrics.value[0].metricName
      selectMetric(form.metricId)
    }
  } catch (caught) {
    error.value = caught instanceof ApiError ? caught : new ApiError(15000, String(caught))
  } finally {
    metricsLoading.value = false
  }
}

watch(() => form.metricId, (value) => {
  if (value) selectMetric(value)
})

onMounted(async () => {
  await loadMetrics()
  const preset = route.query.preset
  if (preset === 'normal' || preset === 'drift') {
    setPreset(preset)
    await submit()
  }
})
</script>

<template>
  <div class="page">
    <div class="page-head">
      <div>
        <span class="kicker">指标分析 · 查询台</span>
        <h1 class="page-title">指标分析</h1>
        <p class="page-desc">选择指标、维度与时间范围，查看业务数据。</p>
      </div>
      <div class="toolbar">
        <el-button @click="setPreset('normal')">填入示例条件</el-button>
        <el-button @click="setPreset('drift')">填入异常示例</el-button>
      </div>
    </div>

    <div class="card">
      <el-form label-position="top">
        <div class="form-grid">
          <el-form-item label="指标">
            <el-select v-model="form.metricId" :loading="metricsLoading" style="width: 100%">
              <el-option v-for="metric in metrics" :key="metric.metricName" :label="metric.metricName" :value="metric.metricName" />
            </el-select>
          </el-form-item>
          <el-form-item label="时间范围">
            <div class="toolbar">
              <el-date-picker v-model="form.start" type="date" value-format="YYYY-MM-DD" />
              <span>至</span>
              <el-date-picker v-model="form.end" type="date" value-format="YYYY-MM-DD" />
            </div>
          </el-form-item>
          <el-form-item label="返回上限">
            <el-input-number v-model="form.limit" :min="1" :max="10000" />
          </el-form-item>
        </div>
        <el-form-item label="分组维度">
          <el-checkbox-group v-model="form.groupBy">
            <el-checkbox v-for="dimension in dimensions" :key="dimension" :label="dimension">{{ dimension }}</el-checkbox>
          </el-checkbox-group>
        </el-form-item>
        <el-form-item label="过滤条件">
          <div class="filter-list">
            <div v-for="(filter, index) in form.filters" :key="index" class="toolbar">
              <el-select v-model="filter.field" style="width: 160px">
                <el-option v-for="field in allowedFilters" :key="field" :label="field" :value="field" />
              </el-select>
              <el-select v-model="filter.op" style="width: 110px">
                <el-option v-for="op in ['EQ', 'NE', 'GT', 'GTE', 'LT', 'LTE', 'LIKE']" :key="op" :label="op" :value="op" />
              </el-select>
              <el-input v-model="filter.value" placeholder="值" />
              <el-button text type="danger" @click="removeFilter(index)">删除</el-button>
            </div>
            <el-button text type="primary" :disabled="form.filters.length >= allowedFilters.length" @click="addFilter">+ 添加过滤</el-button>
          </div>
        </el-form-item>
        <el-form-item label="自定义 SQL（可选）">
          <el-input v-model="form.candidateSql" type="textarea" :rows="3" placeholder="留空则使用指标默认查询" />
        </el-form-item>
        <el-button type="primary" :loading="loading" @click="submit">发起查询</el-button>
      </el-form>
    </div>

    <div v-if="result" class="card result-card">
      <h2 class="card-title">查询结果</h2>
      <div class="signal-grid">
        <span>请求编号 <b class="mono">{{ result.requestId }}</b></span>
        <span>快照编号 <b class="mono">{{ result.snapshotId }}</b></span>
        <span>指标版本 <b>{{ result.metricVersion }}</b></span>
        <span>耗时（毫秒）<b>{{ result.costMs }}</b></span>
        <span>口径校验 <b>{{ result.equivalenceVerified ? '通过' : '未通过' }}</b></span>
      </div>
      <el-table :data="result.rows" border stripe empty-text="查询无数据">
        <el-table-column v-for="column in columns" :key="column" :prop="column" :label="column" min-width="140" />
      </el-table>
    </div>

    <div v-if="error" class="card error-card">
      <h2 class="card-title">{{ blocked ? '查询未通过校验' : '查询失败' }}</h2>
      <p>{{ errorText }}</p>
      <p v-if="lastRequestId">请求编号：<b class="mono">{{ lastRequestId }}</b></p>
      <el-button v-if="blocked && lastRequestId" type="primary" @click="router.push({ path: '/audits', query: { requestId: lastRequestId } })">
        查看查询记录
      </el-button>
    </div>
  </div>
</template>
