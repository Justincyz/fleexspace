import { afterEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import QuickOutboundView from '../views/QuickOutboundView.vue'
import ReceivingView from '../views/ReceivingView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 深挖十九轮·WMS：快捷出库批量运行守卫+mock 清勾选（此前循环中途可
 * 重触发、已落定项逐单重发，mock 勾选不清重跑已出库单）；收货 real
 * 提交禁用明示（此前纯本地假成功，实收/差异未落服务端）——深挖二十二轮
 * receive/finish-receiving 接线后翻转为启用断言（强度不变）。
 */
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
function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}
function ok<T>(data: T) {
  return { code: '0', message: 'ok', data }
}

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('深挖十九轮·WMS', { timeout: 30000 }, () => {
  it('快捷出库 real 批量在途：按钮禁用、重触发不重发已落定单', async () => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
    seedSession()
    let quickCalls = 0
    let releaseQuick: (() => void) | undefined
    const outbound = {
      id: 91,
      docNo: 'OB-REAL-1',
      customerId: 11,
      warehouseId: 21,
      channelCode: 'CH1',
      channelType: 'EXPRESS',
      recipientName: '收件人',
      recipientCountry: 'US',
      recipientState: 'CA',
      recipientCity: 'LA',
      recipientAddress: 'x',
      recipientZip: '90001',
      addressType: 'RESIDENTIAL',
      currency: 'USD',
      omsStatus: 'WAREHOUSE_PROCESSING',
      wmsStatus: 'PENDING_OUTBOUND',
      interceptionStatus: 'NONE',
      reviewed: true,
      actualWeightKg: null,
      labelFileRef: null,
      waveId: null,
      createdAt: '2026-12-24T00:00:00',
    }
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = String(input)
        if (url.includes('/api/wms/customers')) {
          return jsonResponse(
            ok([
              {
                id: 11,
                code: '5PAE001',
                name: '真实客户',
                company: '真实客户',
                country: 'CN',
                adminAccount: 'x',
                usableWarehouseIds: [21],
                productReviewExempt: false,
                status: 'ACTIVE',
                balances: {},
                creditLimit: 0,
                creditExpiry: null,
                warningBalance: 0,
                orderLimitAmount: 0,
                frozenAmount: 0,
              },
            ]),
          )
        }
        if (url.includes('/quick-complete')) {
          quickCalls += 1
          await new Promise<void>((resolve) => {
            releaseQuick = resolve
          })
          return jsonResponse(ok({ ...outbound, wmsStatus: 'SHIPPED' }))
        }
        if (url.includes('/api/wms/outbound-orders?')) {
          return jsonResponse(
            ok(
              quickCalls
                ? []
                : [
                    {
                      order: outbound,
                      customerDisabled: false,
                      disabledNotice: null,
                      waveCode: null,
                    },
                  ],
            ),
          )
        }
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    const wrapper = await mountPage(QuickOutboundView)
    await settle()
    const row = wrapper.findAll('tr').find((r) => r.text().includes('OB-REAL-1'))
    if (!row) throw new Error('未找到 OB-REAL-1 行')
    await row.find('input[type="checkbox"]').setValue(true)
    await settle()
    byTestId('wms-quick-outbound-batch-submit').click()
    await settle()
    byTestId('wms-quick-outbound-run-dialog-confirm').click()
    await settle()
    // 在途期间批量按钮禁用，再点不弹第二确认框、不重发
    expect((byTestId('wms-quick-outbound-batch-submit') as HTMLButtonElement).disabled).toBe(true)
    byTestId('wms-quick-outbound-batch-submit').click()
    await settle()
    releaseQuick?.()
    await settle()
    expect(quickCalls).toBe(1)
  })

  it('收货 real：提交启用 + 无未接服务端明示条（深挖二十二轮翻转）', async () => {
    configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
    seedSession()
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = String(input)
        if (url.includes('/api/wms/inbound-settings')) {
          return jsonResponse(ok({ warehouseId: 21, allowOverReceipt: false }))
        }
        if (url.includes('/api/wms/inbound-orders/41')) {
          return jsonResponse(
            ok({
              order: {
                id: 41,
                tenantId: 7,
                docNo: 'IB2612070021',
                customerId: 11,
                warehouseId: 21,
                arrivalType: 'EXPRESS_PARCEL',
                loadingType: null,
                trackingNo: 'MUSETEST-TRK-101',
                stagingLocationId: null,
                status: 'SUBMITTED',
                hasAbnormal: false,
                blockedReason: null,
                createdAt: '2026-12-07T01:00:00',
              },
              lines: [
                {
                  id: 71,
                  productId: 61,
                  forecastQty: 10,
                  receivedQty: 0,
                  putawayQty: 0,
                },
              ],
              discrepancies: [],
            }),
          )
        }
        if (url.includes('/api/wms/inbound-orders')) {
          return jsonResponse(
            ok([
              {
                id: 41,
                tenantId: 7,
                docNo: 'IB2612070021',
                customerId: 11,
                warehouseId: 21,
                arrivalType: 'EXPRESS_PARCEL',
                loadingType: null,
                trackingNo: 'MUSETEST-TRK-101',
                stagingLocationId: null,
                status: 'SUBMITTED',
                hasAbnormal: false,
                blockedReason: null,
                createdAt: '2026-12-07T01:00:00',
              },
            ]),
          )
        }
        if (url.includes('/api/wms/customers')) {
          return jsonResponse(
            ok([
              {
                id: 11,
                code: '5PAE001',
                name: '5PAE001',
                company: '5PAE001',
                country: 'CN',
                adminAccount: 'x',
                usableWarehouseIds: [21],
                productReviewExempt: false,
                status: 'ACTIVE',
                balances: {},
                creditLimit: 0,
                creditExpiry: null,
                warningBalance: 0,
                orderLimitAmount: 0,
                frozenAmount: 0,
              },
            ]),
          )
        }
        if (url.includes('/api/wms/products')) {
          return jsonResponse(
            ok([
              {
                id: 61,
                customerId: 11,
                sku: 'MUSETESTSKU61',
                barcode: null,
                name: '测试产品61',
                status: 'APPROVED',
                kind: 'NORMAL',
                retired: false,
                newPending: false,
              },
            ]),
          )
        }
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    const wrapper = await mountPage(ReceivingView)
    await settle()
    expect(document.body.querySelector('[data-testid="wms-receiving-real-note"]')).toBeNull()
    const row = wrapper.findAll('tr').find((r) => r.text().includes('IB2612070021'))
    if (!row) throw new Error('未找到入库单行')
    await row.trigger('click')
    await settle()
    expect((byTestId('wms-receiving-submit') as HTMLButtonElement).disabled).toBe(false)
    // SUBMITTED 尚不可完成收货（仅 RECEIVING 可 finish）
    expect((byTestId('wms-receiving-finish') as HTMLButtonElement).disabled).toBe(true)
  })
})
