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
  /**
   * 锁藏（D0017 B1）：菜单不展示、路由不落占位页，权限节点保留
   * （权限树计数不变）；与套餐锁定（可见+标记）不同。待真实需求/
   * 字段级证据出现再建页并解除。
   */
  hidden?: boolean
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
    if (node.hidden || HIDDEN_MENU_CODES.has(node.code)) continue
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
 * 页内入口键可见性（后端 §58 起随 /auth/menus 下发；mock 模式由本地装配同语义
 * 生成，见 mock.ts）：入口键不是菜单节点（如 OMP 审计日志页经任务中心页内入口
 * 进入），其可见性由装配层逐键判定，页面只消费本结构、不再本地推导。
 */
export interface PageEntryVisibility {
  code: string
  catalogCode: string | null
  visible: boolean
}

/**
 * 页内入口键是否可见：装配结果中有该键条目时以其 visible 为准；无条目
 * （旧落盘会话未含本字段、页面独立挂载未装配会话）时回落 true——保持既有
 * 入口呈现，real 模式正式装配恒逐键下发全集，不存在无条目情形。
 */
export function pageEntryVisible(
  entries: readonly PageEntryVisibility[] | undefined,
  code: string,
): boolean {
  const entry = entries?.find((e) => e.code === code)
  return entry === undefined ? true : entry.visible
}

/**
 * 锁藏菜单 code 全集（D0017 B1）：WMS-3.12 换单工作台、OMP-7.9 打印模板。
 * real 模式菜单由后端下发（节点保留），前端按 code 剔除展示；
 * mock 树同节点另标 hidden。权限授予/计数不受影响。
 */
export const HIDDEN_MENU_CODES: ReadonlySet<string> = new Set([
  'omp.system.print-templates',
  'omp.pricing.rent', // D0019 B14 仓租费占位锁藏
  'wms.outbound.label-swap',
])

/** 锁藏菜单直达路径（路由落占位时明示未开放） */
export const HIDDEN_MENU_PATHS: ReadonlySet<string> = new Set([
  '/system/print-templates',
  '/pricing/rent', // D0019 B14
  '/outbound/label-swap',
])

export function isHiddenMenuPath(path: string): boolean {
  return HIDDEN_MENU_PATHS.has(path)
}

/** 剔除锁藏节点（递归；分组子项全剔除且自身非叶子时保留分组口径同 filterMenus） */
export function stripHiddenMenus(nodes: MenuNode[]): MenuNode[] {
  const result: MenuNode[] = []
  for (const node of nodes) {
    if (node.hidden || HIDDEN_MENU_CODES.has(node.code)) continue
    result.push(
      node.children ? { ...node, children: stripHiddenMenus(node.children) } : { ...node },
    )
  }
  return result
}
