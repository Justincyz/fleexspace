import { describe, expect, it } from 'vitest'
import { catalogCodeCovers, MENU_CATALOG_CODES } from '../menu-catalog'
import { APP_MENUS } from '../mock'
import { collectMenuCodes } from '../permissions'

/**
 * 前端菜单 ↔ 后端权限目录对应表（安全轮 · 会话装配接线）：
 * - 完备性：三端全部菜单节点在对应表中有条目（缺条目会在装配时被当作无对应节点，
 *   必须以本测试守住逐条登记）；
 * - 目录码同链覆盖判定：相等 / 子孙 / 祖先成立，序号点分边界不串扰、异树不覆盖。
 */
describe('MENU_CATALOG_CODES 完备性', () => {
  it('三端 APP_MENUS 全部节点均有对应条目（值可为 null）', () => {
    const allCodes = [
      ...collectMenuCodes(APP_MENUS.omp),
      ...collectMenuCodes(APP_MENUS.wms),
      ...collectMenuCodes(APP_MENUS.oms),
    ]
    // 162 = 159 基线 + 处置簇接线包（2026-12-08）新增 3 节点：wms.returns.defective
    // （WMS-8.1）、wms.internal.disposition / disposition-states（WMS-4.10）
    expect(allCodes.length).toBe(162)
    for (const code of allCodes) {
      expect(
        Object.prototype.hasOwnProperty.call(MENU_CATALOG_CODES, code),
        `菜单节点 ${code} 缺对应条目`,
      ).toBe(true)
    }
    // 键集 = 菜单节点集 + 页内入口型页面键 3 个（非菜单节点，见 menu-catalog.ts
    // 注记：omp.tools.audit-logs 审计日志查询页经任务中心页内入口进入；
    // omp.system.warning-messages 预警消息队列页经预警设置页内入口进入，
    // 前端预警包 2026-12-08 新增；omp.tools.source-platforms 来源平台维护页
    // 经任务中心页内入口进入，主数据簇接线包 2026-12-09 新增）
    expect(Object.keys(MENU_CATALOG_CODES).length).toBe(allCodes.length + 3)
    expect(MENU_CATALOG_CODES['omp.tools.audit-logs']).toBe('OMP-11.1')
    expect(MENU_CATALOG_CODES['omp.system.warning-messages']).toBe('OMP-7.8')
    expect(MENU_CATALOG_CODES['omp.tools.source-platforms']).toBe('OMP-7.6')
    // 预警设置按权限目录位修正：OMP-7.4「消息推送」（其按钮集 = 规则 CRUD）
    expect(MENU_CATALOG_CODES['omp.system.alert-settings']).toBe('OMP-7.4')
  })

  it('非 null 对应值均为对应端的目录一级/二级码形状', () => {
    for (const [menuCode, catalogCode] of Object.entries(MENU_CATALOG_CODES)) {
      if (catalogCode === null) continue
      const tree = menuCode.split('.')[0]!.toUpperCase()
      expect(catalogCode).toMatch(new RegExp(`^${tree}-\\d+(\\.\\d+)?$`))
    }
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
