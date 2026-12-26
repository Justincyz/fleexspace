import {
  buildLoginResultFromEmployeeMe,
  getApiClient,
  getAuthToken,
  getEmployeeMe,
  getEmployeeMenus,
  isRealApiMode,
} from '@fleex/shared'
import { createSessionStore } from '@fleex/ui-shell'

/**
 * WMS 会话壳（A22 抽共享壳）：保存/恢复/重装配/上下文语义在
 * @fleex/ui-shell createSessionStore，本文件只注入端别装配源——
 * real 模式调 /api/wms/auth/me + /auth/menus 双下发装配
 * （backend §22.1/§58），mock/无令牌回 null 不动作。
 */
const store = createSessionStore({
  storageKey: 'fleex-wms-session',
  authEnd: 'wms',
  refreshAssembly: async () => {
    if (!isRealApiMode()) return null
    const auth = getAuthToken()
    if (auth === null) return null
    const client = getApiClient()
    const me = await getEmployeeMe(client, 'wms')
    const menus = await getEmployeeMenus(client, 'wms')
    return buildLoginResultFromEmployeeMe(me, menus, auth.token)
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
