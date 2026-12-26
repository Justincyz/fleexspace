import { computed, type ComputedRef } from 'vue'
import { collectMenuCodes } from '@fleex/shared'
import { session } from './session'

/**
 * WMS 页面呈现门（深挖三十六轮工单面首用，与 OMP menu-gate 同口径）：
 * 以会话装配菜单集（real 后端 /auth/menus 权威下发、mock 本地过滤，
 * 同源）判定功能面节点是否在集内；不在集内整页收起。无会话/装配
 * 缺失（页面独立挂载）回落呈现，授权边界仍在服务端逐接口校验
 * （规格 §8.2，菜单隐藏≠权限拦截；WMS 工单另有本仓归属守卫）。
 */
export function useMenuGate(menuCode: string): ComputedRef<boolean> {
  return computed(() => {
    const result = session.result
    if (!result || result.menus.length === 0) return true
    return collectMenuCodes(result.menus).includes(menuCode)
  })
}
