import { afterEach, describe, expect, it } from 'vitest'
import WarehouseView from '../views/WarehouseView.vue'
import { mountPage } from './helpers'

afterEach(() => {
  document.body.innerHTML = ''
})

describe('OMP 仓库管理（第 1 波 #5）', () => {
  it('仓库页签渲染三仓与币种/时区', async () => {
    const wrapper = await mountPage(WarehouseView, { tab: 'warehouses' })
    const text = wrapper.text()
    expect(text).toContain('MUSEZIYING')
    expect(text).toContain('MUSEDAILI')
    expect(text).toContain('USD')
    expect(text).toContain('EUR')
    expect(text).toContain('America/Los_Angeles')
  })

  it('编辑弹窗中仓库编码与币种禁用（§4.1 建后不可改）', async () => {
    const wrapper = await mountPage(WarehouseView, { tab: 'warehouses' })
    const editButtons = wrapper.findAll('button').filter((b) => b.text() === '编辑')
    await editButtons[0].trigger('click')
    const dialogInputs = document.body.querySelectorAll<HTMLInputElement>('.el-dialog input')
    // 编码输入禁用；币种为下拉，禁用态体现在其内部 input 的 disabled
    expect(dialogInputs[0].disabled).toBe(true)
    expect(dialogInputs[0].value).toBe('MUSEZIYING')
    const selectInputs = document.body.querySelectorAll<HTMLInputElement>(
      '.el-dialog .el-select input',
    )
    expect(Array.from(selectInputs).some((i) => i.disabled)).toBe(true)
  })

  it('库位页签按仓列出库区库位，系统虚拟库位带标记', async () => {
    const wrapper = await mountPage(WarehouseView, { tab: 'locations' })
    const text = wrapper.text()
    expect(text).toContain('MUSEAQ01')
    expect(text).toContain('MUSEAQ02')
    expect(text).toContain('MUSEKW01')
    expect(text).toContain('Virtual_Location')
    expect(text).toContain('系统虚拟库位')
  })
})
