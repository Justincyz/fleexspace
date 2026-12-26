import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import DashboardBoard from '../components/DashboardBoard.vue'
import AccountAssetsView from '../views/AccountAssetsView.vue'
import AccountsView from '../views/AccountsView.vue'
import InboundView from '../views/InboundView.vue'
import OmsRechargeView from '../views/OmsRechargeView.vue'
import OutboundExceptionsView from '../views/OutboundExceptionsView.vue'
import { session } from '../session'
import { mountPage, seedSession } from './helpers'

/**
 * 深挖三十轮 · OMS 切片③红测：看板 loaded 守卫+三路分面 / 异常改渠道 real
 * 锁藏+当前渠道明示 / 入库箱唛 real 未接通 / 充值凭证弹窗 busy+关窗确认+
 * target 校验 / AccountAssets·Accounts Promise.all 分面。
 */
function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}
const ok = <T>(data: T) => ({ code: '0', message: 'ok', data })
const fail = (message: string) => jsonResponse({ code: 'INTERNAL', message, data: null }, 500)
async function settle(ms = 80) {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, ms))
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
function isDisabled(el: HTMLElement): boolean {
  return (
    (el as HTMLButtonElement).disabled === true ||
    el.classList.contains('is-disabled') ||
    el.getAttribute('aria-disabled') === 'true'
  )
}
function inputOf(testId: string): HTMLInputElement {
  const host = byTestId(testId)
  const input = host.tagName === 'INPUT' ? host : host.querySelector('input')
  if (!input) throw new Error(`未找到输入框：${testId}`)
  return input as HTMLInputElement
}
function deferred<T>() {
  let resolve!: (v: T) => void
  const promise = new Promise<T>((r) => {
    resolve = r
  })
  return { promise, resolve }
}
function useReal(menus: string[] = []) {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
  session.result!.menus = menus.map((code) => ({ code, title: code, path: '/' })) as never
}

const field = {
  key: 'stock_total_qty',
  name: '库存总量',
  category: 'stock',
  categoryLabel: '库存',
  unit: '件',
  formula: '求和',
  defaultSortOrder: 1,
  configurableParams: [],
}
const catalog = { fields: [field] }
const config = {
  customized: true,
  items: [{ key: 'stock_total_qty', visible: true, sortOrder: 0, params: {} }],
}
const values = {
  values: [
    {
      key: 'stock_total_qty',
      name: '库存总量',
      value: 42,
      valueStatus: 'OK',
      anomaly: false,
      note: null,
    },
  ],
}

beforeEach(() => {
  seedSession()
})
afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('深挖三十 · OMS 看板 loaded 守卫与分面', { timeout: 60000 }, () => {
  it('目录/配置加载失败：自定义入口禁用，不可保存空配置', async () => {
    await mountPage(DashboardBoard, {
      prefix: 'oms',
      scopeLabel: '本客户',
      ownerKey: 'a',
      fetchFields: async () => {
        throw new Error('目录不可用')
      },
      fetchConfig: async () => config,
      saveConfig: async () => config,
      fetchValues: async () => values,
    })
    await settle()
    expect(byTestId('oms-dashboard-error').textContent).toContain('目录不可用')
    expect(isDisabled(byTestId('oms-dashboard-customize-open'))).toBe(true)
    byTestId('oms-dashboard-customize-open').click()
    await settle()
    expect(maybeTestId('oms-dashboard-customize-dialog')).toBeNull()
  })

  it('values 失败不拖死 fields/config：取值错误明示，自定义仍可打开', async () => {
    await mountPage(DashboardBoard, {
      prefix: 'oms',
      scopeLabel: '本客户',
      ownerKey: 'a',
      fetchFields: async () => catalog,
      fetchConfig: async () => config,
      saveConfig: async () => config,
      fetchValues: async () => {
        throw new Error('取值不可用')
      },
    })
    await settle()
    expect(byTestId('oms-dashboard-error').textContent).toContain('取值不可用')
    expect(isDisabled(byTestId('oms-dashboard-customize-open'))).toBe(false)
    byTestId('oms-dashboard-customize-open').click()
    await settle()
    expect(byTestId('oms-dashboard-draft-stock_total_qty')).toBeTruthy()
  })

  it('保存成功后 values 回读失败：明示已保存、取值刷新失败，不冒充保存失败', async () => {
    let valuesCalls = 0
    await mountPage(DashboardBoard, {
      prefix: 'oms',
      scopeLabel: '本客户',
      ownerKey: 'a',
      fetchFields: async () => catalog,
      fetchConfig: async () => config,
      saveConfig: async () => config,
      fetchValues: async () => {
        valuesCalls += 1
        if (valuesCalls > 1) throw new Error('取值回读不可用')
        return values
      },
    })
    await settle()
    byTestId('oms-dashboard-customize-open').click()
    await settle()
    byTestId('oms-dashboard-customize-save').click()
    await settle()
    expect(byTestId('oms-dashboard-error').textContent).toContain('已保存')
    expect(byTestId('oms-dashboard-error').textContent).toContain('取值刷新失败')
  })
})

