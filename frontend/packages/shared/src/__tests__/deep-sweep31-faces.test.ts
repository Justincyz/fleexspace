import { describe, expect, it } from 'vitest'
import { settleFaces } from '../faces'

describe('深挖三十一轮 settleFaces 分面', () => {
  it('一面失败不拖死其余面，失败面回落 fallback 并收集错误', async () => {
    const { values, errors } = await settleFaces(
      [Promise.resolve([1, 2]), Promise.reject(new Error('目录挂了')), Promise.resolve('ok')],
      [[], [] as number[], ''],
    )
    expect(values).toEqual([[1, 2], [], 'ok'])
    expect(errors).toHaveLength(1)
    expect((errors[0] as Error).message).toBe('目录挂了')
  })

  it('全成功 errors 为空', async () => {
    const { values, errors } = await settleFaces([Promise.resolve(1)], [0])
    expect(values).toEqual([1])
    expect(errors).toEqual([])
  })
})
