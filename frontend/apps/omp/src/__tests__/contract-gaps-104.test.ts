import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import RolesView from '../views/RolesView.vue'
import FreightSetupView from '../views/FreightSetupView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 契约缺口三面前端接线（backend §135）：角色勾选回读保存、
 * 运费三页签列表 real 回读。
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

describe('OMP 契约缺口三面 real 接线', () => {
  beforeEach(() => {
    seedSession({ profile: { account: 'omp-admin' } as never })
    configureApi({ mode: 'real' })
  })
  afterEach(() => {
    resetApiConfig()
    vi.unstubAllGlobals()
    document.body.innerHTML = ''
  })

  it('角色 real：详情回读勾选，保存走 POST /roles/{id} 全量替换', async () => {
    const calls: Array<{ url: string; method: string; body?: string }> = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        const method = init?.method ?? 'GET'
        calls.push({ url, method, body: init?.body as string })
        let data: unknown = [{ id: 3, name: '真实仓管' }]
        if (url.endsWith('/api/omp/roles/3') && method === 'GET')
          data = { id: 3, name: '真实仓管', ompPermissions: ['OMP-1'], wmsPermissions: [] }
        if (url.endsWith('/api/omp/roles/3') && method === 'POST') {
          const body = JSON.parse(init?.body as string)
          data = { id: 3, name: '真实仓管', ...body }
        }
        return new Response(JSON.stringify(ok(data)), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }),
    )
    const wrapper = await mountPage(RolesView)
    await settle()
    expect(calls.some((c) => c.method === 'GET' && c.url.endsWith('/api/omp/roles/3'))).toBe(true)
    expect(wrapper.text()).toContain('OMP 1 · WMS 0')
    await wrapper.find('[data-testid="omp-roles-save"]').trigger('click')
    await settle()
    const post = calls.find((c) => c.method === 'POST' && c.url.endsWith('/api/omp/roles/3'))
    expect(post).toBeTruthy()
    expect(JSON.parse(post?.body ?? '{}').ompPermissions).toContain('OMP-1')
    wrapper.unmount()
  })

  it('运费设置 real：三页签列表回读（燃油/分区方案行/模板）', async () => {
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        calls.push(url)
        let data: unknown = []
        if (url.endsWith('/freight/fuel-rate-tables'))
          data = [{ id: 1, name: '真实燃油表', sourceCode: 'DHL' }]
        else if (url.endsWith('/freight/zone-schemes'))
          data = [{ id: 7, name: '真实分区方案', country: 'US' }]
        else if (url.endsWith('/freight/zone-schemes/7/rows'))
          data = [
            { id: 1, schemeId: 7, zoneCode: 'Z2', zipFrom: '90000', zipTo: '96199', matchType: 'RANGE', matchValues: null },
          ]
        else if (url.endsWith('/freight/templates'))
          data = [{ id: 9, name: '真实运费模板', method: 'BAND_TOTAL', unitSystem: 'KG', divisor: 5000, zoneSchemeId: 7 }]
        return new Response(JSON.stringify(ok(data)), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        })
      }),
    )
    const wrapper = await mountPage(FreightSetupView)
    await settle()
    expect(calls.some((u) => u.endsWith('/freight/zone-schemes'))).toBe(true)
    expect(calls.some((u) => u.endsWith('/freight/templates'))).toBe(true)
    expect(calls.some((u) => u.endsWith('/freight/fuel-rate-tables'))).toBe(true)
    expect(wrapper.text()).toContain('真实燃油表')
    wrapper.unmount()
  })
})
