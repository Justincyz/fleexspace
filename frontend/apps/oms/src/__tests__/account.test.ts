import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import { resetSharedMockBillingState } from '@fleex/shared'
import AccountAssetsView from '../views/AccountAssetsView.vue'
import OmsBillsView from '../views/OmsBillsView.vue'
import OmsRechargeView from '../views/OmsRechargeView.vue'
import { mountPage, seedSession } from './helpers'

// 同账单例（深挖三十轮）跨用例隔离
beforeEach(() => resetSharedMockBillingState())

afterEach(() => {
  document.body.innerHTML = ''
})

async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}

describe('OMS 我的账户（第 5 波）', { timeout: 30000 }, () => {
  it('#36 五格卡口径：可下单 = 余额 + 授信；流水逐笔 balanceAfter 且链闭合', async () => {
    seedSession()
    const wrapper = await mountPage(AccountAssetsView)
    await settle()
    expect(wrapper.text()).toContain('账户余额')
    expect(wrapper.text()).toContain('可下单金额')
    expect(wrapper.text()).toContain('12.6000')
    expect(wrapper.text()).toContain('待核销账单额')
    // 流水逐笔呈现变动后余额，链尾 = 账户余额
    expect(wrapper.text()).toContain('25.1000')
    expect(wrapper.text()).toContain('-8.9000')
    expect(wrapper.text()).toContain('流水链逐笔复算闭合（与 OMP 同源同序）')
    // A25-018 页面终局对齐：五格卡 testid 逐格可断（QA 页面腿前置）
    for (const tid of ['oms-account-balance','oms-account-credit-limit','oms-account-orderable','oms-account-warning-balance','oms-account-pending-writeoff']) {
      expect(document.body.querySelector(`[data-testid="${tid}"]`)).not.toBeNull()
    }
    expect(document.body.querySelector('[data-testid="oms-account-balance"]')?.textContent).toContain('12.6000')
  })

  it('业务流水分页呈现（backend §120）：分页控件 + total 为筛选后全量', async () => {
    seedSession()
    const wrapper = await mountPage(AccountAssetsView)
    await settle()
    const pagination = document.body.querySelector('[data-testid="oms-account-flows-pagination"]')
    expect(pagination).not.toBeNull()
    expect(pagination?.textContent).toContain('3')
    expect(wrapper.text()).toContain('25.1000')
  })

  it('账单：仅 OMP 审核后可见（未对账不出现），核销状态同步呈现', async () => {
    seedSession({ customerCode: '5PAE003' })
    const wrapper = await mountPage(OmsBillsView)
    await settle()
    expect(wrapper.text()).toContain('BL-JDT-RECONCILING')
    expect(wrapper.text()).toContain('对账中')
    expect(wrapper.text()).not.toContain('BL-JDT-UNRECONCILED')
    expect(wrapper.text()).toContain('核销状态（同步）')
  })

  it('充值：币种必选拦截，未选币种提交报错且不产生记录', async () => {
    seedSession()
    const wrapper = await mountPage(OmsRechargeView)
    await settle()
    expect(wrapper.text()).toContain('RC-261124-001')
    const btn = wrapper.findAll('button').find((b) => b.text() === '提交充值')
    await btn?.trigger('click')
    await settle()
    expect(document.body.querySelector('.el-message')?.textContent).toContain('币种必选')
    expect(wrapper.text()).not.toContain('RC-NEW')
  })
})
