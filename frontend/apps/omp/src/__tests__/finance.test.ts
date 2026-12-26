import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import BillsView from '../views/BillsView.vue'
import CostReconcileView from '../views/CostReconcileView.vue'
import FeeDocumentsView from '../views/FeeDocumentsView.vue'
import GlobalOrdersView from '../views/GlobalOrdersView.vue'
import RechargeAuditView from '../views/RechargeAuditView.vue'
import TasksView from '../views/TasksView.vue'
import WarningMessagesView from '../views/WarningMessagesView.vue'
import { mountPage, seedSession } from './helpers'

/** OMP helpers 的 seedSession 需完整登录结果形状，此处给最小 profile */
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

afterEach(() => {
  document.body.innerHTML = ''
})

async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}

function rowWith(wrapper: Awaited<ReturnType<typeof mountPage>>, text: string) {
  const row = wrapper.findAll('tr').find((r) => r.text().includes(text))
  if (!row) throw new Error(`未找到行: ${text}`)
  return row
}

describe('OMP 费用与监管（第 5 波）', { timeout: 30000 }, () => {
  it('#34 业务费用：未计费明示、未计成本标记、详情双页签与利润口径', async () => {
    seed()
    const wrapper = await mountPage(FeeDocumentsView)
    await settle()
    // 未计费单据金额列明示「未计费」，不显示 0
    expect(rowWith(wrapper, 'FD-OUT-NOPLAN-001').text()).toContain('未计费')
    // 未计成本单据带标记
    expect(rowWith(wrapper, 'FD-IB-JDT-2640').text()).toContain('未计成本')
    // 已计成本单详情：成本页签有利润与利润率
    const row = rowWith(wrapper, 'FD-OBS0012611210RS')
    await row
      .findAll('button')
      .find((b) => b.text() === '详情')
      ?.trigger('click')
    await settle()
    const dialog = document.body.querySelector<HTMLElement>('.el-dialog')
    expect(dialog?.textContent).toContain('费用详情')
    expect(dialog?.textContent).toContain('出库操作费')
    const costTab = [...document.body.querySelectorAll('.el-tabs__item')].find((t) =>
      t.textContent?.includes('成本详情'),
    ) as HTMLElement
    costTab.click()
    await settle()
    expect(dialog?.textContent).toContain('物流费（成本）')
    expect(dialog?.textContent).toContain('利润')
    expect(dialog?.textContent).toContain('63.08%')
  })

  it('#34 未计成本单详情：成本页签明示利润口径不可用，不显示假利润率', async () => {
    seed()
    const wrapper = await mountPage(FeeDocumentsView)
    await settle()
    const row = rowWith(wrapper, 'FD-IB-JDT-2640')
    await row
      .findAll('button')
      .find((b) => b.text() === '详情')
      ?.trigger('click')
    await settle()
    const costTab = [...document.body.querySelectorAll('.el-tabs__item')].find((t) =>
      t.textContent?.includes('成本详情'),
    ) as HTMLElement
    costTab.click()
    await settle()
    const dialog = document.body.querySelector<HTMLElement>('.el-dialog')
    expect(dialog?.textContent).toContain('未计成本：无生效应付方案，利润口径不可用')
    expect(dialog?.textContent).toContain('利润口径不可用（未计成本，不显示利润率）')
  })

  it('成本对账：未计成本行利润为 —，汇总只含已计成本单据', async () => {
    seed()
    const wrapper = await mountPage(CostReconcileView)
    await settle()
    expect(rowWith(wrapper, 'FD-IB-JDT-2640').text()).toContain('未计成本')
    expect(rowWith(wrapper, 'FD-IB-JDT-2640').text()).toContain('—（利润口径不可用）')
    expect(wrapper.text()).toContain('汇总仅含已计成本单据')
    expect(rowWith(wrapper, 'FD-OBS0012611210RS').text()).toContain('63.08%')
  })

  it('应收账单：核销进度派生呈现，已核销单核销按钮禁用', async () => {
    seed()
    const wrapper = await mountPage(BillsView)
    await settle()
    const row = rowWith(wrapper, 'BL#26112500')
    expect(row.text()).toContain('FULL')
    expect(row.text()).toContain('已核销')
    const writeOffBtn = row.findAll('button').find((b) => b.text() === '核销')
    expect(writeOffBtn?.attributes('disabled')).toBeDefined()
  })

  it('应收账单生成日期面（D-49-02）：默认今日、未来日期生成拦截（规格 §9.1 允许选今日）', async () => {
    seed()
    const wrapper = await mountPage(BillsView)
    await settle()
    const picker = document.body.querySelector<HTMLElement>(
      '[data-testid="omp-bill-generate-date-picker"]',
    )
    expect(picker).not.toBeNull()
    const input = picker!.querySelector('input') as HTMLInputElement
    const now = new Date()
    const today = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}-${String(now.getDate()).padStart(2, '0')}`
    expect(input.value).toBe(today)
    // 文本填入未来日期后生成被拦截、错误明示（不静默生成）
    input.focus()
    input.value = '2999-01-01'
    input.dispatchEvent(new Event('input', { bubbles: true }))
    input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }))
    input.dispatchEvent(new Event('change', { bubbles: true }))
    input.blur()
    await settle()
    // 未来日期被 disabled-date 拒绝、内部值不更新（回滚今日），生成不带未来日期
    expect(input.value).not.toBe('2999-01-01')
    expect(input.value).toBe(today)
    expect(wrapper.text()).not.toContain('BL-20261206-001')
  })

  it('任务中心：失败页签分列且带失败原因原文', async () => {
    seed()
    const wrapper = await mountPage(TasksView)
    await settle()
    expect(wrapper.text()).toContain('成功（2）')
    expect(wrapper.text()).toContain('失败（1）')
    const failedTab = wrapper.findAll('.el-tabs__item').find((t) => t.text().includes('失败'))
    await failedTab?.trigger('click')
    await settle()
    expect(wrapper.text()).toContain('未找到对应的方案')
    expect(wrapper.text()).toContain('FD-OUT-NOPLAN-001')
  })

  it('充值审核：待审可操作、已驳回标注未入账', async () => {
    seed()
    const wrapper = await mountPage(RechargeAuditView)
    await settle()
    const pendingRow = rowWith(wrapper, 'RC-261128-001')
    expect(pendingRow.text()).toContain('通过入账')
    expect(pendingRow.text()).toContain('更正')
    expect(rowWith(wrapper, 'RC-261127-002').text()).toContain('已驳回')
    expect(rowWith(wrapper, 'RC-261127-002').text()).toContain('（未入账）')
  })

  it('预警消息：余额预警真实落点（非恒 0）+ 未处理计数', async () => {
    seed()
    const wrapper = await mountPage(WarningMessagesView)
    await settle()
    expect(wrapper.text()).toContain('BALANCE')
    expect(wrapper.text()).toContain('5PAE002')
    expect(wrapper.text()).toContain('未处理')
    const badge = document.body.querySelector('.el-badge__content')
    expect(badge?.textContent).toBe('2')
  })

  it('#35 全局订单监管：出库只读列表有数据、工单页签呈现真实行', async () => {
    seed()
    const wrapper = await mountPage(GlobalOrdersView, { tab: 'outbound' })
    await settle()
    expect(wrapper.text()).toContain('只读监管')
    // 深挖三十五轮：四页签分页（mock 同语义），首屏最新 10 条 + 总数
    expect(wrapper.text()).toContain('OBS2612060012')
    expect(wrapper.text()).toContain('共 12 条')
    // 深挖三十六轮：工单实体立项后页签呈现真实行（mock 本地集同语义），空态销项
    const tickets = await mountPage(GlobalOrdersView, { tab: 'workorders' })
    await settle()
    expect(tickets.text()).toContain('WO2612260001')
    expect(tickets.text()).toContain('工单已接通真实服务')
    expect(tickets.text()).not.toContain('工单暂无实体面')
  })
})
