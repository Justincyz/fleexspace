import { afterEach, describe, expect, it } from 'vitest'
import CustomerView from '../views/CustomerView.vue'
import { mountPage } from './helpers'

afterEach(() => {
  document.body.innerHTML = ''
})

describe('OMP 客户管理（第 1 波 #6）', () => {
  it('渲染客户行，余额按 4 位小数展示（存 6 显 4 口径）', async () => {
    const wrapper = await mountPage(CustomerView)
    const text = wrapper.text()
    expect(text).toContain('5PAE001')
    expect(text).toContain('MUSETEST客户')
    expect(text).toContain('12.6000')
    expect(text).toContain('5PAE003')
    expect(text).toContain('270.8175')
    expect(text).toContain('-0.1200')
  })

  it('关键词筛选收窄列表（filterCustomers 驱动）', async () => {
    const wrapper = await mountPage(CustomerView)
    const input = wrapper.find('.filter-keyword input')
    await input.setValue('5PAE002')
    const text = wrapper.text()
    expect(text).toContain('MUSETEST-EUR')
    expect(text).not.toContain('MUSETEST-JDT')
  })

  it('新建客户自动生成客户代码（5PAE 序列下一号）', async () => {
    const wrapper = await mountPage(CustomerView)
    const createButton = wrapper.findAll('button').find((b) => b.text() === '新建客户')
    await createButton?.trigger('click')
    const dialogInputs = document.body.querySelectorAll<HTMLInputElement>('.el-dialog input')
    const codeInput = Array.from(dialogInputs).find((i) => i.value.startsWith('5PAE'))
    expect(codeInput?.value).toBe('5PAE011')
    expect(codeInput?.disabled).toBe(true)
  })

  it('停用客户的 SSO 跳转被拦截（§8.3）', async () => {
    const wrapper = await mountPage(CustomerView)
    // 找到停用客户 5PAE009 行的「跳转OMS登录」按钮
    const rows = wrapper.findAll('tbody tr')
    const disabledRow = rows.find((r) => r.text().includes('5PAE009'))
    const jumpButton = disabledRow?.findAll('button').find((b) => b.text() === '跳转OMS登录')
    await jumpButton?.trigger('click')
    expect(document.body.textContent).toContain('跳转 OMS 登录被拦截')
  })
})
