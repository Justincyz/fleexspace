import { describe, expect, it } from 'vitest'

/**
 * 深挖三十二轮·OMP 审计钉（§122 登记接续 + §152 呈现）：
 * ① 编辑弹窗 saving busy 全量 opt-in——每个 useDirty* 钩子都解构
 *    saving/runSaving；
 * ② 消息队列 SENDING 认领列、凭证 REMOVED 明示；
 * ③ 币种/时区选项走 shared 全量常量；
 * ④ 三端 Shell router-view 以 contextVersion 为 key 统一刷新。
 * 源码审计与 §122 AST 改造同口径（行为腿由 ui-shell/shared 单测覆盖）。
 */
const ompViews = import.meta.glob('../views/*.vue', {
  query: '?raw',
  import: 'default',
  eager: true,
}) as Record<string, string>
const ompComponents = import.meta.glob('../components/*.vue', {
  query: '?raw',
  import: 'default',
  eager: true,
}) as Record<string, string>

function pick(map: Record<string, string>, name: string): string {
  const hit = Object.entries(map).find(([path]) => path.endsWith(`/${name}`))
  if (!hit) throw new Error(`missing ${name}`)
  return hit[1]
}

describe('deep-sweep32 OMP', () => {
  it('每个脏守卫钩子都 opt-in saving/runSaving', () => {
    const offenders: string[] = []
    for (const [path, s] of [...Object.entries(ompViews), ...Object.entries(ompComponents)]) {
      const hooks = s.match(/const \{[^}]*\} = useDirty(?:FormDialog|DialogClose)/gs) ?? []
      hooks.forEach((hook, i) => {
        if (!hook.includes('runSaving')) offenders.push(`${path}#${i}`)
      })
    }
    expect(offenders).toEqual([])
  })

  it('消息队列呈现 SENDING 认领列且发送中不可重放，凭证 REMOVED 明示', () => {
    const integration = pick(ompViews, 'IntegrationView.vue')
    expect(integration).toContain('omp-integration-message-claimed-by')
    expect(integration).toContain("row.status !== 'SENDING'")
    expect(pick(ompViews, 'RechargeAuditView.vue')).toContain('已清理')
  })

  it('币种/时区下拉走 shared 全量选项', () => {
    expect(pick(ompViews, 'WarehouseView.vue')).toContain('timeZoneOptionsWith')
    expect(pick(ompViews, 'WarehouseView.vue')).toContain('currencyOptionsWith')
    expect(pick(ompViews, 'BalanceFlowsView.vue')).toContain('CURRENCY_OPTIONS')
    expect(pick(ompViews, 'FeeDocumentsView.vue')).toContain('CURRENCY_OPTIONS')
  })

  it('Shell 以 contextVersion 为 router-view key（OMS/WMS 同口径各端审计）', () => {
    const shell = pick(ompViews, 'ShellView.vue')
    expect(shell).toContain('contextVersion')
    expect(shell).toMatch(/<router-view[^>]*:key=/)
  })
})
