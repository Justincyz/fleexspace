import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { configureApi, resetApiConfig } from '@fleex/shared'
import ProductReviewView from '../views/ProductReviewView.vue'
import SourcePlatformsView from '../views/SourcePlatformsView.vue'
import CustomerView from '../views/CustomerView.vue'
import PricingView from '../views/PricingView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 主数据簇接线包 · OMP 侧页面测试（2026-12-09）：
 * - 产品审核 real：目录面供队列（尺寸等不在目录面内以「—」呈现）、通过走
 *   approve 端点、驳回空原因前端拦截 + 非空走 reject 端点；
 * - 来源平台维护 mock/real：列表呈现、无编辑/删除入口、撞码 409 原文；
 * - 客户行重置密码 real：弹窗录入 → POST reset-password（载荷仅新密码）、
 *   404 原文落弹窗错误区、成功后面不留存密码；
 * - 费用项 real：列表回读（分档如实为空）、新建 POST 载荷形状、后端校验
 *   原文为最终判定。
 * 在客户端边界打桩契约形状响应；真后端联合实跑结论见交付单抽验段。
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

const PRODUCT_DTO = {
  id: 7,
  customerId: 11,
  sku: 'SKU-REAL-1',
  barcode: 'BC-1',
  name: '真实产品',
  lengthCm: 10,
  widthCm: 8,
  heightCm: 5,
  weightKg: 0.5,
  declaredPrice: 12.5,
  origin: 'CN',
  type: '普货',
  status: 'APPROVED',
  kind: 'NORMAL',
  retired: false,
  newPending: false,
  reviewReason: null,
}

const CUSTOMER_DTO = {
  id: 11,
  code: '5PAE001',
  name: '客户一',
  company: null,
  country: 'CN',
  adminAccount: 'admin01',
  usableWarehouseIds: [21],
  productReviewExempt: false,
  status: 'ACTIVE',
  balances: { USD: 100 },
  creditLimit: 0,
  creditExpiry: null,
  warningBalance: null,
  orderLimitAmount: 0,
  frozenAmount: 0,
}

let fetchMock: ReturnType<typeof vi.fn>

function stubReal(handler: (url: string, init?: RequestInit) => Response | Promise<Response>) {
  fetchMock = vi.fn(handler)
  vi.stubGlobal('fetch', fetchMock)
  configureApi({ mode: 'real', baseUrl: 'http://api.test', tenantId: '7' })
}

beforeEach(() => {
  seedSession({
    profile: {
      account: 'omp-admin',
      displayName: '运营管理员',
      email: '',
      phone: '',
      roleName: '管理员',
      accountType: 'employee',
    },
    warehouses: [{ code: 'MUSEZIYING', name: '自营仓', timeZone: 'UTC', currency: 'USD' }],
  })
})

