import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import OmsRechargeView from '../views/OmsRechargeView.vue'
import { mountPage, seedSession } from './helpers'
import { session } from '../session'

/**
 * 凭证上传前端接线（backend §125/§126，契约 OMS v1.0.37）：充值记录行
 * 「凭证」开弹窗——清单呈现、待审单上传、READY 下载；real 走
 * /api/oms/billing/recharges/{id}/voucher 三端点。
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

const RECHARGE = {
  id: 501,
  docNo: 'RC2612200001',
  customerId: 11,
  currency: 'USD',
  amount: 100.5,
  serialNo: 'BANK-1',
  voucherRef: null,
  status: 'PENDING',
  auditedBy: null,
  auditNote: null,
  createdAt: '2026-12-20T02:00:00Z',
}

const VOUCHER = {
  id: 9001,
  rechargeOrderId: 501,
  fileName: 'bank-slip.png',
  extension: 'png',
  contentType: 'image/png',
  sizeBytes: 12345,
  status: 'READY',
  scanStatus: 'PASSED',
  downloadable: true,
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

beforeEach(() => {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1' })
  seedSession({ account: 'devcust' })
  session.result!.menus = [
    {
      code: 'oms.account',
      title: '我的账户',
      children: [{ code: 'oms.account.recharge', title: '充值', path: '/account/recharge' }],
    },
  ]
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('OMS 充值凭证（契约 v1.0.37）', () => {
  it('行凭证弹窗：清单回读、上传新凭证落清单、下载走代理', async () => {
    const calls: Array<{ url: string; method: string }> = []
    let uploaded = false
    const fetchMock = vi.fn(async (input: string, init?: RequestInit) => {
      const url = String(input)
      const method = init?.method ?? 'GET'
      calls.push({ url, method })
      if (url.includes('/voucher/9001/download')) {
        return new Response(new Blob(['png'], { type: 'image/png' }), {
          status: 200,
          headers: {
            'Content-Disposition': "attachment; filename*=UTF-8''bank-slip.png",
          },
        })
      }
      if (url.includes('/recharges/501/voucher')) {
        if (method === 'POST') {
          uploaded = true
          return jsonResponse(ok({ ...VOUCHER, id: 9002, fileName: 'second.png' }))
        }
        return jsonResponse(
          ok(uploaded ? [VOUCHER, { ...VOUCHER, id: 9002, fileName: 'second.png' }] : [VOUCHER]),
        )
      }
      if (url.includes('/api/oms/billing/recharges')) return jsonResponse(ok([RECHARGE]))
      throw new Error(`未预期的请求: ${method} ${url}`)
    })
    vi.stubGlobal('fetch', fetchMock)
    // 上传走 XHR 通道（shared 客户端取真实进度），同公告 real 测试口径 stub
    class FakeXMLHttpRequest {
      upload: { onprogress: ((event: ProgressEvent) => void) | null } = { onprogress: null }
      status = 0
      responseText = ''
      onload: (() => void) | null = null
      onerror: (() => void) | null = null
      onabort: (() => void) | null = null
      method = ''
      url = ''
      open(method: string, url: string) {
        this.method = method
        this.url = url
      }
      setRequestHeader() {}
      send() {
        calls.push({ url: this.url, method: this.method })
        uploaded = true
        this.status = 200
        this.responseText = JSON.stringify(
          ok({ ...VOUCHER, id: 9002, fileName: 'second.png' }),
        )
        this.onload?.()
      }
    }
    vi.stubGlobal('XMLHttpRequest', FakeXMLHttpRequest)
    const createObjectURL = vi.fn(() => 'blob:mock')
    vi.stubGlobal('URL', { ...URL, createObjectURL, revokeObjectURL: vi.fn() })

    const wrapper = await mountPage(OmsRechargeView)
    await settle()
    byTestId('oms-recharge-row-voucher-RC2612200001').click()
    await settle()
    expect(byTestId('oms-recharge-voucher-dialog').textContent).toContain('bank-slip.png')
    expect(calls.some((c) => c.url.includes('/recharges/501/voucher?account=devcust'))).toBe(true)

    // 选文件并上传
    const input = byTestId('oms-recharge-voucher-file-input') as HTMLInputElement
    const file = new File([new Uint8Array([0x89, 0x50, 0x4e, 0x47])], 'second.png', {
      type: 'image/png',
    })
    Object.defineProperty(input, 'files', { value: [file], configurable: true })
    input.dispatchEvent(new Event('change', { bubbles: true }))
    await settle()
    byTestId('oms-recharge-voucher-upload').click()
    await settle()
    expect(calls.some((c) => c.method === 'POST' && c.url.includes('/recharges/501/voucher'))).toBe(
      true,
    )
    expect(byTestId('oms-recharge-voucher-dialog').textContent).toContain('second.png')

    byTestId('oms-recharge-voucher-download-9001').click()
    await settle()
    expect(calls.some((c) => c.url.includes('/voucher/9001/download'))).toBe(true)
    expect(wrapper.find('[data-testid="oms-recharge-voucher-error"]').exists()).toBe(false)
  })
})
