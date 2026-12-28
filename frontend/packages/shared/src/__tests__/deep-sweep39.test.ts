import { describe, expect, it } from 'vitest'
import {
  announcementAttachmentSummaryText,
  createApiClient,
  getOmpAnnouncementAttachmentSummary,
  getOmsAnnouncementAttachmentSummary,
  mockAnnouncementAttachmentSummary,
} from '../api'
import { MENU_CATALOG_CODES } from '../menu-catalog'
import { OMP_MENUS } from '../mock'
import { stripHiddenMenus, type MenuNode } from '../permissions'

/**
 * 深挖三十九轮前端（backend §159，契约 OMP v1.0.64 / OMS v1.0.45）：
 * - PDA 设备管理菜单行（menu-catalog 166，omp.system.pda-devices ↔
 *   OMP-7.12）：前端镜像在系统设置下、路由 /tools/pda-devices、不被
 *   锁藏剔除；real 授权可见性由后端 /auth/menus 按 OMP-7.12 下发，
 *   前端不臆造、不补发未授权菜单。
 * - 公告附件 summary 容量呈现：OMP/OMS wrapper 路径与定界、mock 与
 *   清单同源、呈现文案不臆造上限。
 */

function findMenu(nodes: MenuNode[], code: string): MenuNode | undefined {
  for (const node of nodes) {
    if (node.code === code) return node
    const hit = node.children ? findMenu(node.children, code) : undefined
    if (hit) return hit
  }
  return undefined
}

describe('深挖三十九轮 · PDA 菜单呈现与公告附件 summary', () => {
  it('PDA 菜单行镜像：对应表 OMP-7.12、mock 菜单系统设置下、路由对齐、不被锁藏剔除', () => {
    expect(MENU_CATALOG_CODES['omp.system.pda-devices']).toBe('OMP-7.12')
    const node = findMenu(OMP_MENUS, 'omp.system.pda-devices')
    expect(node?.title).toBe('PDA设备管理')
    expect(node?.path).toBe('/tools/pda-devices')
    // 授权可见性前端侧：下发即呈现（stripHiddenMenus 不剔除），未下发不补发
    expect(findMenu(stripHiddenMenus(OMP_MENUS), 'omp.system.pda-devices')).toBeDefined()
    const withoutGrant = OMP_MENUS.map((n) => ({
      ...n,
      children: n.children?.filter((c) => c.code !== 'omp.system.pda-devices'),
    }))
    expect(findMenu(stripHiddenMenus(withoutGrant), 'omp.system.pda-devices')).toBeUndefined()
  })

  it('公告附件 summary wrapper：OMP 路径与 OMS account 定界', async () => {
    const calls: string[] = []
    const client = createApiClient({
      baseUrl: 'http://x',
      tenantId: '7',
      fetchFn: async (url: string) => {
        calls.push(url)
        return new Response(
          JSON.stringify({
            code: '0', message: 'ok',
            data: { count: 2, totalSizeBytes: 2048, maxCount: 10, maxFileSizeBytes: 10485760, remainingCount: 8 },
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        )
      },
    })
    const omp = await getOmpAnnouncementAttachmentSummary(client, 42)
    expect(omp.remainingCount).toBe(8)
    const oms = await getOmsAnnouncementAttachmentSummary(client, 'devcust', 42)
    expect(oms.count).toBe(2)
    expect(calls[0]).toContain('/api/omp/announcements/42/attachments/summary')
    expect(calls[1]).toContain('/api/oms/announcements/42/attachments/summary')
    expect(calls[1]).toContain('account=devcust')
  })

  it('mock summary 与清单同源同上限，文案呈现份数/总量/剩余/单文件上限', () => {
    const summary = mockAnnouncementAttachmentSummary([
      { sizeBytes: 1024 },
      { sizeBytes: 2048 },
    ] as never)
    expect(summary).toEqual({
      count: 2,
      totalSizeBytes: 3072,
      maxCount: 10,
      maxFileSizeBytes: 10 * 1024 * 1024,
      remainingCount: 8,
    })
    const text = announcementAttachmentSummaryText(summary)
    expect(text).toContain('2/10')
    expect(text).toContain('还可上传 8 份')
    expect(text).toContain('10.0MB')
  })
})
