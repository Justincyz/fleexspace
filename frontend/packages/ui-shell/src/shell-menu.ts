import type { MenuNode } from '@fleex/shared'

/**
 * ShellView 壳层菜单逻辑（§80 登记「壳模板抽取」清扫）：三端壳的
 * 纯逻辑部分抽入 ui-shell，端别模板（顶栏选择器/公告弹窗等）仍各端
 * 自有。语义与抽取前 OMP findByPath / WMS placement 分流逐字一致。
 */

/** 按路由 path 递归找菜单节点（套餐锁定判定等壳层点击逻辑用） */
export function findMenuByPath(nodes: MenuNode[], path: string): MenuNode | undefined {
  for (const node of nodes) {
    if (node.path === path) return node
    if (node.children) {
      const hit = findMenuByPath(node.children, path)
      if (hit) return hit
    }
  }
  return undefined
}

/** 该 path 是否套餐锁定项（菜单可见但不可进入，点击弹升级提示） */
export function isLockedMenuPath(nodes: MenuNode[], path: string): boolean {
  return findMenuByPath(nodes, path)?.locked === true
}

/** 左侧菜单与顶栏入口分流：placement='topbar' 的节点渲染到顶栏 */
export function splitShellMenus(nodes: MenuNode[]): { sidebar: MenuNode[]; topbar: MenuNode[] } {
  return {
    sidebar: nodes.filter((n) => n.placement !== 'topbar'),
    topbar: nodes.filter((n) => n.placement === 'topbar'),
  }
}
