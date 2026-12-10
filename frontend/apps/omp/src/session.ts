import { reactive } from 'vue'
import {
  ApiError,
  buildLoginResultFromEmployeeMe,
  clearAuthToken,
  getApiClient,
  getAuthToken,
  getEmployeeMe,
  getEmployeeMenus,
  isRealApiMode,
  type LoginResult,
} from '@fleex/shared'

const STORAGE_KEY = 'fleex-omp-session'

interface SessionState {
  result: LoginResult | null
  /** 菜单重装配失败原文（壳层错误提示用；不落盘，刷新成功即清） */
  menuError: string
  currentWarehouseCode: string
  currentCustomerCode: string
}

export const session = reactive<SessionState>({
  result: null,
  menuError: '',
  currentWarehouseCode: '',
  currentCustomerCode: '',
})

/** 装配失败原文格式（与登录页错误区同口径：ApiError 带错误码、其余取 message） */
function formatAssemblyError(error: unknown): string {
  if (error instanceof ApiError) return `${error.message}（${error.code}）`
  if (error instanceof Error) return error.message
  return '会话装配失败'
}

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
  session.menuError = ''
  session.currentWarehouseCode = result.warehouses[0]?.code ?? ''
  session.currentCustomerCode = result.customers[0]?.code ?? ''
  persist()
}

export function updateContext(): void {
  persist()
}

/**
 * 刷新恢复会话后的服务端重装配（安全轮·会话装配接线；2026-12-09 菜单目录消费包
 * 改版）：real 模式且本地恢复出会话与令牌时，调 /auth/me + /auth/menus 双下发以
 * 服务端最新装配（权限集/仓库/客户清单与菜单树）替换恢复的装配，当前仓/客户选择
 * 仍在下发清单内则保留、否则回落首项。/me 回 401 时 API 层会话失效处置已接管
 * （清会话 + 跳登录）；其他失败保留恢复的本地会话（它本就是服务端已装配过的
 * 会话，绝不回落本地全量菜单防越权呈现），但失败原文落 session.menuError 由壳层
 * 错误提示明示、不静默。mock 模式不走本函数（演示会话即装配真源）。
 */
export async function refreshSessionFromServer(): Promise<void> {
  if (!isRealApiMode() || session.result === null) return
  const auth = getAuthToken()
  if (auth === null) return
  try {
    const client = getApiClient()
    const me = await getEmployeeMe(client, 'omp')
    const menus = await getEmployeeMenus(client, 'omp')
    const result = buildLoginResultFromEmployeeMe(me, menus, auth.token)
    const keepWarehouse = result.warehouses.some((w) => w.code === session.currentWarehouseCode)
    const keepCustomer = result.customers.some((c) => c.code === session.currentCustomerCode)
    session.result = result
    session.menuError = ''
    session.currentWarehouseCode = keepWarehouse
      ? session.currentWarehouseCode
      : (result.warehouses[0]?.code ?? '')
    session.currentCustomerCode = keepCustomer
      ? session.currentCustomerCode
      : (result.customers[0]?.code ?? '')
    persist()
  } catch (error) {
    // 401 已由 API 层处置（会话已清）；其余失败保留恢复会话并明示原文（见函数注释）
    if (session.result !== null) session.menuError = formatAssemblyError(error)
  }
}

export function clearSession(): void {
  session.result = null
  session.menuError = ''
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
