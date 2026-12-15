import { afterEach, describe, expect, it } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { elementPlusOptions } from '../element-plus'
import { defineComponent } from 'vue'
import { createMemoryHistory, createRouter } from 'vue-router'
import { mockLogin } from '@fleex/shared'
import ShellView from '../views/ShellView.vue'
import PlaceholderView from '../views/PlaceholderView.vue'
import { seedSession } from './helpers'

const Blank = defineComponent({ template: '<div>页面占位</div>' })
afterEach(() => {
  document.body.innerHTML = ''
})

describe('B1 悬空菜单锁藏（D0017）', () => {
  it('全权限账号壳菜单不展示打印模板（权限节点保留在树）', async () => {
    const login = await mockLogin('omp', 'admin', 'mock1234')
    seedSession(login)
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/', component: ShellView, children: [{ path: '/home', component: Blank }] },
      ],
    })
    const wrapper = mount(ShellView, {
      global: { plugins: [[ElementPlus, elementPlusOptions], router] },
      attachTo: document.body,
    })
    await router.push('/home')
    await router.isReady()
    await flushPromises()
    await new Promise((r) => setTimeout(r, 350))
    await flushPromises()
    const aside = wrapper.find('.aside')
    expect(aside.text()).not.toContain('打印模板')
    expect(aside.text()).toContain('全局设置')
    expect(
      wrapper.find('[data-testid="omp-shell-menu-item-omp.system.print-templates"]').exists(),
    ).toBe(false)
  })

  it('直达锁藏路由明示未开放', async () => {
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/:rest(.*)*', component: PlaceholderView }],
    })
    const wrapper = mount(PlaceholderView, {
      global: { plugins: [[ElementPlus, elementPlusOptions], router] },
    })
    await router.push('/system/print-templates')
    await router.isReady()
    await flushPromises()
    const el = wrapper.find('[data-testid="omp-placeholder-not-open"]')
    expect(el.exists()).toBe(true)
    expect(el.text()).toContain('尚未开放')
    expect(wrapper.text()).toContain('功能未开放')
  })
})
