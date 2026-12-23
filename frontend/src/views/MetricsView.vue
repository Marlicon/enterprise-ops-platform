<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { api } from '@/api/modules'
import { ApiError } from '@/types/api'
import StatusTag from '@/components/StatusTag.vue'
import ErrorState from '@/components/ErrorState.vue'
import type { MetricDefinitionResponse } from '@/types/query'

const metrics = ref<MetricDefinitionResponse[]>([])
const loading = ref(false)
const error = ref('')
const search = reactive({ metricName: '', domain: '' })
const dialogOpen = ref(false)
const saving = ref(false)
const editing = ref<string | null>(null)

interface MetricForm {
  domain: string
  metricName: string
  businessDefinition: string
  grain: string
  timeDimension: string
  sqlTemplate: string
  allowedDimensions: string
  allowedFilters: string
  owner: string
}
const form = reactive<MetricForm>({
  domain: 'SALES', metricName: '', businessDefinition: '', grain: '', timeDimension: '',
  sqlTemplate: 'SELECT {groupBy}, COUNT(*) AS cnt FROM {table} WHERE {filters} AND {timeRange} GROUP BY {groupBy} LIMIT {limit}',
  allowedDimensions: 'status', allowedFilters: 'status', owner: 'ops',
})

const filtered = computed(() => metrics.value.filter((m) => {
  const hitName = !search.metricName || m.metricName.includes(search.metricName)
  const hitDomain = !search.domain || m.domain === search.domain
  return hitName && hitDomain
}))

function splitList(value: string): string[] {
  return value.split(',').map((s) => s.trim()).filter(Boolean)
}

async function load(): Promise<void> {
  loading.value = true
  error.value = ''
  try {
    metrics.value = await api.metrics(search.domain || undefined)
  } catch (caught) {
    error.value = caught instanceof ApiError ? caught.message : String(caught)
  } finally {
    loading.value = false
  }
}

function openCreate(): void {
  editing.value = null
  Object.assign(form, {
    domain: 'SALES', metricName: '', businessDefinition: '', grain: '', timeDimension: '',
    sqlTemplate: 'SELECT {groupBy}, COUNT(*) AS cnt FROM {table} WHERE {filters} AND {timeRange} GROUP BY {groupBy} LIMIT {limit}',
    allowedDimensions: 'status', allowedFilters: 'status', owner: 'ops',
  })
  dialogOpen.value = true
}

async function openEdit(metric: MetricDefinitionResponse): Promise<void> {
  // 列表接口不返回 sqlTemplate，编辑必须从管理员端点取完整定义。
  const detail = await api.metricAdmin(metric.metricName)
  editing.value = detail.metricName
  Object.assign(form, {
    domain: detail.domain,
    metricName: detail.metricName,
    businessDefinition: detail.businessDefinition,
    grain: detail.grain,
    timeDimension: detail.timeDimension,
    sqlTemplate: detail.sqlTemplate ?? '',
    allowedDimensions: splitList(detail.allowedDimensions).join(', '),
    allowedFilters: splitList(detail.allowedFilters).join(', '),
    owner: detail.owner,
  })
  dialogOpen.value = true
}

async function save(): Promise<void> {
  saving.value = true
  try {
    const payload = {
      domain: form.domain,
      metricName: form.metricName,
      businessDefinition: form.businessDefinition,
      grain: form.grain,
      timeDimension: form.timeDimension,
      sqlTemplate: form.sqlTemplate,
      allowedDimensions: splitList(form.allowedDimensions),
      allowedFilters: splitList(form.allowedFilters),
      owner: form.owner,
    }
    if (editing.value) await api.updateMetric(editing.value, payload)
    else await api.registerMetric(payload)
    ElMessage.success(editing.value ? '指标已更新' : '指标已注册')
    dialogOpen.value = false
    await load()
  } catch (caught) {
    ElMessage.error(caught instanceof ApiError ? caught.message : String(caught))
  } finally {
    saving.value = false
  }
}

onMounted(load)
</script>

<template>
  <div class="page">
    <div class="page-head">
      <div>
        <span class="kicker">管理 · 指标口径</span>
        <h1 class="page-title">指标管理</h1>
        <p class="page-desc">维护指标定义与统计口径；保存后版本号自动 +1。</p>
      </div>
      <div>
        <el-button type="primary" @click="openCreate">注册指标</el-button>
        <el-button @click="load" :loading="loading">刷新</el-button>
      </div>
    </div>
    <div class="card">
      <div class="toolbar">
        <el-input v-model="search.metricName" placeholder="指标名" clearable style="width: 200px" />
        <el-select v-model="search.domain" placeholder="全部域" clearable style="width: 160px">
          <el-option v-for="d in ['SALES', 'SERVICE', 'CONTRACT', 'CUSTOMER']" :key="d" :label="d" :value="d" />
        </el-select>
        <el-button type="primary" @click="load">筛选</el-button>
      </div>
    </div>
    <div class="card">
      <ErrorState v-if="error" :message="error" @retry="load" />
      <el-table v-else :data="filtered" v-loading="loading" stripe>
        <el-table-column prop="metricName" label="指标名" min-width="180" />
        <el-table-column prop="domain" label="业务域" width="110" />
        <el-table-column prop="businessDefinition" label="业务定义" min-width="220" show-overflow-tooltip />
        <el-table-column prop="timeDimension" label="时间维度" width="130" />
        <el-table-column prop="version" label="版本" width="80" />
        <el-table-column prop="status" label="状态" width="100">
          <template #default="{ row }"><StatusTag :value="row.status" /></template>
        </el-table-column>
        <el-table-column label="操作" width="90" fixed="right">
          <template #default="{ row }"><el-button link type="primary" @click="openEdit(row)">编辑</el-button></template>
        </el-table-column>
      </el-table>
    </div>

    <el-dialog v-model="dialogOpen" :title="editing ? `编辑指标 · ${editing}` : '注册新指标'" width="680px">
      <el-form label-width="120px" size="default">
        <el-form-item label="业务域">
          <el-select v-model="form.domain" style="width: 100%">
            <el-option v-for="d in ['SALES', 'SERVICE', 'CONTRACT', 'CUSTOMER']" :key="d" :label="d" :value="d" />
          </el-select>
        </el-form-item>
        <el-form-item label="指标名"><el-input v-model="form.metricName" :disabled="Boolean(editing)" /></el-form-item>
        <el-form-item label="业务定义"><el-input v-model="form.businessDefinition" type="textarea" :rows="2" /></el-form-item>
        <el-form-item label="粒度"><el-input v-model="form.grain" /></el-form-item>
        <el-form-item label="时间维度"><el-input v-model="form.timeDimension" placeholder="如 ordered_at" /></el-form-item>
        <el-form-item label="SQL 模板">
          <el-input v-model="form.sqlTemplate" type="textarea" :rows="3" />
          <p class="muted">可用占位符：{'{groupBy}'}、{'{filters}'}、{'{timeRange}'}、{'{limit}'}</p>
        </el-form-item>
        <el-form-item label="允许维度"><el-input v-model="form.allowedDimensions" placeholder="逗号分隔，如 status, region" /></el-form-item>
        <el-form-item label="允许过滤"><el-input v-model="form.allowedFilters" placeholder="逗号分隔" /></el-form-item>
        <el-form-item label="负责人"><el-input v-model="form.owner" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogOpen = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">{{ editing ? '保存' : '注册' }}</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.muted { color: var(--ops-text-soft); font-size: 12px; margin: 4px 0 0; }
</style>
