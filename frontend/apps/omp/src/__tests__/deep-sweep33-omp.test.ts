import { describe, expect, it } from 'vitest'

/**
 * 深挖三十三轮·OMP 审计钉（§124 接续 + backend §153 呈现）：
 * ① 认领列在回传消息表（不在接口异常表——异常行永不 SENDING，
 *    §124 误置本轮纠正），租约过期明示；
 * ② 充值审核页凭证保留期手动清理面：dry-run 预览→确认真清，
 *    未预览不许真清；
 * ③ 费用单整面 real 接线：列表/详情/调整/重新计费走契约端点，
 *    real-note 演示锁藏退役。
 */
const ompViews = import.meta.glob('../views/*.vue', {
  query: '?raw',
  import: 'default',
  eager: true,
}) as Record<string, string>

function pick(name: string): string {
  const hit = Object.entries(ompViews).find(([path]) => path.endsWith(`/${name}`))
  if (!hit) throw new Error(`missing ${name}`)
  return hit[1]
}

describe('deep-sweep33 OMP', () => {
  it('认领列在回传消息表内、接口异常表内无认领列，租约过期明示', () => {
    const s = pick('IntegrationView.vue')
    const exceptionsTab = s.slice(s.indexOf('name="exceptions"'), s.indexOf('name="messages"'))
    const messagesTab = s.slice(s.indexOf('name="messages"'))
    expect(exceptionsTab).not.toContain('omp-integration-message-claimed-by')
    expect(messagesTab).toContain('omp-integration-message-claimed-by')
    expect(s).toContain('租约已过期待回收')
    expect(s).toContain('integrationClaimState')
  })

  it('凭证保留期手动清理面：dry-run 预览后才可真清、真清二次确认', () => {
    const s = pick('RechargeAuditView.vue')
    expect(s).toContain('omp-recharge-audit-retention-days')
    expect(s).toContain('omp-recharge-audit-retention-dry-run')
    expect(s).toContain('omp-recharge-audit-retention-cleanup')
    expect(s).toContain('cleanupOmpVoucherRetention')
    expect(s).toContain('cleanupVoucherRetentionLocal')
    // 未预览（或天数已改）真清钮禁用
    expect(s).toMatch(/retentionPreviewDays/)
  })

  it('费用单整面 real 接线：列表/详情/调整/重算走端点，演示锁藏退役', () => {
    const s = pick('FeeDocumentsView.vue')
    expect(s).toContain('listOmpFeeDocuments')
    expect(s).toContain('getOmpFeeDocument')
    expect(s).toContain('adjustOmpFeeDocument')
    expect(s).toContain('recalculateOmpFeeDocument')
    expect(s).not.toContain('费用单本体为演示数据')
    expect(s).not.toContain('未接通服务端，已禁用')
  })
})
