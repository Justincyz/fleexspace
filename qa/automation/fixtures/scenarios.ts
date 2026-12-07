/**
 * D0007 提交门三场景的演示坐标。
 *
 * 出处：database/seed/dev-demo-dataset.md「D0007 演示坐标」表（联调演示
 * 数据集自带坐标，与种子数值联动；改种子须同步改此表与本文件）。
 * 注意：这是**联调演示数据**的坐标，不是黄金数据集（database/golden-dataset/，
 * AGENTS.md §7）——黄金数据集的计费锚点不在本工程硬编码，机制版黄金数据集
 * 逐条核验待其批准后另行接入（见 regression/FEATURE-MAP.md）。
 */
export const D0007_SCENARIOS = {
  /** 主客户 DEV-SKU-001 ×1：试算 6.5（运费 5 + 燃油 0.5 + 操作费 1），≤ 限制 100 且 ≤ 可下单 150 → 提交成功 */
  success: { trial: '6.5' },
  /** 主客户 DEV-SKU-HEAVY ×2（70kg）：试算 112 > 限制下单金额 100 → ORDER_LIMIT_EXCEEDED，文案须明示 112 与 100 */
  limitExceeded: { code: 'ORDER_LIMIT_EXCEEDED', trial: '112', limit: '100' },
  /** 客户二 DEV-SKU-HEAVY ×1（35kg）：试算 34 > 可下单 10 → ORDERABLE_INSUFFICIENT，文案须明示 34 与 10 */
  orderableInsufficient: { code: 'ORDERABLE_INSUFFICIENT', trial: '34', orderable: '10' },
} as const;