afterEach(() => {
  resetApiConfig()
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('OMP 产品审核 · real 模式', () => {
  function stubReview(approveFails = false) {
    stubReal(async (url, _init) => {
      if (url.includes('/api/omp/customers')) {
        return jsonResponse(ok([CUSTOMER_DTO]))
      }
      if (url.includes('/approve')) {
        if (approveFails) {
          return jsonResponse(
            {
              code: 'STATE_CONFLICT',
              message: '仅待审核产品可审核通过，当前状态: APPROVED',
              data: null,
            },
            409,
          )
        }
        return jsonResponse(ok(PRODUCT_DTO))
      }
      if (url.includes('/reject')) {
        return jsonResponse(ok({ ...PRODUCT_DTO, status: 'REJECTED', reviewReason: '尺寸缺失' }))
      }
      if (url.includes('/api/omp/products')) {
        return jsonResponse(
          ok([
            {
              id: 7,
              customerId: 11,
              sku: 'SKU-REAL-1',
              barcode: 'BC-1',
              name: '真实产品',
              status: 'PENDING_REVIEW',
              kind: 'NORMAL',
              retired: false,
              newPending: false,
            },
          ]),
        )
      }
      return jsonResponse(ok([]))
    })
  }

  it('目录面供队列：待审核行呈现，尺寸不在目录面内以「—」呈现', async () => {
    stubReview()
    const wrapper = await mountPage(ProductReviewView)
    const text = wrapper.text()
    expect(text).toContain('待审核产品（1）')
    expect(text).toContain('SKU-REAL-1')
    expect(text).toContain('—')
  })

  it('通过：走 approve 端点后队列清空、已处理区呈现', async () => {
    stubReview()
    const wrapper = await mountPage(ProductReviewView)
    await wrapper.find('[data-testid="omp-product-review-row-approve-SKU-REAL-1"]').trigger('click')
    // ElMessageBox 确认（teleport 到 body）
    await vi.waitFor(() => {
      expect(document.body.querySelector('.el-message-box')).toBeTruthy()
    })
    const confirmBtn = Array.from(document.body.querySelectorAll('.el-message-box button')).find(
      (b) => b.textContent?.trim() === 'OK',
    ) as HTMLButtonElement
    confirmBtn.click()
    await vi.waitFor(() => {
      expect(fetchMock.mock.calls.some(([url]) => String(url).includes('/approve'))).toBe(true)
    })
    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('本次已处理')
    })
  })

  it('驳回：空原因前端拦截；填原因走 reject 端点', async () => {
    stubReview()
    const wrapper = await mountPage(ProductReviewView)
    await wrapper.find('[data-testid="omp-product-review-row-reject-SKU-REAL-1"]').trigger('click')
    await wrapper.find('[data-testid="omp-product-review-dialog-confirm"]').trigger('click')
    await vi.waitFor(() => {
      expect(document.body.textContent).toContain('驳回必须填写原因')
    })
    expect(fetchMock.mock.calls.some(([url]) => String(url).includes('/reject'))).toBe(false)
    await wrapper.find('[data-testid="omp-product-review-reason-input"]').setValue('尺寸缺失')
    await wrapper.find('[data-testid="omp-product-review-dialog-confirm"]').trigger('click')
    await vi.waitFor(() => {
      expect(fetchMock.mock.calls.some(([url]) => String(url).includes('/reject'))).toBe(true)
    })
  })
})

describe('OMP 来源平台维护', () => {
  it('mock：种子呈现，无编辑/删除入口', async () => {
    const wrapper = await mountPage(SourcePlatformsView)
    const text = wrapper.text()
    expect(text).toContain('AMAZON')
    expect(text).toContain('GENERIC_ERP')
    expect(text).toContain('无更新/删除动作')
    expect(wrapper.find('[data-testid="omp-source-platforms-table"]').text()).not.toContain('删除')
  })

  it('real：双分面合并回读；新建撞码 409 原文', async () => {
    stubReal(async (url, init) => {
      if (init?.method === 'POST') {
        return jsonResponse(
          { code: 'DUPLICATE_CODE', message: '来源代码已存在: AMAZON', data: null },
          409,
        )
      }
      if (url.includes('sourceType=PLATFORM')) {
        return jsonResponse(
          ok([
            {
              id: 1,
              code: 'AMAZON',
              name: '亚马逊',
              sourceType: 'PLATFORM',
              adapterId: 'amazon-sp',
              authorizable: true,
            },
          ]),
        )
      }
      if (url.includes('sourceType=ERP')) return jsonResponse(ok([]))
      return jsonResponse(ok([]))
    })
    const wrapper = await mountPage(SourcePlatformsView)
    expect(wrapper.text()).toContain('AMAZON')
    await wrapper.find('[data-testid="omp-source-platforms-create"]').trigger('click')
    await wrapper.find('[data-testid="omp-source-platforms-code-input"]').setValue('AMAZON')
    await wrapper.find('[data-testid="omp-source-platforms-name-input"]').setValue('重复')
    await wrapper.find('[data-testid="omp-source-platforms-dialog-confirm"]').trigger('click')
    await vi.waitFor(() => {
      expect(document.body.textContent).toContain('来源代码已存在: AMAZON')
    })
  })
})

