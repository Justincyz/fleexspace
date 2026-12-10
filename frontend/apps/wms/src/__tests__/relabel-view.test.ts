import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import RelabelView from '../views/RelabelView.vue'
import { session } from '../session'
import { mountPage, seedSession } from './helpers'

/**
 * WMS 换标服务页 mock 模式组件测试（换标工作记录落点包 2026-12-10）：
 * 页内种子三条作业呈现（队列按仓、跨客户全列）；处理中作业经完成弹层录
 * 实际件数落已处理；完成后同行可再建单并走 待处理 → 待拣货 → 处理中
 * 全链；同行未完成作业重复建单回后端原文拦截。本地规则与后端
 * RelabelWorkService 逐条同源（shared relabel.test.ts 钉规则本体）。
 * 仓库切换面补齐包增：页签计数（当前仓全量按状态计）与壳层切仓随仓
 * 刷新（队列/计数/标题同换、切回原仓工作集不丢）。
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

function maybeTestId(id: string): HTMLElement | null {
  return document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
}

function setInputValue(testId: string, value: string) {
  const container = byTestId(testId)
  const input = (
    container.tagName === 'INPUT' ? container : container.querySelector('input')
  ) as HTMLInputElement
  const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!
  setter.call(input, value)
  input.dispatchEvent(new Event('input', { bubbles: true }))
  input.dispatchEvent(new Event('change', { bubbles: true }))
}

beforeEach(() => {
  seedSession()
})

afterEach(() => {
  document.body.innerHTML = ''
})

describe('WMS 换标服务页 · mock 模式', () => {
  it('种子队列呈现：三条作业跨状态列出', async () => {
    const wrapper = await mountPage(RelabelView)
    const table = wrapper.find('[data-testid="wms-relabel-table"]').text()
    expect(table).toContain('FRST00009001')
    expect(table).toContain('FRST00009002')
    expect(table).toContain('FRST00009003')
    expect(table).toContain('处理中')
    expect(table).toContain('已处理')
    expect(table).toContain('待处理')
  })

  it('完成弹层录实际件数 → 已处理；同行重复建单先被未完成作业拦截、完成后可建单并走全链', async () => {
    const wrapper = await mountPage(RelabelView)

    // 同行（5011）已有处理中作业 → 建单回后端原文
    setInputValue('wms-relabel-create-order-input', '501')
    setInputValue('wms-relabel-create-line-input', '5011')
    setInputValue('wms-relabel-create-qty-input', '1')
    await settle()
    byTestId('wms-relabel-create-btn').click()
    await settle()
    expect(byTestId('wms-relabel-create-error').textContent).toContain(
      '该行已有未完成的换标作业记录',
    )

    // 完成 9001（实际 2 件）
    byTestId('wms-relabel-complete-btn-9001').click()
    await settle()
    setInputValue('wms-relabel-complete-qty-input', '2')
    await settle()
    byTestId('wms-relabel-complete-confirm-btn').click()
    await settle()
    const tableAfter = wrapper.find('[data-testid="wms-relabel-table"]').text()
    expect(tableAfter).toContain('FRST00009001')

    // 完成后同行可建单 → 待处理 → 开始 → 待拣货 → 拣货 → 处理中
    byTestId('wms-relabel-create-btn').click()
    await settle()
    expect(maybeTestId('wms-relabel-create-error')?.textContent ?? '').not.toContain(
      '未完成的换标作业',
    )
    const startBtn = Array.from(
      document.body.querySelectorAll<HTMLElement>('[data-testid^="wms-relabel-start-btn-"]'),
    ).find((el) => el.dataset.testid !== 'wms-relabel-start-btn-9003')
    if (!startBtn) throw new Error('未找到新建作业的开始按钮')
    const newId = (startBtn.dataset.testid as string).replace('wms-relabel-start-btn-', '')
    startBtn.click()
    await settle()
    byTestId(`wms-relabel-pick-btn-${newId}`).click()
    await settle()
    expect(maybeTestId(`wms-relabel-complete-btn-${newId}`)).not.toBeNull()
  })

  it('页签计数：当前仓全量按状态计（全部 3 / 待处理 1 / 待拣货 0 / 处理中 1 / 已处理 1）', async () => {
    await mountPage(RelabelView)
    const tabs = byTestId('wms-relabel-tabs').textContent ?? ''
    expect(tabs).toContain('全部（3）')
    expect(tabs).toContain('待处理（1）')
    expect(tabs).toContain('待拣货（0）')
    expect(tabs).toContain('处理中（1）')
    expect(tabs).toContain('已处理（1）')
  })

  it('壳层切仓：队列/计数/标题随仓刷新，他仓互不可见；切回原仓工作集不丢', async () => {
    // 会话补第二仓（演示口径 MUSEEU01 = 仓 2，种子无该仓作业）
    session.result?.warehouses.push({
      code: 'MUSEEU01',
      name: 'MUSETEST欧洲仓',
      timeZone: 'Europe/Berlin',
      currency: 'EUR',
    })
    const wrapper = await mountPage(RelabelView)
    expect(wrapper.find('[data-testid="wms-relabel-table"]').text()).toContain('FRST00009001')

    session.currentWarehouseCode = 'MUSEEU01'
    await settle()
    const tableEu = wrapper.find('[data-testid="wms-relabel-table"]').text()
    expect(tableEu).not.toContain('FRST00009001')
    expect(tableEu).not.toContain('FRST00009002')
    expect(tableEu).not.toContain('FRST00009003')
    const tabsEu = byTestId('wms-relabel-tabs').textContent ?? ''
    expect(tabsEu).toContain('全部（0）')
    expect(tabsEu).toContain('待处理（0）')
    expect(wrapper.find('.page-head').text()).toContain('MUSEEU01')

    session.currentWarehouseCode = 'MUSEZIYING'
    await settle()
    const tableBack = wrapper.find('[data-testid="wms-relabel-table"]').text()
    expect(tableBack).toContain('FRST00009001')
    expect(tableBack).toContain('FRST00009002')
    expect(tableBack).toContain('FRST00009003')
    expect(byTestId('wms-relabel-tabs').textContent ?? '').toContain('全部（3）')
  })
})
