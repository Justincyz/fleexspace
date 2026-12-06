/**
 * 菜单与权限 —— 规格 §8：三端各有独立权限树（菜单 + 按钮粒度），
 * 角色决定菜单可见性；侧边菜单按「当前账号被授予的权限码」渲染。
 * 注意 §8.2 复刻修正：菜单隐藏 ≠ 权限拦截，服务端仍须逐接口校验；
 * 本模块只负责前端渲染层过滤。
 */

export interface MenuNode {
  /** 权限码，如 'oms.warehouse-service' */
  code: string
  title: string
  path?: string
  children?: MenuNode[]
}

/** 收集一棵菜单树的全部权限码 */
export function collectMenuCodes(nodes: MenuNode[]): string[] {
  const codes: string[] = []
  const walk = (list: MenuNode[]) => {
    for (const node of list) {
      codes.push(node.code)
      if (node.children) walk(node.children)
    }
  }
  walk(nodes)
  return codes
}

/**
 * 按已授予权限码过滤菜单：
 * - 叶子节点：被授予才显示；
 * - 分组节点：自身被授予、或任一子孙可见时显示（子节点按同一规则过滤）。
 */
export function filterMenus(nodes: MenuNode[], granted: ReadonlySet<string>): MenuNode[] {
  const result: MenuNode[] = []
  for (const node of nodes) {
    const children = node.children ? filterMenus(node.children, granted) : undefined
    const selfGranted = granted.has(node.code)
    if (node.children) {
      if (selfGranted || (children && children.length > 0)) {
        result.push({ ...node, children: children ?? [] })
      }
    } else if (selfGranted) {
      result.push({ ...node })
    }
  }
  return result
}
