import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import WarningQueueView from '../views/WarningQueueView.vue'
import { mountPage } from './helpers'

/**
 * OMP 预警消息队列页 · mock 模式（P0009 / 规格 §10.3 / 契约 OMP v1.0.16）：
 * 默认待处理页签、状态页签切换、契约筛选面本地同源语义（类型/仓库/客户/
 * 规则/单据号精确/时间窗）、详情作业时间戳组与推送失败原文、标记已处理/
 * 回退闭环（处理人回显）。real 模式见 warning-queue-real-api.test.ts。
 */

afterEach(() => {
  document.body.innerHTML = ''
})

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
  const input = (host.tagName === 'INPUT' ? host : host.querySelector('input')) as HTMLInputElement
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
  await settle()
}

async function chooseSelectOption(testId: string, label: string) {
  byTestId(testId).click()
  await settle()
  const item = [...document.body.querySelectorAll<HTMLElement>('.el-select-dropdown__item')].find(
    (el) => el.textContent?.trim() === label,
  )
  if (!item) throw new Error(`未找到下拉选项：${label}`)
  item.click()
  await settle()
}

async function clickTab(label: string) {
  const tab = [...document.body.querySelectorAll<HTMLElement>('.el-tabs__item')].find(
    (el) => el.textContent?.trim() === label,
  )
  if (!tab) throw new Error(`未找到页签：${label}`)
  tab.click()
  await settle()
}

function tableRows(): HTMLElement[] {
  return [
    ...document.body.querySelectorAll<HTMLElement>(
      '[data-testid="omp-warning-queue-table"] tbody tr',
    ),
  ]
}

describe('OMP 预警消息队列页 · mock 模式', () => {
  it('默认待处理页签：仅待处理五条（含 SENDING 发送中种子），单据/仓库/客户落点明示', async () => {
    const wrapper = await mountPage(WarningQueueView)
    const text = wrapper.text()
    expect(text).toContain('OUT20261208001')
    expect(text).toContain('IN20261208007')
    expect(text).toContain('TEST')
    expect(text).not.toContain('OUT20261207019')
    expect(text).not.toContain('TR20261206003')
    expect(text).toContain('MUSEZIYING')
    expect(text).toContain('5PAE001')
    expect(text).toContain('出库超时群推送')
    expect(text).toContain('一件代发-拣货超时')
    expect(text).toContain('已推送')
    expect(tableRows().length).toBe(5)
  })

  it('波次单消息（契约 v1.0.17）：WAV 单号 + 波次单类型、客户列占位「波次跨客户」', async () => {
    const wrapper = await mountPage(WarningQueueView)
    const text = wrapper.text()
    expect(text).toContain('WAV20261208002')
    expect(text).toContain('波次单')
    expect(text).toContain('波次跨客户')
    expect(text).toContain('波次拣货超时预警')
    // 详情：客户行明示无单一客户落点、生成波次时间在作业时间戳组内
    byTestId('omp-warning-queue-row-detail-106').click()
    await settle()
    const detail = byTestId('omp-warning-queue-detail')
    expect(detail.textContent).toContain('—（波次跨客户，无单一客户落点）')
    expect(detail.textContent).toContain('2026-12-08 02:15:00')
    expect(detail.textContent).toContain('MUSEZIYING')
  })

  it('页签切换：已处理两条（含处理人回显）、全部七条', async () => {
    const wrapper = await mountPage(WarningQueueView)
    await clickTab('已处理')
    expect(tableRows().length).toBe(2)
    expect(wrapper.text()).toContain('OUT20261207019')
    expect(wrapper.text()).toContain('平台管理员')
    expect(wrapper.text()).toContain('推送失败')
    await clickTab('全部')
    expect(tableRows().length).toBe(7)
  })

  it('筛选：单据号精确命中、类型收窄、重置恢复', async () => {
    const wrapper = await mountPage(WarningQueueView)
    await clickTab('全部')
    await setInputValue('omp-warning-queue-docno-input', 'OUT2026')
    byTestId('omp-warning-queue-query').click()
    await settle()
    expect(tableRows().length).toBe(0)
    await setInputValue('omp-warning-queue-docno-input', 'OUT20261208001')
    byTestId('omp-warning-queue-query').click()
    await settle()
    expect(tableRows().length).toBe(1)
    byTestId('omp-warning-queue-reset').click()
    await settle()
    expect(tableRows().length).toBe(7)
    await chooseSelectOption('omp-warning-queue-type-select', '入库差异异常')
    byTestId('omp-warning-queue-query').click()
    await settle()
    expect(tableRows().length).toBe(1)
    expect(wrapper.text()).toContain('IN20261208007')
  })

  it('筛选：仓库与规则目录收窄', async () => {
    await mountPage(WarningQueueView)
    await clickTab('全部')
    await chooseSelectOption('omp-warning-queue-warehouse-select', 'MUSEEU01 MUSETEST欧洲仓')
    byTestId('omp-warning-queue-query').click()
    await settle()
    expect(tableRows().length).toBe(1)
    expect(document.body.textContent).toContain('TR20261206003')
    byTestId('omp-warning-queue-reset').click()
    await settle()
    await chooseSelectOption('omp-warning-queue-rule-select', '出库超时群推送')
    byTestId('omp-warning-queue-query').click()
    await settle()
    expect(tableRows().length).toBe(3)
  })

  it('详情：作业时间戳组与推送状态呈现；失败原文直显', async () => {
    await mountPage(WarningQueueView)
    byTestId('omp-warning-queue-row-detail-101').click()
    await settle()
    const detail = byTestId('omp-warning-queue-detail')
    expect(detail.textContent).toContain('生成波次时间')
    expect(detail.textContent).toContain('2026-12-07 22:40:00')
    expect(detail.textContent).toContain('已推送')
    expect(detail.textContent).toContain('OUT20261208001')

    await clickTab('已处理')
    byTestId('omp-warning-queue-row-detail-103').click()
    await settle()
    const failedDetail = byTestId('omp-warning-queue-detail')
    expect(failedDetail.textContent).toContain('推送失败')
    expect(failedDetail.textContent).toContain('errcode=93000 errmsg=invalid webhook key')
    expect(failedDetail.textContent).toContain('平台管理员')
  })

  it('处理闭环：标记已处理后离开待处理队列、已处理页签可见处理痕；回退后返回', async () => {
    const wrapper = await mountPage(WarningQueueView)
    byTestId('omp-warning-queue-row-handle-102').click()
    await settle()
    expect(wrapper.text()).not.toContain('IN20261208007')
    await clickTab('已处理')
    expect(wrapper.text()).toContain('IN20261208007')
    expect(wrapper.text()).toContain('平台管理员')
    byTestId('omp-warning-queue-row-unhandle-102').click()
    await settle()
    expect(wrapper.text()).not.toContain('IN20261208007')
    await clickTab('待处理')
    expect(wrapper.text()).toContain('IN20261208007')
  })

  it('详情内处理动作与列表联动', async () => {
    await mountPage(WarningQueueView)
    expect(tableRows().length).toBe(5)
    byTestId('omp-warning-queue-row-detail-104').click()
    await settle()
    byTestId('omp-warning-queue-detail-handle').click()
    await settle()
    expect(byTestId('omp-warning-queue-detail').textContent).toContain('已处理')
    // 列表（待处理页签）同步移除该行（详情抽屉仍开、其文本不计入表格断言）
    expect(tableRows().length).toBe(4)
    const rowTexts = tableRows().map((r) => r.textContent ?? '')
    expect(rowTexts.some((t) => t.includes('TEST'))).toBe(false)
  })
})
