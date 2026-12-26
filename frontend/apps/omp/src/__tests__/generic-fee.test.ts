import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import {
  getMockGenericFeeState,
  resetMockGenericFeeState,
  resetSharedMockBillingState,
} from '@fleex/shared'
import BillsView from '../views/BillsView.vue'
import FeeDocumentsView from '../views/FeeDocumentsView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * D0003 通用费用记录前端面（mock 模式）：业务费用页列表三态/创建补入
 * 费用（关联同有同无拦截）/作废终态，应收账单页只含通用费用汇集出账
 * → 详情内含呈现 → 废弃回滚未出账。mock 状态跨页共享同一本账。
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
  const host = byTestId(testId)
  const input = (
    host.tagName === 'INPUT' || host.tagName === 'TEXTAREA'
      ? host
      : host.querySelector('input, textarea')
  ) as HTMLInputElement
  input.focus()
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
  input.dispatchEvent(new Event('change', { bubbles: true }))
  input.blur()
  await settle()
}

beforeEach(() => {
  resetMockGenericFeeState()
  resetSharedMockBillingState()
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
})

afterEach(() => {
  document.body.innerHTML = ''
})

describe('OMP 通用费用记录 mock 面（D0003）', { timeout: 30000 }, () => {
  it('业务费用页列表：种子未出账记录三态呈现、负金额冲减可见', async () => {
    const wrapper = await mountPage(FeeDocumentsView)
    await settle()
    const table = byTestId('omp-generic-fee-table')
    expect(table.textContent).toContain('GF202612100001')
    expect(table.textContent).toContain('128.5000')
    expect(table.textContent).toContain('未出账')
    expect(table.textContent).toContain('-15.0000')
    expect(wrapper.text()).toContain('创建补入费用')
  })

  it('创建补入费用：关联只填单号被同有同无拦截，补齐类型后记账成功', async () => {
    await mountPage(FeeDocumentsView)
    await settle()
    byTestId('omp-generic-fee-create').click()
    await settle()
    await setInputValue('omp-generic-fee-create-amount-input', '66.66666')
    await setInputValue('omp-generic-fee-create-remark-input', '头程海运费补记')
    await setInputValue('omp-generic-fee-create-related-no-input', 'OBS-TEST-1')
    byTestId('omp-generic-fee-create-dialog-confirm').click()
    await settle()
    expect(byTestId('omp-generic-fee-error').textContent).toContain('同时填写或同时留空')
    expect(getMockGenericFeeState().records).toHaveLength(3)
    // 补选关联类型后确认记账
    byTestId('omp-generic-fee-create-related-type-select').click()
    await settle()
    const option = [
      ...document.body.querySelectorAll<HTMLElement>('.el-select-dropdown__item'),
    ].find((el) => el.textContent?.trim() === '出库单')
    if (!option) throw new Error('未找到关联类型选项')
    option.click()
    await settle()
    byTestId('omp-generic-fee-create-dialog-confirm').click()
    await settle()
    const created = getMockGenericFeeState().records[0]!
    expect(created.amount).toBe('66.666700')
    expect(created.relatedDocType).toBe('OUTBOUND_ORDER')
    expect(created.status).toBe('UNBILLED')
    expect(byTestId('omp-generic-fee-table').textContent).toContain(created.docNo)
  })

  it('作废：二次确认终态文案、作废后状态已作废且按钮禁用', async () => {
    await mountPage(FeeDocumentsView)
    await settle()
    byTestId('omp-generic-fee-row-void-GF202612100001').click()
    await settle()
    expect(byTestId('omp-generic-fee-void-dialog').textContent).toContain('终态、不可恢复')
    await setInputValue('omp-generic-fee-void-reason-input', '重复记账')
    byTestId('omp-generic-fee-void-dialog-confirm').click()
    await settle()
    const record = getMockGenericFeeState().records.find((r) => r.docNo === 'GF202612100001')!
    expect(record.status).toBe('VOIDED')
    expect(record.voidReason).toBe('重复记账')
    const table = byTestId('omp-generic-fee-table')
    expect(table.textContent).toContain('已作废')
    const voidButton = byTestId('omp-generic-fee-row-void-GF202612100001') as HTMLButtonElement
    expect(voidButton.disabled || voidButton.classList.contains('is-disabled')).toBe(true)
  })

  it('账单只含通用费用汇集：勾选生成转已出账、详情内含呈现、废弃回滚', async () => {
    const wrapper = await mountPage(BillsView)
    await settle()
    const gfTable = byTestId('omp-bill-generic-fee-table')
    expect(gfTable.textContent).toContain('GF202612100001')
    const checkboxes = gfTable.querySelectorAll<HTMLElement>('tbody .el-checkbox')
    expect(checkboxes.length).toBe(2)
    checkboxes.forEach((c) => c.click())
    await settle()
    byTestId('omp-bill-generate').click()
    await settle()
    const state = getMockGenericFeeState()
    expect(state.records.filter((r) => r.status === 'BILLED')).toHaveLength(2)
    expect(wrapper.text()).toContain('113.5000')
    // 详情内含通用费用记录
    byTestId('omp-bill-row-view-BL-20261206-001').click()
    await settle()
    const detailFees = byTestId('omp-bill-detail-generic-fees')
    expect(detailFees.textContent).toContain('GF202612100001')
    expect(detailFees.textContent).toContain('GF202612100002')
    // 废弃回滚未出账
    byTestId('omp-bill-row-discard-BL-20261206-001').click()
    await settle()
    const box = document.body.querySelector<HTMLElement>('.el-message-box')
    const okButton = [...(box?.querySelectorAll('button') ?? [])].find((b) =>
      ['确定'].includes(b.textContent?.trim() ?? ''),
    )
    if (!okButton) throw new Error('未找到废弃确认按钮')
    okButton.click()
    await settle()
    expect(state.records.filter((r) => r.status === 'UNBILLED')).toHaveLength(2)
    expect(byTestId('omp-bill-generic-fee-table').textContent).toContain('GF202612100001')
  })
})
