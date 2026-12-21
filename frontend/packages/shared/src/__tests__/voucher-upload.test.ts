import { describe, expect, it, vi } from 'vitest'
import {
  MOCK_RECHARGES,
  RECHARGE_VOUCHER_MAX_COUNT,
  appendRechargeVoucher,
  createApiClient,
  createLocalRechargeVoucherStore,
  downloadOmpRechargeVoucher,
  downloadOmsRechargeVoucher,
  downloadRechargeVoucherLocal,
  listOmpPendingRecharges,
  listOmpRechargeVouchers,
  listOmsRechargeVouchers,
  listRechargeVouchersLocal,
  uploadOmsRechargeVoucher,
  uploadRechargeVoucherLocal,
  type FetchFn,
  type RechargeVoucherAttachment,
} from '../index'

/**
 * 凭证上传前端接线（backend §125/§126，契约 OMS v1.0.37 / OMP v1.0.51）：
 * OMS 本客户待审单上传（multipart ≤10MB、单单最多 5 份、他客户 404）/
 * 清单 / 下载代理；OMP 审核面清单 / 下载（仅 READY，隔离 404）。
 * mock 本地引擎同语义（文件头校验复用公告附件、扫描如实 NOT_SCANNED）。
 */

const PNG_BYTES = new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1, 2, 3])

function pngFile(name = 'voucher.png') {
  return {
    name,
    size: PNG_BYTES.length,
    type: 'image/png',
    arrayBuffer: async () => PNG_BYTES.slice().buffer as ArrayBuffer,
  }
}

function okResponse(data: unknown): Response {
  return new Response(JSON.stringify({ code: '0', message: 'ok', data }), {
    status: 200,
    headers: { 'Content-Type': 'application/json' },
  })
}

const VOUCHER_DTO = {
  id: 9001,
  rechargeOrderId: 501,
  fileName: 'voucher.png',
  extension: 'png',
  contentType: 'image/png',
  sizeBytes: 12345,
  status: 'READY',
  scanStatus: 'PASSED',
  downloadable: true,
}

describe('凭证上传：mock 本地引擎同语义', () => {
  it('种子待审单带 READY 凭证可下载；上传落清单、下载回原字节', async () => {
    const store = createLocalRechargeVoucherStore()
    const pending = MOCK_RECHARGES.find((r) => r.status === 'PENDING')!
    const seed = listRechargeVouchersLocal(store, pending.id)
    expect(seed.length).toBeGreaterThanOrEqual(1)
    expect(seed[0]).toMatchObject({ status: 'READY', downloadable: true })

    const uploaded = await uploadRechargeVoucherLocal(store, pending, pngFile('bank-slip.png'))
    expect(uploaded).toMatchObject({
      rechargeOrderId: pending.id,
      fileName: 'bank-slip.png',
      extension: 'png',
      status: 'READY',
      scanStatus: 'NOT_SCANNED',
      downloadable: true,
    })
    expect(listRechargeVouchersLocal(store, pending.id).map((v) => v.id)).toContain(uploaded.id)

    const download = downloadRechargeVoucherLocal(store, pending.id, uploaded.id)
    expect(download.fileName).toBe('bank-slip.png')
    expect(download.sizeBytes).toBe(PNG_BYTES.length)
  })

  it('仅待审可上传、单单最多 5 份、伪装文件拒收、隔离/不存在下载 404 口径', async () => {
    const store = createLocalRechargeVoucherStore()
    const approved = MOCK_RECHARGES.find((r) => r.status === 'APPROVED')!
    await expect(uploadRechargeVoucherLocal(store, approved, pngFile())).rejects.toThrow(
      '只有待审充值单可上传凭证，当前: APPROVED',
    )

    const pending = { ...MOCK_RECHARGES.find((r) => r.status === 'PENDING')!, id: 777 }
    for (let i = 0; i < RECHARGE_VOUCHER_MAX_COUNT; i += 1) {
      await uploadRechargeVoucherLocal(store, pending, pngFile(`v${i}.png`))
    }
    await expect(uploadRechargeVoucherLocal(store, pending, pngFile('v6.png'))).rejects.toThrow(
      `凭证附件最多 ${RECHARGE_VOUCHER_MAX_COUNT} 个`,
    )

    const fresh = { ...pending, id: 778 }
    const disguised = {
      name: 'fake.png',
      size: 4,
      type: 'image/png',
      arrayBuffer: async () => new Uint8Array([1, 2, 3, 4]).buffer as ArrayBuffer,
    }
    await expect(uploadRechargeVoucherLocal(store, fresh, disguised)).rejects.toThrow(
      '疑似改名伪装',
    )
    expect(listRechargeVouchersLocal(store, fresh.id)).toEqual([])

    expect(() => downloadRechargeVoucherLocal(store, pending.id, 999999)).toThrow(
      '凭证附件不存在: 999999',
    )
  })

  it('appendRechargeVoucher 按 id 去重（在途合并双回同一行）', () => {
    const att = { ...VOUCHER_DTO } as RechargeVoucherAttachment
    const once = appendRechargeVoucher([], att)
    expect(appendRechargeVoucher(once, att)).toHaveLength(1)
    expect(appendRechargeVoucher(once, { ...att, id: 9002 })).toHaveLength(2)
  })
})

