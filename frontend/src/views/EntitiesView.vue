<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { api, type ResourceKey } from '@/api/modules'
import { ApiError, type PageResult } from '@/types/api'
import { useSessionStore } from '@/stores/session'
import { TICKET_TRANSITIONS, STATUS_LABELS, useBusinessActions } from '@/composables/useBusinessActions'
import ErrorState from '@/components/ErrorState.vue'
import StatusTag from '@/components/StatusTag.vue'
import type {
  BusinessEntity,
  CreateEnterprisePayload,
  CreateOrderPayload,
  CreateProductPayload,
  CreateTicketPayload,
  EnterpriseCustomer,
  ProductPackage,
  SalesOrder,
  ServiceContract,
  ServiceTicket,
} from '@/types/entities'

interface ResourceConfig {
  label: string
  desc: string
  columns: Array<{ prop: string; label: string; width?: number }>
  filters: string[]
  creatable: boolean
}

const configs: Record<ResourceKey, ResourceConfig> = {
  enterprises: {
    label: '企业客户',
    desc: '企业客户主数据。',
    columns: [
      { prop: 'enterpriseName', label: '企业名称' }, { prop: 'creditCode', label: '统一社会信用代码' },
      { prop: 'region', label: '区域' }, { prop: 'industry', label: '行业' },
      { prop: 'status', label: '状态', width: 120 },
    ],
    filters: ['region', 'status'], creatable: true,
  },
  products: {
    label: '产品套餐',
    desc: '产品套餐与月价。',
    columns: [
      { prop: 'productCode', label: '产品编码' }, { prop: 'productName', label: '产品名称' },
      { prop: 'billingCycle', label: '计费周期' }, { prop: 'monthlyPrice', label: '月价' },
      { prop: 'status', label: '状态', width: 120 },
    ],
    filters: ['status'], creatable: true,
  },
  orders: {
    label: '销售订单',
    desc: '销售订单与审批状态；审批通过后生成服务合同。',
    columns: [
      { prop: 'orderNo', label: '订单号' }, { prop: 'enterpriseId', label: '企业 ID', width: 100 },
      { prop: 'totalAmount', label: '金额' }, { prop: 'status', label: '状态', width: 140 },
      { prop: 'orderedAt', label: '下单时间' },
    ],
    filters: ['status', 'enterpriseId'], creatable: true,
  },
  contracts: {
    label: '服务合同',
    desc: '订单审批后生成的服务合同（只读）。',
    columns: [
      { prop: 'contractNo', label: '合同号' }, { prop: 'orderId', label: '订单 ID', width: 100 },
      { prop: 'enterpriseId', label: '企业 ID', width: 100 }, { prop: 'amount', label: '金额' },
      { prop: 'status', label: '状态', width: 120 }, { prop: 'endDate', label: '到期日' },
    ],
    filters: ['status', 'enterpriseId'], creatable: false,
  },
  tickets: {
    label: '服务工单',
    desc: '报障与整改工单，支持建单、流转与评价。',
    columns: [
      { prop: 'ticketNo', label: '工单号' }, { prop: 'enterpriseId', label: '企业 ID', width: 100 },
      { prop: 'title', label: '标题' }, { prop: 'priority', label: '优先级' },
      { prop: 'status', label: '状态', width: 130 },
    ],
    filters: ['status', 'priority', 'enterpriseId'], creatable: true,
  },
}

const route = useRoute()
const session = useSessionStore()
const actions = useBusinessActions()
const resource = computed(() =>
  configs[route.params.resource as ResourceKey] ? (route.params.resource as ResourceKey) : 'enterprises',
)
const config = computed(() => configs[resource.value])
const page = ref<PageResult<BusinessEntity>>({ items: [], total: 0, page: 1, pageSize: 10 })
const loading = ref(false)
const error = ref('')
const selected = ref<BusinessEntity | null>(null)
const detailOpen = ref(false)
const detailLoading = ref(false)
const detailEntity = ref<BusinessEntity | null>(null)
const linkedContract = ref<ServiceContract | null>(null)
const filters = reactive<Record<string, string>>({ status: '', region: '', enterpriseId: '', priority: '' })
const enterprises = ref<Array<{ id: number; enterpriseName: string }>>([])
const products = ref<Array<{ id: number; productName: string; status: string }>>([])
const contracts = ref<ServiceContract[]>([])
const satisfaction = reactive({ score: 5, comment: '' })

