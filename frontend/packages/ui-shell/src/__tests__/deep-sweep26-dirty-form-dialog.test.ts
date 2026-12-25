/* eslint-disable vue/one-component-per-file -- 测试内多组件装配 */
import { describe, expect, it, vi } from 'vitest'
import { defineComponent, h, reactive, ref } from 'vue'
import { mount } from '@vue/test-utils'
import { RouterView, createMemoryHistory, createRouter } from 'vue-router'
import { useDirtyFormDialog } from '../dirty-guard'

/**
 * 深挖二十六轮·前端：P1 编辑弹窗统一接法——快照 tracker + 离开守卫 +
 * 关闭路一站式。打开填值 markClean 为基线；改值判脏；关闭后 onClosed
 * 重设基线不假脏；保存成功 markClean 后关闭不拦。
 */
async function setup(confirmImpl: () => Promise<string>) {
  const visible = ref(false)
  const form = reactive({ name: '', qty: 0 })
  const confirm = vi.fn(confirmImpl)
  let api!: ReturnType<typeof useDirtyFormDialog>
  const Page = defineComponent({
    setup() {
      api = useDirtyFormDialog(
        () => (visible.value ? { ...form } : null),
        { leave: 'test-form-dirty-leave-dialog', close: 'test-form-dirty-close-dialog' },
        { confirm },
      )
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
  mount(defineComponent({ render: () => h(RouterView) }), { global: { plugins: [router] } })
  await router.push('/')
  await router.isReady()
  return { router, visible, form, confirm, api: () => api }
}

describe('useDirtyFormDialog（深挖二十六轮）', () => {
  it('打开填值 markClean 后干净，改值判脏，改回恢复干净', async () => {
    const { visible, form, api } = await setup(() => Promise.resolve('confirm'))
    visible.value = true
    form.name = '甲'
    api().markClean()
    expect(api().isDirty()).toBe(false)
    form.qty = 3
    expect(api().isDirty()).toBe(true)
    form.qty = 0
    expect(api().isDirty()).toBe(false)
  })

  it('脏时路由离开确认，取消留页', async () => {
    const { router, visible, form, api, confirm } = await setup(() =>
      Promise.reject(new Error('cancel')),
    )
    visible.value = true
    api().markClean()
    form.name = '乙'
    await router.push('/other').catch(() => undefined)
    expect(router.currentRoute.value.path).toBe('/')
    expect(confirm).toHaveBeenCalledWith(
      expect.any(String),
      '未保存修改',
      expect.objectContaining({ testId: 'test-form-dirty-leave-dialog' }),
    )
  })

  it('脏时 beforeClose 确认后 done，onClosed 后不假脏', async () => {
    const { visible, form, api } = await setup(() => Promise.resolve('confirm'))
    visible.value = true
    api().markClean()
    form.name = '丙'
    const done = vi.fn(() => {
      visible.value = false
    })
    api().beforeClose(done)
    await vi.waitFor(() => expect(done).toHaveBeenCalledTimes(1))
    api().onClosed()
    expect(api().isDirty()).toBe(false)
  })

  it('保存成功 markClean 后 requestClose 不弹确认', async () => {
    const { visible, form, api, confirm } = await setup(() => Promise.resolve('confirm'))
    visible.value = true
    api().markClean()
    form.name = '丁'
    api().markClean()
    const close = vi.fn(() => {
      visible.value = false
    })
    await expect(api().requestClose(close)).resolves.toBe(true)
    expect(close).toHaveBeenCalledTimes(1)
    expect(confirm).not.toHaveBeenCalled()
  })
})
