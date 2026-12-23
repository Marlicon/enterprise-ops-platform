<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '@/api/modules'
import { useSessionStore } from '@/stores/session'
import { STATUS_LABELS, TICKET_TRANSITIONS, useBusinessActions } from '@/composables/useBusinessActions'
import ErrorState from '@/components/ErrorState.vue'
import StatusTag from '@/components/StatusTag.vue'
import { DATA_AS_OF, shiftDate } from '@/config/data'
import type { EnterpriseCustomer, SalesOrder, ServiceContract, ServiceTicket } from '@/types/entities'
import type { MetricDefinitionResponse, QueryAudit } from '@/types/query'

const router = useRouter()
const session = useSessionStore()
const actions = useBusinessActions()
const role = computed(() => session.role.value)

const orders = ref<SalesOrder[]>([])
const ordersTotal = ref(0)
const enterprises = ref<EnterpriseCustomer[]>([])
const enterprisesTotal = ref(0)
const tickets = ref<ServiceTicket[]>([])
const contracts = ref<ServiceContract[]>([])
const metrics = ref<MetricDefinitionResponse[]>([])
const audits = ref<QueryAudit[]>([])
const enterpriseName = ref('')
const managerEnterpriseId = ref<number | null>(null)
const errors = reactive<Record<string, string>>({})
const loading = ref(true)

const needOrders = computed(() => ['OPS_ADMIN', 'CUSTOMER_MANAGER'].includes(role.value.code))
const needContracts = computed(() => ['OPS_ADMIN', 'CUSTOMER_MANAGER', 'ENTERPRISE_ADMIN'].includes(role.value.code))
const needEnterprises = computed(() => ['CUSTOMER_MANAGER', 'SERVICE_AGENT'].includes(role.value.code))
const needMetrics = computed(() => role.value.code !== 'SERVICE_AGENT')
const needAudits = computed(() => role.value.code === 'OPS_ADMIN')
const needEnterpriseName = computed(() => role.value.code === 'ENTERPRISE_ADMIN')

const FINAL_TICKET_STATUS = ['RESOLVED', 'CLOSED']
const HIGH_PRIORITY = ['HIGH', 'URGENT', 'P1']
// 业务判断统一锚定在冻结数据日 2026-09-30；不用运行机器的当前日期（否则换一天打开页面“超期/到期”就变了）。
const AS_OF_END_MS = new Date(`${DATA_AS_OF}T23:59:59`).getTime()
const AS_OF_START_MS = new Date(`${DATA_AS_OF}T00:00:00`).getTime()
const EXPIRING_LIMIT_MS = new Date(`${shiftDate(DATA_AS_OF, 90)}T23:59:59`).getTime()

const closedTickets = computed(() => tickets.value.filter((t) => t.status === 'CLOSED' && !t.satisfied))
const rateOpen = ref(false)
const rateTarget = ref<ServiceTicket | null>(null)
const rateScore = ref(5)
const rateComment = ref('')

function openRate(ticket: ServiceTicket): void {
  rateTarget.value = ticket
  rateScore.value = 5
  rateComment.value = ''
  rateOpen.value = true
}

async function submitRate(): Promise<void> {
  if (!rateTarget.value) return
  await actions.submitSatisfaction(rateTarget.value.id, rateScore.value, rateComment.value, load)
  rateOpen.value = false
}

