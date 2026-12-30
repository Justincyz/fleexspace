import { describe, expect, it } from 'vitest'
import {
  filterWarningMessagesLocal,
  MOCK_WARNING_QUEUE_MESSAGES,
  WARNING_PUSH_STATUS_LABELS,
  WARNING_PUSH_STATUS_OPTIONS,
  warningPushStatusTagType,
} from '../index'

/**
 * 深挖五十八轮前端：预警 pushStatus 新增 SENDING（backend §178 推送认领
 * 租约）呈现接续——标签「发送中」明示、筛选选项全集、标签色口径、
 * 本地筛选同源、mock 种子含 SENDING 行可见。
 */
describe('深挖五十八轮 预警推送 SENDING 呈现', () => {
  it('SENDING 标签发送中，筛选选项含五态且标签逐字一致', () => {
    expect(WARNING_PUSH_STATUS_LABELS.SENDING).toBe('发送中')
    expect(WARNING_PUSH_STATUS_OPTIONS.map((o) => o.value)).toEqual([
      'NOT_REQUIRED',
      'PENDING',
      'SENDING',
      'SENT',
      'FAILED',
    ])
    for (const option of WARNING_PUSH_STATUS_OPTIONS) {
      expect(option.label).toBe(WARNING_PUSH_STATUS_LABELS[option.value])
    }
  })

  it('标签色口径：失败危险红、已推送成功、发送中主色、待推送/无需推送信息灰', () => {
    expect(warningPushStatusTagType('FAILED')).toBe('danger')
    expect(warningPushStatusTagType('SENT')).toBe('success')
    expect(warningPushStatusTagType('SENDING')).toBe('primary')
    expect(warningPushStatusTagType('PENDING')).toBe('info')
    expect(warningPushStatusTagType('NOT_REQUIRED')).toBe('info')
  })

  it('本地筛选按 pushStatus 精确过滤，mock 种子含 SENDING 行', () => {
    const sending = filterWarningMessagesLocal(MOCK_WARNING_QUEUE_MESSAGES, {
      pushStatus: 'SENDING',
    })
    expect(sending.length).toBeGreaterThan(0)
    expect(sending.every((m) => m.pushStatus === 'SENDING')).toBe(true)
    const sent = filterWarningMessagesLocal(MOCK_WARNING_QUEUE_MESSAGES, { pushStatus: 'SENT' })
    expect(sent.every((m) => m.pushStatus === 'SENT')).toBe(true)
    expect(filterWarningMessagesLocal(MOCK_WARNING_QUEUE_MESSAGES, {})).toHaveLength(
      MOCK_WARNING_QUEUE_MESSAGES.length,
    )
  })
})
