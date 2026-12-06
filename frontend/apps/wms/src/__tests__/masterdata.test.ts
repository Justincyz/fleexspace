import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import MasterDataView from '../views/MasterDataView.vue'
import { mountPage, seedSession } from './helpers'

beforeEach(() => {
  seedSession({ account: 'wms.picker' })
})
afterEach(() => {
  document.body.innerHTML = ''
})

describe('WMS 基础数据（第 1 波 #12）', () => {
  it('库区页签按当前仓列出正品/次品/虚拟区', async () => {
    const wrapper = await mountPage(MasterDataView, { tab: 'zones' })
    const text = wrapper.text()
    expect(text).toContain('MUSEZIYING')
    expect(text).toContain('MUSEAQ01')
    expect(text).toContain('MUSEAQ02')
    expect(text).toContain('Virtual_Zone')
  })

  it('库位页签含系统虚拟库位且标注不可删（TC-WP02-009）', async () => {
    const wrapper = await mountPage(MasterDataView, { tab: 'locations' })
    const text = wrapper.text()
    expect(text).toContain('MUSEKW01')
    expect(text).toContain('Virtual_Location')
    expect(text).toContain('系统虚拟库位')
    expect(text).toContain('不可删除')
  })

  it('产品页签只读展示已审核产品与体积重', async () => {
    const wrapper = await mountPage(MasterDataView, { tab: 'products' })
    const text = wrapper.text()
    expect(text).toContain('MUSETESTSKU02-BIG')
    expect(text).toContain('200.00')
    // 待审核产品不进 WMS 作业口径
    expect(text).not.toContain('JDT-PEND-001')
  })
})