// 新建表单
const createOpen = ref(false)
const creating = ref(false)
const enterpriseForm = reactive<CreateEnterprisePayload>({ enterpriseName: '', creditCode: '', industry: '', region: '' })
const productForm = reactive<CreateProductPayload>({
  productCode: '', productName: '', description: '', billingCycle: 'MONTHLY',
  monthlyPrice: 99, targetCustomerType: 'ENTERPRISE',
})
const orderForm = reactive<CreateOrderPayload>({ enterpriseId: 0, productId: 0, quantity: 1, totalAmount: 0, campaignId: null })
const ticketForm = reactive<CreateTicketPayload>({
  enterpriseId: null, contractId: null, title: '', description: '', category: 'CLOUD', priority: 'NORMAL',
})

const canCreate = computed(() => {
  if (!config.value.creatable) return false
  if (resource.value === 'tickets') return session.isAdmin.value || session.isEnterpriseScoped.value || session.profile.value?.roles.includes('SERVICE_AGENT') === true
  if (resource.value === 'orders') return session.isAdmin.value || session.isManager.value
  return session.isAdmin.value
})
const canTransition = computed(() =>
  session.isAdmin.value || session.profile.value?.roles.includes('SERVICE_AGENT') === true,
)
const canRate = computed(() =>
  (session.isAdmin.value || session.isEnterpriseScoped.value)
  && (detailEntity.value as ServiceTicket | null)?.status === 'CLOSED'
  && !(detailEntity.value as ServiceTicket | null)?.satisfied,
)
const rateHint = computed(() => {
  const ticket = detailEntity.value as ServiceTicket | null
  if (!session.isAdmin.value && !session.isEnterpriseScoped.value) return '暂无评价权限'
  if (!ticket || ticket.status !== 'CLOSED') return '工单关闭后可评价'
  if (ticket.satisfied) return '该工单已评价'
  return ''
})
const allowedTargets = computed<string[]>(() => {
  const status = (detailEntity.value as ServiceTicket | null)?.status
  return status ? (TICKET_TRANSITIONS[status] ?? []) : []
})

function rowValue(row: BusinessEntity, prop: string): unknown {
  return (row as unknown as Record<string, unknown>)[prop]
}

function isStatus(prop: string): boolean {
  return prop === 'status' || prop === 'priority' || prop === 'billingCycle'
}

async function load(): Promise<void> {
  loading.value = true
  error.value = ''
  try {
    const params: Record<string, unknown> = {
      page: page.value.page,
      pageSize: page.value.pageSize,
      ...Object.fromEntries(Object.entries(filters).filter(([, value]) => value)),
    }
    page.value = await api.list(resource.value, params)
  } catch (caught) {
    error.value = caught instanceof ApiError ? `${caught.code}: ${caught.message}` : String(caught)
  } finally {
    loading.value = false
  }
}

async function loadOptions(): Promise<void> {
  try {
    const ent = await api.list('enterprises', { page: 1, pageSize: 100 })
    enterprises.value = ent.items.map((item) => ({
      id: (item as EnterpriseCustomer).id,
      enterpriseName: (item as EnterpriseCustomer).enterpriseName,
    }))
    const prod = await api.list('products', { page: 1, pageSize: 100 })
    products.value = prod.items.map((item) => ({
      id: (item as ProductPackage).id,
      productName: (item as ProductPackage).productName,
      status: (item as ProductPackage).status,
    }))
    const con = await api.list('contracts', { page: 1, pageSize: 100 })
    contracts.value = con.items as ServiceContract[]
    if (!orderForm.enterpriseId && enterprises.value.length) {
      orderForm.enterpriseId = enterprises.value[0].id
    }
    if (!orderForm.productId && products.value.length) {
      orderForm.productId = products.value[0].id
    }
  } catch {
    // 选项加载失败不阻塞主列表
  }
}

async function openDetail(row: BusinessEntity): Promise<void> {
  selected.value = row
  detailOpen.value = true
  detailLoading.value = true
  detailEntity.value = null
  linkedContract.value = null
  satisfaction.score = 5
  satisfaction.comment = ''
  try {
    detailEntity.value = await api.detail(resource.value, row.id)
    if (resource.value === 'tickets' && (detailEntity.value as ServiceTicket).contractId) {
      const cid = (detailEntity.value as ServiceTicket).contractId as number
      linkedContract.value = contracts.value.find((c) => c.id === cid) ?? null
    }
  } catch (caught) {
    ElMessage.error(caught instanceof ApiError ? caught.message : String(caught))
  } finally {
    detailLoading.value = false
  }
}

