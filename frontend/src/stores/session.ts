import { computed, reactive } from 'vue'
import { clearToken, getToken, setToken } from '@/api/client'
import { resolveRole } from '@/config/roles'
import type { LoginResponse } from '@/types/entities'

const PROFILE_KEY = 'enterprise-ops-profile'

interface SessionState {
  profile: LoginResponse | null
}

function loadProfile(): LoginResponse | null {
  try {
    const raw = sessionStorage.getItem(PROFILE_KEY)
    return raw ? (JSON.parse(raw) as LoginResponse) : null
  } catch {
    return null
  }
}

const state = reactive<SessionState>({ profile: loadProfile() })

export function useSessionStore() {
  const profile = computed(() => state.profile)
  const role = computed(() => resolveRole(state.profile?.roles))
  const isLoggedIn = computed(() => Boolean(getToken() && state.profile))
  const isAdmin = computed(() => state.profile?.roles.includes('OPS_ADMIN') ?? false)
  const isEnterpriseScoped = computed(
    () => state.profile?.roles.includes('ENTERPRISE_ADMIN') ?? false,
  )
  const isManager = computed(
    () => state.profile?.roles.includes('CUSTOMER_MANAGER') ?? false,
  )

  function signIn(login: LoginResponse): void {
    setToken(login.token)
    state.profile = login
    sessionStorage.setItem(PROFILE_KEY, JSON.stringify(login))
  }

  function signOut(): void {
    clearToken()
    state.profile = null
    sessionStorage.removeItem(PROFILE_KEY)
  }

  function scopedParams(params: Record<string, unknown>): Record<string, unknown> {
    const result = { ...params }
    if (isEnterpriseScoped.value && result.enterpriseId == null) {
      result.enterpriseId = state.profile?.enterpriseId ?? undefined
    }
    return result
  }

  return {
    profile,
    role,
    isLoggedIn,
    isAdmin,
    isEnterpriseScoped,
    isManager,
    signIn,
    signOut,
    scopedParams,
  }
}
