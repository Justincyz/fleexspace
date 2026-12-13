import { afterEach, describe, expect, it } from 'vitest'
import HomeView from '../views/HomeView.vue'
import { mountPage, seedSession } from './helpers'
import { session } from '../session'

/**
 * WMS 首页概览卡 data-testid（B10 收尾补标）：当前仓库/待处理队列/
 * 建设进度三卡有稳定 testid，供 QA 页面腿只用 testid 定位。
 */

afterEach(() => {
  document.body.innerHTML = ''
})

function byTestId(id: string): HTMLElement | null {
  return document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
}

describe('WMS 首页 · 本仓作业概览', () => {
  it('三张概览卡可按 testid 定位，当前仓与时区口径随卡呈现', async () => {
    seedSession()
    await mountPage(HomeView)
    const warehouseCard = byTestId('wms-home-warehouse-card')
    expect(warehouseCard?.textContent).toContain('当前仓库')
    expect(warehouseCard?.textContent).toContain('MUSETEST自营仓（MUSEZIYING）')
    expect(warehouseCard?.textContent).toContain('America/Los_Angeles')
    expect(byTestId('wms-home-queue-card')?.textContent).toContain('待处理队列')
    expect(byTestId('wms-home-progress-card')?.textContent).toContain('建设进度')
  })

  it('D-53-02：空时区整卡不消失，明示未配置按 UTC 显示', async () => {
    seedSession()
    if (session.result?.warehouses[0]) session.result.warehouses[0].timeZone = ''
    await mountPage(HomeView)
    const warehouseCard = byTestId('wms-home-warehouse-card')
    expect(warehouseCard).not.toBeNull()
    expect(warehouseCard?.textContent).toContain('当前仓库')
    expect(warehouseCard?.textContent).toContain('时区未配置，按 UTC 显示')
  })

  it('D-53-02：非法时区整卡不消失，明示未配置按 UTC 显示', async () => {
    seedSession()
    if (session.result?.warehouses[0]) session.result.warehouses[0].timeZone = 'Not/AZone'
    await mountPage(HomeView)
    const warehouseCard = byTestId('wms-home-warehouse-card')
    expect(warehouseCard).not.toBeNull()
    expect(warehouseCard?.textContent).toContain('时区未配置，按 UTC 显示')
    expect(warehouseCard?.textContent).not.toContain('Not/AZone')
  })
})
