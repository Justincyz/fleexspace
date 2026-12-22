import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import WarehouseView from '../views/WarehouseView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 深挖十一轮·前端：仓库库区/库位写面（此前只读回读，新建/删除无入口）。
 * real 走契约 POST/DELETE zones/locations；mock 本地引擎同语义
 * （重码拦截、系统对象不可删）。
 */
function ok<T>(data: T) {
  return { code: '0', message: 'ok', data }
}

async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}

const WAREHOUSE = {
  id: 31,
  code: 'MUSEWH11',
  name: '十一轮仓',
  type: 'SELF_OPERATED',
  currency: 'USD',
  timezone: 'America/Los_Angeles',
  address: 'LA',
  enabled: true,
}

describe('OMP 仓库库区/库位写面', () => {
  beforeEach(() => {
    seedSession({ profile: { account: 'omp-admin' } as never })
  })
  afterEach(() => {
    resetApiConfig()
    vi.unstubAllGlobals()
    document.body.innerHTML = ''
  })

  it('real：新建库区/库位走 POST 落表，删除走 DELETE', async () => {
    configureApi({ mode: 'real' })
    const calls: Array<{ url: string; method: string; body?: string }> = []
    let zones = [
      {
        id: 7,
        warehouseId: 31,
        code: 'AQ01',
        type: 'POSITIVE',
        enabled: true,
        systemVirtual: false,
      },
    ]
    let locations = [{ id: 9, zoneId: 7, code: 'KW01', enabled: true, systemVirtual: false }]
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        const method = init?.method ?? 'GET'
        calls.push({ url, method, body: init?.body as string })
        let data: unknown = null
        if (url.endsWith('/api/omp/warehouses')) data = [WAREHOUSE]
        else if (url.endsWith('/warehouses/31/zones') && method === 'GET') data = zones
        else if (url.endsWith('/warehouses/31/zones') && method === 'POST') {
          const body = JSON.parse(init?.body as string)
          data = {
            id: 8,
            warehouseId: 31,
            code: body.code,
            type: body.type,
            enabled: true,
            systemVirtual: false,
          }
          zones = [...zones, data as (typeof zones)[0]]
        } else if (url.includes('/zones/') && url.endsWith('/locations') && method === 'GET') {
          data = url.includes('/zones/7/') ? locations : []
        } else if (url.endsWith('/zones/8/locations') && method === 'POST') {
          const body = JSON.parse(init?.body as string)
          data = { id: 10, zoneId: 8, code: body.code, enabled: true, systemVirtual: false }
          locations = [...locations, data as (typeof locations)[0]]
        } else if (url.endsWith('/locations/9') && method === 'DELETE') {
          locations = locations.filter((l) => l.id !== 9)
        }
        return new Response(JSON.stringify(ok(data)), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }),
    )
    const wrapper = await mountPage(WarehouseView, { tab: 'locations' })
    await settle()
    expect(wrapper.find('[data-testid="omp-warehouse-zones-table"]').text()).toContain('AQ01')

    // 新建库区
    await wrapper.find('[data-testid="omp-warehouse-zone-create"]').trigger('click')
    await settle()
    const zoneHost = document.querySelector(
      '[data-testid="omp-warehouse-zone-code-input"]',
    ) as HTMLElement
    const zoneCode = (
      zoneHost.tagName === 'INPUT' ? zoneHost : zoneHost.querySelector('input')
    ) as HTMLInputElement
    zoneCode.value = 'AQ11'
    zoneCode.dispatchEvent(new Event('input'))
    await nextTick()
    ;(
      document.querySelector('[data-testid="omp-warehouse-zone-dialog-confirm"]') as HTMLElement
    ).click()
    await settle()
    expect(calls.some((c) => c.method === 'POST' && c.url.endsWith('/warehouses/31/zones'))).toBe(
      true,
    )
    expect(wrapper.find('[data-testid="omp-warehouse-zones-table"]').text()).toContain('AQ11')

    // 新建库位（默认首个库区 AQ01 时改选 AQ11 由弹窗选择器决定，此处断言 POST 发出）
    await wrapper.find('[data-testid="omp-warehouse-location-create"]').trigger('click')
    await settle()
    const locHost = document.querySelector(
      '[data-testid="omp-warehouse-location-code-input"]',
    ) as HTMLElement
    const locCode = (
      locHost.tagName === 'INPUT' ? locHost : locHost.querySelector('input')
    ) as HTMLInputElement
    locCode.value = 'KW11'
    locCode.dispatchEvent(new Event('input'))
    await nextTick()
    ;(
      document.querySelector('[data-testid="omp-warehouse-location-dialog-confirm"]') as HTMLElement
    ).click()
    await settle()
    expect(calls.some((c) => c.method === 'POST' && /\/zones\/\d+\/locations$/.test(c.url))).toBe(
      true,
    )

    // 删除库位 KW01（确认框）
    await wrapper.find('[data-testid="omp-warehouse-location-row-delete-KW01"]').trigger('click')
    await settle()
    const confirmBtn = document.querySelector(
      '[data-testid="omp-warehouse-location-delete-dialog"] .el-button--primary',
    ) as HTMLElement
    confirmBtn?.click()
    await settle()
    expect(calls.some((c) => c.method === 'DELETE' && c.url.endsWith('/locations/9'))).toBe(true)
  })

  it('mock：新建库区落表、重码拦截、系统库区删除禁用', async () => {
    const wrapper = await mountPage(WarehouseView, { tab: 'locations' })
    await settle()
    const systemDelete = wrapper.find('[data-testid="omp-warehouse-zone-row-delete-Virtual_Zone"]')
    expect(systemDelete.exists()).toBe(true)
    expect((systemDelete.element as HTMLButtonElement).disabled).toBe(true)

    await wrapper.find('[data-testid="omp-warehouse-zone-create"]').trigger('click')
    await settle()
    const zoneHost = document.querySelector(
      '[data-testid="omp-warehouse-zone-code-input"]',
    ) as HTMLElement
    const zoneCode = (
      zoneHost.tagName === 'INPUT' ? zoneHost : zoneHost.querySelector('input')
    ) as HTMLInputElement
    zoneCode.value = 'MUSEAQ01'
    zoneCode.dispatchEvent(new Event('input'))
    await nextTick()
    ;(
      document.querySelector('[data-testid="omp-warehouse-zone-dialog-confirm"]') as HTMLElement
    ).click()
    await settle()
    // 重码拦截：弹窗仍在、表内仍恰一行 MUSEAQ01
    expect(document.querySelector('[data-testid="omp-warehouse-zone-dialog"]')).not.toBeNull()
    const rows =
      wrapper.find('[data-testid="omp-warehouse-zones-table"]').text().split('MUSEAQ01').length - 1
    expect(rows).toBe(1)
  })
})
