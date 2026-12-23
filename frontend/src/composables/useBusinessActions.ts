import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from '@/api/modules'
import { ApiError } from '@/types/api'
import { useSessionStore } from '@/stores/session'

/**
 * 业务写操作的统一入口：工作台与列表页共用，避免审批/流转/评价逻辑重复。
 * 所有确认弹窗、Toast 与错误提示都在这里收口。
 */
export function useBusinessActions() {
  const session = useSessionStore()

  /** 后端错误码优先用后端中文文案；旧版本英文文案做兜底映射。 */
  const MESSAGE_FALLBACK: Record<string, string> = {
    'request validation failed': '请求参数不合法',
    'only closed tickets can receive satisfaction': '工单未关闭，仅已关闭工单可评价',
    'satisfaction score must be between 1 and 5': '评分需在 1 到 5 之间',
    'ticket satisfaction has already been submitted': '该工单已提交满意度评价',
  }

  function message(caught: unknown): string {
    if (!(caught instanceof ApiError)) {
      return caught instanceof Error ? caught.message : String(caught)
    }
    return MESSAGE_FALLBACK[caught.message] ?? caught.message
  }

  async function approveOrder(id: number, onDone: () => void | Promise<void>): Promise<void> {
    try {
      await ElMessageBox.confirm('确认审批通过该订单？审批后将自动生成服务合同。', '订单审批')
      await api.approveOrder(id)
      ElMessage.success('订单已审批，服务合同已生成')
      await onDone()
    } catch (caught) {
      if (caught !== 'cancel' && !(caught instanceof Error && caught.message === 'cancel')) {
        ElMessage.error(message(caught))
      }
    }
  }

  async function rejectOrder(id: number, onDone: () => void | Promise<void>): Promise<void> {
    try {
      await ElMessageBox.confirm('确认驳回该订单？', '订单驳回', { type: 'warning' })
      await api.rejectOrder(id)
      ElMessage.success('订单已驳回')
      await onDone()
    } catch (caught) {
      if (caught !== 'cancel' && !(caught instanceof Error && caught.message === 'cancel')) {
        ElMessage.error(message(caught))
      }
    }
  }

  async function transitionTicket(id: number, target: string,
                                  onDone: () => void | Promise<void>): Promise<void> {
    try {
      await api.transitionTicket(id, target)
      ElMessage.success(`工单状态已更新为 ${STATUS_LABELS[target] ?? target}`)
      await onDone()
    } catch (caught) {
      ElMessage.error(message(caught))
    }
  }

  async function submitSatisfaction(id: number, score: number, comment: string,
                                    onDone: () => void | Promise<void>): Promise<void> {
    try {
      await api.submitSatisfaction(id, score, comment || undefined)
      ElMessage.success('满意度已提交')
      await onDone()
    } catch (caught) {
      ElMessage.error(message(caught))
    }
  }

  return { approveOrder, rejectOrder, transitionTicket, submitSatisfaction, session }
}

/** 工单相邻流转规则，与后端 ServiceTicketStatus 一致。 */
export const TICKET_TRANSITIONS: Record<string, string[]> = {
  OPEN: ['IN_PROGRESS'],
  IN_PROGRESS: ['RESOLVED'],
  RESOLVED: ['CLOSED'],
  CLOSED: [],
}

export const STATUS_LABELS: Record<string, string> = {
  OPEN: '待受理', IN_PROGRESS: '处理中', RESOLVED: '已解决', CLOSED: '已关闭',
  PENDING_APPROVAL: '待审批', APPROVED: '已审批', REJECTED: '已驳回',
  ACTIVE: '生效中', EXPIRED: '已到期', ON_SALE: '在售', DRAFT: '草稿', OFF_SALE: '停售',
  LOW: '低', NORMAL: '普通', HIGH: '高', URGENT: '紧急',
  ENABLED: '启用', DISABLED: '停用',
  ALLOW: '通过', BLOCK: '拦截', DENIED: '无权限', COST_REJECTED: '超出限制', TIMEOUT: '查询超时', FAILED: '失败', PASS: '通过',
}
