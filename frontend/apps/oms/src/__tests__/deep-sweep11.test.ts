import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import ClaimsView from '../views/ClaimsView.vue'
import StoresView from '../views/StoresView.vue'
import { mountPage, seedSession } from './helpers'
import { session } from '../session'

/**
 * 深挖十一轮·前端 OMS：
 * ①认领页此前纯 mock（real 呈现演示认领单、认领假成功不落服务端），
 *   现接契约 GET claims + POST claim；
 * ②店铺建店表单值重置核查（QA97 登记）：real 新建弹窗填来源/代码/名称
 *   后值保留、确认 POST 载荷逐字，不被重置。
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

function setInput(testId: string, value: string) {
  const host = document.querySelector(`[data-testid="${testId}"]`) as HTMLElement
  const input = (host.tagName === 'INPUT' ? host : host.querySelector('input')) as HTMLInputElement
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
  return input
}

describe('OMS 深挖十一轮', () => {
  beforeEach(() => {
    configureApi({ mode: 'real' })
    seedSession()
    session.result!.menus = [
      {
        code: 'oms.warehouse-service',
        title: '仓储服务',
        children: [
          { code: 'oms.warehouse-service.claims', title: '入库认领', path: '/service/claims' },
        ],
      },
    ] as never
  })
  afterEach(() => {
    resetApiConfig()
    vi.unstubAllGlobals()
    document.body.innerHTML = ''
  })

  it('认领页 real：列表回读服务端，认领走 POST 落状态', async () => {
    const calls: Array<{ url: string; method: string }> = []
    const claim = {
      id: 5,
      docNo: 'IC-REAL-11',
      warehouseId: 21,
      trackingNo: 'TRK-11',
      operationType: 'DIRECT',
      customerId: 11,
      stagingLocationId: 3,
      remark: '',
      imageUrls: [],
      expiryDate: '2099-01-01',
      status: 'PENDING_CLAIM',
      abnormalLocationId: null,
      expiredAt: null,
      convertedDocNo: null,
      createdAt: '2026-12-21T00:00:00Z',
    }
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        const method = init?.method ?? 'GET'
        calls.push({ url, method })
        const data = url.includes('/claim?')
          ? { ...claim, status: 'CLAIMED' }
          : url.includes('/claims')
            ? [claim]
            : []
        return new Response(JSON.stringify(ok(data)), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }),
    )
    const wrapper = await mountPage(ClaimsView)
    await settle()
    const table = wrapper.find('[data-testid="oms-claims-table"]')
    expect(table.text()).toContain('IC-REAL-11')
    expect(table.text()).toContain('待认领')
    await wrapper.find('[data-testid="oms-claims-row-claim-IC-REAL-11"]').trigger('click')
    await settle()
    expect(
      calls.some(
        (c) =>
          c.method === 'POST' &&
          c.url.includes('/claims/5/claim') &&
          c.url.includes('customerId=11'),
      ),
    ).toBe(true)
    expect(wrapper.find('[data-testid="oms-claims-table"]').text()).toContain('已认领')
  })

  it('店铺建店 real：来源/代码/名称填值保留，确认 POST 载荷逐字', async () => {
    const calls: Array<{ url: string; method: string; body?: string }> = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        const method = init?.method ?? 'GET'
        calls.push({ url, method, body: init?.body as string })
        const data =
          method === 'POST'
            ? {
                id: 9,
                customerId: 11,
                sourceCode: 'R11SRC',
                shopCode: 'r11shop',
                name: '十一轮店',
                siteRegion: 'US',
                authStatus: 'UNAUTHORIZED',
                syncStatus: 'ENABLED',
                connectionId: null,
                credentialRefMasked: null,
                credentialRefPresent: false,
                inventorySyncEnabled: false,
              }
            : []
        return new Response(JSON.stringify(ok(data)), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }),
    )
    const wrapper = await mountPage(StoresView)
    await settle()
    await wrapper.find('[data-testid="oms-stores-create"]').trigger('click')
    await settle()
    const source = setInput('oms-stores-source-input', 'R11SRC')
    const shop = setInput('oms-stores-shop-code-input', 'r11shop')
    setInput('oms-stores-name-input', '十一轮店')
    await settle()
    // QA97 登记的「填值被重置」核查：填后经重渲染值仍保留
    expect(source.value).toBe('R11SRC')
    expect(shop.value).toBe('r11shop')
    ;(
      document.querySelector('[data-testid="oms-stores-create-dialog-confirm"]') as HTMLElement
    ).click()
    await settle()
    const post = calls.find((c) => c.method === 'POST')
    expect(post?.url).toContain('/api/oms/stores')
    expect(JSON.parse(post?.body ?? '{}')).toMatchObject({
      sourceCode: 'R11SRC',
      shopCode: 'r11shop',
      name: '十一轮店',
    })
    expect(wrapper.find('[data-testid="oms-stores-table"]').text()).toContain('r11shop')
  })
})
