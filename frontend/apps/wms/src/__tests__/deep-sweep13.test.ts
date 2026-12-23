import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { configureApi, resetApiConfig } from '@fleex/shared'
import PickingView from '../views/PickingView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 深挖十三轮·前端 mock/real 一致性抽查实锤：WMS 工作站页 real
 * 模式仍呈演示数据——接线二（§108）后拣货页 real 走服务端，不得再呈演示波次。
 */
describe('WMS 工作站 real 明示', () => {
  beforeEach(() => seedSession())
  afterEach(() => {
    resetApiConfig()
    document.body.innerHTML = ''
  })

  it('real 模式拣货页已接服务端：无未接横幅且不呈现演示波次', async () => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
    vi.stubGlobal(
      'fetch',
      vi.fn(async () =>
        new Response(JSON.stringify({ code: '0', message: 'ok', data: [] }), {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        }),
      ),
    )
    const wrapper = await mountPage(PickingView)
    await new Promise((resolve) => setTimeout(resolve, 80))
    expect(wrapper.find('[data-testid="wms-picking-real-note"]').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('W2612')
    wrapper.unmount()
    vi.unstubAllGlobals()
  })

  it('mock 模式不呈现 real 明示', async () => {
    const wrapper = await mountPage(PickingView)
    expect(wrapper.find('[data-testid="wms-picking-real-note"]').exists()).toBe(false)
    wrapper.unmount()
  })
})
