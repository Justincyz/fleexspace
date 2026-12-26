import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { configureApi, resetApiConfig } from '@fleex/shared'
import BoxTypesView from '../views/BoxTypesView.vue'
import { mountPage, seedSession } from './helpers'

/** 深挖三十一轮 OMS：编辑弹窗 saving busy opt-in（双击只发一次+按钮禁用） */
function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}
const ok = <T>(data: T) => ({ code: '0', message: 'ok', data })

beforeEach(() => {
  seedSession({ account: 'devcust' })
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
})
afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('深挖三十一轮 OMS saving busy', () => {
  it('箱型保存双击只 POST 一次，保存中确认按钮禁用', async () => {
    let release: () => void = () => undefined
    let posts = 0
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        if (init?.method === 'POST' && url.includes('/api/oms/box-types')) {
          posts += 1
          await new Promise<void>((resolve) => (release = resolve))
          const body = JSON.parse(init.body as string) as Record<string, unknown>
          return jsonResponse(ok({ id: 31, customerId: 11, ...body }))
        }
        if (url.includes('/api/oms/box-types')) return jsonResponse(ok([]))
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    const wrapper = await mountPage(BoxTypesView)
    await wrapper.find('[data-testid="oms-box-types-create"]').trigger('click')
    await wrapper.find('[data-testid="oms-box-types-barcode-input"]').setValue('BX-BUSY-1')
    await wrapper.find('[data-testid="oms-box-types-name-input"]').setValue('忙箱')
    const confirm = wrapper.find('[data-testid="oms-box-types-dialog-confirm"]')
    await confirm.trigger('click')
    await vi.waitFor(() => expect(posts).toBe(1))
    expect((confirm.element as HTMLButtonElement).disabled).toBe(true)
    await confirm.trigger('click')
    expect(posts).toBe(1)
    release()
    await vi.waitFor(() => expect(wrapper.text()).toContain('BX-BUSY-1'))
  })
})