const openTickets = computed(() =>
  tickets.value.filter((ticket) => !FINAL_TICKET_STATUS.includes(ticket.status)),
)
const overdue = computed(() => {
  return openTickets.value
    .filter((ticket) => new Date(ticket.slaDeadline).getTime() < AS_OF_END_MS)
    .sort((a, b) => new Date(a.slaDeadline).getTime() - new Date(b.slaDeadline).getTime())
})
const highPriority = computed(() =>
  openTickets.value.filter((ticket) => HIGH_PRIORITY.includes(ticket.priority.toUpperCase())),
)
const todayTickets = computed(() => {
  return tickets.value.filter((ticket) => String(ticket.createdAt ?? '').slice(0, 10) === DATA_AS_OF)
})
const pendingOrders = computed(() =>
  orders.value.filter((order) => order.status === 'PENDING_APPROVAL'),
)
const expiring = computed(() => {
  return contracts.value
    .filter((contract) => contract.status === 'ACTIVE')
    .filter((contract) => {
      const end = new Date(contract.endDate).getTime()
      return end >= AS_OF_START_MS && end <= EXPIRING_LIMIT_MS
    })
    .sort((a, b) => new Date(a.endDate).getTime() - new Date(b.endDate).getTime())
})
const activeContracts = computed(() => contracts.value.filter((item) => item.status === 'ACTIVE'))
const priorityBreakdown = computed(() => {
  const values = ['HIGH', 'MEDIUM', 'LOW']
  return values.map((value) => ({
    value,
    count: tickets.value.filter((ticket) => ticket.priority.toUpperCase() === value).length,
  }))
})
const maxPriority = computed(() => Math.max(1, ...priorityBreakdown.value.map((item) => item.count)))

function reason(caught: unknown): string {
  return caught instanceof Error ? caught.message : String(caught)
}

async function load(): Promise<void> {
  loading.value = true
  Object.keys(errors).forEach((key) => delete errors[key])

  let settled: PromiseSettledResult<unknown>[]

  if (needEnterprises.value) {
    try {
      const page = await api.list('enterprises', { page: 1, pageSize: 20 })
      enterprises.value = page.items as EnterpriseCustomer[]
      enterprisesTotal.value = page.total
      if (role.value.code === 'CUSTOMER_MANAGER') {
        if (managerEnterpriseId.value == null && enterprises.value.length) {
          managerEnterpriseId.value = enterprises.value[0].id
        }
      }
    } catch (caught) {
      errors.enterprises = reason(caught)
    }
  }

  const managerScope = role.value.code === 'CUSTOMER_MANAGER' && managerEnterpriseId.value != null
    ? { enterpriseId: managerEnterpriseId.value }
    : {}

  const requests: Promise<unknown>[] = [
    api.list('tickets', { page: 1, pageSize: 100, ...managerScope }),
  ]
  if (needOrders.value) {
    const orderParams = role.value.code === 'OPS_ADMIN'
      ? { page: 1, pageSize: 12, status: 'PENDING_APPROVAL' }
      : { page: 1, pageSize: 12, ...managerScope }
    requests.push(api.list('orders', orderParams))
  }
  if (needContracts.value) requests.push(api.list('contracts', { page: 1, pageSize: 100, ...managerScope }))
  if (needMetrics.value) requests.push(api.metrics())
  if (needAudits.value) requests.push(api.audits({ page: 1, pageSize: 5 }))
  if (needEnterpriseName.value && session.profile.value?.enterpriseId != null) {
    requests.push(api.detail('enterprises', session.profile.value.enterpriseId))
  }

  settled = await Promise.allSettled(requests)
  const at = (index: number) => settled[index]

  const ticketResult = at(0)
  if (ticketResult?.status === 'fulfilled') {
    tickets.value = (ticketResult.value as { items: ServiceTicket[] }).items
  } else if (ticketResult?.status === 'rejected') {
    errors.tickets = reason(ticketResult.reason)
  }

  let cursor = 1
  if (needOrders.value) {
    const result = at(cursor++)
    if (result?.status === 'fulfilled') {
      orders.value = (result.value as { items: SalesOrder[]; total: number }).items
      ordersTotal.value = (result.value as { total: number }).total
    } else if (result?.status === 'rejected') {
      errors.orders = reason(result.reason)
    }
  }
  if (needContracts.value) {
    const result = at(cursor++)
    if (result?.status === 'fulfilled') {
      contracts.value = (result.value as { items: ServiceContract[] }).items
    } else if (result?.status === 'rejected') {
      errors.contracts = reason(result.reason)
    }
  }
  if (needMetrics.value) {
    const result = at(cursor++)
    if (result?.status === 'fulfilled') {
      metrics.value = result.value as MetricDefinitionResponse[]
    } else if (result?.status === 'rejected') {
      errors.metrics = reason(result.reason)
    }
  }
  if (needAudits.value) {
    const result = at(cursor++)
    if (result?.status === 'fulfilled') {
      audits.value = (result.value as { items: QueryAudit[] }).items
    } else if (result?.status === 'rejected') {
      errors.audits = reason(result.reason)
    }
  }
  if (needEnterpriseName.value) {
    const result = at(cursor)
    if (result?.status === 'fulfilled') {
      enterpriseName.value = (result.value as EnterpriseCustomer).enterpriseName
    }
  }

  loading.value = false
}

