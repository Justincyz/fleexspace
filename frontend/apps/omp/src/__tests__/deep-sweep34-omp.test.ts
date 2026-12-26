import { describe, expect, it } from 'vitest'

/**
 * 深挖三十四轮·OMP 审计钉（§125 余面 + backend §154）：
 * 物流商/渠道、定价两页签、运费编辑三面 real 接线销锁藏。
 */
const views = import.meta.glob('../views/*.vue', {
  query: '?raw',
  import: 'default',
  eager: true,
}) as Record<string, string>
const pick = (name: string) => {
  const hit = Object.entries(views).find(([p]) => p.endsWith(`/${name}`))
  if (!hit) throw new Error(`missing ${name}`)
  return hit[1]
}

describe('deep-sweep34 OMP', () => {
  it('物流商/渠道 real 接线：列表/新建/更新/启停走端点，演示锁藏退役', () => {
    const s = pick('LogisticsView.vue')
    for (const fn of [
      'listOmpLogisticsCarriers',
      'createOmpLogisticsCarrier',
      'updateOmpLogisticsCarrier',
      'listOmpLogisticsChannels',
      'createOmpLogisticsChannel',
      'updateOmpLogisticsChannel',
    ])
      expect(s).toContain(fn)
    expect(s).not.toContain('物流商账号未接通服务端')
    expect(s).not.toContain('物流渠道未接通服务端')
    expect(s).toContain('omp-logistics-error')
  })

  it('定价两页签 real 接线：方案/物流费走端点，演示锁藏退役', () => {
    const s = pick('PricingView.vue')
    for (const fn of [
      'createOmpPricingPlan',
      'updateOmpPricingPlan',
      'listOmpPlanFeeItems',
      'attachOmpPlanFeeItem',
      'detachOmpPlanFeeItem',
      'approveOmpPricingPlan',
      'discardOmpPricingPlan',
      'listOmpFreights',
      'updateOmpFreight',
      'syncOmpFreightFromTemplate',
    ])
      expect(s).toContain(fn)
    expect(s).not.toContain('总报价方案未接通服务端')
    expect(s).not.toContain('物流费未接通服务端')
  })

  it('运费编辑 real 接线：分区保存/模板管线保存/段表导入走端点', () => {
    const s = pick('FreightSetupView.vue')
    for (const fn of ['saveOmpZoneScheme', 'saveOmpFreightTemplate', 'importOmpTemplateBands'])
      expect(s).toContain(fn)
    expect(s).not.toContain('编辑未接通保存端点')
    expect(s).toContain('omp-freight-setup-zone-save')
    expect(s).toContain('omp-freight-setup-template-pipeline-save')
  })
})
