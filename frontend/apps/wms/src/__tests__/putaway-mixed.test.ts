import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import PutawayView from '../views/PutawayView.vue'
import { mountPage, seedSession } from './helpers'

afterEach(() => {
  document.body.innerHTML = ''
})

async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 100))
  await flushPromises()
}

async function clickRow(wrapper: Awaited<ReturnType<typeof mountPage>>, text: string) {
  const row = wrapper.findAll('tr').find((r) => r.text().includes(text))
  if (!row) throw new Error(`未找到行: ${text}`)
  await row.trigger('click')
  await nextTick()
}

function messageBox(): HTMLElement {
  const box = document.body.querySelector<HTMLElement>('.el-message-box')
  if (!box) throw new Error('未找到 ElMessageBox 确认框')
  return box
}

function boxButton(text: string): HTMLButtonElement {
  const btn = [...messageBox().querySelectorAll('button')].find((b) => b.textContent === text)
  if (!btn) throw new Error(`确认框未找到按钮: ${text}`)
  return btn as HTMLButtonElement
}

/** 选中 PO2612060001（SKU01 待上架 12、已上架 5、目标库位 MUSEKW01 已存 BIG → 混放）并点「上架」 */
async function openMixedConfirm() {
  seedSession()
  const wrapper = await mountPage(PutawayView)
  await clickRow(wrapper, 'PO2612060001')
  expect(wrapper.text()).toContain('上架进度 5 / 12')
  const btn = wrapper.findAll('button').find((b) => b.text() === '上架')
  if (!btn) throw new Error('未找到上架按钮')
  await btn.trigger('click')
  await settle()
  return wrapper
}

// 串行驱动多步真实 UI 交互（挂载/选单/确认框），慢机易破默认 5s 超时，故放宽套件超时
describe('WMS 上架 · 混放确认弹窗两路（第 3 波 QA 第 14 轮 S3-1 销项）', { timeout: 30000 }, () => {
  it('取消路：弹窗取消后不上架、不改状态（putawayQty 与进度不变）', async () => {
    const wrapper = await openMixedConfirm()
    const box = messageBox()
    expect(box.querySelector('.el-message-box__title')?.textContent).toContain('混放确认')
    expect(box.querySelector('.el-message-box__message')?.textContent).toContain(
      'MUSETESTSKU02-BIG',
    )
    boxButton('取消').click()
    await settle()
    // 取消即 early return：已上架仍 5、进度仍 5 / 12、状态仍「上架中」
    expect(wrapper.text()).toContain('上架进度 5 / 12')
    expect(wrapper.text()).toContain('上架中')
  })

  it('确认路：确认混放后上架正常累加至完成', async () => {
    const wrapper = await openMixedConfirm()
    boxButton('确认混放').click()
    await settle()
    // 本次上架默认 = 待上架量 7，累加后 5 + 7 = 12 → 全部完成
    expect(wrapper.text()).toContain('上架进度 12 / 12')
    expect(wrapper.text()).toContain('已上架')
  })
})
