import { describe, expect, it } from 'vitest'
import { canTransition, isTerminal, nextStates, statusLabel, STATE_MACHINES } from '../status'

describe('状态字典（规格 §5）', () => {
  it('每台状态机的迁移目标都是已声明状态', () => {
    for (const machine of Object.values(STATE_MACHINES)) {
      const codes = new Set(machine.states.map((s) => s.code))
      expect(codes.has(machine.initial)).toBe(true)
      for (const t of machine.terminal) expect(codes.has(t)).toBe(true)
      for (const [from, targets] of Object.entries(machine.transitions)) {
        expect(codes.has(from)).toBe(true)
        for (const to of targets) expect(codes.has(to)).toBe(true)
      }
    }
  })

  it('§5.2 WMS 出库主线：待处理→拣货中→待复核→待出库→已出库', () => {
    expect(canTransition('outboundWms', 'pending', 'picking')).toBe(true)
    expect(canTransition('outboundWms', 'picking', 'pending_review')).toBe(true)
    expect(canTransition('outboundWms', 'pending_review', 'pending_outbound')).toBe(true)
    expect(canTransition('outboundWms', 'pending_outbound', 'shipped')).toBe(true)
    expect(isTerminal('outboundWms', 'shipped')).toBe(true)
  })

  it('§5.2 快捷出库可跳过中间态，但草稿不可直接出库', () => {
    expect(canTransition('outboundWms', 'pending', 'shipped')).toBe(true)
    expect(canTransition('outboundOms', 'draft', 'shipped')).toBe(false)
    expect(canTransition('outboundWms', 'pending', 'pending_outbound')).toBe(false)
  })

  it('§5.2 OMS 出库异常可回主线或取消', () => {
    expect(canTransition('outboundOms', 'warehouse_processing', 'exception')).toBe(true)
    expect(canTransition('outboundOms', 'exception', 'warehouse_processing')).toBe(true)
    expect(canTransition('outboundOms', 'exception', 'cancelled')).toBe(true)
  })

  it('§5.3 截单：作业各阶段可进截单处理，截单回库为终态', () => {
    for (const from of ['pending', 'picking', 'pending_review', 'pending_outbound']) {
      expect(canTransition('outboundWms', from, 'intercepting')).toBe(true)
    }
    expect(canTransition('outboundWms', 'intercepting', 'intercepted')).toBe(true)
    expect(isTerminal('outboundWms', 'intercepted')).toBe(true)
  })

  it('§5.7 账单全链与废弃旁支', () => {
    expect(canTransition('bill', 'unreconciled', 'reconciling')).toBe(true)
    expect(canTransition('bill', 'reconciling', 'reconciled')).toBe(true)
    expect(canTransition('bill', 'reconciled', 'written_off')).toBe(true)
    expect(canTransition('bill', 'unreconciled', 'discarded')).toBe(true)
    expect(canTransition('bill', 'reconciled', 'discarded')).toBe(false)
  })

  it('§5.7 费用单：未计费→已计费→已出账，不可跳步', () => {
    expect(canTransition('feeDocument', 'unbilled', 'billed')).toBe(true)
    expect(canTransition('feeDocument', 'unbilled', 'posted')).toBe(false)
  })

  it('§5.6 认领单到期后仍可认领（复刻要求）', () => {
    expect(canTransition('claimOrder', 'pending', 'expired')).toBe(true)
    expect(canTransition('claimOrder', 'expired', 'claimed')).toBe(true)
  })

  it('状态中文名查表与下一步状态', () => {
    expect(statusLabel('outboundWms', 'pending_review')).toBe('待复核')
    expect(nextStates('inboundOrder', 'received')).toEqual(['putaway_in_progress', 'completed'])
    expect(() => statusLabel('bill', 'nope')).toThrow()
  })
})