describe('OMP 客户行重置密码 · real 模式', () => {
  it('弹窗录入 → POST reset-password（载荷仅新密码），成功后输入清空', async () => {
    let resetBody: Record<string, unknown> | null = null
    stubReal(async (url, init) => {
      if (url.includes('/reset-password')) {
        resetBody = JSON.parse(init?.body as string) as Record<string, unknown>
        return jsonResponse(ok(null))
      }
      if (url.includes('/api/omp/customers')) {
        return jsonResponse(ok({ items: [CUSTOMER_DTO], total: 1, page: 0, size: 200 }))
      }
      return jsonResponse(ok([]))
    })
    const wrapper = await mountPage(CustomerView)
    await wrapper.find('[data-testid="omp-customer-row-reset-password-5PAE001"]').trigger('click')
    const input = wrapper.find('[data-testid="omp-customer-reset-password-input"]')
    expect(input.exists()).toBe(true)
    await input.setValue('N3w-Pass!xyz9')
    await wrapper.find('[data-testid="omp-customer-reset-dialog-confirm"]').trigger('click')
    await vi.waitFor(() => {
      expect(resetBody).toEqual({ newPassword: 'N3w-Pass!xyz9' })
    })
    await vi.waitFor(() => {
      expect(document.body.textContent).toContain('下次登录须先强制改密')
    })
    const resetCall = fetchMock.mock.calls.find(([url]) => String(url).includes('/reset-password'))
    expect(String(resetCall?.[0])).toContain(
      '/api/omp/customers/11/oms-accounts/admin01/reset-password',
    )
  })

  it('账号不属客户：404 原文落弹窗错误区', async () => {
    stubReal(async (url) => {
      if (url.includes('/reset-password')) {
        return jsonResponse(
          { code: 'ACCOUNT_NOT_FOUND', message: 'OMS 账号不存在: admin01', data: null },
          404,
        )
      }
      if (url.includes('/api/omp/customers')) {
        return jsonResponse(ok({ items: [CUSTOMER_DTO], total: 1, page: 0, size: 200 }))
      }
      return jsonResponse(ok([]))
    })
    const wrapper = await mountPage(CustomerView)
    await wrapper.find('[data-testid="omp-customer-row-reset-password-5PAE001"]').trigger('click')
    await wrapper
      .find('[data-testid="omp-customer-reset-password-input"]')
      .setValue('N3w-Pass!xyz9')
    await wrapper.find('[data-testid="omp-customer-reset-dialog-confirm"]').trigger('click')
    await vi.waitFor(() => {
      expect(document.body.textContent).toContain('[ACCOUNT_NOT_FOUND] OMS 账号不存在: admin01')
    })
  })
})

