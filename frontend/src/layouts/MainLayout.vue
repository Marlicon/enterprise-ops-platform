<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessageBox } from 'element-plus'
import { useSessionStore } from '@/stores/session'
import type { ResourceKey } from '@/config/roles'
import { DATA_AS_OF } from '@/config/data'

const session = useSessionStore()
const route = useRoute()
const router = useRouter()

const resourceLabels: Record<ResourceKey, string> = {
  enterprises: '企业客户',
  products: '产品套餐',
  orders: '销售订单',
  contracts: '服务合同',
  tickets: '服务工单',
}

interface NavItem {
  label: string
  path: string
}

interface NavGroup {
  label: string
  items: NavItem[]
}

const groups = computed<NavGroup[]>(() => {
  const role = session.role.value
  const ledgerItems: NavItem[] = role.resources.map((key) => ({
    label: resourceLabels[key],
    path: `/entities/${key}`,
  }))
  // 运行异常是平台级自动检测结果，只给平台运营看（与 /overview、/metrics 一致）。
  if (role.code === 'OPS_ADMIN') ledgerItems.push({ label: '运行异常', path: '/anomalies' })
  const list: NavGroup[] = [
    {
      label: '概览',
      items: [{ label: role.code === 'OPS_ADMIN' ? '运营总览' : '工作台', path: role.homePath }],
    },
    {
      label: '分析',
      items: [{ label: '指标分析', path: '/query' }],
    },
    {
      label: '业务台账',
      items: ledgerItems,
    },
  ]
  const manage: NavItem[] = []
  if (role.showMetrics) manage.push({ label: '指标管理', path: '/metrics' })
  if (role.showAudit) manage.push({ label: '审计中心', path: '/audits' })
  if (manage.length) list.push({ label: '管理', items: manage })
  return list
})

const pageTitle = computed(() => {
  if (route.name === 'entities') {
    const key = route.params.resource as ResourceKey
    return `业务台账 / ${resourceLabels[key] ?? ''}`
  }
  return (route.meta.title as string | undefined) ?? '工作台'
})

function isActive(path: string): boolean {
  if (path === '/') return route.path === '/'
  return route.path === path || route.path.startsWith(`${path}/`)
}

function go(path: string): void {
  if (route.fullPath !== path) void router.push(path)
}

async function logout(): Promise<void> {
  try {
    await ElMessageBox.confirm('确认退出当前账号？', '退出登录', {
      confirmButtonText: '退出',
      cancelButtonText: '取消',
      type: 'warning',
    })
  } catch {
    return
  }
  session.signOut()
  void router.push({ name: 'login' })
}
</script>

<template>
  <div class="shell">
    <aside class="aside">
      <button class="brand" type="button" @click="go(session.role.value.homePath)">
        <img class="brand-mark" src="/logo-mark.svg" width="34" height="34" alt="" aria-hidden="true" />
        <span class="brand-copy">
          <strong>企业运营台</strong>
          <small>运营数据工作台</small>
        </span>
      </button>

      <nav class="nav" aria-label="主导航">
        <div v-for="group in groups" :key="group.label" class="nav-group">
          <div class="nav-label">{{ group.label }}</div>
          <button
            v-for="item in group.items"
            :key="item.path"
            type="button"
            class="nav-item"
            :class="{ active: isActive(item.path) }"
            :aria-current="isActive(item.path) ? 'page' : undefined"
            @click="go(item.path)"
          >
            <span class="nav-dot" aria-hidden="true"></span>
            <span class="nav-text">{{ item.label }}</span>
          </button>
        </div>
      </nav>

      <div class="aside-foot">
        <div class="foot-label">数据日期</div>
        <div class="foot-date">截至 {{ DATA_AS_OF }}</div>
        <div class="foot-note">冻结数据 · 只读</div>
      </div>
    </aside>

    <div class="main-wrap">
      <header class="topbar">
        <div class="crumb">
          <span class="crumb-root">企业运营平台</span>
          <span class="crumb-sep">/</span>
          <span class="crumb-current">{{ pageTitle }}</span>
        </div>
        <div class="top-right">
          <span class="snapshot-chip"><i class="chip-dot" aria-hidden="true"></i>数据截至 {{ DATA_AS_OF }}</span>
          <div class="user-block">
            <span class="user-name">{{ session.profile.value?.displayName ?? '未登录' }}</span>
            <span class="user-role">{{ session.role.value.label }} · {{ session.role.value.scope }}</span>
          </div>
          <button type="button" class="exit-btn" @click="logout">退出</button>
        </div>
      </header>
      <main class="main">
        <router-view />
      </main>
    </div>
  </div>
</template>

<style scoped>
.shell {
  min-height: 100vh;
  background: var(--ops-page);
}

.aside {
  position: fixed;
  inset: 0 auto 0 0;
  z-index: 20;
  display: flex;
  flex-direction: column;
  width: 220px;
  padding: 22px 14px 16px;
  overflow: hidden;
  color: var(--ops-sidebar-text);
  background: var(--ops-sidebar);
}

