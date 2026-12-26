import { reactive } from 'vue'
import {
  ApiError,
  clearAuthToken,
  configureAuthEnd,
  getAuthToken,
  isRealApiMode,
  resolveSessionContext,
  type AuthEnd,
  type LoginResult,
  type SessionContext,
} from '@fleex/shared'

/**
 * 三端共享会话壳（盘点 A22 收口）：原三端各复制一份 session.ts
 * （保存/恢复/清除/服务端重装配/登录判定），现抽为本工厂，端别差异
 * 只剩注入项——存储键、装配源（refreshAssembly：real 模式调本端
 * /auth/me + /auth/menus 装配，mock/无令牌回 null 不动作）、
 * 保存/清除钩子（OMS 公告串行闸重置）。
 *
 * 语义与抽取前一致：重装配以服务端下发替换恢复装配，当前仓/客户
 * 选择仍在下发清单内保留、否则回落首项；装配失败保留恢复的本地
 * 会话（服务端已装配过的会话，绝不回落本地全量菜单防越权呈现），
 * 失败原文落 session.menuError 由壳层明示、不静默；401 会话失效
 * 已由 API 层处置（清会话 + 跳登录），此处只在会话仍在时记原文。
 * sessionContext 为 A23 数值 ID 真源（见 shared session-context）。
 */
export interface SessionState {
  result: LoginResult | null
  /** 菜单重装配失败原文（壳层错误提示用；不落盘，刷新成功即清） */
  menuError: string
  currentWarehouseCode: string
  currentCustomerCode: string
  /** 深挖三十二轮：上下文切换代际——切仓/切客户 bump，三端 Shell 以其
   * 为 router-view key 统一重挂当前页（此前各页不 watch、旧仓数据滞留） */
  contextVersion: number
}

export interface SessionStoreOptions {
  storageKey: string
  /** 本端别（深挖二十八轮：令牌按端分键，同源切端不串令牌） */
  authEnd: AuthEnd
  /** real 模式服务端重装配源；回 null 表示不动作（mock/无会话/无令牌） */
  refreshAssembly?: () => Promise<LoginResult | null>
  onSave?: () => void
  onClear?: () => void
}

export interface SessionStore {
  session: SessionState
  restoreSession: () => void
  saveSession: (result: LoginResult) => void
  updateContext: () => void
  refreshSessionFromServer: () => Promise<void>
  clearSession: () => void
  isLoggedIn: () => boolean
  sessionContext: () => SessionContext
}

/** 装配失败原文格式（与登录页错误区同口径：ApiError 带错误码、其余取 message） */
function formatAssemblyError(error: unknown): string {
  if (error instanceof ApiError) return `${error.message}（${error.code}）`
  if (error instanceof Error) return error.message
  return '会话装配失败'
}

export function createSessionStore(options: SessionStoreOptions): SessionStore {
  configureAuthEnd(options.authEnd)
  const session = reactive<SessionState>({
    result: null,
    menuError: '',
    currentWarehouseCode: '',
    currentCustomerCode: '',
    contextVersion: 0,
  })

  function persist(): void {
    // 深挖二十八轮：存储不可用时不抛——登录已成功却报错、clearSession
    // 在 clearAuthToken 前抛错致令牌不清，均同 api 令牌层 try 口径。
    try {
      sessionStorage.setItem(
        options.storageKey,
        JSON.stringify({
          result: session.result,
          currentWarehouseCode: session.currentWarehouseCode,
          currentCustomerCode: session.currentCustomerCode,
        }),
      )
    } catch {
      // 退化为内存会话（当前页生命周期内有效）
    }
  }

  function restoreSession(): void {
    try {
      const raw = sessionStorage.getItem(options.storageKey)
      if (raw) {
        const parsed = JSON.parse(raw) as SessionState
        // 深挖二十八轮：形状校验——result={} 此前也算已登录、菜单渲染崩
        if (
          !parsed?.result ||
          typeof parsed.result !== 'object' ||
          !Array.isArray(parsed.result.menus)
        ) {
          session.result = null
          return
        }
        session.result = parsed.result
        session.currentWarehouseCode = parsed.currentWarehouseCode ?? ''
        session.currentCustomerCode = parsed.currentCustomerCode ?? ''
      }
    } catch {
      session.result = null
    }
  }

  function saveSession(result: LoginResult): void {
    options.onSave?.()
    session.result = result
    session.menuError = ''
    session.currentWarehouseCode = result.warehouses[0]?.code ?? ''
    session.currentCustomerCode = result.customers[0]?.code ?? ''
    persist()
  }

  function updateContext(): void {
    session.contextVersion += 1
    persist()
  }

  let refreshSeq = 0

  async function refreshSessionFromServer(): Promise<void> {
    // 是否重装配（real 模式/持有令牌）由端别装配源判定并以回 null 表示不动作
    if (session.result === null || !options.refreshAssembly) return
    // 深挖二十八轮：代际守卫——登出/换号后旧装配响应回来不得复活旧会话
    const seq = ++refreshSeq
    const accountAtStart = session.result.profile.account
    try {
      const result = await options.refreshAssembly()
      if (result === null) return
      if (
        seq !== refreshSeq ||
        session.result === null ||
        session.result.profile.account !== accountAtStart
      )
        return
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
      if (session.result !== null) session.menuError = formatAssemblyError(error)
    }
  }

  function clearSession(): void {
    options.onClear?.()
    session.result = null
    session.menuError = ''
    session.currentWarehouseCode = ''
    session.currentCustomerCode = ''
    session.contextVersion = 0
    try {
      sessionStorage.removeItem(options.storageKey)
    } catch {
      // 内存已清；令牌清除在下方独立执行不被存储异常阻断
    }
    // 安全轮：登出/会话失效时本地令牌一并清除（服务端吊销由 ShellView 登出动作尽力通知）
    clearAuthToken()
  }

  function isLoggedIn(): boolean {
    if (session.result === null) return false
    // real 模式必须持有登录签发的令牌才算登录（安全轮严格口径）；mock 模式沿既有口径
    if (isRealApiMode() && getAuthToken() === null) return false
    return true
  }

  function sessionContext(): SessionContext {
    return resolveSessionContext(
      session.result,
      session.currentWarehouseCode,
      session.currentCustomerCode,
    )
  }

  return {
    session,
    restoreSession,
    saveSession,
    updateContext,
    refreshSessionFromServer,
    clearSession,
    isLoggedIn,
    sessionContext,
  }
}
