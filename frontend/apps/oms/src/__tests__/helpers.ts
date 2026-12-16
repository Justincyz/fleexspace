import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { elementPlusOptions } from '../element-plus'
import { nextTick, type Component } from 'vue'
import type { LoginResult } from '@fleex/shared'
import { session } from '../session'
import { releaseAnnouncementGate } from '../dialogGate'

/** 构造一份最小可用的登录结果并写入会话（页面组件测试共用） */
export function seedSession(partial: { account?: string; customerCode?: string } = {}): void {
  // 单页挂载无壳层公告弹窗，串行闸默认放行；壳层挂载用例由 ShellView setup 重新占闸
  releaseAnnouncementGate()
  const account = partial.account ?? 'tester'
  const customerCode = partial.customerCode ?? '5PAE001'
  session.result = {
    token: 'test-token',
    profile: {
      account,
      displayName: '测试用户',
      email: 'tester@example.com',
      phone: '13000000000',
      roleName: '测试角色',
      accountType: 'customer_admin',
      customerCode,
      customerName: 'MUSETEST客户',
      customerId: 11,
    },
    permissions: [],
    menus: [],
    pageEntries: [],
    warehouses: [
      {
        id: 21,
        code: 'MUSEZIYING',
        name: 'MUSETEST自营仓',
        timeZone: 'America/Los_Angeles',
        currency: 'USD',
      },
    ],
    customers: [{ id: 11, code: '5PAE001', name: 'MUSETEST客户' }],
  } as LoginResult
  session.currentWarehouseCode = session.result.warehouses[0]?.code ?? ''
  if ('currentCustomerCode' in session) {
    ;(session as unknown as { currentCustomerCode: string }).currentCustomerCode =
      session.result.customers[0]?.code ?? ''
  }
}

export async function mountPage(
  component: Component,
  props: Record<string, unknown> = {},
): Promise<VueWrapper> {
  const wrapper = mount(component, {
    props,
    global: { plugins: [[ElementPlus, elementPlusOptions]] },
    attachTo: document.body,
  })
  await flushPromises()
  await nextTick()
  // el-table 等组件需真实时钟节拍才完成首轮布局渲染（jsdom 无布局引擎）
  await new Promise((resolve) => setTimeout(resolve, 350))
  await flushPromises()
  return wrapper
}