.brand {
  display: flex;
  align-items: center;
  gap: 11px;
  width: 100%;
  margin-bottom: 6px;
  padding: 2px 8px 18px;
  border: 0;
  border-bottom: 1px solid rgba(255, 255, 255, 0.08);
  background: transparent;
  color: #f2efe6;
  text-align: left;
  cursor: pointer;
}

.brand-mark {
  flex: none;
  width: 34px;
  height: 34px;
  border-radius: 8px;
}

.brand-copy strong {
  display: block;
  font-family: var(--ops-font-serif);
  font-size: 17px;
  font-weight: 600;
  letter-spacing: 0.04em;
}

.brand-copy small {
  display: block;
  margin-top: 3px;
  color: #7f9488;
  font-size: 11px;
  letter-spacing: 0.06em;
}

.nav {
  flex: 1;
  overflow-y: auto;
  padding-top: 2px;
}

.nav-label {
  padding: 16px 10px 6px;
  color: #6f8378;
  font-size: 10.5px;
  letter-spacing: 0.18em;
}

.nav-item {
  position: relative;
  display: flex;
  align-items: center;
  gap: 9px;
  width: 100%;
  padding: 8px 10px;
  border: 0;
  border-radius: 4px;
  background: transparent;
  color: var(--ops-sidebar-text);
  font-family: inherit;
  font-size: 13.5px;
  text-align: left;
  cursor: pointer;
}

.nav-item:hover {
  background: rgba(255, 255, 255, 0.045);
  color: #f1eee3;
}

.nav-item.active {
  background: rgba(255, 255, 255, 0.075);
  color: #ffffff;
}

.nav-item.active::before {
  position: absolute;
  top: 8px;
  bottom: 8px;
  left: 0;
  width: 2px;
  border-radius: 2px;
  background: var(--ops-gold);
  content: '';
}

.nav-dot {
  flex: none;
  width: 4px;
  height: 4px;
  border-radius: 50%;
  background: #5b7066;
}

.nav-item.active .nav-dot {
  background: var(--ops-gold);
}

.aside-foot {
  margin-top: 12px;
  padding: 14px 10px 2px;
  border-top: 1px solid rgba(255, 255, 255, 0.08);
}

.foot-label {
  color: #6f8378;
  font-size: 10.5px;
  letter-spacing: 0.16em;
}

.foot-version {
  display: none;
}

.foot-date {
  margin-top: 5px;
  color: #e9e2cf;
  font-family: var(--ops-font-serif);
  font-size: 18px;
  font-weight: 600;
  letter-spacing: 0.02em;
  font-variant-numeric: tabular-nums;
}

.foot-note {
  margin-top: 3px;
  color: #7f9488;
  font-size: 11px;
}

.main-wrap {
  display: flex;
  flex-direction: column;
  min-height: 100vh;
  margin-left: 220px;
}

.topbar {
  position: sticky;
  top: 0;
  z-index: 10;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 24px;
  height: 64px;
  padding: 0 34px;
  border-bottom: 1px solid var(--ops-border);
  background: rgba(242, 238, 228, 0.94);
  backdrop-filter: blur(6px);
}

.crumb {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  font-size: 13px;
}

.crumb-root {
  color: var(--ops-text-faint);
}

.crumb-sep {
  color: #b8b09f;
}

.crumb-current {
  overflow: hidden;
  color: var(--ops-text);
  font-weight: 500;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.top-right {
  display: flex;
  align-items: center;
  gap: 18px;
}

.snapshot-chip {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  padding: 5px 10px;
  border: 1px solid var(--ops-border);
  border-radius: 999px;
  color: var(--ops-text-soft);
  font-size: 11.5px;
  white-space: nowrap;
}

.chip-dot {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--ops-copper);
}

.user-block {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  line-height: 1.35;
}

.user-name {
  color: var(--ops-text);
  font-size: 13px;
  font-weight: 500;
}

.user-role {
  color: var(--ops-text-faint);
  font-size: 11px;
}

.exit-btn {
  padding: 4px 0;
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

.exit-btn:hover {
  color: var(--ops-danger);
}

.main {
  flex: 1;
  min-width: 0;
}

@media (max-width: 1080px) {
  .aside {
    width: 64px;
    padding: 16px 8px 12px;
  }

  .brand {
    justify-content: center;
    padding: 0 0 14px;
  }

  .brand-copy,
  .nav-label,
  .nav-text,
  .aside-foot {
    display: none;
  }

  .nav-item {
    justify-content: center;
    padding: 10px 0;
  }

  .nav-dot {
    width: 6px;
    height: 6px;
  }

  .main-wrap {
    margin-left: 64px;
  }

  .topbar {
    padding: 0 18px;
  }

  .snapshot-chip {
    display: none;
  }
}
</style>
