import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { configureApi, resetApiConfig } from '@fleex/shared'
import CustomerView from '../views/CustomerView.vue'
import WarningMessagesView from '../views/WarningMessagesView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 联调轮 · OMP real 模式组件测试（客户端边界打桩契约形状响应）：
 * - 预警页：GET /api/omp/warnings 拉取 + 客户目录回填代码、筛选参数透传、
 *   POST /{id}/handle 后行状态回显；
 * - 客户页：GET /api/omp/customers 拉取并按 DTO 映射渲染（状态枚举/金额）。
 * 请求断言含路径、query 与请求头（安全轮口径：real 模式业务请求停发 X-Tenant-Id，身份归令牌）；真后端联合实跑由 QA 下一轮做。
 */

function seed() {
  seedSession({
    profile: {
      account: 'tester',
      displayName: '测试用户',
      email: 'tester@example.com',
      phone: '13000000000',
      roleName: '超级管理员',
      accountType: 'employee',
    },
  })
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

const CUSTOMER_DTO = {
  id: 3,
  code: '5PAE002',
  name: 'MUSETEST-EUR',
  company: 'MUSETEST-EUR',
  country: 'DE',
  adminAccount: 'museteur',
  usableWarehouseIds: [21],
  productReviewExempt: false,
  status: 'ACTIVE',
  balances: { USD: -0.12 },
  creditLimit: 0,
  creditExpiry: null,
  warningBalance: 10,
  orderLimitAmount: 0,
  frozenAmount: 0,
}

const WARNING_DTO = {
  id: 5,
  tenantId: 7,
  warningType: 'BALANCE',
  customerId: 3,
  message: '[USD] 客户 5PAE002 可下单金额 -0.1200 低于预警余额 10.0000',
  handled: false,
  createdAt: '2026-12-06T03:05:00',
  updatedAt: '2026-12-06T03:05:00',
}

type Handler = (url: string, init?: RequestInit) => Response

function stubFetch(handler: Handler) {
  const fetchMock = vi.fn(async (input: string, init?: RequestInit) => handler(input, init))
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}

async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}

