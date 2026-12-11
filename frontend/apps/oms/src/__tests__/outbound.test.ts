import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import HomeView from '../views/HomeView.vue'
import OutboundExceptionsView from '../views/OutboundExceptionsView.vue'
import OutboundView from '../views/OutboundView.vue'
import { mountPage, seedSession } from './helpers'

afterEach(() => {
  document.body.innerHTML = ''
})

async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}

async function clickRow(wrapper: Awaited<ReturnType<typeof mountPage>>, text: string) {
  const row = wrapper.findAll('tr').find((r) => r.text().includes(text))
  if (!row) throw new Error(`未找到行: ${text}`)
  await row.trigger('click')
  await nextTick()
}

function bodyButton(text: string, scope: HTMLElement = document.body): HTMLButtonElement {
  const btn = [...scope.querySelectorAll('button')].find((b) => b.textContent === text)
  if (!btn) throw new Error(`未找到按钮: ${text}`)
  return btn as HTMLButtonElement
}

// 串行驱动多步真实 UI 交互，慢机易破默认 5s 超时，故放宽套件超时
describe('OMS 出库链（第 4 波）', { timeout: 30000 }, () => {
  it('#25 列表页签计数真实、详情收件脱敏与费用详情呈现', async () => {
    seedSession()
    const wrapper = await mountPage(OutboundView)
    expect(wrapper.text()).toContain('仓库处理中（7）')
    expect(wrapper.text()).toContain('已出库（1）')
    await clickRow(wrapper, 'OBS2612060009')
    expect(wrapper.text()).toContain('J***')
    expect(wrapper.text()).toContain('1234 M***')
    expect(wrapper.text()).toContain('（脱敏）')
    expect(wrapper.text()).toContain('费用详情')
    expect(wrapper.text()).toContain('FD-OBS2612060009')
    expect(wrapper.text()).toContain('Z2')
  })

  it('#25 列表波次列（mock 同语义）：已入波次呈波次号、未入波次呈「—」', async () => {
    seedSession()
    const wrapper = await mountPage(OutboundView)
    await settle()
    const inWaveRow = wrapper.findAll('tr').find((r) => r.text().includes('OBS2612060004'))
    expect(inWaveRow?.text()).toContain('W2612060001')
    const noWaveRow = wrapper.findAll('tr').find((r) => r.text().includes('OBS2612060001'))
    expect(noWaveRow?.text()).toContain('—')
    expect(noWaveRow?.text()).not.toContain('W2612')
  })

  it('#24 新建：产品选择器只列有可用库存 SKU（HEAVY 可用 0 不出现）+ 试算区无包材行', async () => {
    seedSession()
    const wrapper = await mountPage(OutboundView)
    bodyButton('新建出库单', wrapper.element as HTMLElement).click()
    await settle()
    const dialog = document.body.querySelector<HTMLElement>('.el-dialog')
    if (!dialog) throw new Error('未找到新建弹窗')
    expect(dialog.textContent).toContain('费用试算')
    expect(dialog.textContent).toContain('不含包材行')
    expect(dialog.textContent).toContain('地址类型')
    // 打开产品下拉
    const select = dialog.querySelector<HTMLElement>('.el-select')
    select?.click()
    await settle()
    const options = [...document.body.querySelectorAll('.el-select-dropdown__item')].map(
      (i) => i.textContent ?? '',
    )
    expect(options.some((t) => t.includes('MUSETESTSKU01'))).toBe(true)
    expect(options.some((t) => t.includes('MUSETESTSKU04-HEAVY'))).toBe(false)
    expect(options.some((t) => t.includes('ceshi'))).toBe(false)
  })

  it('#24 新建多行：加行选第二产品建单，详情逐行呈现两行；空行提交错误定位到行', async () => {
    seedSession()
    const wrapper = await mountPage(OutboundView)
    bodyButton('新建出库单', wrapper.element as HTMLElement).click()
    await settle()
    const pickSku = async (selectTestid: string, skuText: string) => {
      // 经 aria-controls 定位该 select 自己的 popper 再选选项（多 select 定界，
      // 沿 exception-parcels-real-api 先例），避免命中其他 select 残留的下拉项
      const select = document.body.querySelector<HTMLElement>(`[data-testid="${selectTestid}"]`)
      if (!select) throw new Error(`未找到 select: ${selectTestid}`)
      const popperId = select.querySelector('input')?.getAttribute('aria-controls')
      select.click()
      await settle()
      const scope = popperId ? document.getElementById(popperId) : document.body
      const item = [
        ...(scope ?? document.body).querySelectorAll<HTMLElement>('.el-select-dropdown__item'),
      ].find((i) => (i.textContent ?? '').includes(skuText))
      if (!item) throw new Error(`下拉未出现 ${skuText}`)
      item.click()
      await settle()
    }
    await pickSku('oms-outbound-line-product-select-0', 'MUSETESTSKU01')
    // 加行但第二行不选产品 → 确认时错误定位到第 2 行（行下红字 + 消息含行号）
    await wrapper.find('[data-testid="oms-outbound-line-add"]').trigger('click')
    await settle()
    const zipInput = document.body.querySelector<HTMLInputElement>(
      '[data-testid="oms-outbound-recipient-zip-input"]',
    )
    if (!zipInput) throw new Error('未找到邮编输入')
    zipInput.value = '90210'
    zipInput.dispatchEvent(new Event('input', { bubbles: true }))
    await settle()
    await wrapper.find('[data-testid="oms-outbound-dialog-confirm"]').trigger('click')
    await settle()
    const lineError = wrapper.find('[data-testid="oms-outbound-line-error-1"]')
    expect(lineError.exists()).toBe(true)
    expect(lineError.text()).toContain('第 2 行')
    // 第二行选另一产品后建单成功，详情逐行呈现两行
    await pickSku('oms-outbound-line-product-select-1', 'MUSETESTSKU02')
    await wrapper.find('[data-testid="oms-outbound-dialog-confirm"]').trigger('click')
    await settle()
    const firstRow = wrapper.findAll('tr').find((r) => r.text().includes('待提交'))
    if (!firstRow) throw new Error('未找到新建的待提交单行')
    await firstRow.trigger('click')
    await nextTick()
    const detailRows = wrapper.findAll('[data-testid="oms-outbound-detail-table"] tr')
    const detailText = detailRows.map((r) => r.text()).join(' ')
    expect(detailText).toContain('MUSETESTSKU01')
    expect(detailText).toContain('MUSETESTSKU02')
  })

  it('#25 提交：待提交单提交成功后进入仓库处理中（双状态同步呈现）', async () => {
    seedSession()
    const wrapper = await mountPage(OutboundView)
    const row = wrapper.findAll('tr').find((r) => r.text().includes('OBS2612060002'))
    if (!row) throw new Error('未找到 0002 行')
    const btn = row.findAll('button').find((b) => b.text() === '提交')
    await btn?.trigger('click')
    await settle()
    expect(document.body.querySelector('.el-message')?.textContent).toContain(
      '提交成功：库存已锁定，订单同步仓库待处理',
    )
    const rowAfter = wrapper.findAll('tr').find((r) => r.text().includes('OBS2612060002'))
    expect(rowAfter?.text()).toContain('仓库处理中')
  })

  it('#26 异常队列：分区异常呈现 + 改渠道重提后出清出队（TC-WP06-001 页面路）', async () => {
    seedSession()
    const wrapper = await mountPage(OutboundExceptionsView)
    expect(wrapper.text()).toContain('OBS2612060008')
    expect(wrapper.text()).toContain('收件邮编超出物流渠道的分区范围')
    // 改渠道（默认辰狮 USPS / 仓库面单）→ 异常出清、订单回待提交
    bodyButton('改渠道重提', wrapper.element as HTMLElement).click()
    await settle()
    const dialog = document.body.querySelector<HTMLElement>('.el-dialog')
    if (!dialog) throw new Error('未找到改渠道弹窗')
    bodyButton('重提校验', dialog).click()
    await settle()
    expect(wrapper.text()).toContain('暂无待处置异常订单')
  })

  it('#27 首页仪表盘：资产/库存/异常三卡与口径注呈现', async () => {
    seedSession()
    const wrapper = await mountPage(HomeView)
    expect(wrapper.text()).toContain('账号资产')
    expect(wrapper.text()).toContain('12.6000')
    expect(wrapper.text()).toContain('库存概览（OMS 口径）')
    expect(wrapper.text()).toContain('可用 SKU：5')
    expect(wrapper.text()).toContain('待处置异常：1 单')
    expect(wrapper.text()).toContain('OMS 在库总数含在途')
  })
})