describe('深挖三十 · OMS 异常改渠道 real 目录（深挖三十四轮同步）', { timeout: 60000 }, () => {
  it('real 改渠道走服务端目录可用+接通明示，当前渠道呈「—」不空白', async () => {
    useReal(['oms.warehouse-service.outbound'])
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = String(input)
        if (url.includes('/api/oms/outbound-orders/exceptions'))
          return jsonResponse(
            ok([
              {
                id: 5,
                docNo: 'EXC-1',
                outboundOrderId: 9,
                type: 'ZONE_WEIGHT',
                reason: '邮编超出分区',
                status: 'OPEN',
                omsVisible: true,
                disposition: null,
                dispositionNote: null,
                createdAt: '2026-12-20T00:00:00',
              },
            ]),
          )
        if (url.includes('/api/oms/logistics/channels'))
          return jsonResponse(
            ok([
              {
                id: 1,
                code: 'ch-real-usps',
                name: '真实USPS',
                carrierCode: 'JDT',
                kind: 'CARRIER',
                warehouseCodes: ['WH01'],
                freightId: null,
                enabled: true,
              },
            ]),
          )
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    await mountPage(OutboundExceptionsView)
    await settle()
    expect(byTestId('oms-outbound-exceptions-channel-real-note').textContent).toContain('已接通')
    expect(isDisabled(byTestId('oms-outbound-exceptions-row-change-channel-EXC-1'))).toBe(false)
    expect(byTestId('oms-outbound-exceptions-row-channel-EXC-1').textContent?.trim()).toBe('—')
    // 改址仍可用
    expect(isDisabled(byTestId('oms-outbound-exceptions-row-change-zip-EXC-1'))).toBe(false)
  })
})

describe('深挖三十 · OMS 入库箱唛 real 未接通', { timeout: 60000 }, () => {
  it('real 箱唛输入禁用+明示不保存', async () => {
    useReal(['oms.warehouse-service.inbound'])
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = String(input)
        if (url.includes('/api/oms/warehouses/business')) return jsonResponse(ok([]))
        if (url.includes('/api/oms/inbound-orders'))
          return jsonResponse(ok({ items: [], total: 0 }))
        if (url.includes('/api/oms/outbound-orders/selectable-products'))
          return jsonResponse(ok([]))
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    await mountPage(InboundView)
    await settle()
    byTestId('oms-inbound-create').click()
    await settle()
    expect(inputOf('oms-inbound-box-mark-input').disabled).toBe(true)
    expect(byTestId('oms-inbound-box-mark-real-note').textContent).toContain('未接通')
  })
})

