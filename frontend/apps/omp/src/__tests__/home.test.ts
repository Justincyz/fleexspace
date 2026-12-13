import { afterEach, describe, expect, it } from 'vitest'
import HomeView from '../views/HomeView.vue'
import { mountPage } from './helpers'

afterEach(() => {
  document.body.innerHTML = ''
})

describe('OMP 首页看板（第 1 波 #4）', () => {
  it('渲染四张统计卡片，数值与 dashboardSummary 口径一致', async () => {
    const wrapper = await mountPage(HomeView)
    const text = wrapper.text()
    expect(text).toContain('客户总数')
    expect(text).toContain('仓库 / 库区 / 库位')
    expect(text).toContain('待审核产品')
    expect(text).toContain('员工账号')
    const values = wrapper.findAll('.stat-value').map((n) => n.text())
    // 客户 5（可用 3 / 待激活 1 / 停用 1）；仓库 3；待审核 2（免审客户不入队）；员工 4
    expect(values[0]).toBe('5')
    expect(values[1]).toBe('3')
    expect(values[2]).toBe('2')
    expect(values[3]).toBe('4')
    expect(text).toContain('库区 4 · 库位 4')
  })

  it('四张统计卡可按 data-testid 定位（B10 收尾补标）', async () => {
    await mountPage(HomeView)
    const byTestId = (id: string) =>
      document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
    expect(byTestId('omp-home-customer-card')?.textContent).toContain('客户总数')
    expect(byTestId('omp-home-customer-card')?.textContent).toContain('可用 3')
    expect(byTestId('omp-home-warehouse-card')?.textContent).toContain('仓库 / 库区 / 库位')
    expect(byTestId('omp-home-warehouse-card')?.textContent).toContain('启用仓库')
    expect(byTestId('omp-home-pending-review-card')?.textContent).toContain('待审核产品')
    expect(byTestId('omp-home-employee-card')?.textContent).toContain('员工账号')
  })

  it('待办清单含待审核与待激活事项，并标注停用不冻结在途口径', async () => {
    const wrapper = await mountPage(HomeView)
    const text = wrapper.text()
    expect(text).toContain('待审核产品')
    expect(text).toContain('待激活客户')
    expect(text).toContain('在途作业不受停用冻结')
  })
})
