import { afterEach, describe, expect, it } from 'vitest'
import EmployeesView from '../views/EmployeesView.vue'
import RolesView from '../views/RolesView.vue'
import { mountPage } from './helpers'

afterEach(() => {
  document.body.innerHTML = ''
})

describe('OMP 员工账号（第 1 波 #7）', () => {
  it('渲染员工行，WMS/OMP 可见仓分列展示（三维数据范围 F10）', async () => {
    const wrapper = await mountPage(EmployeesView)
    const text = wrapper.text()
    expect(text).toContain('museteststaff')
    expect(text).toContain('WMS 可见仓')
    expect(text).toContain('OMP 可见仓')
    expect(text).toContain('可见客户')
    expect(text).toContain('MUSEDAILI')
  })

  it('新建员工弹窗打开且含三维范围字段', async () => {
    const wrapper = await mountPage(EmployeesView)
    const createButton = wrapper.findAll('button').find((b) => b.text() === '新建员工')
    await createButton?.trigger('click')
    const dialogText = document.body.querySelector('.el-dialog')?.textContent ?? ''
    expect(dialogText).toContain('WMS 可见仓')
    expect(dialogText).toContain('OMP 可见仓')
    expect(dialogText).toContain('可见客户')
  })
})

describe('OMP 角色管理（第 1 波 #7）', () => {
  it('渲染角色列表与 OMP/WMS 双权限树', async () => {
    const wrapper = await mountPage(RolesView)
    const text = wrapper.text()
    expect(text).toContain('MUSETEST角色')
    expect(text).toContain('OMP 权限树')
    expect(text).toContain('WMS 权限树')
    // 权限树骨架节点（菜单级）
    expect(text).toContain('客户管理')
    expect(text).toContain('一件代发')
    expect(text).toContain('拣货')
    // 管理员角色为全树授予
    expect(text).toContain('OMP 全部 · WMS 全部')
  })
})
