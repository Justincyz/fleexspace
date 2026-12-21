import { describe, expect, it } from 'vitest'
import { createDirtyTracker, dirtyLeaveMessage } from '../dirty-form'
import { submitRecharge } from '../billing'

/**
 * 深挖四轮·前端：脏表单离开提示判定 + 充值凭证引用落记录。
 * 凭证附件文件上传后端无端点（契约仅 voucherRef 字符串），前端先接
 * 引用录入/呈现，文件体上传待 Backend 端点（登记）。
 */
describe('脏表单判定', () => {
  it('初始干净、改字段变脏、改回原值恢复干净、markClean 后以新值为基线', () => {
    const tracker = createDirtyTracker({ amount: '', serialNo: '' })
    expect(tracker.isDirty({ amount: '', serialNo: '' })).toBe(false)
    expect(tracker.isDirty({ amount: '100', serialNo: '' })).toBe(true)
    expect(tracker.isDirty({ amount: '', serialNo: '' })).toBe(false)
    tracker.markClean({ amount: '100', serialNo: 'B1' })
    expect(tracker.isDirty({ amount: '100', serialNo: 'B1' })).toBe(false)
    expect(tracker.isDirty({ amount: '200', serialNo: 'B1' })).toBe(true)
  })

  it('嵌套对象/数组按值比较，键序不影响', () => {
    const tracker = createDirtyTracker({ a: 1, list: [{ x: 1 }] })
    expect(tracker.isDirty({ list: [{ x: 1 }], a: 1 })).toBe(false)
    expect(tracker.isDirty({ a: 1, list: [{ x: 2 }] })).toBe(true)
  })

  it('离开提示文案明示未保存', () => {
    expect(dirtyLeaveMessage()).toContain('未保存')
  })
})

describe('充值凭证引用', () => {
  it('submitRecharge 落 voucherRef，未传为 null', () => {
    const withRef = submitRecharge({
      customerCode: '5PAE001',
      currency: 'USD',
      amount: '10',
      serialNo: 'B1',
      voucherRef: 'voucher/rc-1.png',
    })
    expect(withRef.voucherRef).toBe('voucher/rc-1.png')
    const without = submitRecharge({ customerCode: '5PAE001', currency: 'USD', amount: '10' })
    expect(without.voucherRef).toBeNull()
  })
})
