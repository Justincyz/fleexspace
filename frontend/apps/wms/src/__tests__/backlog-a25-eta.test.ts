import { afterEach, describe, expect, it } from 'vitest'
import ReceivingView from '../views/ReceivingView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 盘点 A25/B11 · WMS 入库列表预计到达呈现（契约 WMS v1.0.25，后端 §95）：
 * 预计到达为服务端字段三端同源，收货列表呈现该列（mock 种子同口径，
 * real 经 inboundOrderFromDto 同源映射，shared 单测钉住）。
 */
describe('A25 WMS 入库列表预计到达', () => {
  afterEach(() => {
    document.body.innerHTML = ''
  })

  it('收货列表呈现预计到达列与种子日期', async () => {
    seedSession()
    const wrapper = await mountPage(ReceivingView)
    const table = wrapper.find('[data-testid="wms-receiving-table"]')
    expect(table.text()).toContain('预计到达')
    expect(table.text()).toContain('2026-12-07')
  })
})
