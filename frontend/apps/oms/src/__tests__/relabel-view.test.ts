import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import RelabelView from '../views/RelabelView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * OMS 换标服务页 mock 模式组件测试（换标工作记录落点包 2026-12-10）：
 * 客户维度只读——本客户（演示客户一）两条作业呈现、他人客户记录不出现；
 * 详情展开回读全字段；页面无任何写入口（无建单表单/推进按钮）。
 */

async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}

function byTestId(id: string): HTMLElement {
  const el = document.body.querySelector<HTMLElement>(`[data-testid="${id}"]`)
  if (!el) throw new Error(`未找到元素：${id}`)
  return el
}

beforeEach(() => {
  seedSession()
})

afterEach(() => {
  document.body.innerHTML = ''
})

describe('OMS 换标服务页 · mock 模式', () => {
  it('只列本客户作业，他人记录不出现；无写入口', async () => {
    const wrapper = await mountPage(RelabelView)
    const table = wrapper.find('[data-testid="oms-relabel-table"]').text()
    expect(table).toContain('FRST00009001')
    expect(table).toContain('FRST00009002')
    expect(table).not.toContain('FRST00009003')
    expect(document.body.querySelector('[data-testid^="oms-relabel-create"]')).toBeNull()
    expect(document.body.querySelector('[data-testid^="wms-relabel-"]')).toBeNull()
  })

  it('详情展开回读全字段', async () => {
    await mountPage(RelabelView)
    byTestId('oms-relabel-detail-btn-9002').click()
    await settle()
    const detail = byTestId('oms-relabel-detail').textContent ?? ''
    expect(detail).toContain('FRST00009002')
    expect(detail).toContain('X002RELABEL2')
    expect(detail).toContain('已处理')
  })
})
