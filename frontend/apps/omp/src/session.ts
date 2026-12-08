import { reactive } from 'vue'
import {
  buildLoginResultFromEmployeeMe,
  clearAuthToken,
  getApiClient,
  getAuthToken,
  getEmployeeMe,
  isRealApiMode,
  type LoginResult,
} from '@fleex/shared'

const STORAGE_KEY = 'fleex-omp-session'

interface SessionState {
  result: LoginResult | null
  currentWarehouseCode: string
  currentCustomerCode: string
}

export const session = reactive<SessionState>({
  result: null,
  currentWarehouseCode: '',
  currentCustomerCode: '',
})

export function restoreSession(): void {
  try {
    const raw = sessionStorage.getItem(STORAGE_KEY)
    if (raw) {
      const parsed = JSON.parse(raw) as SessionState
      session.result = parsed.result
      session.currentWarehouseCode = parsed.currentWarehouseCode
      session.currentCustomerCode = parsed.currentCustomerCode
    }
  } catch {
    session.result = null
  }
}

export function saveSession(result: LoginResult): void {
  session.result = result
  session.currentWarehouseCode = result.warehouses[0]?.code ?? ''
  session.currentCustomerCode = result.customers[0]?.code ?? ''
  persist()
}

export function updateContext(): void {
  persist()
}

/**
 * 刷新恢复会话后的服务端重装配（安全轮·会话装配接线）：real 模式且本地恢复出会话与
 * 令牌时，调 /auth/me 以服务端最新下发（权限集/仓库/客户清单）替换恢复的装配，
 * 当前仓/客户选择仍在下发清单内则保留、否则回落首项。/me 回 401 时 API 层会话失效
 * 处置已接管（清会话 + 跳登录）；其他失败保留恢复的本地会话、不阻塞启动。
 * mock 模式不走本函数（演示会话即装配真源）。
 */
export async function refreshSessionFromServer(): Promise<void> {
  if (!isRealApiMode() || session.result === null) return
  const auth = getAuthToken()
  if (auth === null) return
  try {
    const me = await getEmployeeMe(getApiClient(), 'omp')
    const result = buildLoginResultFromEmployeeMe('omp', me, auth.token)
    const keepWarehouse = result.warehouses.some((w) => w.code === session.currentWarehouseCode)
    const keepCustomer = result.customers.some((c) => c.code === session.currentCustomerCode)
    session.result = result
    session.currentWarehouseCode = keepWarehouse
      ? session.currentWarehouseCode
      : (result.warehouses[0]?.code ?? '')
    session.currentCustomerCode = keepCustomer
      ? session.currentCustomerCode
      : (result.customers[0]?.code ?? '')
    persist()
  } catch {
    // 401 已由 API 层处置；其余失败保留恢复会话（见函数注释）
  }
}

export function clearSession(): void {
  session.result = null
  session.currentWarehouseCode = ''
  session.currentCustomerCode = ''
  sessionStorage.removeItem(STORAGE_KEY)
  // 安全轮：登出/会话失效时本地令牌一并清除（服务端吊销由 ShellView 登出动作尽力通知）
  clearAuthToken()
}

function persist(): void {
  sessionStorage.setItem(
    STORAGE_KEY,
    JSON.stringify({
      result: session.result,
      currentWarehouseCode: session.currentWarehouseCode,
      currentCustomerCode: session.currentCustomerCode,
    }),
  )
}

export function isLoggedIn(): boolean {
  if (session.result === null) return false
  // real 模式必须持有登录签发的令牌才算登录（安全轮严格口径）；mock 模式沿既有口径
  if (isRealApiMode() && getAuthToken() === null) return false
  return true
}
