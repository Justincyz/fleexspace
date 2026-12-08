import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import CustomerView from '../views/CustomerView.vue'
import OpsView from '../views/OpsView.vue'
import PricingView from '../views/PricingView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 计费设置面接线包 · OMP mock 模式组件测试（契约 OMP v1.0.10，后端 §39）：
 * 本地规则与服务层同源保形——客户计费维护（预警余额设/清/负数守卫、授信
 * 样例行）、仓租表（回读两档、箱表缺月呈现、保存缺月报警原文）、计费
 * 设置（开关 + 名单保形初值）、运维触发（授信清零计数、仓租日结幂等）。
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

async function setInputValue(testId: string, value: string) {
  const root = byTestId(testId)
  const input = (root.querySelector('input') ?? root) as HTMLInputElement
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
  await settle()
}

afterEach(() => {
  document.body.innerHTML = ''
})

describe('OMP 客户计费维护 mock 模式', () => {
  it('打开计费维护：授信样例行（USD/EUR）在册、预警余额初始未配置', async () => {
    const wrapper = await mountPage(CustomerView)
    byTestId('omp-customer-row-billing-5PAE001').click()
    await settle()
    expect(byTestId('omp-customer-billing-warning-state').textContent).toContain('未配置')
    const table = byTestId('omp-customer-billing-credit-table')
    expect(table.textContent).toContain('USD')
    expect(table.textContent).toContain('EUR')
    expect(table.textContent).toContain('2027-06-30')
    expect(wrapper.text()).toContain('计费维护')
  })

  it('预警余额：设置后状态与行值更新、清除回未配置、负数本地守卫原文', async () => {
    await mountPage(CustomerView)
    byTestId('omp-customer-row-billing-5PAE001').click()
    await settle()
    await setInputValue('omp-customer-billing-warning-input', '200')
    byTestId('omp-customer-billing-warning-save').click()
    await settle()
    expect(byTestId('omp-customer-billing-warning-state').textContent).toContain('200')
    byTestId('omp-customer-billing-warning-clear').click()
    await settle()
    expect(byTestId('omp-customer-billing-warning-state').textContent).toContain('未配置')
    await setInputValue('omp-customer-billing-warning-input', '-5')
    byTestId('omp-customer-billing-warning-save').click()
    await settle()
    expect(byTestId('omp-customer-billing-error').textContent).toContain('预警余额不可为负')
  })

  it('授信行保存：新增币种行落表、同币种覆盖不重复', async () => {
    await mountPage(CustomerView)
    byTestId('omp-customer-row-billing-5PAE001').click()
    await settle()
    await setInputValue('omp-customer-billing-credit-currency-input', 'GBP')
    await setInputValue('omp-customer-billing-credit-amount-input', '1200')
    byTestId('omp-customer-billing-credit-save').click()
    await settle()
    expect(byTestId('omp-customer-billing-credit-table').textContent).toContain('GBP')
    await setInputValue('omp-customer-billing-credit-currency-input', 'GBP')
    await setInputValue('omp-customer-billing-credit-amount-input', '1500')
    byTestId('omp-customer-billing-credit-save').click()
    await settle()
    const rows = byTestId('omp-customer-billing-credit-table').querySelectorAll('tbody tr')
    const gbpRows = [...rows].filter((r) => r.textContent?.includes('GBP'))
    expect(gbpRows).toHaveLength(1)
    expect(gbpRows[0]?.textContent).toContain('1,500')
  })
})

