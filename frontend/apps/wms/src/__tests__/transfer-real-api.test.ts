import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import TransferView from '../views/TransferView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * WMS 移库页 real 模式（D-49-01 修复 2026-12-12）：库位目录供目标选择器
 * （只列启用、排除系统虚拟位与停用位，TC-WP03-006 选择器腿）、库位库存
 * 供源行、执行串联创建 + 完成两段 REST（载荷逐字）、完成段失败保留
 * 在途移库单重试入口、创建 400 原文落错误区。以契约形状 stub fetch 在
 * 客户端边界断言；真后端验收 = QA 去 fixme 转绿。
 */

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

function ok<T>(data: T) {
  return { code: '0', message: 'ok', data }
}

async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}

function byTestId(id: string): HTMLElement {
  const el = document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
  if (!el) throw new Error(`未找到元素：${id}`)
  return el
}

function maybeTestId(id: string): HTMLElement | null {
  return document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
}

async function pickSelectOption(selectTestId: string, optionText: string) {
  const select = byTestId(selectTestId)
  select.click()
  await settle()
  const popperId = select.querySelector('input')?.getAttribute('aria-controls')
  const scope = (popperId && document.getElementById(popperId)) || document.body
  const item = Array.from(scope.querySelectorAll('.el-select-dropdown__item')).find((o) =>
    o.textContent?.includes(optionText),
  )
  if (!item) throw new Error(`未找到下拉选项：${optionText}`)
  ;(item as HTMLElement).click()
  await settle()
}

async function openSelectOptions(selectTestId: string): Promise<string[]> {
  const select = byTestId(selectTestId)
  select.click()
  await settle()
  const popperId = select.querySelector('input')?.getAttribute('aria-controls')
  const scope = (popperId && document.getElementById(popperId)) || document.body
  return Array.from(scope.querySelectorAll('.el-select-dropdown__item')).map(
    (o) => o.textContent ?? '',
  )
}

const LOCATIONS = [
  {
    id: 101,
    code: 'DEVWH01-KW01',
    zoneId: 1,
    zoneCode: 'A01',
    zoneType: 'POSITIVE',
    warehouseId: 21,
    enabled: true,
    systemVirtual: false,
  },
  {
    id: 102,
    code: 'DEVWH01-KW02',
    zoneId: 2,
    zoneCode: 'A02',
    zoneType: 'DEFECTIVE',
    warehouseId: 21,
    enabled: true,
    systemVirtual: false,
  },
  {
    id: 103,
    code: 'Virtual_Location',
    zoneId: 3,
    zoneCode: 'Virtual_Zone',
    zoneType: 'POSITIVE',
    warehouseId: 21,
    enabled: true,
    systemVirtual: true,
  },
  {
    id: 104,
    code: 'DEVWH01-KW99',
    zoneId: 1,
    zoneCode: 'A01',
    zoneType: 'POSITIVE',
    warehouseId: 21,
    enabled: false,
    systemVirtual: false,
  },
]

const STOCK_PAGE = {
  items: [
    {
      id: 501,
      customerId: 11,
      warehouseId: 21,
      productId: 31,
      locationId: 101,
      batchNo: '2026-12-04',
      expiryDate: null,
      quality: 'POSITIVE',
      qtyTotal: 7,
      qtyAvailable: 7,
      qtyLocked: 0,
      qtyInTransit: 0,
    },
  ],
  total: 1,
  page: 0,
  size: 200,
}

const TRANSFER = {
  id: 55,
  fromInventoryId: 501,
  toLocationId: 102,
  customerId: 11,
  warehouseId: 21,
  productId: 31,
  batchNo: '2026-12-04',
  expiryDate: null,
  fromQuality: 'POSITIVE',
  toQuality: 'DEFECTIVE',
  qty: 1,
  status: 'IN_TRANSIT',
  docNo: null,
}

function stubFetch(handler?: (url: string, init?: RequestInit) => Response | null) {
  const fetchFn = vi.fn(async (input: string, init?: RequestInit) => {
    const url = String(input)
    const custom = handler?.(url, init)
    if (custom) return custom
    if (url.includes('/api/wms/customers')) {
      return jsonResponse(ok([{ id: 11, code: '5PAE001', name: '客户一' }]))
    }
    if (url.includes('/api/wms/products')) {
      return jsonResponse(ok([{ id: 31, sku: 'DEV-SKU-001' }]))
    }
    if (url.includes('/api/wms/locations')) return jsonResponse(ok(LOCATIONS))
    if (url.includes('/api/wms/inventory/location-stock')) return jsonResponse(ok(STOCK_PAGE))
    if (url.endsWith('/api/wms/inventory/transfers/55/complete')) {
      return jsonResponse(ok({ ...TRANSFER, status: 'COMPLETED' }))
    }
    if (url.includes('/api/wms/inventory/transfers?')) return jsonResponse(ok([]))
    if (url.endsWith('/api/wms/inventory/transfers')) return jsonResponse(ok(TRANSFER))
    return jsonResponse(ok(null), 404)
  })
  vi.stubGlobal('fetch', fetchFn)
  return fetchFn
}

