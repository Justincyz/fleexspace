import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import {
  MOCK_CUSTOMERS,
  MOCK_OUTBOUND_ORDERS,
  MOCK_PRODUCTS,
  MOCK_STOCK,
  type CustomerRecord,
  type OutboundOrderRecord,
} from '@fleex/shared'
import OutboundView from '../views/OutboundView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * QA 第 15 轮 S3-1 销项（方案①）：TC-WP06-003/004 两错误码的 OMS 提交页组件级触发。
 * 测试内注入门槛夹具客户（不进正式种子）：
 * - 5PAE901 复演批次 H02：余额 31.6000、授信 0 → 可下单 31.600000；
 * - 5PAE902 余额充足（500）但限制下单金额 50.0000。
 * 两户共用同一夹具订单（0.337kg × 89 件、ch-no-service、90210）——同源试算精确落
 * 114.500000（运费段 20 + 操作费 89 + 出库处理费 5 档 + JDT 订单处理费 0.5；
 * 票总重 29.993kg = 66.13lb 落 60–120lb 档，盘点 A11 单位对齐后口径——
 * 对齐前 kg 数值误作 lb 落 2.5 档得 112），真实驱动列表「提交」按钮，断言 ElMessage 明示透传
 * `[错误码] 文案` 且文案含试算与门槛两金额。
 */

const FIXTURE_SKU = 'FIXTURE-LIGHT-0337'

function fixtureCustomer(overrides: Partial<CustomerRecord>): CustomerRecord {
  return {
    code: '5PAE901',
    name: 'MUSETEST-门槛夹具',
    company: 'MUSETEST-门槛夹具',
    country: 'CN',
    adminAccount: 'fixture',
    usableWarehouses: ['MUSEZIYING'],
    productReviewExempt: true,
    status: '可用',
    balances: { USD: '31.6000' },
    creditLimit: '0.0000',
    creditExpiry: null,
    warningBalance: '0.0000',
    orderLimitAmount: '0.0000',
    frozenAmount: '0.0000',
    ...overrides,
  }
}

function fixtureOrder(customerCode: string, code: string): OutboundOrderRecord {
  return {
    id: 9900,
    code,
    customerCode,
    warehouseCode: 'MUSEZIYING',
    channelCode: 'ch-no-service',
    channelType: 'NO_SERVICE',
    recipientName: 'John Smith',
    recipientCountry: 'US',
    recipientState: 'CA',
    recipientCity: 'Los Angeles',
    recipientAddress: '1234 Main Street',
    recipientZip: '90210',
    addressType: 'RESIDENTIAL',
    currency: 'USD',
    labelFileRef: null,
    lines: [{ sku: FIXTURE_SKU, qty: 89, lockedQty: 0 }],
    omsStatus: 'pending_submit',
    wmsStatus: null,
    interceptionStatus: 'NONE',
    waveCode: null,
    parcels: [],
    reviewed: false,
    reviewedQty: 0,
    weighedWeightKg: null,
    zone: null,
    trialAmount: null,
    feeAmount: null,
    feeDocCode: null,
    abnormalHold: false,
    routingCarrier: null,
    routingZone: null,
    routingTrace: null,
    createdAtIso: '2026-12-06T08:00:00.000Z',
  }
}

function injectFixtures() {
  for (const customer of [
    fixtureCustomer({ code: '5PAE901' }),
    fixtureCustomer({
      code: '5PAE902',
      balances: { USD: '500.0000' },
      orderLimitAmount: '50.0000',
    }),
  ]) {
    if (!MOCK_CUSTOMERS.some((c) => c.code === customer.code)) MOCK_CUSTOMERS.push(customer)
    MOCK_PRODUCTS.push({
      id: `p-${customer.code}`,
      customerCode: customer.code,
      sku: FIXTURE_SKU,
      barcode: 'FIXTURE-0337',
      name: '门槛夹具产品（0.337kg）',
      lengthCm: 10,
      widthCm: 8,
      heightCm: 5,
      weightKg: 0.337,
      declaredPrice: '10.0000',
      origin: 'CN',
      type: '普通货',
      status: '已审核',
      isNewPending: false,
    })
    MOCK_STOCK.push({
      customerCode: customer.code,
      sku: FIXTURE_SKU,
      warehouseCode: 'MUSEZIYING',
      availableQty: 200,
      lockedQty: 0,
      defectiveQty: 0,
      locationCode: 'MUSEKW01',
    })
  }
  MOCK_OUTBOUND_ORDERS.push(fixtureOrder('5PAE901', 'OBS-FIXTURE-H02'))
  MOCK_OUTBOUND_ORDERS.push(fixtureOrder('5PAE902', 'OBS-FIXTURE-LIMIT'))
}
injectFixtures()

afterEach(() => {
  document.body.innerHTML = ''
})

async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}

async function submitFixtureOrder(customerCode: string, orderCode: string) {
  seedSession({ customerCode })
  const wrapper = await mountPage(OutboundView)
  await settle()
  const row = wrapper.findAll('tr').find((r) => r.text().includes(orderCode))
  if (!row) throw new Error(`未找到夹具订单行: ${orderCode}`)
  const btn = row.findAll('button').find((b) => b.text() === '提交')
  if (!btn) throw new Error('未找到提交按钮')
  await btn.trigger('click')
  await settle()
  return wrapper
}

function messageText(): string {
  return document.body.querySelector('.el-message')?.textContent ?? ''
}

describe(
  'OMS 提交页两错误码组件级触发（TC-WP06-003/004 · QA 第 15 轮 S3-1）',
  {
    timeout: 30000,
  },
  () => {
    it('TC-WP06-003 ★ H02 复演：余额 31.6 提交试算 114.5 的单 → [ORDERABLE_INSUFFICIENT] 明示两金额且不锁定', async () => {
      const wrapper = await submitFixtureOrder('5PAE901', 'OBS-FIXTURE-H02')
      const text = messageText()
      expect(text).toContain('[ORDERABLE_INSUFFICIENT]')
      expect(text).toContain('114.500000')
      expect(text).toContain('31.600000')
      // 拦截后订单仍待提交（未成单、未锁定）
      const row = wrapper.findAll('tr').find((r) => r.text().includes('OBS-FIXTURE-H02'))
      expect(row?.text()).toContain('待提交')
    })

    it('TC-WP06-004 限制下单金额：试算 114.5 超限额 50 → [ORDER_LIMIT_EXCEEDED] 明示两金额', async () => {
      const wrapper = await submitFixtureOrder('5PAE902', 'OBS-FIXTURE-LIMIT')
      const text = messageText()
      expect(text).toContain('[ORDER_LIMIT_EXCEEDED]')
      expect(text).toContain('114.500000')
      expect(text).toContain('50.0000')
      const row = wrapper.findAll('tr').find((r) => r.text().includes('OBS-FIXTURE-LIMIT'))
      expect(row?.text()).toContain('待提交')
    })
  },
)