function openCreate(): void {
  if (resource.value === 'tickets') {
    ticketForm.enterpriseId = session.isEnterpriseScoped.value ? (session.profile.value?.enterpriseId ?? null) : (enterprises.value[0]?.id ?? null)
    ticketForm.contractId = null
    ticketForm.title = ''
    ticketForm.description = ''
    ticketForm.category = 'CLOUD'
    ticketForm.priority = 'NORMAL'
  } else if (resource.value === 'orders') {
    orderForm.enterpriseId = enterprises.value[0]?.id ?? 0
    orderForm.productId = products.value[0]?.id ?? 0
    orderForm.quantity = 1
    orderForm.totalAmount = 0
  }
  createOpen.value = true
}

async function submitCreate(): Promise<void> {
  creating.value = true
  try {
    if (resource.value === 'enterprises') await api.createEnterprise(enterpriseForm)
    else if (resource.value === 'products') await api.createProduct(productForm)
    else if (resource.value === 'orders') await api.createOrder(orderForm)
    else if (resource.value === 'tickets') await api.createTicket(ticketForm)
    ElMessage.success(`${config.value.label}创建成功`)
    createOpen.value = false
    await load()
    await loadOptions()
  } catch (caught) {
    ElMessage.error(caught instanceof ApiError ? caught.message : String(caught))
  } finally {
    creating.value = false
  }
}

const visibleContracts = computed(() => {
  if (!ticketForm.enterpriseId) return contracts.value
  return contracts.value.filter((c) => c.enterpriseId === ticketForm.enterpriseId)
})

watch(() => route.params.resource, () => {
  page.value.page = 1
  Object.keys(filters).forEach((key) => { filters[key] = '' })
  void load()
})
onMounted(async () => {
  await loadOptions()
  await load()
  if (route.query.create === '1' && canCreate.value) openCreate()
})
</script>