describe('深挖三十 · OMS 充值凭证弹窗 busy/target', { timeout: 60000 }, () => {
  const recharge = (id: number, docNo: string) => ({
    id,
    docNo,
    customerId: 11,
    currency: 'USD',
    amount: 100,
    serialNo: null,
    voucherRef: null,
    status: 'PENDING',
    auditedBy: null,
    auditNote: null,
    createdAt: '2026-12-20T00:00:00Z',
  })
  const voucher = (id: number, fileName: string, rechargeOrderId = 1) => ({
    id,
    rechargeOrderId,
    fileName,
    extension: 'png',
    contentType: 'image/png',
    sizeBytes: 10,
    status: 'READY',
    scanStatus: 'PASSED',
    downloadable: true,
  })
  // 上传走 XHR 通道：可控 stub（send 后由测试决定何时回包/失败）
  function stubUploadXhr() {
    const state: { send: (() => void) | null; url: string } = { send: null, url: '' }
    class FakeXHR {
      upload: { onprogress: ((e: ProgressEvent) => void) | null } = { onprogress: null }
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
        state.url = url
      }
      setRequestHeader() {}
      send() {
        state.send = () => {
          this.status = 200
          this.responseText = JSON.stringify(ok(voucher(11, 'a.png')))
          this.onload?.()
        }
      }
      fail() {
        this.status = 500
        this.responseText = JSON.stringify({
          code: 'INTERNAL',
          message: '凭证存储不可用',
          data: null,
        })
        this.onload?.()
      }
    }
    const instances: FakeXHR[] = []
    class TrackedXHR extends FakeXHR {
      constructor() {
        super()
        instances.push(this)
      }
    }
    vi.stubGlobal('XMLHttpRequest', TrackedXHR)
    return { state, instances }
  }
  async function pickVoucherFile() {
    const fileInput = byTestId('oms-recharge-voucher-file-input') as HTMLInputElement
    Object.defineProperty(fileInput, 'files', {
      value: [new File(['x'], 'a.png', { type: 'image/png' })],
      configurable: true,
    })
    fileInput.dispatchEvent(new Event('change', { bubbles: true }))
    await settle()
  }

  it('已选未传文件关窗须确认；取消保留弹窗', async () => {
    useReal(['oms.account.recharge'])
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = String(input)
        if (url.includes('/voucher')) return jsonResponse(ok([]))
        if (url.includes('/api/oms/billing/recharges'))
          return jsonResponse(ok([recharge(1, 'RC-1')]))
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    await mountPage(OmsRechargeView)
    await settle()
    byTestId('oms-recharge-row-voucher-RC-1').click()
    await settle()
    await pickVoucherFile()
    byTestId('oms-recharge-voucher-dialog-close').click()
    await settle()
    expect(byTestId('oms-recharge-voucher-dirty-close-dialog')).toBeTruthy()
    byTestId('oms-recharge-voucher-dirty-close-dialog-cancel').click()
    await settle()
    expect(maybeTestId('oms-recharge-voucher-dialog')).toBeTruthy()
    expect(isDisabled(byTestId('oms-recharge-voucher-upload'))).toBe(false)
  })

  it('上传中关窗按钮禁用；关 A 开 B 后 A 上传完成不串入 B 清单', async () => {
    useReal(['oms.account.recharge'])
    const xhr = stubUploadXhr()
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = String(input)
        if (url.includes('/recharges/1/voucher')) return jsonResponse(ok([]))
        if (url.includes('/recharges/2/voucher')) return jsonResponse(ok([voucher(22, 'b.png', 2)]))
        if (url.includes('/api/oms/billing/recharges'))
          return jsonResponse(ok([recharge(1, 'RC-1'), recharge(2, 'RC-2')]))
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    await mountPage(OmsRechargeView)
    await settle()
    byTestId('oms-recharge-row-voucher-RC-1').click()
    await settle()
    await pickVoucherFile()
    byTestId('oms-recharge-voucher-upload').click()
    await settle()
    expect(xhr.state.send).not.toBeNull()
    // 上传中：关闭按钮禁用（不可关窗）
    expect(isDisabled(byTestId('oms-recharge-voucher-dialog-close'))).toBe(true)
    // 模拟强行切到 B（程序化关闭后打开 B）：直接点 B 行凭证
    byTestId('oms-recharge-row-voucher-RC-2').click()
    await settle()
    expect(byTestId('oms-recharge-voucher-table').textContent).toContain('b.png')
    xhr.state.send?.()
    await settle()
    // A 的上传结果不得 append 进 B 清单
    expect(byTestId('oms-recharge-voucher-table').textContent).not.toContain('a.png')
    expect(byTestId('oms-recharge-voucher-table').textContent).toContain('b.png')
  })

  it('上传失败落弹窗内错误区，文件保留可重试', async () => {
    useReal(['oms.account.recharge'])
    const xhr = stubUploadXhr()
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = String(input)
        if (url.includes('/voucher')) return jsonResponse(ok([]))
        if (url.includes('/api/oms/billing/recharges'))
          return jsonResponse(ok([recharge(1, 'RC-1')]))
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    await mountPage(OmsRechargeView)
    await settle()
    byTestId('oms-recharge-row-voucher-RC-1').click()
    await settle()
    await pickVoucherFile()
    byTestId('oms-recharge-voucher-upload').click()
    await settle()
    xhr.instances[0]?.fail()
    await settle()
    expect(byTestId('oms-recharge-voucher-error').textContent).toContain('凭证存储不可用')
    expect(isDisabled(byTestId('oms-recharge-voucher-upload'))).toBe(false)
  })
})