beforeEach(() => {
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('OMP 联调 real 模式', { timeout: 30000 }, () => {
  it('预警页：真实端点拉取 + 客户目录回填代码 + 请求头/路径断言', async () => {
    seed()
    const fetchMock = stubFetch((url) => {
      if (url.startsWith('http://api.test/api/omp/warnings')) return jsonResponse(ok([WARNING_DTO]))
      if (url.startsWith('http://api.test/api/omp/customers'))
        return jsonResponse(ok([CUSTOMER_DTO]))
      throw new Error(`未预期的请求: ${url}`)
    })
    const wrapper = await mountPage(WarningMessagesView)
    await settle()
    // 列表来自服务端 DTO，客户列经目录回填为代码（非数值 ID）
    expect(wrapper.text()).toContain('5PAE002')
    expect(wrapper.text()).toContain('可下单金额 -0.1200 低于预警余额')
    expect(wrapper.text()).toContain('未处理')
    const warningsCall = fetchMock.mock.calls.find(([url]) => url.includes('/api/omp/warnings'))
    expect(warningsCall?.[0]).toBe('http://api.test/api/omp/warnings')
    // 安全轮口径：业务请求停发 X-Tenant-Id（身份以令牌为准，本例未登录故亦无 Authorization）
    expect((warningsCall?.[1]?.headers as Record<string, string>)['X-Tenant-Id']).toBeUndefined()
  })

  it('预警页：按客户代码筛选 → 目录解析为 customerId 参数；标记处理走 POST handle 并回显', async () => {
    seed()
    const handledDto = { ...WARNING_DTO, handled: true }
    const fetchMock = stubFetch((url, init) => {
      if (url.includes('/api/omp/warnings/5/handle')) return jsonResponse(ok(handledDto))
      if (url.startsWith('http://api.test/api/omp/warnings')) return jsonResponse(ok([WARNING_DTO]))
      if (url.startsWith('http://api.test/api/omp/customers'))
        return jsonResponse(ok([CUSTOMER_DTO]))
      throw new Error(`未预期的请求: ${url} ${init?.method}`)
    })
    const wrapper = await mountPage(WarningMessagesView)
    await settle()
    const filterInput = wrapper.find('[data-testid="omp-warnings-customer-filter"]')
    await filterInput.setValue('5PAE002')
    await wrapper.find('[data-testid="omp-warnings-filter-apply"]').trigger('click')
    await settle()
    const listCalls = fetchMock.mock.calls.filter(([url]) =>
      url.startsWith('http://api.test/api/omp/warnings?'),
    )
    expect(listCalls.length).toBeGreaterThan(0)
    expect(listCalls[listCalls.length - 1]?.[0]).toContain('customerId=3')
    // 标记处理
    await wrapper.find('[data-testid="omp-warnings-row-handle-5"]').trigger('click')
    await settle()
    const handleCall = fetchMock.mock.calls.find(([url]) => url.includes('/warnings/5/handle'))
    expect(handleCall?.[1]?.method).toBe('POST')
    expect(wrapper.text()).toContain('已处理')
  })

  it('预警页：服务端错误码透传到页内错误区（不笼统化）', async () => {
    seed()
    stubFetch((url) => {
      if (url.startsWith('http://api.test/api/omp/warnings')) {
        return jsonResponse({ code: 'VALIDATION_FAILED', message: '租户头缺失', data: null }, 400)
      }
      return jsonResponse(ok([]))
    })
    const wrapper = await mountPage(WarningMessagesView)
    await settle()
    const alert = wrapper.find('[data-testid="omp-warnings-error"]')
    expect(alert.exists()).toBe(true)
    expect(alert.text()).toContain('[VALIDATION_FAILED] 租户头缺失')
  })

  it('客户页：服务端分页拉取（v1.0.4 变体），DTO 映射渲染（状态/余额 4 位展示）', async () => {
    seed()
    const realCustomer = {
      ...CUSTOMER_DTO,
      id: 8,
      code: '5PAE777',
      name: '真实接口客户甲',
      adminAccount: 'realcust',
      balances: { USD: 12.6 },
    }
    const fetchMock = stubFetch((url) => {
      if (url.startsWith('http://api.test/api/omp/customers'))
        return jsonResponse(ok({ items: [realCustomer], total: 1, page: 0, size: 20 }))
      throw new Error(`未预期的请求: ${url}`)
    })
    const wrapper = await mountPage(CustomerView)
    await settle()
    expect(wrapper.text()).toContain('5PAE777')
    expect(wrapper.text()).toContain('真实接口客户甲')
    expect(wrapper.text()).toContain('12.6000')
    expect(wrapper.text()).toContain('可用')
    expect(wrapper.text()).not.toContain('MUSETEST-JDT')
    const call = fetchMock.mock.calls[0]
    expect(call?.[0]).toBe('http://api.test/api/omp/customers?page=0&size=20')
    expect((call?.[1]?.headers as Record<string, string>)['X-Tenant-Id']).toBeUndefined()
  })
})

describe('OMP 客户服务端分页（契约 v1.0.4）', { timeout: 30000 }, () => {
  function pageDto(id: number, code: string) {
    return { ...CUSTOMER_DTO, id, code, name: `分页客户${code}`, adminAccount: `acct${id}` }
  }

  it('分页控件接服务端 total；翻页按 page=1 重新拉取并换页渲染', async () => {
    seed()
    const fetchMock = stubFetch((url) => {
      if (url.includes('/api/omp/customers?page=1&size=20')) {
        return jsonResponse(ok({ items: [pageDto(31, '5PAE131')], total: 21, page: 1, size: 20 }))
      }
      if (url.startsWith('http://api.test/api/omp/customers')) {
        return jsonResponse(ok({ items: [pageDto(30, '5PAE130')], total: 21, page: 0, size: 20 }))
      }
      throw new Error(`未预期的请求: ${url}`)
    })
    const wrapper = await mountPage(CustomerView)
    await settle()
    expect(wrapper.text()).toContain('5PAE130')
    const pagination = wrapper.find('[data-testid="omp-customer-pagination"]')
    expect(pagination.exists()).toBe(true)
    expect(pagination.find('.el-pagination__total').text()).toContain('21')
    const nextButton = pagination.find('.btn-next')
    await nextButton.trigger('click')
    await settle()
    const pageCall = fetchMock.mock.calls.find(([url]) => url.includes('page=1&size=20'))
    expect(pageCall?.[0]).toBe('http://api.test/api/omp/customers?page=1&size=20')
    expect(wrapper.text()).toContain('5PAE131')
    expect(wrapper.text()).not.toContain('5PAE130')
  })

  it('参数非法 400：VALIDATION_FAILED 错误码与后端文案落页内错误区明示', async () => {
    seed()
    stubFetch((url) => {
      if (url.startsWith('http://api.test/api/omp/customers')) {
        return jsonResponse(
          { code: 'VALIDATION_FAILED', message: 'size 必须在 1~200 之间', data: null },
          400,
        )
      }
      throw new Error(`未预期的请求: ${url}`)
    })
    const wrapper = await mountPage(CustomerView)
    await settle()
    const alert = wrapper.find('[data-testid="omp-customer-error"]')
    expect(alert.exists()).toBe(true)
    expect(alert.text()).toContain('VALIDATION_FAILED')
    expect(alert.text()).toContain('size 必须在 1~200 之间')
  })
})
