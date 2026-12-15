import { describe, expect, it } from 'vitest'
import { collectMenuCodes, filterMenus, isHiddenMenuPath, stripHiddenMenus } from '../permissions'
import { OMP_MENUS, WMS_MENUS } from '../mock'

describe('B1 悬空菜单锁藏（D0017）', () => {
  it('权限节点保留在菜单树（计数不变），但标记 hidden', () => {
    expect(collectMenuCodes(OMP_MENUS)).toContain('omp.system.print-templates')
    expect(collectMenuCodes(WMS_MENUS)).toContain('wms.outbound.label-swap')
    const find = (nodes: typeof OMP_MENUS, code: string) =>
      nodes.flatMap((n) => [n, ...(n.children ?? [])]).find((n) => n.code === code)
    expect(find(OMP_MENUS, 'omp.system.print-templates')?.hidden).toBe(true)
    expect(find(WMS_MENUS, 'wms.outbound.label-swap')?.hidden).toBe(true)
  })

  it('filterMenus 即使全授予也不展示锁藏节点', () => {
    const all = new Set(collectMenuCodes(OMP_MENUS))
    const codes = collectMenuCodes(filterMenus(OMP_MENUS, all))
    expect(codes).not.toContain('omp.system.print-templates')
    expect(codes).toContain('omp.system.global')
  })

  it('stripHiddenMenus 按 code 剔除（real 后端下发菜单同口径）', () => {
    const real = [
      {
        code: 'wms.outbound',
        title: '出库',
        children: [
          { code: 'wms.outbound.label-swap', title: '换单工作台', path: '/outbound/label-swap' },
          { code: 'wms.outbound.relabel', title: '换标', path: '/outbound/relabel' },
        ],
      },
    ]
    const stripped = stripHiddenMenus(real)
    expect(stripped[0].children?.map((c) => c.code)).toEqual(['wms.outbound.relabel'])
  })

  it('直达路由识别锁藏路径', () => {
    expect(isHiddenMenuPath('/system/print-templates')).toBe(true)
    expect(isHiddenMenuPath('/outbound/label-swap')).toBe(true)
    expect(isHiddenMenuPath('/system/global')).toBe(false)
  })
})
