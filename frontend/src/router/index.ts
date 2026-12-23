import { createRouter, createWebHashHistory, type RouteRecordRaw } from 'vue-router'
import MainLayout from '@/layouts/MainLayout.vue'
import { useSessionStore } from '@/stores/session'
import type { ResourceKey } from '@/config/roles'

const routes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'login',
    component: () => import('@/views/LoginView.vue'),
    meta: { public: true, title: '登录' },
  },
  {
    path: '/',
    component: MainLayout,
    children: [
      {
        path: '',
        name: 'workspace',
        component: () => import('@/views/WorkspaceView.vue'),
        meta: { title: '工作台' },
      },
      {
        path: 'overview',
        name: 'overview',
        component: () => import('@/views/OverviewView.vue'),
        meta: { title: '运营总览', requiresAdmin: true },
      },
      {
        path: 'query',
        name: 'query',
        component: () => import('@/views/QueryView.vue'),
        meta: { title: '指标分析' },
      },
      {
        path: 'metrics',
        name: 'metrics',
        component: () => import('@/views/MetricsView.vue'),
        meta: { title: '指标管理', requiresAdmin: true },
      },
      {
        path: 'audits',
        name: 'audits',
        component: () => import('@/views/AuditView.vue'),
        meta: { title: '审计中心', requiresAdmin: true },
      },
      {
        path: 'entities/:resource',
        name: 'entities',
        component: () => import('@/views/EntitiesView.vue'),
        meta: { title: '业务数据' },
      },
      {
        path: 'anomalies',
        name: 'anomalies',
        component: () => import('@/views/AnomaliesView.vue'),
        meta: { title: '运行异常', requiresAdmin: true },
      },
    ],
  },
  { path: '/:pathMatch(.*)*', redirect: '/' },
]

export const router = createRouter({
  history: createWebHashHistory(),
  routes,
})

router.beforeEach((to) => {
  const session = useSessionStore()
  if (!to.meta.public && !session.isLoggedIn.value) {
    return { name: 'login', query: { redirect: to.fullPath } }
  }
  if (to.name === 'login' && session.isLoggedIn.value) {
    return { path: session.role.value.homePath }
  }
  // 平台运营的默认落地页是“运营总览”，其它角色是各自的工作台。
  if (to.name === 'workspace' && session.role.value.code === 'OPS_ADMIN') {
    return { name: 'overview' }
  }
  if (to.meta.requiresAdmin && !session.isAdmin.value) {
    return { name: 'workspace' }
  }
  if (to.name === 'entities') {
    const resource = to.params.resource as ResourceKey
    if (!session.role.value.resources.includes(resource)) {
      return { name: 'workspace' }
    }
  }
  return true
})
