<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api } from '@/api/modules'
import { useSessionStore } from '@/stores/session'
import { ApiError } from '@/types/api'
import { DATA_AS_OF } from '@/config/data'

const session = useSessionStore()
const route = useRoute()
const router = useRouter()

const form = reactive({ username: '', password: '' })
const loading = ref(false)
const error = ref('')
const expired = route.query.reason === 'expired'

// 当前 v2 冻结数据里的四个演示角色（另有两个基线 OPS 账号 ops_admin / ops_admin_2，口令相同）。
const demoAccounts = [
  { username: 'demo_ops_admin', label: '平台运营', note: '全局指标 · 台账 · 指标管理 · 审计' },
  { username: 'demo_manager', label: '客户经理', note: '名下企业 · 订单 · 合同 · 工单' },
  { username: 'demo_enterprise_admin', label: '企业管理员', note: '本企业合同 · 报障建单 · 评价' },
  { username: 'demo_service_agent', label: '客服专员', note: '工单受理 · 流转 · 满意度' },
]

function fill(username: string): void {
  form.username = username
  form.password = 'demo-only'
  error.value = ''
}

async function submit(): Promise<void> {
  if (!form.username.trim() || !form.password.trim() || loading.value) return
  loading.value = true
  error.value = ''
  session.signOut()
  try {
    const login = await api.login({ username: form.username.trim(), password: form.password })
    session.signIn(login)
    const redirect = route.query.redirect
    const target = typeof redirect === 'string' && redirect.startsWith('/')
      ? redirect
      : session.role.value.homePath
    await router.push(target)
  } catch (caught) {
    error.value = caught instanceof ApiError && caught.code === 10002
      ? '账号或密码错误，请检查后重试'
      : caught instanceof Error ? caught.message : '登录失败，请稍后重试'
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="login-page">
    <section class="login-aside">
      <div class="aside-top">
        <img class="seal" src="/logo-mark.svg" width="34" height="34" alt="" aria-hidden="true" />
        <div class="aside-brand">
          <strong>企业运营台</strong>
          <span>内部工作台</span>
        </div>
      </div>

      <div class="aside-main">
        <p class="aside-kicker">OPERATIONS DESK · 2026</p>
        <h1>把经营数字、<br />业务台账和每一次查询<br />放在同一个地方。</h1>
        <p class="aside-lead">
          平台运营与四类业务岗位的内部工作台。
        </p>
      </div>

      <div class="snapshot">
        <div class="snapshot-head">
          <span>当前数据</span>
          <span class="mono">截至 {{ DATA_AS_OF }}</span>
        </div>
        <div class="snapshot-grid">
          <div><b>144</b><span>企业客户</span></div>
          <div><b>4,173</b><span>销售订单</span></div>
          <div><b>3,021</b><span>服务合同</span></div>
          <div><b>13,209</b><span>服务工单</span></div>
        </div>
      </div>
    </section>

    <section class="login-pane">
      <div class="login-box">
        <header class="login-head">
          <p class="login-kicker">账号登录</p>
          <h2>欢迎回来</h2>
          <p class="login-note">演示环境，所有账号口令统一为 <code>demo-only</code>。</p>
        </header>

        <el-alert
          v-if="expired"
          type="warning"
          :closable="false"
          show-icon
          title="登录状态已失效，请重新登录"
          class="login-alert"
        />
        <el-form label-position="top" @submit.prevent="submit">
          <el-form-item label="登录名">
            <el-input v-model="form.username" placeholder="请输入登录名" autocomplete="username" />
          </el-form-item>
          <el-form-item label="密码">
            <el-input
              v-model="form.password"
              type="password"
              placeholder="请输入密码"
              autocomplete="current-password"
              show-password
              @keyup.enter="submit"
            />
          </el-form-item>
          <el-alert v-if="error" type="error" :closable="false" show-icon :title="error" class="login-alert" />
          <el-button type="primary" class="submit" :loading="loading" @click="submit">进入工作台</el-button>
        </el-form>

        <div class="demo-block">
          <div class="demo-title">演示账号 <span>点一下填入</span></div>
          <div class="demo-list">
            <button
              v-for="account in demoAccounts"
              :key="account.username"
              type="button"
              class="demo-item"
              :class="{ picked: form.username === account.username }"
              @click="fill(account.username)"
            >
              <span class="demo-info">
                <span class="demo-role">{{ account.label }}</span>
                <span class="demo-note">{{ account.note }}</span>
              </span>
              <span class="demo-user mono">{{ account.username }}</span>
            </button>
          </div>
          <p class="baseline-note">基线 OPS 账号：<span class="mono">ops_admin</span> / <span class="mono">ops_admin_2</span>（同口令）</p>
        </div>
      </div>
    </section>
  </div>
</template>

<style scoped>
.login-page {
  display: grid;
  grid-template-columns: minmax(0, 1.08fr) minmax(440px, 0.92fr);
  min-height: 100vh;
  background: var(--ops-page);
}

.login-aside {
  position: relative;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  padding: 46px clamp(36px, 5vw, 84px) 40px;
  overflow: hidden;
  color: #e9e6d8;
  background-color: #18251f;
  background-image:
    linear-gradient(rgba(255, 255, 255, 0.032) 1px, transparent 1px),
    linear-gradient(90deg, rgba(255, 255, 255, 0.032) 1px, transparent 1px);
  background-size: 52px 52px;
}

.login-aside::after {
  position: absolute;
  right: -120px;
  bottom: -160px;
  width: 460px;
  height: 460px;
  border: 1px solid rgba(214, 189, 138, 0.22);
  border-radius: 50%;
  content: '';
  pointer-events: none;
}

.aside-top {
  position: relative;
  z-index: 1;
  display: flex;
  align-items: center;
  gap: 11px;
}

.seal {
  flex: none;
  width: 34px;
  height: 34px;
  border-radius: 8px;
}

.aside-brand strong {
  display: block;
  font-family: var(--ops-font-serif);
  font-size: 17px;
  font-weight: 600;
  letter-spacing: 0.05em;
}

.aside-brand span {
  display: block;
  margin-top: 2px;
  color: #8da095;
  font-size: 11px;
  letter-spacing: 0.08em;
}

.aside-main {
  position: relative;
  z-index: 1;
  margin: 40px 0 32px;
}

.aside-kicker {
  margin: 0 0 18px;
  color: #9aae9f;
  font-family: var(--ops-font-mono);
  font-size: 11px;
  letter-spacing: 0.16em;
}

.aside-main h1 {
  margin: 0;
  font-family: var(--ops-font-serif);
  font-size: clamp(28px, 3.1vw, 42px);
  font-weight: 600;
  line-height: 1.45;
  letter-spacing: 0.02em;
  color: #f3f0e4;
}

.aside-lead {
  max-width: 520px;
  margin: 22px 0 0;
  color: #a9b9ae;
  font-size: 14px;
  line-height: 1.9;
}

.snapshot {
  position: relative;
  z-index: 1;
  max-width: 560px;
  padding-top: 16px;
  border-top: 1px solid rgba(255, 255, 255, 0.14);
}

.snapshot-head {
  display: flex;
  justify-content: space-between;
  gap: 16px;
  color: #9aae9f;
  font-size: 11.5px;
  letter-spacing: 0.04em;
}

.snapshot-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin: 12px 0 10px;
}

.snapshot-grid b {
  display: block;
  font-family: var(--ops-font-serif);
  font-size: 24px;
  font-weight: 600;
  color: #f0ecde;
  font-variant-numeric: tabular-nums;
}

.snapshot-grid span {
  display: block;
  margin-top: 3px;
  color: #8da095;
  font-size: 11.5px;
}

.snapshot-foot {
  color: #73877b;
  font-size: 11.5px;
}

.login-pane {
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 40px clamp(24px, 5vw, 72px);
  background: var(--ops-page);
}

.login-box {
  width: 100%;
  max-width: 408px;
}

.login-head {
  margin-bottom: 22px;
}

.login-kicker {
  margin: 0 0 8px;
  color: var(--ops-text-faint);
  font-family: var(--ops-font-mono);
  font-size: 11px;
  letter-spacing: 0.14em;
}

.login-head h2 {
  margin: 0;
  font-family: var(--ops-font-serif);
  font-size: 28px;
  font-weight: 600;
  letter-spacing: 0.02em;
}

.login-note {
  margin: 8px 0 0;
  color: var(--ops-text-soft);
  font-size: 12.5px;
}

.login-note code {
  padding: 1px 5px;
  border: 1px solid var(--ops-border);
  border-radius: 3px;
  background: #f8f4ea;
  font-family: var(--ops-font-mono);
  font-size: 11.5px;
}

.login-alert {
  margin-bottom: 14px;
}

.submit {
  width: 100%;
  height: 40px;
  margin-top: 4px;
  letter-spacing: 0.04em;
}

.demo-block {
  margin-top: 28px;
  padding-top: 18px;
  border-top: 1px solid var(--ops-border);
}

.demo-title {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  margin-bottom: 8px;
  color: var(--ops-text);
  font-size: 12.5px;
  font-weight: 500;
}

.demo-title span {
  color: var(--ops-text-faint);
  font-size: 11.5px;
  font-weight: 400;
}

.demo-list {
  display: grid;
  gap: 4px;
}

.demo-item {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  align-items: center;
  gap: 14px;
  width: 100%;
  padding: 8px 9px;
  border: 1px solid transparent;
  border-radius: 4px;
  background: transparent;
  color: var(--ops-text);
  font-family: inherit;
  text-align: left;
  cursor: pointer;
}

.demo-item:hover,
.demo-item.picked {
  border-color: var(--ops-border);
  background: #f8f4ea;
}

.demo-info {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.demo-role {
  font-size: 12.5px;
  font-weight: 500;
}

.demo-user {
  color: var(--ops-text-soft);
  font-size: 11.5px;
  white-space: nowrap;
}

.demo-note {
  overflow: hidden;
  color: var(--ops-text-faint);
  font-size: 11px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.baseline-note {
  margin: 12px 0 0;
  color: var(--ops-text-faint);
  font-size: 11.5px;
}

.baseline-note .mono {
  color: var(--ops-text-soft);
  font-size: 11px;
}

@media (max-width: 980px) {
  .login-page {
    grid-template-columns: minmax(0, 1fr);
  }

  .login-aside {
    padding: 28px 24px 26px;
  }

  .aside-main {
    margin: 24px 0 20px;
  }

  .aside-main h1 {
    font-size: 26px;
  }

  .aside-lead,
  .snapshot-foot {
    display: none;
  }

  .login-pane {
    padding: 26px 24px 44px;
  }
}

@media (max-width: 520px) {
  .demo-note {
    display: none;
  }

  .snapshot-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
