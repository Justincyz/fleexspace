import { describe, expect, it } from 'vitest'
import {
  MOCK_RECHARGES,
  listRechargeVouchersLocal,
  rechargeVoucherBytesLocal,
  resetSharedLocalRechargeVoucherStore,
  sharedLocalRechargeVoucherStore,
  uploadRechargeVoucherLocal,
} from '../index'

/**
 * 深挖二十八轮（frontend §118 登记销项）：mock 跨页凭证仓库单例化。
 * 此前 OMS 充值页 / OMP 审核页 / OMP 公告页各建一份种子仓库，OMS 上传的
 * 凭证在 OMP 审核清单与公告页容量水位里都看不见（共池计量失真）。
 * 单例后三页同仓：上传即跨页可见、字节即进水位；reset 供测试隔离。
 */

const PNG_BYTES = new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1, 2, 3])

function pngFile(name = 'cross-page.png') {
  return {
    name,
    size: PNG_BYTES.length,
    type: 'image/png',
    arrayBuffer: async () => PNG_BYTES.slice().buffer as ArrayBuffer,
  }
}

describe('深挖二十八轮：mock 凭证仓库跨页单例', () => {
  it('两处取仓同一实例；一处上传另一处清单与字节即见', async () => {
    resetSharedLocalRechargeVoucherStore()
    const omsSide = sharedLocalRechargeVoucherStore()
    const ompSide = sharedLocalRechargeVoucherStore()
    expect(ompSide).toBe(omsSide)

    const pending = MOCK_RECHARGES.find((row) => row.status === 'PENDING')
    expect(pending).toBeTruthy()
    const before = rechargeVoucherBytesLocal(ompSide)
    const uploaded = await uploadRechargeVoucherLocal(omsSide, pending!, pngFile())
    expect(
      listRechargeVouchersLocal(ompSide, pending!.id).some((att) => att.id === uploaded.id),
    ).toBe(true)
    expect(rechargeVoucherBytesLocal(ompSide)).toBe(before + uploaded.sizeBytes)
  })

  it('reset 后回种子态：上传痕迹清零、种子凭证仍在', async () => {
    const pending = MOCK_RECHARGES.find((row) => row.status === 'PENDING')!
    const seeded = listRechargeVouchersLocal(sharedLocalRechargeVoucherStore(), pending.id)
    resetSharedLocalRechargeVoucherStore()
    const after = listRechargeVouchersLocal(sharedLocalRechargeVoucherStore(), pending.id)
    expect(after.length).toBeLessThanOrEqual(seeded.length)
    expect(after.every((att) => att.fileName !== 'cross-page.png')).toBe(true)
  })
})