describe('凭证上传：real 端点逐字（契约 OMS v1.0.37 / OMP v1.0.51）', () => {
  it('OMS 上传 multipart + account、清单、下载代理路径逐字', async () => {
    const calls: Array<{ url: string; init?: RequestInit }> = []
    const fetchFn = vi.fn<FetchFn>(async (input, init) => {
      const url = String(input)
      calls.push({ url, init })
      if (url.includes('/download')) {
        return new Response(new Blob(['png-bytes'], { type: 'image/png' }), {
          status: 200,
          headers: {
            'Content-Type': 'image/png',
            'Content-Disposition': "attachment; filename*=UTF-8''voucher.png",
          },
        })
      }
      if (init?.method === 'POST') return okResponse(VOUCHER_DTO)
      return okResponse([VOUCHER_DTO])
    })
    const client = createApiClient({ baseUrl: 'http://api.test', tenantId: '7', fetchFn })

    const uploaded = await uploadOmsRechargeVoucher(
      client,
      'devcust',
      501,
      new File([PNG_BYTES.slice().buffer as ArrayBuffer], 'voucher.png', { type: 'image/png' }),
    )
    expect(uploaded).toMatchObject({ id: 9001, fileName: 'voucher.png', downloadable: true })
    expect(calls[0]!.url).toBe(
      'http://api.test/api/oms/billing/recharges/501/voucher?account=devcust',
    )
    expect(calls[0]!.init?.method).toBe('POST')
    expect(calls[0]!.init?.body).toBeInstanceOf(FormData)
    expect((calls[0]!.init?.body as FormData).get('file')).toBeTruthy()

    const list = await listOmsRechargeVouchers(client, 'devcust', 501)
    expect(list).toHaveLength(1)
    expect(calls[1]!.url).toBe(
      'http://api.test/api/oms/billing/recharges/501/voucher?account=devcust',
    )

    const download = await downloadOmsRechargeVoucher(client, 'devcust', 501, 9001)
    expect(download.fileName).toBe('voucher.png')
    expect(calls[2]!.url).toBe(
      'http://api.test/api/oms/billing/recharges/501/voucher/9001/download?account=devcust',
    )
  })

  it('OMP 待审列表 + 审核面清单/下载路径逐字，隔离件 downloadable=false 原样呈现', async () => {
    const quarantined = {
      ...VOUCHER_DTO,
      id: 9002,
      status: 'QUARANTINED',
      scanStatus: 'INFECTED',
      downloadable: false,
    }
    const calls: string[] = []
    const fetchFn = vi.fn<FetchFn>(async (input) => {
      const url = String(input)
      calls.push(url)
      if (url.includes('/download')) {
        return new Response(new Blob(['x'], { type: 'image/png' }), {
          status: 200,
          headers: { 'Content-Disposition': "attachment; filename*=UTF-8''voucher.png" },
        })
      }
      if (url.endsWith('/api/omp/recharges/pending')) {
        return okResponse([
          {
            id: 501,
            docNo: 'RC2612200001',
            customerId: 11,
            currency: 'USD',
            amount: 100.5,
            serialNo: 'BANK-1',
            voucherRef: null,
            status: 'PENDING',
            createdAt: '2026-12-20T02:00:00Z',
          },
        ])
      }
      return okResponse([VOUCHER_DTO, quarantined])
    })
    const client = createApiClient({ baseUrl: 'http://api.test', tenantId: '7', fetchFn })

    const pending = await listOmpPendingRecharges(client)
    expect(pending[0]).toMatchObject({ id: 501, docNo: 'RC2612200001', amount: '100.500000' })
    expect(calls[0]).toBe('http://api.test/api/omp/recharges/pending')

    const list = await listOmpRechargeVouchers(client, 501)
    expect(list[1]).toMatchObject({ status: 'QUARANTINED', downloadable: false })
    expect(calls[1]).toBe('http://api.test/api/omp/recharges/501/voucher')

    await downloadOmpRechargeVoucher(client, 501, 9001)
    expect(calls[2]).toBe('http://api.test/api/omp/recharges/501/voucher/9001/download')
  })
})
