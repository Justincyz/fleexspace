import {
  buildLoginResultFromOmsMe,
  getApiClient,
  getAuthToken,
  getOmsMe,
  getOmsMenus,
  isRealApiMode,
} from '@fleex/shared'
import { createSessionStore } from '@fleex/ui-shell'
import { resetAnnouncementGate } from './dialogGate'

/**
 * OMS 会话壳（A22 抽共享壳）：保存/恢复/重装配/上下文语义在
 * @fleex/ui-shell createSessionStore，本文件只注入端别装配源
 * （real 模式 /api/oms/auth/me + /auth/menus 双下发，mock/无令牌
 * 回 null 不动作）与公告串行闸重置钩子（登录/登出防跨账号残留）。
 */
const store = createSessionStore({
  storageKey: 'fleex-oms-session',
  authEnd: 'oms',
  onSave: resetAnnouncementGate,
  onClear: resetAnnouncementGate,
  refreshAssembly: async () => {
    if (!isRealApiMode()) return null
    const auth = getAuthToken()
    if (auth === null) return null
    const client = getApiClient()
    const me = await getOmsMe(client)
    const menus = await getOmsMenus(client)
    return buildLoginResultFromOmsMe(me, menus, auth.token)
  },
})

export const session = store.session
export const restoreSession = store.restoreSession
export const saveSession = store.saveSession
export const updateContext = store.updateContext
export const refreshSessionFromServer = store.refreshSessionFromServer
export const clearSession = store.clearSession
export const isLoggedIn = store.isLoggedIn
export const sessionContext = store.sessionContext
