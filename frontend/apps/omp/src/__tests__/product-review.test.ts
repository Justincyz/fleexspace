import { afterEach, describe, expect, it } from 'vitest'
import ProductReviewView from '../views/ProductReviewView.vue'
import { mountPage } from './helpers'

afterEach(() => {
  document.body.innerHTML = ''
})

describe('OMP 产品审核（第 1 波 #8）', () => {
  it('待审核队列只含非免审客户产品，体积重列走共享口径', async () => {
    const wrapper = await mountPage(ProductReviewView)
    const text = wrapper.text()
    expect(text).toContain('JDT-PEND-001')
    expect(text).toContain('MUSETESTSKU05-NEW')
    expect(text).toContain('待审核产品（2）')
    // 免审客户（5PAE001）的产品不入队
    expect(text).not.toContain('MUSETESTSKU01')
  })

  it('驳回不填原因被拦截，填写后移出队列并记录', async () => {
    const wrapper = await mountPage(ProductReviewView)
    const rejectButton = wrapper.findAll('button').find((b) => b.text() === '驳回')
    await rejectButton?.trigger('click')
    const confirmButton = Array.from(document.body.querySelectorAll('button')).find(
      (b) => b.textContent === '确认驳回',
    ) as HTMLButtonElement
    confirmButton.click()
    await new Promise((r) => setTimeout(r, 0))
    expect(document.body.textContent).toContain('驳回必须填写原因')
    expect(wrapper.text()).toContain('JDT-PEND-001')

    const textarea = document.body.querySelector<HTMLTextAreaElement>('.el-dialog textarea')
    if (textarea) {
      textarea.value = '尺寸与实物不符'
      textarea.dispatchEvent(new Event('input', { bubbles: true }))
    }
    confirmButton.click()
    await new Promise((r) => setTimeout(r, 0))
    // 待审队列减为 1，且「本次已处理」记录驳回原因
    expect(wrapper.text()).toContain('待审核产品（1）')
    expect(wrapper.text()).toContain('尺寸与实物不符')
    expect(wrapper.text()).toContain('已驳回')
  })
})
