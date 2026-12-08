/**
 * 菜单与权限 —— 规格 §8：三端各有独立权限树（菜单 + 按钮粒度），
 * 角色决定菜单可见性；侧边菜单按「当前账号被授予的权限码」渲染。
 * 注意 §8.2 复刻修正：菜单隐藏 ≠ 权限拦截，服务端仍须逐接口校验；
 * 本模块只负责前端渲染层过滤。
 */

import { catalogCodeCovers } from './menu-catalog'

export interface MenuNode {
  /** 权限码，如 'oms.warehouse-service' */
  code: string
  title: string
  path?: string
  /**
   * 入口位置：缺省（undefined）为左侧菜单；'topbar' 为顶栏入口。
   * WMS「设置」即此形态——实测不在左侧菜单、是顶栏入口（对应领星 /wms/system/），
   * 权限过滤与授权口径与菜单节点完全一致，只是渲染位置不同。
   */
  placement?: 'topbar'
  /**
   * 套餐锁定：菜单可见、带锁定标记，点击弹套餐升级提示而非进入页面。
   * 实测形态（批次 E）：领星 OMP 序列号管理、公告设置、品牌设置、预警设置即此形态，
   * 仍是正式菜单项、计入菜单计数（QA 第 4 轮 S3-4 差额复核定论）。
   */
  locked?: boolean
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

/**
 * 按后端权限目录授权集过滤菜单（安全轮 · 会话装配接线）：granted 为 /auth/me 下发的
 * 权限目录节点码集（PermissionCatalog 编码），菜单节点经 catalogCodeOf 取得其目录
 * 对应节点后判定（见 menu-catalog.ts）；
 * - 叶子：授权集含菜单码本身（骨架期自由字符串兼容）、或与对应节点同链覆盖
 *   （相等 / 子孙 / 祖先，与服务端校验同口径）时显示；目录中无对应节点
 *   （catalogCodeOf 回 null）的叶子呈现层不设门、恒显示；
 * - 分组：任一子节点可见时显示；或授权集含分组菜单码本身、或恰含其目录对应
 *   节点本身（整组授予且子项无前端页面时）才独立显示——子孙级授予只经子项
 *   显形，不把分组撑成空壳（如授予 OMS 产品库存不点亮仓储服务分组）。
 * 本过滤只收口呈现，授权边界仍在服务端各业务端点（§8.2）。
 */
export function filterMenusByCatalogGrants(
  nodes: MenuNode[],
  granted: ReadonlySet<string>,
  catalogCodeOf: (menuCode: string) => string | null,
): MenuNode[] {
  const leafGranted = (node: MenuNode): boolean => {
    if (granted.has(node.code)) return true
    const catalogCode = catalogCodeOf(node.code)
    return catalogCode !== null && catalogCodeCovers(granted, catalogCode)
  }
  const groupGranted = (node: MenuNode): boolean => {
    if (granted.has(node.code)) return true
    const catalogCode = catalogCodeOf(node.code)
    return catalogCode !== null && granted.has(catalogCode)
  }
  const result: MenuNode[] = []
  for (const node of nodes) {
    const children = node.children
      ? filterMenusByCatalogGrants(node.children, granted, catalogCodeOf)
      : undefined
    if (node.children) {
      if (groupGranted(node) || (children && children.length > 0)) {
        result.push({ ...node, children: children ?? [] })
      }
    } else if (leafGranted(node) || catalogCodeOf(node.code) === null) {
      result.push({ ...node })
    }
  }
  return result
}
