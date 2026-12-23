export type RoleCode = 'OPS_ADMIN' | 'SERVICE_AGENT' | 'CUSTOMER_MANAGER' | 'ENTERPRISE_ADMIN'

export type ResourceKey = 'enterprises' | 'products' | 'orders' | 'contracts' | 'tickets'

export interface Shortcut {
  label: string
  path: string
}

export interface RoleProfile {
  code: RoleCode
  label: string
  scope: string
  /** 登录后默认落点：平台运营进“运营总览”，其他角色进各自工作台 */
  homePath: string
  workspaceTitle: string
  workspaceIntro: string
  resources: ResourceKey[]
  showAudit: boolean
  showMetrics: boolean
  shortcuts: Shortcut[]
}

const PROFILES: Record<RoleCode, RoleProfile> = {
  OPS_ADMIN: {
    code: 'OPS_ADMIN',
    label: '运营管理员',
    scope: '平台运营',
    homePath: '/overview',
    workspaceTitle: '运营工作台',
    workspaceIntro: '平台运行概览与待办事项',
    resources: ['enterprises', 'products', 'orders', 'contracts', 'tickets'],
    showAudit: true,
    showMetrics: true,
    shortcuts: [
      { label: '处理待审批订单', path: '/entities/orders' },
      { label: '查看超时工单', path: '/entities/tickets' },
      { label: '维护指标', path: '/metrics' },
      { label: '查看查询记录', path: '/audits' },
    ],
  },
  SERVICE_AGENT: {
    code: 'SERVICE_AGENT',
    label: '客服专员',
    scope: '客户服务',
    homePath: '/',
    workspaceTitle: '客服工单台',
    workspaceIntro: '聚焦待处理与超期工单',
    resources: ['tickets', 'enterprises'],
    showAudit: false,
    showMetrics: false,
    shortcuts: [
      { label: '处理待办工单', path: '/entities/tickets' },
      { label: '查询客户信息', path: '/entities/enterprises' },
    ],
  },
  CUSTOMER_MANAGER: {
    code: 'CUSTOMER_MANAGER',
    label: '客户经理',
    scope: '客户经营',
    homePath: '/',
    workspaceTitle: '客户经理工作台',
    workspaceIntro: '负责客户与订单进展',
    resources: ['enterprises', 'orders', 'contracts', 'tickets'],
    showAudit: false,
    showMetrics: false,
    shortcuts: [
      { label: '新建销售订单', path: '/entities/orders?create=1' },
      { label: '查看负责客户', path: '/entities/enterprises' },
      { label: '跟进销售订单', path: '/entities/orders' },
      { label: '查询业务数据', path: '/query' },
    ],
  },
  ENTERPRISE_ADMIN: {
    code: 'ENTERPRISE_ADMIN',
    label: '企业管理员',
    scope: '本企业服务',
    homePath: '/',
    workspaceTitle: '企业服务台',
    workspaceIntro: '本企业合同与服务进展',
    resources: ['contracts', 'tickets'],
    showAudit: false,
    showMetrics: false,
    shortcuts: [
      { label: '报障建单', path: '/entities/tickets?create=1' },
      { label: '查看本企业工单', path: '/entities/tickets' },
      { label: '查看本企业合同', path: '/entities/contracts' },
    ],
  },
}

const PRIORITY: RoleCode[] = ['OPS_ADMIN', 'SERVICE_AGENT', 'CUSTOMER_MANAGER', 'ENTERPRISE_ADMIN']

export function resolveRole(roles: string[] | undefined): RoleProfile {
  for (const code of PRIORITY) {
    if (roles?.includes(code)) return PROFILES[code]
  }
  return PROFILES.ENTERPRISE_ADMIN
}
