/* eslint-disable vue/one-component-per-file -- 测试内多组件装配 */
import { describe, expect, it, vi } from 'vitest'
import { defineComponent, h, ref } from 'vue'
import { mount } from '@vue/test-utils'
import { RouterView, createMemoryHistory, createRouter } from 'vue-router'
import { useDirtyLeaveGuard } from '../dirty-guard'

/**
 * 深挖七轮·前端：脏表单离开守卫组合式——路由离开脏时确认
 * （取消留页、确认放行）、干净不打扰、beforeunload 脏时原生提示。
 */
async function setup(dirty: boolean, confirmImpl: () => Promise<string>) {
  const isDirty = ref(dirty)
  const confirm = vi.fn(confirmImpl)
  const Page = defineComponent({
    setup() {
      useDirtyLeaveGuard(() => isDirty.value, 'test-dirty-leave-dialog', confirm)
      return () => h('div', 'page')
    },
  })
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/', component: Page },
      { path: '/other', component: defineComponent({ render: () => h('div', 'other') }) },
    ],
  })
  const wrapper = mount(defineComponent({ render: () => h(RouterView) }), {
    global: { plugins: [router] },
  })
  await router.push('/')
  await router.isReady()
  return { router, wrapper, isDirty, confirm }
}

describe('useDirtyLeaveGuard', () => {
  it('干净时离开不确认', async () => {
    const { router, confirm } = await setup(false, () => Promise.resolve('confirm'))
    await router.push('/other')
    expect(router.currentRoute.value.path).toBe('/other')
    expect(confirm).not.toHaveBeenCalled()
  })

  it('脏时取消确认留页，确认后放行', async () => {
    let allow = false
    const { router, confirm } = await setup(true, () =>
      allow ? Promise.resolve('confirm') : Promise.reject(new Error('cancel')),
    )
    await router.push('/other').catch(() => undefined)
    expect(router.currentRoute.value.path).toBe('/')
    expect(confirm).toHaveBeenCalledWith(
      expect.stringContaining('未保存'),
      '未保存修改',
      expect.objectContaining({ testId: 'test-dirty-leave-dialog' }),
    )
    allow = true
    await router.push('/other')
    expect(router.currentRoute.value.path).toBe('/other')
  })

  it('beforeunload 脏时 preventDefault，干净不拦，卸载后注销', async () => {
    const { wrapper, isDirty } = await setup(true, () => Promise.resolve('confirm'))
    const dirtyEvent = new Event('beforeunload', { cancelable: true })
    window.dispatchEvent(dirtyEvent)
    expect(dirtyEvent.defaultPrevented).toBe(true)
    isDirty.value = false
    const cleanEvent = new Event('beforeunload', { cancelable: true })
    window.dispatchEvent(cleanEvent)
    expect(cleanEvent.defaultPrevented).toBe(false)
    isDirty.value = true
    wrapper.unmount()
    const afterEvent = new Event('beforeunload', { cancelable: true })
    window.dispatchEvent(afterEvent)
    expect(afterEvent.defaultPrevented).toBe(false)
  })
})
