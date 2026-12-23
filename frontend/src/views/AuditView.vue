<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '@/api/modules'
import { ApiError, type PageResult } from '@/types/api'
import type { QueryAudit } from '@/types/query'
import ErrorState from '@/components/ErrorState.vue'
import StatusTag from '@/components/StatusTag.vue'

const route = useRoute()
const router = useRouter()
const loading = ref(false)
const error = ref('')
const detail = ref<QueryAudit | null>(null)
const detailOpen = ref(false)
const page = ref<PageResult<QueryAudit>>({ items: [], total: 0, page: 1, pageSize: 20 })
const filters = reactive({
  requestId: typeof route.query.requestId === 'string' ? route.query.requestId : '',
  tenantId: '',
  from: '',
  to: '',
})

async function load(): Promise<void> {
  loading.value = true
  error.value = ''
  try {
    page.value = await api.audits({
      requestId: filters.requestId || undefined,
      tenantId: filters.tenantId || undefined,
      from: filters.from || undefined,
      to: filters.to || undefined,
      page: page.value.page,
      pageSize: page.value.pageSize,
    })
  } catch (caught) {
    error.value = caught instanceof ApiError ? `${caught.code}: ${caught.message}` : String(caught)
  } finally {
    loading.value = false
  }
}

function reset(): void {
  filters.requestId = ''
  filters.tenantId = ''
  filters.from = ''
  filters.to = ''
  page.value.page = 1
  void load()
}

onMounted(load)
</script>

<template>
  <div class="page">
    <div class="page-head">
      <div>
        <span class="kicker">管理 · 可追溯</span>
        <h1 class="page-title">审计中心</h1>
        <p class="page-desc">查看数据查询记录与处理详情。</p>
      </div>
      <el-button @click="load" :loading="loading">刷新</el-button>
    </div>
    <div class="card">
      <div class="toolbar audit-toolbar">
        <el-input v-model="filters.requestId" placeholder="请求编号" clearable />
        <el-input v-model="filters.tenantId" placeholder="租户编号" clearable />
        <el-date-picker v-model="filters.from" type="datetime" value-format="YYYY-MM-DDTHH:mm:ss" placeholder="开始时间" />
        <el-date-picker v-model="filters.to" type="datetime" value-format="YYYY-MM-DDTHH:mm:ss" placeholder="结束时间" />
        <el-button type="primary" @click="page.page = 1; load()">查询</el-button>
        <el-button @click="reset">重置</el-button>
      </div>
    </div>
    <div v-if="error" class="card"><ErrorState :message="error" @retry="load" /></div>
    <div v-else-if="!loading && !page.items.length" class="card empty-state">
      <h2>暂无查询记录</h2>
      <el-button type="primary" @click="router.push('/query?preset=normal')">运行一次示例查询</el-button>
    </div>
    <div v-else class="card">
      <el-table :data="page.items" v-loading="loading" stripe>
        <el-table-column prop="requestId" label="请求编号" min-width="238" show-overflow-tooltip />
        <el-table-column prop="caller" label="调用者" min-width="158" show-overflow-tooltip />
        <el-table-column prop="metricId" label="指标" width="70" />
        <el-table-column label="结果" width="92"><template #default="{ row }"><StatusTag :value="row.verdict" /></template></el-table-column>
        <el-table-column prop="blockedReason" label="拦截原因" min-width="160" show-overflow-tooltip />
        <el-table-column prop="scanRows" label="扫描行数" width="86" />
        <el-table-column prop="costMs" label="耗时(ms)" width="84" />
        <el-table-column prop="createdAt" label="时间" min-width="158" />
        <el-table-column label="详情" width="62"><template #default="{ row }"><el-button link type="primary" @click="detail = row; detailOpen = true">查看</el-button></template></el-table-column>
      </el-table>
      <div class="pagination"><el-pagination v-model:current-page="page.page" :page-size="page.pageSize" :total="page.total" layout="prev, pager, next" @current-change="load" /></div>
    </div>
    <el-drawer v-model="detailOpen" title="审计详情" size="56%">
      <template v-if="detail">
        <div class="signal-grid">
          <span>请求编号 <b class="mono">{{ detail.requestId }}</b></span>
          <span>租户编号 <b>{{ detail.tenantId }}</b></span>
          <span>快照编号 <b class="mono">{{ detail.snapshotId }}</b></span>
          <span>拦截原因 <b>{{ detail.blockedReason || '无' }}</b></span>
        </div>
        <h3>执行 SQL</h3><pre>{{ detail.sqlExecuted }}</pre>
        <h3>自定义 SQL</h3><pre>{{ detail.candidateSql || '（未提供）' }}</pre>
      </template>
    </el-drawer>
  </div>
</template>

<style scoped>
.audit-toolbar .el-input {
  width: 220px;
}

.audit-toolbar .el-date-editor {
  width: 208px;
}
</style>
