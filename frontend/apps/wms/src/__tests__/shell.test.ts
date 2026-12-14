import { afterEach, describe, expect, it } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { elementPlusOptions } from '../element-plus'
import { defineComponent } from 'vue'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import { mockLogin } from '@fleex/shared'
import ShellView from '../views/ShellView.vue'
import { session } from '../session'
import { seedSession } from './helpers'

const Blank = defineComponent({ template: '<div>作业页占位</div>' })

function makeRouter(): Router {
  return createRouter({
    history: createMemoryHistory(),
    routes: [
      {
        path: '/',
        component: ShellView,
        children: [{ path: '/home', component: Blank }],
      },
    ],
  })
}

/** 以真实 Mock 登录结果（含菜单）挂载应用壳 */
async function mountShell(account: string): Promise<VueWrapper> {
  seedSession({ account })
  const login = await mockLogin('wms', account, 'mock1234')
  if (session.result) session.result.menus = login.menus
  const router = makeRouter()
  const wrapper = mount(ShellView, {
    global: { plugins: [[ElementPlus, elementPlusOptions], router] },
    attachTo: document.body,
  })
  await router.push('/home')
  await router.isReady()
  await flushPromises()
  // el-menu 首轮渲染需真实时钟节拍（同 mountPage 口径）
  await new Promise((r) => setTimeout(r, 350))
  await flushPromises()
  return wrapper
}

afterEach(() => {
  document.body.innerHTML = ''
})

describe('WMS 应用壳 · 设置顶栏入口（规格 §3.3，总控裁定）', () => {
  it('全权限账号：设置渲染在顶栏，左侧菜单不含设置', async () => {
    const wrapper = await mountShell('musetestwms')
    const aside = wrapper.find('.aside')
    expect(aside.text()).toContain('基础数据')
    expect(aside.text()).not.toContain('设置')
    const topbarEntry = wrapper.find('.topbar-entry')
    expect(topbarEntry.exists()).toBe(true)
    expect(topbarEntry.text()).toBe('设置')
    expect(wrapper.find('.header').text()).toContain('设置')
  })

  it('未授予设置权限的拣货员：顶栏无设置入口', async () => {
    const wrapper = await mountShell('wms.picker')
    expect(wrapper.find('.topbar-entry').exists()).toBe(false)
    expect(wrapper.find('.header').text()).not.toContain('设置')
    expect(wrapper.find('.aside').text()).not.toContain('设置')
  })

  it('菜单重装配失败：壳层错误提示呈现失败原文（无失败时不呈现）', async () => {
    const clean = await mountShell('musetestwms')
    expect(clean.find('[data-testid="wms-shell-menu-error"]').exists()).toBe(false)
    clean.unmount()
    const wrapper = await mountShell('musetestwms')
    session.menuError = '菜单服务不可用（INTERNAL）'
    await flushPromises()
    const banner = wrapper.find('[data-testid="wms-shell-menu-error"]')
    expect(banner.exists()).toBe(true)
    expect(banner.text()).toContain('菜单服务不可用（INTERNAL）')
    expect(banner.text()).toContain('上次装配的菜单')
    session.menuError = ''
  })
})
