/* eslint-disable vue/one-component-per-file -- 测试内多组件装配 */
import { describe, expect, it, vi } from 'vitest'
import { defineComponent, h, ref } from 'vue'
import { mount } from '@vue/test-utils'
import { RouterView, createMemoryHistory, createRouter } from 'vue-router'
import { useDirtyDialogClose, useDirtyLeaveGuard } from '../dirty-guard'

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

describe('useDirtyDialogClose（深挖二十四轮·弹窗关闭路）', () => {
  it('干净时 beforeClose 同步 done 且不弹确认', () => {
    const confirm = vi.fn(() => Promise.resolve('confirm'))
    const { beforeClose } = useDirtyDialogClose(() => false, 'test-dirty-close-dialog', { confirm })
    const done = vi.fn()
    beforeClose(done)
    expect(done).toHaveBeenCalledTimes(1)
    expect(done).toHaveBeenCalledWith()
    expect(confirm).not.toHaveBeenCalled()
  })

  it('脏时确认 resolve 才 done，文案为关闭口径', async () => {
    const confirm = vi.fn(() => Promise.resolve('confirm'))
    const { beforeClose } = useDirtyDialogClose(() => true, 'test-dirty-close-dialog', { confirm })
    const done = vi.fn()
    beforeClose(done)
    expect(done).not.toHaveBeenCalled()
    await vi.waitFor(() => expect(done).toHaveBeenCalledTimes(1))
    expect(done).toHaveBeenCalledWith()
    expect(confirm).toHaveBeenCalledWith(
      expect.stringContaining('关闭'),
      '未保存修改',
      expect.objectContaining({ testId: 'test-dirty-close-dialog' }),
    )
  })

  it('脏时取消确认 done(true) 明确取消关闭', async () => {
    const confirm = vi.fn(() => Promise.reject(new Error('cancel')))
    const { beforeClose } = useDirtyDialogClose(() => true, 'test-dirty-close-dialog', { confirm })
    const done = vi.fn()
    beforeClose(done)
    await vi.waitFor(() => expect(done).toHaveBeenCalledTimes(1))
    expect(done).toHaveBeenCalledWith(true)
  })

  it('确认未决期间二次触发不叠框、其 done 不被调，settle 后可重试', async () => {
    let settleConfirm: ((v: string) => void) | undefined
    const confirm = vi.fn(
      () =>
        new Promise<string>((resolve) => {
          settleConfirm = resolve
        }),
    )
    const { beforeClose } = useDirtyDialogClose(() => true, 'test-dirty-close-dialog', { confirm })
    const done1 = vi.fn()
    const done2 = vi.fn()
    beforeClose(done1)
    beforeClose(done2)
    expect(confirm).toHaveBeenCalledTimes(1)
    settleConfirm?.('confirm')
    await vi.waitFor(() => expect(done1).toHaveBeenCalledTimes(1))
    expect(done2).not.toHaveBeenCalled()
    const done3 = vi.fn()
    beforeClose(done3)
    expect(confirm).toHaveBeenCalledTimes(2)
    settleConfirm?.('confirm')
    await vi.waitFor(() => expect(done3).toHaveBeenCalledTimes(1))
  })

  it('requestClose：干净直接关、脏取消不关、脏确认关', async () => {
    let dirty = false
    let allow = false
    const confirm = vi.fn(() =>
      allow ? Promise.resolve('confirm') : Promise.reject(new Error('cancel')),
    )
    const { requestClose } = useDirtyDialogClose(() => dirty, 'test-dirty-close-dialog', {
      confirm,
    })
    const close = vi.fn()
    await expect(requestClose(close)).resolves.toBe(true)
    expect(close).toHaveBeenCalledTimes(1)
    dirty = true
    await expect(requestClose(close)).resolves.toBe(false)
    expect(close).toHaveBeenCalledTimes(1)
    allow = true
    await expect(requestClose(close)).resolves.toBe(true)
    expect(close).toHaveBeenCalledTimes(2)
  })

  it('busy 时不关也不弹确认（保存进行中防竞态）', async () => {
    const confirm = vi.fn(() => Promise.resolve('confirm'))
    const { beforeClose, requestClose } = useDirtyDialogClose(
      () => true,
      'test-dirty-close-dialog',
      { confirm, busy: () => true },
    )
    const done = vi.fn()
    beforeClose(done)
    expect(done).toHaveBeenCalledWith(true)
    const close = vi.fn()
    await expect(requestClose(close)).resolves.toBe(false)
    expect(close).not.toHaveBeenCalled()
    expect(confirm).not.toHaveBeenCalled()
  })
})