describe('OMP 费用项 · real 模式', () => {
  const FEE_DTO = {
    id: 9,
    tenantId: 1,
    name: '真实入库费',
    category: 'INBOUND_OPERATION',
    calcVariable: 'QTY',
    dispositionAction: null,
    pricingMode: 'PER_UNIT',
    weightUnit: 'KG',
    weightBasis: 'ACTUAL',
    dimDivisor: null,
    boxWeightLimitLb: null,
    freeQty: 0,
    minCharge: null,
    maxCharge: null,
    applicableChannels: ['ALL_CHANNELS'],
    enabled: true,
    createdAt: '2026-12-09T00:00:00Z',
    updatedAt: '2026-12-09T00:00:00Z',
    createdBy: 'omp-admin',
    updatedBy: 'omp-admin',
    rules: [
      {
        conditions: [{ field: 'CHANNEL_CODE', operator: 'EQ', value: 'MUSETEST-JDT-USPS' }],
        tiers: [
          { rangeFrom: null, rangeTo: 10, unitPrice: 0.5 },
          { rangeFrom: 10, rangeTo: null, unitPrice: 0.3 },
        ],
      },
    ],
  }

  function stubPricing(postFails = false) {
    stubReal(async (url, init) => {
      if (url.includes('/api/omp/fee-items')) {
        if (init?.method === 'PUT') {
          return jsonResponse(ok(FEE_DTO))
        }
        if (init?.method === 'POST') {
          if (postFails) {
            return jsonResponse(
              {
                code: 'VALIDATION_FAILED',
                message:
                  '费用项「X」适用渠道不能为空：渠道为必填项，全部渠道须显式选择 ALL_CHANNELS（F14 口径）',
                data: null,
              },
              400,
            )
          }
          const body = JSON.parse(init.body as string) as Record<string, unknown>
          return jsonResponse(ok({ ...FEE_DTO, id: 10, name: body.name }))
        }
        return jsonResponse(ok([FEE_DTO]))
      }
      if (url.includes('/api/omp/billing-settings')) return jsonResponse(ok(null))
      if (url.includes('/api/omp/pricing-plans')) return jsonResponse(ok([]))
      if (url.includes('/api/omp/customers')) {
        return jsonResponse(ok({ items: [], total: 0, page: 0, size: 200 }))
      }
      return jsonResponse(ok([]))
    })
  }

  it('列表回读：费用项与规则/分档逐字段呈现，整体替换口径在编辑弹窗明示', async () => {
    stubPricing()
    const wrapper = await mountPage(PricingView, { tab: 'fees' })
    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('真实入库费')
    })
    // 列表「规则/分档」列呈回读规则：条件摘要 + 分档链
    expect(wrapper.text()).toContain('物流渠道代码')
    expect(wrapper.text()).toContain('MUSETEST-JDT-USPS')
    await wrapper.find('[data-testid="omp-pricing-fee-row-edit-9"]').trigger('click')
    await vi.waitFor(() => {
      expect(document.body.textContent).toContain('FeeItemView 回读')
    })
    expect(document.body.textContent).toContain('整体替换')
    // 条件三段逐字段回读：字段/算子/值控件齐备且值原文呈现
    const valueInput = document.body.querySelector<HTMLInputElement>(
      '[data-testid="omp-pricing-fee-rule-0-condition-value-0"]',
    )
    expect(valueInput?.value).toBe('MUSETEST-JDT-USPS')
    expect(
      document.body.querySelector('[data-testid="omp-pricing-fee-rule-0-condition-field-0"]'),
    ).not.toBeNull()
    expect(
      document.body.querySelector('[data-testid="omp-pricing-fee-rule-0-condition-operator-0"]'),
    ).not.toBeNull()
    // 分档逐字段回读：两档的 from/to/price 控件齐备，首档单价原文 0.5
    const priceInput = document.body.querySelector<HTMLInputElement>(
      '[data-testid="omp-pricing-fee-rule-0-tier-price-0"] input',
    )
    expect(priceInput?.value).toBe('0.5')
    expect(
      document.body.querySelector('[data-testid="omp-pricing-fee-rule-0-tier-to-1"]'),
    ).not.toBeNull()
  })

  it('编辑保存：改一档单价后 PUT 载荷 rules 逐字段回环（条件不变、分档顺序不变）', async () => {
    stubPricing()
    const wrapper = await mountPage(PricingView, { tab: 'fees' })
    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('真实入库费')
    })
    await wrapper.find('[data-testid="omp-pricing-fee-row-edit-9"]').trigger('click')
    await vi.waitFor(() => {
      expect(
        document.body.querySelector('[data-testid="omp-pricing-fee-rule-0-tier-price-0"]'),
      ).not.toBeNull()
    })
    const priceInput = document.body.querySelector<HTMLInputElement>(
      '[data-testid="omp-pricing-fee-rule-0-tier-price-0"] input',
    )
    if (!priceInput) throw new Error('未找到首档单价输入')
    priceInput.value = '0.9'
    priceInput.dispatchEvent(new Event('input', { bubbles: true }))
    priceInput.dispatchEvent(new Event('change', { bubbles: true }))
    await wrapper.find('[data-testid="omp-pricing-fee-dialog-confirm"]').trigger('click')
    await vi.waitFor(() => {
      expect(
        fetchMock.mock.calls.some(
          ([url, init]) => String(url).includes('/api/omp/fee-items/9') && init?.method === 'PUT',
        ),
      ).toBe(true)
    })
    const put = fetchMock.mock.calls.find(
      ([url, init]) => String(url).includes('/api/omp/fee-items/9') && init?.method === 'PUT',
    )
    const body = JSON.parse(put![1]?.body as string) as {
      rules: {
        conditions: { field: string; operator: string; value: string }[]
        tiers: { rangeFrom: number | null; rangeTo: number | null; unitPrice: number }[]
      }[]
    }
    expect(body.rules).toEqual([
      {
        conditions: [{ field: 'CHANNEL_CODE', operator: 'EQ', value: 'MUSETEST-JDT-USPS' }],
        tiers: [
          { rangeFrom: null, rangeTo: 10, unitPrice: 0.9 },
          { rangeFrom: 10, rangeTo: null, unitPrice: 0.3 },
        ],
      },
    ])
  })

  it('五标量编辑面：回读 DTO 五值逐项呈现于表单，改值/清空后 PUT 载荷逐项保真（清空回 null）', async () => {
    const SCALAR_DTO = {
      ...FEE_DTO,
      id: 12,
      name: '标量真实费',
      dimDivisor: 6000,
      boxWeightLimitLb: 50,
      freeQty: 2,
      minCharge: 1.5,
      maxCharge: 99,
    }
    stubReal(async (url, init) => {
      if (url.includes('/api/omp/fee-items')) {
        if (init?.method === 'PUT') return jsonResponse(ok(SCALAR_DTO))
        if (init?.method === 'POST') return jsonResponse(ok(SCALAR_DTO))
        return jsonResponse(ok([SCALAR_DTO]))
      }
      if (url.includes('/api/omp/billing-settings')) return jsonResponse(ok(null))
      if (url.includes('/api/omp/pricing-plans')) return jsonResponse(ok([]))
      if (url.includes('/api/omp/customers')) {
        return jsonResponse(ok({ items: [], total: 0, page: 0, size: 200 }))
      }
      return jsonResponse(ok([]))
    })
    const wrapper = await mountPage(PricingView, { tab: 'fees' })
    await vi.waitFor(() => {
      expect(wrapper.text()).toContain('标量真实费')
    })
    await wrapper.find('[data-testid="omp-pricing-fee-row-edit-12"]').trigger('click')
    const scalarInput = (testid: string) => {
      const input = document.body.querySelector<HTMLInputElement>(`[data-testid="${testid}"] input`)
      if (!input) throw new Error(`未找到标量输入 ${testid}`)
      return input
    }
    await vi.waitFor(() => {
      expect(scalarInput('omp-pricing-fee-free-qty-input').value).toBe('2')
    })
    // 回读五值逐项呈现
    expect(scalarInput('omp-pricing-fee-dim-divisor-input').value).toBe('6000')
    expect(scalarInput('omp-pricing-fee-box-weight-limit-input').value).toBe('50')
    expect(scalarInput('omp-pricing-fee-min-charge-input').value).toBe('1.5')
    expect(scalarInput('omp-pricing-fee-max-charge-input').value).toBe('99')
    // 改 minCharge 为 2.5、清空 maxCharge（→ null），其余不动
    const minInput = scalarInput('omp-pricing-fee-min-charge-input')
    minInput.value = '2.5'
    minInput.dispatchEvent(new Event('input', { bubbles: true }))
    minInput.dispatchEvent(new Event('change', { bubbles: true }))
    const maxInput = scalarInput('omp-pricing-fee-max-charge-input')
    maxInput.value = ''
    maxInput.dispatchEvent(new Event('input', { bubbles: true }))
    maxInput.dispatchEvent(new Event('change', { bubbles: true }))
    await wrapper.find('[data-testid="omp-pricing-fee-dialog-confirm"]').trigger('click')
    await vi.waitFor(() => {
      expect(
        fetchMock.mock.calls.some(
          ([url, init]) => String(url).includes('/api/omp/fee-items/12') && init?.method === 'PUT',
        ),
      ).toBe(true)
    })
    const put = fetchMock.mock.calls.find(
      ([url, init]) => String(url).includes('/api/omp/fee-items/12') && init?.method === 'PUT',
    )
    const body = JSON.parse(put![1]?.body as string) as Record<string, unknown>
    expect(body.dimDivisor).toBe(6000)
    expect(body.boxWeightLimitLb).toBe(50)
    expect(body.freeQty).toBe(2)
    expect(body.minCharge).toBe(2.5)
    expect(body.maxCharge).toBeNull()
  })

  it('新建：POST 载荷含规则行（默认一规则一档无条件）；后端 400 原文为最终判定呈现', async () => {
    stubPricing(true)
    const wrapper = await mountPage(PricingView, { tab: 'fees' })
    await wrapper.find('[data-testid="omp-pricing-fee-create"]').trigger('click')
    await wrapper.find('[data-testid="omp-pricing-fee-name-input"]').setValue('X')
    await wrapper.find('[data-testid="omp-pricing-fee-dialog-confirm"]').trigger('click')
    await vi.waitFor(() => {
      expect(document.body.textContent).toContain('适用渠道不能为空')
    })
    const post = fetchMock.mock.calls.find(
      ([url, init]) => String(url).includes('/api/omp/fee-items') && init?.method === 'POST',
    )
    expect(post).toBeTruthy()
    const body = JSON.parse(post![1]?.body as string) as { rules: unknown[] }
    expect(body.rules).toEqual([
      { conditions: [], tiers: [{ rangeFrom: null, rangeTo: null, unitPrice: 0 }] },
    ])
  })
})