onMounted(load)
</script>

<template>
  <div class="page">
    <div class="page-head">
      <div>
        <h1 class="page-title">{{ role.workspaceTitle }}</h1>
        <p class="page-desc">
          {{ role.workspaceIntro }} · {{ session.profile.value?.displayName }}
          <span v-if="enterpriseName" class="scope-badge">{{ enterpriseName }}</span>
        </p>
      </div>
      <div>
        <el-button @click="load" :loading="loading">刷新</el-button>
        <el-button type="primary" @click="router.push('/query')">查询数据</el-button>
      </div>
    </div>

    <!-- 运营管理员 -->
    <template v-if="role.code === 'OPS_ADMIN'">
      <div class="grid grid-kpi">
        <div class="card"><div class="kpi-value">{{ ordersTotal }}</div><div class="kpi-label">待审批订单总数</div></div>
        <div class="card"><div class="kpi-value">{{ overdue.length }}</div><div class="kpi-label">已超期工单（未完结）</div></div>
        <div class="card"><div class="kpi-value">{{ expiring.length }}</div><div class="kpi-label">90 天内到期合同</div></div>
        <div class="card"><div class="kpi-value">{{ metrics.length }}</div><div class="kpi-label">启用中的指标</div></div>
      </div>
      <div class="grid grid-two" style="margin-top: 16px">
        <div class="card">
          <h2 class="card-title">待审批销售订单</h2>
          <ErrorState v-if="errors.orders" :message="errors.orders" @retry="load" />
          <el-table v-else :data="pendingOrders" size="small" empty-text="当前没有待审批订单">
            <el-table-column prop="orderNo" label="订单号" min-width="130" />
            <el-table-column prop="enterpriseId" label="企业" width="90" />
            <el-table-column prop="totalAmount" label="金额" width="120" />
            <el-table-column prop="status" label="状态" width="140">
              <template #default="{ row }"><StatusTag :value="row.status" /></template>
            </el-table-column>
            <el-table-column label="操作" width="170">
              <template #default="{ row }">
                <el-button link type="success" @click="actions.approveOrder(row.id, load)">审批</el-button>
                <el-button link type="danger" @click="actions.rejectOrder(row.id, load)">驳回</el-button>
              </template>
            </el-table-column>
          </el-table>
        </div>
        <div class="card">
          <h2 class="card-title">SLA 超期工单</h2>
          <ErrorState v-if="errors.tickets" :message="errors.tickets" @retry="load" />
          <template v-else>
            <div v-for="ticket in overdue.slice(0, 6)" :key="ticket.id" class="stat-row">
              <div>
                <div>{{ ticket.title }}</div>
                <div class="muted mono">{{ ticket.ticketNo }} · {{ ticket.priority }}</div>
              </div>
              <StatusTag :value="ticket.status" />
            </div>
            <div v-if="!overdue.length" class="muted">当前没有超期工单</div>
          </template>
        </div>
      </div>
      <div class="grid grid-two" style="margin-top: 16px">
        <div class="card">
          <h2 class="card-title">合同到期提醒</h2>
          <ErrorState v-if="errors.contracts" :message="errors.contracts" @retry="load" />
          <template v-else>
            <div v-for="contract in expiring.slice(0, 6)" :key="contract.id" class="stat-row">
              <div>
                <div class="mono">{{ contract.contractNo }}</div>
                <div class="muted">企业 {{ contract.enterpriseId }} · 金额 {{ contract.amount }}</div>
              </div>
              <span class="mono">{{ contract.endDate }}</span>
            </div>
            <div v-if="!expiring.length" class="muted">90 天内没有到期合同</div>
          </template>
        </div>
        <div class="card">
          <h2 class="card-title">最近查询记录</h2>
          <ErrorState v-if="errors.audits" :message="errors.audits" @retry="load" />
          <template v-else>
            <div v-for="audit in audits" :key="audit.requestId" class="stat-row">
              <div>
                <div class="mono">{{ audit.requestId }}</div>
                <div class="muted">指标 {{ audit.metricId }} · {{ STATUS_LABELS[audit.verdict] ?? audit.verdict }}</div>
              </div>
              <span class="muted" style="font-size: 12px">{{ audit.createdAt }}</span>
            </div>
            <div v-if="!audits.length" class="muted">暂无查询记录</div>
          </template>
        </div>
      </div>
    </template>

    <!-- 客服专员 -->
    <template v-else-if="role.code === 'SERVICE_AGENT'">
      <div class="grid grid-kpi">
        <div class="card"><div class="kpi-value">{{ openTickets.length }}</div><div class="kpi-label">待处理工单</div></div>
        <div class="card"><div class="kpi-value kpi-alert">{{ overdue.length }}</div><div class="kpi-label">SLA 已超期</div></div>
        <div class="card"><div class="kpi-value">{{ highPriority.length }}</div><div class="kpi-label">高优先级工单</div></div>
        <div class="card"><div class="kpi-value">{{ todayTickets.length }}</div><div class="kpi-label">快照日新建工单（{{ DATA_AS_OF }}）</div></div>
      </div>
      <div class="grid grid-two" style="margin-top: 16px">
        <div class="card">
          <h2 class="card-title">优先处理：超期工单</h2>
          <ErrorState v-if="errors.tickets" :message="errors.tickets" @retry="load" />
          <template v-else>
            <div v-for="ticket in overdue.slice(0, 6)" :key="ticket.id" class="stat-row">
              <div>
                <div>{{ ticket.title }}</div>
                <div class="muted mono">{{ ticket.ticketNo }} · 截止 {{ ticket.slaDeadline }}</div>
              </div>
              <el-button v-if="TICKET_TRANSITIONS[ticket.status]?.length" link type="primary"
                @click="actions.transitionTicket(ticket.id, TICKET_TRANSITIONS[ticket.status][0], load)">
                流转至{{ STATUS_LABELS[TICKET_TRANSITIONS[ticket.status][0]] }}
              </el-button>
            </div>
            <div v-if="!overdue.length" class="muted">暂无超期工单</div>
          </template>
        </div>
        <div class="card">
          <h2 class="card-title">工单优先级分布</h2>
          <div v-for="item in priorityBreakdown" :key="item.value" class="bar-row">
            <span class="bar-label">{{ item.value }}</span>
            <div class="bar-track"><div class="bar-fill" :style="{ width: `${(item.count / maxPriority) * 100}%` }" /></div>
            <span class="bar-value">{{ item.count }}</span>
          </div>
        </div>
      </div>
      <div class="card" style="margin-top: 16px">
        <h2 class="card-title">未完结工单</h2>
        <ErrorState v-if="errors.tickets" :message="errors.tickets" @retry="load" />
        <el-table v-else :data="openTickets.slice(0, 8)" size="small" empty-text="没有未完结工单">
          <el-table-column prop="ticketNo" label="工单号" min-width="140" />
          <el-table-column prop="title" label="标题" min-width="200" />
          <el-table-column prop="priority" label="优先级" width="110">
            <template #default="{ row }"><StatusTag :value="row.priority" /></template>
          </el-table-column>
          <el-table-column prop="status" label="状态" width="140">
            <template #default="{ row }"><StatusTag :value="row.status" /></template>
          </el-table-column>
          <el-table-column prop="slaDeadline" label="SLA 截止" width="170" />
        </el-table>
      </div>
    </template>

    <!-- 客户经理 -->
    <template v-else-if="role.code === 'CUSTOMER_MANAGER'">
      <div v-if="enterprises.length" class="card scope-bar">
        <span class="muted">当前企业范围</span>
        <el-select v-model="managerEnterpriseId" size="small" style="width: 220px" @change="load">
          <el-option v-for="item in enterprises" :key="item.id" :label="item.enterpriseName" :value="item.id" />
        </el-select>
      </div>
      <div class="grid grid-kpi">
        <div class="card"><div class="kpi-value">{{ enterprisesTotal }}</div><div class="kpi-label">负责企业数</div></div>
        <div class="card"><div class="kpi-value">{{ ordersTotal }}</div><div class="kpi-label">关联订单总数</div></div>
        <div class="card"><div class="kpi-value">{{ activeContracts.length }}</div><div class="kpi-label">服务中合同</div></div>
        <div class="card"><div class="kpi-value">{{ openTickets.length }}</div><div class="kpi-label">未完结工单</div></div>
      </div>
      <div class="grid grid-two" style="margin-top: 16px">
        <div class="card">
          <h2 class="card-title">我的客户</h2>
          <ErrorState v-if="errors.enterprises" :message="errors.enterprises" @retry="load" />
          <template v-else>
            <div v-for="item in enterprises" :key="item.id" class="stat-row">
              <div>
                <div>{{ item.enterpriseName }}</div>
                <div class="muted">{{ item.industry }} · {{ item.region }}</div>
              </div>
              <StatusTag :value="item.status" />
            </div>
            <div v-if="!enterprises.length" class="muted">当前没有分配的企业</div>
          </template>
        </div>
        <div class="card">
          <h2 class="card-title">近期订单</h2>
          <ErrorState v-if="errors.orders" :message="errors.orders" @retry="load" />
          <el-table v-else :data="orders" size="small" empty-text="当前没有订单">
            <el-table-column prop="orderNo" label="订单号" min-width="130" />
            <el-table-column prop="totalAmount" label="金额" width="110" />
            <el-table-column prop="status" label="状态" width="140">
              <template #default="{ row }"><StatusTag :value="row.status" /></template>
            </el-table-column>
            <el-table-column prop="orderedAt" label="下单时间" min-width="150" />
          </el-table>
        </div>
      </div>
      <div class="grid grid-two" style="margin-top: 16px">
        <div class="card">
          <h2 class="card-title">合同到期提醒</h2>
          <ErrorState v-if="errors.contracts" :message="errors.contracts" @retry="load" />
          <template v-else>
            <div v-for="contract in expiring.slice(0, 6)" :key="contract.id" class="stat-row">
              <div>
                <div class="mono">{{ contract.contractNo }}</div>
                <div class="muted">企业 {{ contract.enterpriseId }} · 金额 {{ contract.amount }}</div>
              </div>
              <span class="mono">{{ contract.endDate }}</span>
            </div>
            <div v-if="!expiring.length" class="muted">90 天内没有到期合同</div>
          </template>
        </div>
        <div class="card">
          <h2 class="card-title">可用指标</h2>
          <ErrorState v-if="errors.metrics" :message="errors.metrics" @retry="load" />
          <template v-else>
            <div v-for="metric in metrics.slice(0, 6)" :key="metric.id" class="stat-row">
              <div>
                <div class="mono">{{ metric.metricName }}</div>
                <div class="muted">{{ metric.domain }} · v{{ metric.version }}</div>
              </div>
              <StatusTag :value="metric.status" />
            </div>
          </template>
        </div>
      </div>
    </template>

    <!-- 企业管理员 -->
    <template v-else>
      <div class="grid grid-kpi">
        <div class="card"><div class="kpi-value">{{ activeContracts.length }}</div><div class="kpi-label">本企业服务中合同</div></div>
        <div class="card"><div class="kpi-value">{{ openTickets.length }}</div><div class="kpi-label">本企业未完结工单</div></div>
        <div class="card"><div class="kpi-value kpi-alert">{{ overdue.length }}</div><div class="kpi-label">SLA 已超期</div></div>
        <div class="card"><div class="kpi-value">{{ metrics.length }}</div><div class="kpi-label">可用指标</div></div>
      </div>
      <div class="grid grid-two" style="margin-top: 16px">
        <div class="card">
          <h2 class="card-title">本企业工单</h2>
          <ErrorState v-if="errors.tickets" :message="errors.tickets" @retry="load" />
          <template v-else>
            <div v-for="ticket in openTickets.slice(0, 6)" :key="ticket.id" class="stat-row">
              <div>
                <div>{{ ticket.title }}</div>
                <div class="muted mono">{{ ticket.ticketNo }} · {{ ticket.priority }}</div>
              </div>
              <StatusTag :value="ticket.status" />
            </div>
            <div v-if="!openTickets.length" class="muted">本企业没有未完结工单</div>
          </template>
        </div>
        <div class="card">
          <h2 class="card-title">本企业合同</h2>
          <ErrorState v-if="errors.contracts" :message="errors.contracts" @retry="load" />
          <template v-else>
            <div v-for="contract in contracts.slice(0, 6)" :key="contract.id" class="stat-row">
              <div>
                <div class="mono">{{ contract.contractNo }}</div>
                <div class="muted">金额 {{ contract.amount }} · 到期 {{ contract.endDate }}</div>
              </div>
              <StatusTag :value="contract.status" />
            </div>
            <div v-if="!contracts.length" class="muted">本企业暂无合同</div>
          </template>
        </div>
      </div>
      <div class="card" style="margin-top: 16px">
        <h2 class="card-title">待评价工单</h2>
        <ErrorState v-if="errors.tickets" :message="errors.tickets" @retry="load" />
        <template v-else>
          <div v-for="ticket in closedTickets.slice(0, 8)" :key="ticket.id" class="stat-row">
            <div>
              <div>{{ ticket.title }}</div>
              <div class="muted mono">{{ ticket.ticketNo }}</div>
            </div>
            <el-button link type="primary" @click="openRate(ticket)">评价</el-button>
          </div>
          <div v-if="!closedTickets.length" class="muted">暂无待评价工单</div>
        </template>
      </div>
    </template>

    <div class="card" style="margin-top: 16px">
      <h2 class="card-title">快捷入口</h2>
      <div class="toolbar" style="margin-bottom: 0">
        <el-button v-for="item in role.shortcuts" :key="item.path" @click="router.push(item.path)">
          {{ item.label }}
        </el-button>
      </div>
    </div>

    <el-dialog v-model="rateOpen" title="工单满意度评价" width="440px">
      <div v-if="rateTarget" class="rate-dialog">
        <p>{{ rateTarget.title }}</p>
        <p class="muted mono">{{ rateTarget.ticketNo }}</p>
        <div class="rate-line"><span>评分</span><el-rate v-model="rateScore" /></div>
        <el-input v-model="rateComment" type="textarea" :rows="3" placeholder="评价说明（可选）" />
      </div>
      <template #footer>
        <el-button @click="rateOpen = false">取消</el-button>
        <el-button type="primary" @click="submitRate">提交评价</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.kpi-alert {
  color: var(--el-color-danger);
}

.scope-badge {
  display: inline-block;
  margin-left: 8px;
  padding: 2px 8px;
  border: 1px solid var(--ops-border);
  border-radius: 10px;
  color: var(--ops-text-soft);
  font-size: 12px;
}

.scope-bar {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 16px;
  font-size: 13px;
}

.bar-row {
  display: flex;
  align-items: center;
  gap: 12px;
  margin: 14px 0;
}

.bar-label {
  width: 70px;
  color: var(--ops-text-soft);
  font-size: 12px;
}

.bar-track {
  flex: 1;
  height: 10px;
  border-radius: 5px;
  background: var(--ops-page);
  overflow: hidden;
}

.bar-fill {
  height: 100%;
  border-radius: 5px;
  background: var(--ops-brand);
}

.bar-value {
  width: 30px;
  text-align: right;
  font-size: 12px;
  font-variant-numeric: tabular-nums;
}

.rate-dialog p { margin: 4px 0; }
.rate-line { display: flex; align-items: center; gap: 12px; margin: 16px 0; }
.mono { font-variant-numeric: tabular-nums; }
</style>
