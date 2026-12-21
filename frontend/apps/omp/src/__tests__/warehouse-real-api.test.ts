import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import WarehouseView from '../views/WarehouseView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 深挖九轮·前端：仓库管理页 real 接线（此前 real 模式仍纯 mock，
 * 列表呈现演示仓、保存假成功不落服务端；契约既有
 * GET/POST/PUT /api/omp/warehouses + zones/locations 面未消费）。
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
  code: 'MUSEWH09',
  name: '九轮仓',
  type: 'SELF_OPERATED',
  currency: 'EUR',
  timezone: 'Europe/Berlin',
  address: 'Berlin',
  enabled: true,
}

describe('OMP 仓库管理页 real', () => {
  beforeEach(() => {
    configureApi({ mode: 'real' })
    seedSession({ profile: { account: 'omp-admin' } as never })
  })
  afterEach(() => {
    resetApiConfig()
    vi.unstubAllGlobals()
    document.body.innerHTML = ''
  })

  it('列表/库区/库位回读服务端，新建走 POST 落表', async () => {
    const calls: Array<{ url: string; method: string; body?: string }> = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        calls.push({ url, method: init?.method ?? 'GET', body: init?.body as string })
        const data = url.endsWith('/zones')
          ? [
              {
                id: 7,
                warehouseId: 31,
                code: 'WH09AQ01',
                type: 'POSITIVE',
                enabled: true,
                systemVirtual: false,
              },
            ]
          : url.endsWith('/locations')
            ? [{ id: 9, zoneId: 7, code: 'WH09KW01', enabled: true, systemVirtual: false }]
            : init?.method === 'POST'
              ? { ...WAREHOUSE, id: 32, code: 'MUSEWH10', name: '十轮仓' }
              : [WAREHOUSE]
        return new Response(JSON.stringify(ok(data)), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }),
    )
    const wrapper = await mountPage(WarehouseView)
    await settle()
    expect(wrapper.text()).toContain('九轮仓')
    expect(wrapper.text()).toContain('MUSEWH09')
    expect(wrapper.text()).not.toContain('MUSETEST代理仓')
    expect(wrapper.find('[data-testid="omp-warehouse-error"]').exists()).toBe(false)

    await wrapper.find('[data-testid="omp-warehouse-create"]').trigger('click')
    await settle()
    const setInput = async (testId: string, value: string) => {
      const host = document.body.querySelector(`[data-testid="${testId}"]`) as HTMLElement
      const input = (
        host.tagName === 'INPUT' ? host : host.querySelector('input')
      ) as HTMLInputElement
      input.value = value
      input.dispatchEvent(new Event('input', { bubbles: true }))
      await settle()
    }
    await setInput('omp-warehouse-code-input', 'MUSEWH10')
    await setInput('omp-warehouse-name-input', '十轮仓')
    document.body
      .querySelector<HTMLButtonElement>('[data-testid="omp-warehouse-dialog-confirm"]')
      ?.click()
    await settle()
    const post = calls.find((c) => c.method === 'POST')
    expect(post?.url).toBe('/api/omp/warehouses')
    expect(JSON.parse(post?.body ?? '{}')).toMatchObject({ code: 'MUSEWH10', name: '十轮仓' })
    expect(wrapper.text()).toContain('十轮仓')
  })
})
