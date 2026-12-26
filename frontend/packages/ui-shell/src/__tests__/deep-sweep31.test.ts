/* eslint-disable vue/one-component-per-file -- 测试内多组件装配 */
import { describe, expect, it, vi } from 'vitest'
import { defineComponent, h, ref } from 'vue'
import { mount } from '@vue/test-utils'

const confirmMock = vi.fn()
vi.mock('element-plus', () => ({
  ElMessageBox: { confirm: (...args: unknown[]) => confirmMock(...args) },
}))

import { confirmBox } from '../confirm'
import { useDirtyDialogClose } from '../dirty-guard'
import { useRequestSeq } from '../request-seq'

describe('深挖三十一轮 confirmBox 防重入', () => {
  it('同 testId 未决期间重复调用返回同一 promise，只开一个框', async () => {
    let resolveBox: (v: string) => void = () => undefined
    confirmMock.mockImplementationOnce(
      () => new Promise<string>((resolve) => (resolveBox = resolve)),
    )
    const p1 = confirmBox('删?', '确认', { testId: 'x-del-dialog' })
    const p2 = confirmBox('删?', '确认', { testId: 'x-del-dialog' })
    expect(p2).toBe(p1)
    expect(confirmMock).toHaveBeenCalledTimes(1)
    resolveBox('confirm')
    await expect(p1).resolves.toBe('confirm')
  })

  it('不同 testId 互不阻塞；落定后同 testId 可再开', async () => {
    confirmMock.mockResolvedValue('confirm')
    await confirmBox('a', 't', { testId: 'x-a-dialog' })
    await confirmBox('a', 't', { testId: 'x-a-dialog' })
    await confirmBox('b', 't', { testId: 'x-b-dialog' })
    expect(confirmMock).toHaveBeenCalledTimes(4)
  })

  it('取消 reject 后清理登记，可再开', async () => {
    confirmMock.mockRejectedValueOnce(new Error('cancel'))
    await expect(confirmBox('a', 't', { testId: 'x-c-dialog' })).rejects.toThrow('cancel')
    confirmMock.mockResolvedValueOnce('confirm')
    await expect(confirmBox('a', 't', { testId: 'x-c-dialog' })).resolves.toBe('confirm')
  })
})

describe('深挖三十一轮 弹窗 saving busy 内置', () => {
  it('runSaving 防重入、saving 期间 beforeClose 不关窗、落定恢复', async () => {
    let api: ReturnType<typeof useDirtyDialogClose> | undefined
    const Comp = defineComponent({
      setup() {
        api = useDirtyDialogClose(() => true, 'x-dirty-close-dialog')
        return () => h('div')
      },
    })
    mount(Comp)
    let release: () => void = () => undefined
    const save = vi.fn(() => new Promise<void>((resolve) => (release = resolve)))
    const first = api!.runSaving(save)
    expect(api!.saving.value).toBe(true)
    const second = await api!.runSaving(save)
    expect(second).toBe(false)
    expect(save).toHaveBeenCalledTimes(1)
    const done = vi.fn()
    api!.beforeClose(done)
    expect(done).toHaveBeenCalledWith(true)
    release()
    await expect(first).resolves.toBe(true)
    expect(api!.saving.value).toBe(false)
  })

  it('runSaving 抛错也恢复 saving 并透传', async () => {
    let api: ReturnType<typeof useDirtyDialogClose> | undefined
    mount(
      defineComponent({
        setup() {
          api = useDirtyDialogClose(() => false, 'x2-dirty-close-dialog')
          return () => h('div')
        },
      }),
    )
    await expect(
      api!.runSaving(async () => {
        throw new Error('boom')
      }),
    ).rejects.toThrow('boom')
    expect(api!.saving.value).toBe(false)
  })
})

describe('深挖三十一轮 请求序号', () => {
  it('后发使先发失效，invalidate 使全部失效', () => {
    const seq = useRequestSeq()
    const first = seq.begin()
    expect(first()).toBe(true)
    const second = seq.begin()
    expect(first()).toBe(false)
    expect(second()).toBe(true)
    seq.invalidate()
    expect(second()).toBe(false)
    const third = seq.begin()
    expect(third()).toBe(true)
  })

  it('附加条件与序号同判', () => {
    const seq = useRequestSeq()
    const current = ref('A')
    const isCurrent = seq.begin(() => current.value === 'A')
    expect(isCurrent()).toBe(true)
    current.value = 'B'
    expect(isCurrent()).toBe(false)
  })
})