<template>
  <div class="page">
    <div class="page-head">
      <div>
        <span class="kicker">业务台账 · {{ config.label }}</span>
        <h1 class="page-title">{{ config.label }}</h1>
        <p class="page-desc">{{ config.desc }}</p>
      </div>
      <div>
        <el-button v-if="canCreate" type="primary" @click="openCreate">新建{{ config.label }}</el-button>
        <el-button @click="load" :loading="loading">刷新</el-button>
      </div>
    </div>
    <div class="card">
      <div class="toolbar">
        <el-input v-if="config.filters.includes('region')" v-model="filters.region" placeholder="区域" clearable />
        <el-select v-if="config.filters.includes('enterpriseId') && session.isManager.value" v-model="filters.enterpriseId"
          placeholder="选择负责的企业" clearable style="width: 190px" @change="page.page = 1; load()">
          <el-option v-for="company in enterprises" :key="company.id" :label="company.enterpriseName" :value="String(company.id)" />
        </el-select>
        <el-select v-else-if="config.filters.includes('enterpriseId')" v-model="filters.enterpriseId"
          placeholder="全部企业" clearable style="width: 170px">
          <el-option v-for="company in enterprises" :key="company.id" :label="company.enterpriseName" :value="String(company.id)" />
        </el-select>
        <el-select v-if="config.filters.includes('priority')" v-model="filters.priority" placeholder="优先级" clearable style="width: 130px">
          <el-option v-for="p in ['LOW', 'NORMAL', 'HIGH', 'URGENT']" :key="p" :label="STATUS_LABELS[p]" :value="p" />
        </el-select>
        <el-select v-if="config.filters.includes('status')" v-model="filters.status" placeholder="状态" clearable style="width: 150px">
          <el-option v-for="status in ['OPEN', 'IN_PROGRESS', 'RESOLVED', 'CLOSED', 'PENDING_APPROVAL', 'APPROVED', 'REJECTED', 'ACTIVE', 'EXPIRED', 'ON_SALE']"
            :key="status" :label="STATUS_LABELS[status] ?? status" :value="status" />
        </el-select>
        <el-button type="primary" @click="page.page = 1; load()">筛选</el-button>
      </div>
    </div>
    <div class="card">
      <ErrorState v-if="error" :message="error" @retry="load" />
      <el-table v-else :data="page.items" v-loading="loading" stripe @row-click="openDetail">
        <el-table-column v-for="column in config.columns" :key="column.prop" :prop="column.prop"
          :label="column.label" :width="column.width" min-width="130">
          <template #default="{ row }">
            <StatusTag v-if="isStatus(column.prop)" :value="String(rowValue(row, column.prop) ?? '')" />
            <span v-else>{{ rowValue(row, column.prop) ?? '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column v-if="resource === 'orders' && session.isAdmin.value" label="操作" width="150" fixed="right">
          <template #default="{ row }">
            <el-button v-if="row.status === 'PENDING_APPROVAL'" link type="success" @click.stop="actions.approveOrder(row.id, load)">审批</el-button>
            <el-button v-if="row.status === 'PENDING_APPROVAL'" link type="danger" @click.stop="actions.rejectOrder(row.id, load)">驳回</el-button>
          </template>
        </el-table-column>
      </el-table>
      <div class="pagination">
        <el-pagination v-model:current-page="page.page" :page-size="page.pageSize" :total="page.total"
          layout="total, prev, pager, next" @current-change="load" />
      </div>
    </div>

    <!-- 详情抽屉 -->
    <el-drawer v-model="detailOpen" :title="`${config.label}详情`" size="48%">
      <div v-loading="detailLoading">
        <template v-if="detailEntity">
          <div class="detail-list">
            <div v-for="column in config.columns" :key="column.prop">
              <span>{{ column.label }}</span>
              <b><StatusTag v-if="isStatus(column.prop)" :value="String(rowValue(detailEntity, column.prop) ?? '')" />
                <template v-else>{{ rowValue(detailEntity, column.prop) ?? '—' }}</template></b>
            </div>
            <div v-if="resource === 'orders'"><span>生成合同</span><b>{{ (detailEntity as SalesOrder).status === 'APPROVED' ? '审批时已自动生成' : '待审批后生成' }}</b></div>
          </div>
          <template v-if="resource === 'tickets'">
            <el-divider content-position="left">关联合同</el-divider>
            <div v-if="linkedContract" class="link-card">
              <div><span>关联合同</span><b class="mono">{{ linkedContract.contractNo }}</b></div>
              <div><span>合同金额</span><b>{{ linkedContract.amount }}</b></div>
              <div><span>到期日</span><b class="mono">{{ linkedContract.endDate }}</b></div>
            </div>
            <div v-else class="muted">该工单未关联合同</div>
            <el-divider content-position="left">工单状态</el-divider>
            <div class="transition-bar">
              <StatusTag :value="(detailEntity as ServiceTicket).status" />
              <template v-if="canTransition && allowedTargets.length">
                <el-button v-for="target in allowedTargets" :key="target" type="primary" size="small"
                  @click="actions.transitionTicket(detailEntity.id, target, async () => { detailOpen = false; await load() })">
                  更新为 {{ STATUS_LABELS[target] }}
                </el-button>
              </template>
              <span v-else class="muted">{{ (detailEntity as ServiceTicket).status === 'CLOSED' ? '工单已关闭' : '暂无操作权限' }}</span>
            </div>
            <el-divider content-position="left">满意度评价</el-divider>
            <div v-if="canRate" class="rating">
              <el-rate v-model="satisfaction.score" />
              <el-input v-model="satisfaction.comment" type="textarea" placeholder="评价说明（可选）" />
              <el-button type="primary" @click="actions.submitSatisfaction(detailEntity.id, satisfaction.score, satisfaction.comment, async () => { detailOpen = false; await load() })">提交满意度</el-button>
            </div>
            <div v-else class="muted">{{ rateHint }}</div>
          </template>
        </template>
        <el-empty v-else description="加载详情失败" />
      </div>
    </el-drawer>

    <!-- 新建对话框 -->
    <el-dialog v-model="createOpen" :title="`新建${config.label}`" width="520px">
      <el-form label-width="110px" size="default">
        <template v-if="resource === 'enterprises'">
          <el-form-item label="企业名称"><el-input v-model="enterpriseForm.enterpriseName" placeholder="如：星河科技有限公司" /></el-form-item>
          <el-form-item label="信用代码"><el-input v-model="enterpriseForm.creditCode" placeholder="演示环境可使用虚构编码" /></el-form-item>
          <el-form-item label="行业"><el-input v-model="enterpriseForm.industry" placeholder="如：IT / 制造 / 物流" /></el-form-item>
          <el-form-item label="区域"><el-input v-model="enterpriseForm.region" placeholder="如：华东 / 华南" /></el-form-item>
        </template>
        <template v-else-if="resource === 'products'">
          <el-form-item label="产品编码"><el-input v-model="productForm.productCode" placeholder="如：CLOUD-ECS-PRO" /></el-form-item>
          <el-form-item label="产品名称"><el-input v-model="productForm.productName" /></el-form-item>
          <el-form-item label="描述"><el-input v-model="productForm.description" type="textarea" :rows="2" /></el-form-item>
          <el-form-item label="计费周期">
            <el-select v-model="productForm.billingCycle" style="width: 100%">
              <el-option label="按月" value="MONTHLY" /><el-option label="按年" value="YEARLY" />
            </el-select>
          </el-form-item>
          <el-form-item label="月价"><el-input-number v-model="productForm.monthlyPrice" :min="0.01" :precision="2" style="width: 100%" /></el-form-item>
        </template>
        <template v-else-if="resource === 'orders'">
          <el-form-item label="企业">
            <el-select v-model="orderForm.enterpriseId" style="width: 100%">
              <el-option v-for="e in enterprises" :key="e.id" :label="e.enterpriseName" :value="e.id" />
            </el-select>
          </el-form-item>
          <el-form-item label="产品">
            <el-select v-model="orderForm.productId" style="width: 100%">
              <el-option v-for="p in products.filter(p => p.status === 'ON_SALE')" :key="p.id" :label="p.productName" :value="p.id" />
            </el-select>
          </el-form-item>
          <el-form-item label="数量"><el-input-number v-model="orderForm.quantity" :min="1" style="width: 100%" /></el-form-item>
          <el-form-item label="订单金额">
            <el-text type="info">由服务端按产品价格 × 数量自动计算，无需填写</el-text>
          </el-form-item>
        </template>
        <template v-else-if="resource === 'tickets'">
          <el-form-item label="企业">
            <el-select v-model="ticketForm.enterpriseId" style="width: 100%"
              :disabled="session.isEnterpriseScoped.value">
              <el-option v-for="e in enterprises" :key="e.id" :label="e.enterpriseName" :value="e.id" />
            </el-select>
          </el-form-item>
          <el-form-item label="关联合同">
            <el-select v-model="ticketForm.contractId" clearable placeholder="可选" style="width: 100%">
              <el-option v-for="c in visibleContracts" :key="c.id" :label="c.contractNo" :value="c.id" />
            </el-select>
          </el-form-item>
          <el-form-item label="标题"><el-input v-model="ticketForm.title" placeholder="如：云主机访问异常" /></el-form-item>
          <el-form-item label="描述"><el-input v-model="ticketForm.description" type="textarea" :rows="2" /></el-form-item>
          <el-form-item label="分类">
            <el-select v-model="ticketForm.category" style="width: 100%">
              <el-option v-for="c in ['CLOUD', 'IOT', 'NETWORK', 'ACCOUNT']" :key="c" :label="c" :value="c" />
            </el-select>
          </el-form-item>
          <el-form-item label="优先级">
            <el-select v-model="ticketForm.priority" style="width: 100%">
              <el-option v-for="p in ['LOW', 'NORMAL', 'HIGH', 'URGENT']" :key="p" :label="STATUS_LABELS[p]" :value="p" />
            </el-select>
          </el-form-item>
          <el-form-item label="处理时限"><span class="muted">系统会根据优先级自动计算</span></el-form-item>
        </template>
      </el-form>
      <template #footer>
        <el-button @click="createOpen = false">取消</el-button>
        <el-button type="primary" :loading="creating" @click="submitCreate">创建</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.link-card {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 12px;
  padding: 12px 16px;
  border: 1px solid var(--ops-border);
  border-radius: 8px;
  background: var(--ops-page);
}
.link-card div { display: flex; flex-direction: column; gap: 4px; }
.link-card span { color: var(--ops-text-soft); font-size: 12px; }
.transition-bar { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.rating { display: flex; flex-direction: column; gap: 10px; }
.muted { color: var(--ops-text-soft); font-size: 13px; }
.mono { font-variant-numeric: tabular-nums; }
</style>
