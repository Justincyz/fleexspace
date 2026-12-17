import { computed, type ComputedRef } from 'vue'
import { collectMenuCodes } from '@fleex/shared'
import { session } from './session'

/**
 * OMP 高危按钮呈现门（D0019 B16④：按钮级权限先接高危动作——删除/作废/
 * 发布/充值，其余维持页面级）：以会话装配菜单集（real 后端 /auth/menus
 * 权威下发、mock 本地过滤，同源）判定所属功能面节点是否在集内；不在集内
 * 不呈现高危按钮。无会话/装配缺失（页面独立挂载）回落呈现，授权边界仍在服务端
 * 逐接口校验（规格 §8.2，菜单隐藏≠权限拦截）。按钮级目录码未逐项下发前
 * 不臆造码位，先以功能面节点收口。
 */
export function useMenuGate(menuCode: string): ComputedRef<boolean> {
  return computed(() => {
    const result = session.result
    if (!result || result.menus.length === 0) return true
    return collectMenuCodes(result.menus).includes(menuCode)
  })
}