describe('深挖三十 · OMS Promise.all 分面', { timeout: 60000 }, () => {
  it('AccountAssets 账单失败不灭五格卡：待核销呈未知、错误明示', async () => {
    useReal()
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = String(input)
        if (url.includes('/api/oms/billing/balance-warning'))
          return jsonResponse(
            ok([
              {
                currency: 'USD',
                creditLimit: '50.000000',
                orderableAmount: '150.000000',
                warningBalance: '200.000000',
              },
            ]),
          )
        if (url.includes('/api/oms/billing/balance')) return jsonResponse(ok('100.000000'))
        if (url.includes('/api/oms/billing/bills')) return fail('账单不可用')
        if (url.includes('/api/oms/billing/flows')) return jsonResponse(ok({ items: [], total: 0 }))
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    await mountPage(AccountAssetsView)
    await settle()
    expect(byTestId('oms-account-balance').textContent).toContain('100.0000')
    expect(byTestId('oms-account-credit-limit').textContent).toContain('50.0000')
    expect(byTestId('oms-account-pending-writeoff').textContent).toContain('未知')
    expect(byTestId('oms-account-cards-error').textContent).toContain('账单')
  })

  it('Accounts 权限树目录失败不灭账号/角色列表', async () => {
    useReal()
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: string) => {
        const url = String(input)
        if (url.includes('/api/oms/permissions/tree')) return fail('权限树不可用')
        if (url.includes('/api/oms/roles'))
          return jsonResponse(ok([{ id: 3, name: '运营角色', menuPermissions: [] }]))
        if (url.includes('/api/oms/accounts'))
          return jsonResponse(
            ok([
              {
                id: 8,
                account: 'sub1',
                name: '子账号一',
                email: '',
                phone: '',
                roleId: 3,
                warehouseScopeAll: true,
                warehouseIds: [],
                status: 'ENABLED',
              },
            ]),
          )
        if (url.includes('/api/oms/warehouses/business')) return jsonResponse(ok([]))
        throw new Error(`未预期的请求: ${url}`)
      }),
    )
    const wrapper = await mountPage(AccountsView)
    await settle()
    expect(wrapper.text()).toContain('sub1')
    expect(document.body.textContent).toContain('权限树')
  })
})
