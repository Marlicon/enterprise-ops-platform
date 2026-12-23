import axios, { type AxiosRequestConfig, type AxiosResponse } from 'axios'
import { ApiError, type Result } from '@/types/api'

export const TOKEN_KEY = 'enterprise-ops-token'

export function getToken(): string | null {
  return sessionStorage.getItem(TOKEN_KEY)
}

export function setToken(token: string): void {
  sessionStorage.setItem(TOKEN_KEY, token)
}

export function clearToken(): void {
  sessionStorage.removeItem(TOKEN_KEY)
}

const http = axios.create({
  baseURL: import.meta.env.VITE_API_BASE_URL ?? '/api/v1',
  timeout: 20000,
})

http.interceptors.request.use((config) => {
  const token = getToken()
  const isLoginRequest = config.url?.endsWith('/auth/login')
  if (token && !isLoginRequest) {
    config.headers.Authorization = token
  }
  const requestId = config.data && typeof config.data === 'object'
    ? (config.data as { requestId?: unknown }).requestId
    : undefined
  if (typeof requestId === 'string' && requestId) {
    config.headers['X-Request-Id'] = requestId
  }
  return config
})

function isLoginRequest(url?: string): boolean {
  return Boolean(url?.endsWith('/auth/login'))
}

http.interceptors.response.use(
  (response: AxiosResponse<Result<unknown>>) => {
    const body = response.data
    if (body && typeof body.code === 'number' && body.code !== 0) {
      // 登录接口返回 10002 表示账号或密码错误，不能当成会话过期，否则登录页会被重置。
      if (body.code === 10002 && !isLoginRequest(response.config.url)) {
        clearToken()
        window.dispatchEvent(new Event('auth:expired'))
      }
      throw new ApiError(body.code, body.message || '请求失败', body.requestId,
        body.reason ?? undefined, body.retryable ?? false)
    }
    return response
  },
  (error: unknown) => {
    if (axios.isAxiosError(error)) {
      if (error.response?.status === 401) {
        clearToken()
        if (!isLoginRequest(error.config?.url)) {
          window.dispatchEvent(new Event('auth:expired'))
        }
      }
      const body = error.response?.data as Result<unknown> | undefined
      if (body && typeof body.code === 'number') {
        return Promise.reject(new ApiError(body.code, body.message || '请求失败', body.requestId,
          body.reason ?? undefined, body.retryable ?? false))
      }
    }
    return Promise.reject(error)
  },
)

export async function request<T>(config: AxiosRequestConfig): Promise<Result<T>> {
  const response = await http.request<Result<T>>(config)
  return response.data
}

export async function fetchData<T>(config: AxiosRequestConfig): Promise<T> {
  return (await request<T>(config)).data
}
