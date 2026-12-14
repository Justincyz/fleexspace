import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import CustomerView from '../views/CustomerView.vue'
import FreightSetupView from '../views/FreightSetupView.vue'
import ProductReviewView from '../views/ProductReviewView.vue'
import { mountPage } from './helpers'

/**
 * 第 3 波顺手项回归：ElMessageBox.confirm 取消路 reject 处理。
 * 第 2 波销项轮已在 PricingView 修复同款问题（pricing-guard.test.ts 承载）；
 * 本文件把 CustomerView / FreightSetupView / ProductReviewView 三处补齐的行为钉住：
 * 点取消 → 不执行后续动作、不改状态、无未处理 reject。
 * 注：已配置中文语言包，ElMessageBox 默认按钮文案为确定 / 取消（同 pricing-guard 口径）。
 */
afterEach(() => {
  document.body.innerHTML = ''
})

function bodyButton(text: string, root?: ParentNode): HTMLButtonElement {
  // 中文 locale 后确认框「取消」与页面弹窗「取消」同文，默认限定确认框内查找
  root ??= document.body.querySelector('.el-message-box') ?? document.body
  const btn = Array.from(root.querySelectorAll('button')).find(
    (b) => b.textContent?.trim() === text,
  )
  if (!btn) throw new Error(`未找到按钮：${text}`)
  return btn as HTMLButtonElement
}

function messageBoxClosed(): boolean {
  const box = document.body.querySelector<HTMLElement>('.el-message-box')
  if (!box) return true
  const overlay = box.closest<HTMLElement>('.el-overlay')
  return !overlay || (overlay.getAttribute('style') ?? '').includes('display: none')
}

async function settle() {
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await nextTick()
}

describe('OMP confirm 取消路（第 3 波顺手项）', () => {
  it('客户重置密码点取消：不重置、无成功提示', async () => {
    const wrapper = await mountPage(CustomerView)
    const row = wrapper.findAll('tbody tr').find((r) => r.text().includes('5PAE001'))
    const btn = row?.findAll('button').find((b) => b.text() === '重置密码')
    await btn?.trigger('click')
    await settle()
    bodyButton('取消').click()
    await settle()
    expect(messageBoxClosed()).toBe(true)
    expect(document.body.textContent).not.toContain('管理员密码已重置')
  })

  it('产品审核通过点取消：产品仍在待审核队列', async () => {
    const wrapper = await mountPage(ProductReviewView)
    const row = wrapper.findAll('tbody tr').find((r) => r.text().includes('JDT-PEND-001'))
    const btn = row?.findAll('button').find((b) => b.text() === '通过')
    await btn?.trigger('click')
    await settle()
    bodyButton('取消').click()
    await settle()
    expect(messageBoxClosed()).toBe(true)
    expect(wrapper.text()).toContain('JDT-PEND-001')
    expect(document.body.textContent).not.toContain('已审核通过')
  })

  it('段表覆盖导入点取消：不覆盖、导入弹窗保持打开', async () => {
    const wrapper = await mountPage(FreightSetupView, { tab: 'templates' })
    const openBtn = wrapper.findAll('button').find((b) => b.text() === '导入段表')
    await openBtn?.trigger('click')
    await settle()
    const textarea = document.body.querySelector<HTMLTextAreaElement>('.el-dialog textarea')
    if (!textarea) throw new Error('未找到导入文本框')
    textarea.value = 'Z1,10,5'
    textarea.dispatchEvent(new Event('input', { bubbles: true }))
    await settle()
    bodyButton('校验并导入').click()
    await settle()
    bodyButton('取消').click()
    await settle()
    expect(messageBoxClosed()).toBe(true)
    expect(document.body.textContent).not.toContain('已导入')
    // 导入弹窗仍在（取消不关弹窗、不落段表）
    const dialog = document.body.querySelector<HTMLElement>('.el-dialog')
    expect(dialog?.textContent).toContain('导入段表（覆盖导入）')
  })
})