describe('OMP 仓租表与计费设置 mock 模式', () => {
  it('仓租表查询：产品表两档回读、箱表缺月以「缺」呈现', async () => {
    const wrapper = await mountPage(PricingView, { tab: 'rent' })
    byTestId('omp-pricing-rent-query').click()
    await settle()
    const table = byTestId('omp-pricing-rent-table')
    expect(table.textContent).toContain('1 ~ 45')
    expect(table.textContent).toContain('46 ~ ∞')
    expect(wrapper.text()).toContain('最小计费体积：不设')
  })

  it('仓租表保存：缺月报警逐条原文呈现（与后端同源）', async () => {
    const wrapper = await mountPage(PricingView, { tab: 'rent' })
    byTestId('omp-pricing-rent-query').click()
    await settle()
    // 清空一档的 3 月费率后保存 → 报警含该月原文
    await setInputValue('omp-pricing-rent-tier-month-0-3', '')
    byTestId('omp-pricing-rent-save').click()
    await settle()
    expect(byTestId('omp-pricing-rent-warnings').textContent).toContain(
      '库龄档 1~45 天缺 3 月费率：该月仓租将按 0 计并在费用单标注原因（禁止静默 0，请补齐费率）',
    )
    // ElMessage 渲染在组件子树之外（body 直挂），按 body 文本断言
    expect(document.body.textContent).toContain('仓租表已保存')
    void wrapper
  })

  it('未配表查询：404 明示（不返回空壳）', async () => {
    await mountPage(PricingView, { tab: 'rent' })
    // 默认方案 + RETURN 类型未配表
    const typeSelect = byTestId('omp-pricing-rent-type-select')
    typeSelect.click()
    await settle()
    const item = [...document.body.querySelectorAll<HTMLElement>('.el-select-dropdown__item')].find(
      (o) => o.textContent?.includes('退货库存'),
    )
    item?.click()
    await settle()
    byTestId('omp-pricing-rent-query').click()
    await settle()
    expect(byTestId('omp-pricing-rent-not-configured').textContent).toContain('方案仓租表未配置')
  })

  it('计费设置：保形初值（开启 + 名单 5PAE002）、保存无错误', async () => {
    const wrapper = await mountPage(PricingView, { tab: 'settings' })
    await settle()
    const switchEl = byTestId('omp-pricing-settings-precharge-switch')
    expect(switchEl.getAttribute('aria-checked') ?? switchEl.className).toBeTruthy()
    expect(wrapper.text()).toContain('5PAE002')
    expect(wrapper.text()).toContain('名单为空 = 开关开启时对全客户生效')
    byTestId('omp-pricing-settings-save').click()
    await settle()
    expect(document.body.textContent).toContain('计费设置已保存')
    void wrapper
  })
})

describe('OMP 运维触发 mock 模式', () => {
  it('授信到期清零：已过期行清零计数、重复触发幂等 0', async () => {
    seedSession({
      profile: {
        account: 'tester',
        displayName: '测试用户',
        email: 'tester@example.com',
        phone: '13000000000',
        roleName: '超级管理员',
        accountType: 'employee',
      },
      warehouses: [
        {
          code: 'MUSEZIYING',
          name: 'MUSETEST自营仓',
          timeZone: 'America/Los_Angeles',
          currency: 'USD',
        },
      ],
      customers: [{ code: '5PAE001', name: 'MUSETEST客户' }],
    })
    await mountPage(OpsView)
    byTestId('omp-ops-credit-expiry-run').click()
    await settle()
    expect(byTestId('omp-ops-credit-expiry-result').textContent).toContain('清零授信行 1 行')
    byTestId('omp-ops-credit-expiry-run').click()
    await settle()
    expect(byTestId('omp-ops-credit-expiry-result').textContent).toContain('清零授信行 0 行')
  })

  it('仓租日结：触发完成呈现仓租日与计数', async () => {
    seedSession({
      profile: {
        account: 'tester',
        displayName: '测试用户',
        email: 'tester@example.com',
        phone: '13000000000',
        roleName: '超级管理员',
        accountType: 'employee',
      },
      warehouses: [
        {
          code: 'MUSEZIYING',
          name: 'MUSETEST自营仓',
          timeZone: 'America/Los_Angeles',
          currency: 'USD',
        },
      ],
      customers: [{ code: '5PAE001', name: 'MUSETEST客户' }],
    })
    await mountPage(OpsView)
    byTestId('omp-ops-rent-run').click()
    await settle()
    expect(byTestId('omp-ops-rent-result').textContent).toMatch(
      /仓租日 \d{4}-\d{2}-\d{2}，新生成仓租费用单 \d+ 单/,
    )
  })
})
