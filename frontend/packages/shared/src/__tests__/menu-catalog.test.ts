import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'
import { describe, expect, it } from 'vitest'
import { catalogCodeCovers, MENU_CATALOG_CODES } from '../menu-catalog'
import { APP_MENUS } from '../mock'
import { collectMenuCodes, type MenuNode } from '../permissions'

/**
 * 前端菜单目录基线完备性（2026-12-09 菜单目录消费包改版）：
 * - 后端 §58 起菜单↔目录映射收归后端权威（menu-catalog.tsv 种子），前端本地
 *   菜单树（mock.ts APP_MENUS）+ 对应表（MENU_CATALOG_CODES）降为后端基线的
 *   前端镜像（mock 模式装配与本断言在用，real 模式改消费 /auth/menus 下发）；
 * - 本断言把本地镜像与后端基线夹具（fleex-app 测试资源
 *   menu-catalog-frontend-baseline.tsv，与后端种子同为 166 行 9 列）逐行逐字段
 *   比对：节点集/父子/标题/路由/呈现位置/锁定标记/对应目录码/页内入口键任一
 *   漂移即红——变更须前端本地、后端种子、基线夹具三方同步（后端
 *   MenuCatalogBaselineTest 自其侧守住种子 ≡ 夹具）；
 * - 目录码同链覆盖判定：相等 / 子孙 / 祖先成立，序号点分边界不串扰、异树不覆盖
 *   （mock 页内入口推导与 OMS 转运页建单门仍在用）。
 */

const BASELINE_PATH = fileURLToPath(
  new URL(
    '../../../../../backend/fleex-app/src/test/resources/menu-catalog-frontend-baseline.tsv',
    import.meta.url,
  ),
)

function readBaselineRows(): string[][] {
  return readFileSync(BASELINE_PATH, 'utf-8')
    .split('\n')
    .filter((line) => line !== '' && !line.startsWith('#'))
    .map((line) => line.split('\t'))
}

/** 本地镜像 → 基线行序提取：端序 OMP → WMS → OMS；菜单节点 DFS 先序（父先于子），页内入口键随后（对应表插入序）。 */
function extractLocalRows(): string[][] {
  const rows: string[][] = []
  const ends = [
    ['omp', 'OMP'],
    ['wms', 'WMS'],
    ['oms', 'OMS'],
  ] as const
  for (const [app, end] of ends) {
    const walk = (nodes: MenuNode[], parent: string) => {
      for (const node of nodes) {
        rows.push([
          end,
          'MENU',
          node.code,
          parent,
          node.title,
          node.path ?? '',
          node.placement ?? '',
          node.locked ? 'true' : '',
          MENU_CATALOG_CODES[node.code] ?? '',
        ])
        if (node.children) walk(node.children, node.code)
      }
    }
    walk(APP_MENUS[app], '')
    const treeCodes = new Set(collectMenuCodes(APP_MENUS[app]))
    for (const code of Object.keys(MENU_CATALOG_CODES)) {
      if (!code.startsWith(`${app}.`) || treeCodes.has(code)) continue
      rows.push([end, 'PAGE_ENTRY', code, '', '', '', '', '', MENU_CATALOG_CODES[code] ?? ''])
    }
  }
  return rows
}

describe('菜单目录基线完备性（本地镜像 ≡ 后端基线夹具）', () => {
  it('三端 APP_MENUS 全部节点在对应表中有条目（值可为 null）', () => {
    const allCodes = [
      ...collectMenuCodes(APP_MENUS.omp),
      ...collectMenuCodes(APP_MENUS.wms),
      ...collectMenuCodes(APP_MENUS.oms),
    ]
    expect(allCodes.length).toBe(163) // 深挖三十九轮 +PDA设备管理菜单行（OMP-7.12）
    for (const code of allCodes) {
      expect(
        Object.prototype.hasOwnProperty.call(MENU_CATALOG_CODES, code),
        `菜单节点 ${code} 缺对应条目`,
      ).toBe(true)
    }
    // 键集 = 菜单节点集 + 页内入口型页面键 3 个（omp.tools.audit-logs /
    // omp.system.warning-messages / omp.tools.source-platforms，见 menu-catalog.ts 注记）
    expect(Object.keys(MENU_CATALOG_CODES).length).toBe(allCodes.length + 3)
  })

  it('本地菜单树 + 对应表与后端基线夹具逐行逐字段一致（166 行）', () => {
    const baseline = readBaselineRows()
    expect(baseline.length).toBe(166)
    expect(extractLocalRows()).toEqual(baseline)
  })

  it('关键对应值钉：页内入口键与预警设置目录位', () => {
    expect(MENU_CATALOG_CODES['omp.tools.audit-logs']).toBe('OMP-11.1')
    expect(MENU_CATALOG_CODES['omp.system.warning-messages']).toBe('OMP-7.8')
    expect(MENU_CATALOG_CODES['omp.tools.source-platforms']).toBe('OMP-7.6')
    // 预警设置按权限目录位修正：OMP-7.4「消息推送」（其按钮集 = 规则 CRUD）
    expect(MENU_CATALOG_CODES['omp.system.alert-settings']).toBe('OMP-7.4')
  })
})

describe('catalogCodeCovers 同链判定', () => {
  it('相等、子孙授予、祖先授予均覆盖', () => {
    expect(catalogCodeCovers(new Set(['OMP-1.1']), 'OMP-1.1')).toBe(true)
    expect(catalogCodeCovers(new Set(['OMP-1.1.3']), 'OMP-1.1')).toBe(true)
    expect(catalogCodeCovers(new Set(['OMP-1']), 'OMP-1.1')).toBe(true)
  })

  it('序号点分边界不串扰：OMP-12 与 OMP-1.2 互不覆盖', () => {
    expect(catalogCodeCovers(new Set(['OMP-12']), 'OMP-1.2')).toBe(false)
    expect(catalogCodeCovers(new Set(['OMP-1.2']), 'OMP-12')).toBe(false)
    expect(catalogCodeCovers(new Set(['OMP-12.1']), 'OMP-1')).toBe(false)
  })

  it('异树与自由字符串不覆盖目录节点', () => {
    expect(catalogCodeCovers(new Set(['WMS-1.1']), 'OMP-1.1')).toBe(false)
    expect(catalogCodeCovers(new Set(['ME-A-NODE']), 'OMP-1.1')).toBe(false)
    expect(catalogCodeCovers(new Set(), 'OMP-1.1')).toBe(false)
  })
})
