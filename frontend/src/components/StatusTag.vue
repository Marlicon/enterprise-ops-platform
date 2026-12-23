<script setup lang="ts">
import { computed } from 'vue'

const props = defineProps<{ value?: string | null }>()

const LABELS: Record<string, string> = {
  PENDING_APPROVAL: '待审批',
  APPROVED: '已审批',
  REJECTED: '已驳回',
  CANCELLED: '已取消',
  QUALIFIED: '已确认',
  PROPOSAL: '方案阶段',
  ACTIVE: '生效中',
  EXPIRED: '已到期',
  TERMINATED: '已终止',
  NORMAL: '正常',
  INACTIVE: '停用',
  ENABLED: '已启用',
  DISABLED: '已停用',
  ON_SALE: '在售',
  OFF_SALE: '已下架',
  OPEN: '待受理',
  IN_PROGRESS: '处理中',
  RESOLVED: '已解决',
  CLOSED: '已关闭',
  URGENT: '紧急',
  HIGH: '高',
  MEDIUM: '中',
  LOW: '低',
  ALLOWED: '通过',
  BLOCKED: '拦截',
  DENIED: '无权限',
  COST_REJECTED: '超出限制',
  TIMEOUT: '查询超时',
  FAILED: '失败',
  DRIFT: '口径不一致',
  PASS: '通过',
}

const upper = computed(() => (props.value ?? '').toUpperCase())
const text = computed(() => LABELS[upper.value] ?? props.value ?? '—')

const type = computed(() => {
  if (['APPROVED', 'ACTIVE', 'ENABLED', 'ON_SALE', 'CLOSED', 'RESOLVED', 'NORMAL', 'ALLOWED', 'PASS'].includes(upper.value)) {
    return 'success'
  }
  if (['PENDING_APPROVAL', 'IN_PROGRESS', 'QUALIFIED', 'PROPOSAL', 'OPEN', 'MEDIUM', 'DRIFT'].includes(upper.value)) {
    return 'warning'
  }
  if (['REJECTED', 'CANCELLED', 'EXPIRED', 'TERMINATED', 'OFF_SALE', 'DISABLED', 'INACTIVE', 'BLOCKED', 'DENIED', 'COST_REJECTED', 'TIMEOUT', 'FAILED', 'URGENT', 'HIGH'].includes(upper.value)) {
    return 'danger'
  }
  return 'info'
})
</script>

<template>
  <span class="tag" :class="`tag--${type}`" :title="props.value || undefined">
    <i class="tag-dot" aria-hidden="true"></i>{{ text }}
  </span>
</template>

<style scoped>
.tag {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 0 7px 0 6px;
  border: 1px solid transparent;
  border-radius: 3px;
  font-size: 11.5px;
  line-height: 20px;
  white-space: nowrap;
}

.tag-dot {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: currentColor;
}

.tag--success {
  border-color: #cfdfd5;
  background: #eff4f0;
  color: #2f6b4f;
}

.tag--warning {
  border-color: #e4d7be;
  background: #f8f3e8;
  color: #8a5e1e;
}

.tag--danger {
  border-color: #e5c8c0;
  background: #f9efeb;
  color: #a8432e;
}

.tag--info {
  border-color: #ddd7cb;
  background: #f5f2eb;
  color: #6a675d;
}
</style>
