import { computed, type ComputedRef } from 'vue'
import {
  catalogCodeCovers,
  collectMenuCodes,
  isRealApiMode,
  MENU_CATALOG_CODES,
} from '@fleex/shared'
import { session } from './session'

/**
 * OMS 页面/入口呈现门（D-48-01 修复抽共用，口径源 = 转运页 canCreate 先例，
 * frontend README §47）：按菜单节点判定当前会话是否可见该功能面。
 * - real 模式：只读登录会话装配出的菜单集（后端 /auth/menus 权威下发，与壳层
 *   同源）——节点在集内即门开。等价性：后端装配对管理员全量直通
 *   （SessionAssemblyService.omsMenus → MenuCatalog.fullMenus），对子账号以同一
 *   角色菜单权限集过滤菜单树，其叶子判定（MenuCatalog.leafGranted）与下方
 *   mock 腿逐字同构（菜单码直命中，或目录码同链覆盖——相等/子孙/祖先），
 *   且所查节点均为叶子、目录码非空，故「节点在集内」与 /me 权限集判定恒等价。
 *   装配缺失（menus 为空）即门关，不回落本地目录表（防越权呈现）。
 * - mock 模式：管理员直通；子账号按 /me 权限集 + 本地对应表
 *   （MENU_CATALOG_CODES）同链覆盖判定。
 * 呈现层收口而已，授权边界仍在服务端（D0004 角色断言 / 账号归属范围）。
 */
export function useMenuGate(menuCode: string): ComputedRef<boolean> {
  const realMode = isRealApiMode()
  return computed(() => {
    const result = session.result
    if (!result) return false
    if (realMode) return collectMenuCodes(result.menus).includes(menuCode)
    if (result.profile.accountType !== 'customer_sub') return true
    const granted = new Set(result.permissions)
    if (granted.has(menuCode)) return true
    const catalog = MENU_CATALOG_CODES[menuCode]
    return catalog !== null && catalog !== undefined && catalogCodeCovers(granted, catalog)
  })
}
