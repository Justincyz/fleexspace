import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import ProductsView from '../views/ProductsView.vue'
import { mountPage, seedSession } from './helpers'

beforeEach(() => {
  seedSession({ account: 'musetest' })
})
afterEach(() => {
  document.body.innerHTML = ''
})

describe('OMS 产品管理（第 1 波 #9）', () => {
  it('只列当前客户产品，体积重走共享口径（BIG = 200.00）', async () => {
    const wrapper = await mountPage(ProductsView)
    const text = wrapper.text()
    expect(text).toContain('MUSETESTSKU01')
    expect(text).toContain('MUSETESTSKU02-BIG')
    expect(text).toContain('200.00')
    // 其他客户（5PAE003）的产品不出现
    expect(text).not.toContain('JDT-PEND-001')
  })

  it('系统生成产品带口径标注（可用 SKU 含系统产品）', async () => {
    const wrapper = await mountPage(ProductsView)
    const text = wrapper.text()
    expect(text).toContain('系统生成')
    expect(text).toContain('可用 SKU」口径 = 在册已审核产品数')
  })

  it('被引用产品删除被拦截（TC-WP02-003）', async () => {
    const wrapper = await mountPage(ProductsView)
    const rows = wrapper.findAll('tbody tr')
    const sku01Row = rows.find((r) => r.text().includes('MUSETESTSKU01'))
    const deleteButton = sku01Row?.findAll('button').find((b) => b.text() === '删除')
    await deleteButton?.trigger('click')
    // 拦截文案与后端 ProductService 删除拦截原文逐字一致（主数据簇接线包对齐）
    expect(document.body.textContent).toContain('已被单据/库存引用，不可删除')
    expect(wrapper.text()).toContain('MUSETESTSKU01')
  })
})
