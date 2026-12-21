import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import RechargeAuditView from '../views/RechargeAuditView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 凭证上传前端接线（backend §125/§126，契约 OMP v1.0.51）：审核面行
 * 「凭证」开弹窗——清单呈现（隔离件明示不可下载）、READY 下载代理；
 * real 待审列表回读 /api/omp/recharges/pending。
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

beforeEach(() => {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '1' })
  seedSession({
    profile: {
      account: 'omp-admin',
      displayName: '运营',
      email: 'omp@example.com',
      phone: '13000000000',
      roleName: '超级管理员',
      accountType: 'employee',
    },
  })
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('OMP 充值审核凭证（契约 v1.0.51）', () => {
  it('real 待审回读 + 凭证清单（隔离件不可下载）+ READY 下载代理', async () => {
    const calls: string[] = []
    const fetchMock = vi.fn(async (input: string) => {
      const url = String(input)
      calls.push(url)
      if (url.includes('/voucher/9001/download')) {
        return new Response(new Blob(['png'], { type: 'image/png' }), {
          status: 200,
          headers: {
            'Content-Disposition': "attachment; filename*=UTF-8''bank-slip.png",
          },
        })
      }
      if (url.endsWith('/api/omp/recharges/501/voucher')) {
        return jsonResponse(
          ok([
            {
              id: 9001,
              rechargeOrderId: 501,
              fileName: 'bank-slip.png',
              extension: 'png',
              contentType: 'image/png',
              sizeBytes: 12345,
              status: 'READY',
              scanStatus: 'PASSED',
              downloadable: true,
            },
            {
              id: 9002,
              rechargeOrderId: 501,
              fileName: 'evil.png',
              extension: 'png',
              contentType: 'image/png',
              sizeBytes: 999,
              status: 'QUARANTINED',
              scanStatus: 'INFECTED',
              downloadable: false,
            },
          ]),
        )
      }
      if (url.endsWith('/api/omp/recharges/pending')) {
        return jsonResponse(
          ok([
            {
              id: 501,
              docNo: 'RC2612200001',
              customerId: 11,
              currency: 'USD',
              amount: 100.5,
              serialNo: 'BANK-1',
              voucherRef: null,
              status: 'PENDING',
              createdAt: '2026-12-20T02:00:00Z',
            },
          ]),
        )
      }
      throw new Error(`未预期的请求: ${url}`)
    })
    vi.stubGlobal('fetch', fetchMock)
    vi.stubGlobal('URL', {
      ...URL,
      createObjectURL: vi.fn(() => 'blob:mock'),
      revokeObjectURL: vi.fn(),
    })

    const wrapper = await mountPage(RechargeAuditView)
    await settle()
    expect(wrapper.text()).toContain('RC2612200001')

    byTestId('omp-recharge-audit-row-voucher-RC2612200001').click()
    await settle()
    const dialog = byTestId('omp-recharge-audit-voucher-dialog')
    expect(dialog.textContent).toContain('bank-slip.png')
    expect(dialog.textContent).toContain('evil.png')
    expect(dialog.textContent).toContain('已隔离')
    // 隔离件无下载按钮
    expect(
      document.body.querySelector('[data-testid="omp-recharge-audit-voucher-download-9002"]'),
    ).toBeNull()

    byTestId('omp-recharge-audit-voucher-download-9001').click()
    await settle()
    expect(calls.some((u) => u.includes('/api/omp/recharges/501/voucher/9001/download'))).toBe(
      true,
    )
  })
})
