import { describe, expect, it } from 'vitest'
import {
  ApiError,
  beginPageRequest,
  endPageRequest,
  pageErrorText,
  pageRequestPending,
  subscribePageRequests,
} from '../index'

describe('五态深挖：全局加载计数', () => {
  it('begin/end 计数与订阅通知，归零不为负', () => {
    const seen: number[] = []
    const off = subscribePageRequests((n) => seen.push(n))
    beginPageRequest()
    beginPageRequest()
    expect(pageRequestPending()).toBe(2)
    endPageRequest()
    endPageRequest()
    endPageRequest()
    expect(pageRequestPending()).toBe(0)
    off()
    beginPageRequest()
    endPageRequest()
    expect(seen).toEqual([1, 2, 1, 0])
  })
})

describe('五态深挖：无权限/报错文案收口', () => {
  it('403 明示无权限并保留后端原文', () => {
    const text = pageErrorText(new ApiError('FORBIDDEN', '缺少权限节点 OMP-15', 403))
    expect(text).toContain('无权限')
    expect(text).toContain('缺少权限节点 OMP-15')
  })
  it('非 403 保留原文，不加无权限前缀', () => {
    expect(pageErrorText(new ApiError('VALIDATION', '件数必须为正', 400))).toBe('[VALIDATION] 件数必须为正')
    expect(pageErrorText(new Error('boom'))).toBe('boom')
    expect(pageErrorText('raw')).toBe('raw')
  })
  it('网络错误明示连接问题并保留原文', () => {
    const text = pageErrorText(new ApiError('NETWORK_ERROR', '网络请求失败：fetch failed', 0))
    expect(text).toContain('网络')
    expect(text).toContain('fetch failed')
  })
})
