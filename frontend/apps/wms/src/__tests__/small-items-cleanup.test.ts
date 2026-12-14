import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus, { ElPagination, ElTable, ElTableColumn } from 'element-plus'
import { elementPlusOptions } from '../element-plus'
import StockView from '../views/StockView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * 登记小项清理（前端）：Element Plus 中文 locale 全局接入 +
 * el-date-picker data-testid 外包 div 落 DOM（§53 登记面）。
 */
afterEach(() => {
  document.body.innerHTML = ''
})

async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}

describe('WMS 小项清理 · locale 与 date-picker testid', () => {
  it('Element Plus 中文 locale：分页与空态文案中文', async () => {
    const wrapper = mount(
      {
        components: { ElPagination, ElTable, ElTableColumn },
        template:
          '<div><el-pagination layout="total, sizes, prev, pager, next, jumper" :total="25" />' +
          '<el-table :data="[]"><el-table-column prop="name" label="名称" /></el-table></div>',
      },
      { global: { plugins: [[ElementPlus, elementPlusOptions]] }, attachTo: document.body },
    )
    await flushPromises()
    await nextTick()
    const text = wrapper.text()
    expect(text).toContain('共 25 条')
    expect(text).toContain('条/页')
    expect(text).toContain('前往')
    expect(text).toContain('暂无数据')
    expect(text).not.toContain('Total')
    expect(text).not.toContain('No Data')
  })

  it('盘点单列表创建时间窗 testid 落 DOM 且内含范围输入框', async () => {
    seedSession()
    await mountPage(StockView)
    const header = [...document.body.querySelectorAll<HTMLElement>('.el-tabs__item')].find((el) =>
      el.textContent?.includes('盘点单'),
    )
    header?.click()
    await settle()
    const host = document.body.querySelector('[data-testid="wms-stocktake-list-created-range"]')
    expect(host).not.toBeNull()
    expect(host?.querySelectorAll('input').length).toBeGreaterThanOrEqual(2)
  })
})