function calls(fetchFn: ReturnType<typeof stubFetch>): [string, RequestInit | undefined][] {
  return fetchFn.mock.calls.map((c) => [String(c[0]), c[1]] as [string, RequestInit | undefined])
}

beforeEach(() => {
  configureApi({
    mode: 'real',
    baseUrl: 'http://api.test',
    tenantId: '7',
  })
  seedSession()
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('WMS 移库 real 模式', { timeout: 30000 }, () => {
  it('目标选择器只列启用库位：虚拟位与停用位排除，种子正品位在列', async () => {
    stubFetch()
    await mountPage(TransferView)
    await settle()
    const options = await openSelectOptions('wms-transfer-target-location-select')
    expect(options.some((t) => t.includes('DEVWH01-KW01'))).toBe(true)
    expect(options.some((t) => t.includes('DEVWH01-KW02'))).toBe(true)
    expect(options.some((t) => t.includes('Virtual_Location'))).toBe(false)
    expect(options.some((t) => t.includes('DEVWH01-KW99'))).toBe(false)
  })

  it('执行串联创建 + 完成两段：载荷逐字、结果回读目标库位与质量转换', async () => {
    const fetchFn = stubFetch()
    await mountPage(TransferView)
    await settle()
    await pickSelectOption('wms-transfer-source-select', 'DEV-SKU-001 · DEVWH01-KW01')
    await pickSelectOption('wms-transfer-target-location-select', 'DEVWH01-KW02')
    byTestId('wms-transfer-submit').click()
    await settle()
    const posts = calls(fetchFn).filter(([, init]) => init?.method === 'POST')
    expect(posts.map(([u]) => u)).toEqual([
      'http://api.test/api/wms/inventory/transfers',
      'http://api.test/api/wms/inventory/transfers/55/complete',
    ])
    expect(JSON.parse(String(posts[0]?.[1]?.body))).toEqual({
      fromInventoryId: 501,
      toLocationId: 102,
      qty: 1,
      docNo: null,
    })
    const result = byTestId('wms-transfer-result')
    expect(result.textContent).toContain('移库完成')
    expect(result.textContent).toContain('DEVWH01-KW02')
    expect(result.textContent).toContain('正品 → 次品')
    expect(maybeTestId('wms-transfer-retry-complete')).toBeNull()
  })

  it('完成段失败保留在途移库单重试入口，重试成功出清', async () => {
    let completeAttempts = 0
    stubFetch((url) => {
      if (url.endsWith('/api/wms/inventory/transfers/55/complete')) {
        completeAttempts += 1
        if (completeAttempts === 1) {
          return jsonResponse(
            { code: 'ILLEGAL_STATE_TRANSITION', message: '只有在途移库单可完成', data: null },
            400,
          )
        }
        return jsonResponse(ok({ ...TRANSFER, status: 'COMPLETED' }))
      }
      return null
    })
    await mountPage(TransferView)
    await settle()
    await pickSelectOption('wms-transfer-source-select', 'DEV-SKU-001 · DEVWH01-KW01')
    await pickSelectOption('wms-transfer-target-location-select', 'DEVWH01-KW02')
    byTestId('wms-transfer-submit').click()
    await settle()
    expect(byTestId('wms-transfer-error').textContent).toContain('移库单 #55 在途')
    const retry = byTestId('wms-transfer-retry-complete')
    retry.click()
    await settle()
    expect(byTestId('wms-transfer-result').textContent).toContain('移库完成')
    expect(maybeTestId('wms-transfer-retry-complete')).toBeNull()
  })

  it('创建 400 原文落错误区、无重试入口（未产生在途单）', async () => {
    stubFetch((url, init) => {
      if (url.endsWith('/api/wms/inventory/transfers') && init?.method === 'POST') {
        return jsonResponse(
          { code: 'INSUFFICIENT_STOCK', message: '源行可用库存不足：可用 7，需 99', data: null },
          400,
        )
      }
      return null
    })
    await mountPage(TransferView)
    await settle()
    await pickSelectOption('wms-transfer-source-select', 'DEV-SKU-001 · DEVWH01-KW01')
    await pickSelectOption('wms-transfer-target-location-select', 'DEVWH01-KW02')
    byTestId('wms-transfer-submit').click()
    await settle()
    expect(byTestId('wms-transfer-error').textContent).toContain('[INSUFFICIENT_STOCK]')
    expect(byTestId('wms-transfer-error').textContent).toContain('源行可用库存不足')
    expect(maybeTestId('wms-transfer-retry-complete')).toBeNull()
  })
})
