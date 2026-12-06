import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import InterceptionView from '../views/InterceptionView.vue'
import OutboundPendingView from '../views/OutboundPendingView.vue'
import QuickOutboundView from '../views/QuickOutboundView.vue'
import ReviewView from '../views/ReviewView.vue'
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

async function pickFirstSelectOption(
  wrapper: Awaited<ReturnType<typeof mountPage>>,
  optionText: string,
) {
  const select = wrapper.find('.el-select')
  await select.trigger('click')
  await settle()
  const item = [...document.body.querySelectorAll<HTMLElement>('.el-select-dropdown__item')].find(
    (i) => i.textContent === optionText,
  )
  if (!item) throw new Error(`未找到下拉选项: ${optionText}`)
  item.click()
  await settle()
}

function bodyButton(text: string, scope: HTMLElement = document.body): HTMLButtonElement {
  const btn = [...scope.querySelectorAll('button')].find((b) => b.textContent === text)
  if (!btn) throw new Error(`未找到按钮: ${text}`)
  return btn as HTMLButtonElement
}

// 串行驱动多步真实 UI 交互，慢机易破默认 5s 超时，故放宽套件超时
describe('WMS 出库链（第 4 波）', { timeout: 30000 }, () => {
  it('#28 待处理列表：停用客户标记列明示 + 页签计数', async () => {
    seedSession()
    const wrapper = await mountPage(OutboundPendingView)
    expect(wrapper.text()).toContain('OBS2612060011')
    expect(wrapper.text()).toContain('客户已停用')
    expect(wrapper.text()).toContain('在途单不冻结、继续作业')
    expect(wrapper.text()).toContain('截单处理中')
  })

  it('#33 已出库列表：分区在出库时定格呈现', async () => {
    seedSession()
    const wrapper = await mountPage(OutboundPendingView, { initialTab: 'shipped' })
    expect(wrapper.text()).toContain('已出库列表')
    expect(wrapper.text()).toContain('OBS2612060009')
    expect(wrapper.text()).toContain('Z2')
  })

  it('#32 快捷出库：未复核单确认后被硬拦截并逐单明示（★TC-WP05-007 页面路）', async () => {
    seedSession()
    const wrapper = await mountPage(QuickOutboundView)
    expect(wrapper.text()).toContain('包裹未复核，禁止出库（未复核硬拦截）')
    const row = wrapper.findAll('tr').find((r) => r.text().includes('OBS2612060007'))
    if (!row) throw new Error('未找到 0007 行')
    const btn = row.findAll('button').find((b) => b.text() === '快捷出库')
    await btn?.trigger('click')
    await settle()
    const box = document.body.querySelector<HTMLElement>('.el-message-box')
    if (!box) throw new Error('未找到确认框')
    bodyButton('确认出库', box).click()
    await settle()
    expect(document.body.querySelector('.el-message')?.textContent).toContain(
      '包裹未复核，禁止出库（未复核硬拦截）',
    )
    const rowAfter = wrapper.findAll('tr').find((r) => r.text().includes('OBS2612060007'))
    expect(rowAfter).toBeTruthy()
  })

  it('#31 复核工作站：双通道同入口扫码两次达量后统一标记已复核', async () => {
    seedSession()
    const wrapper = await mountPage(ReviewView, { mode: 'order' })
    await pickFirstSelectOption(wrapper, 'OBS2612060005')
    const input = wrapper.find('input[placeholder*="扫描"]')
    await input.setValue('MUSETEST-FNSKU-001')
    bodyButton('扫码枪通道', wrapper.element as HTMLElement).click()
    await settle()
    expect(wrapper.text()).toContain('复核进度：1 / 2')
    await input.setValue('MUSETESTSKU01')
    bodyButton('人工录入通道', wrapper.element as HTMLElement).click()
    await settle()
    expect(wrapper.text()).toContain('复核进度：2 / 2')
    expect(wrapper.text()).toContain('已复核（统一标记）')
  })

  it('截单处理队列：FIFO 呈现 + 确认后回库上架单生成（回架库位 = 原锁定库位）', async () => {
    seedSession()
    const wrapper = await mountPage(InterceptionView)
    expect(wrapper.text()).toContain('INT-261206-001')
    expect(wrapper.text()).toContain('波次内')
    bodyButton('确认截单', wrapper.element as HTMLElement).click()
    await settle()
    expect(wrapper.text()).toContain('暂无待处理截单申请')
    expect(wrapper.text()).toContain('MUSETESTSKU01 ×1 → MUSEKW01')
  })
})
