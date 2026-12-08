/**
 * D0007 提交门三场景的演示坐标。
 *
 * 出处：database/seed/dev-demo-dataset.md「D0007 演示坐标」表（联调演示
 * 数据集自带坐标，与种子数值联动；改种子须同步改此表与本文件）。
 * 注意：这是**联调演示数据**的坐标，不是黄金数据集（database/golden-dataset/，
 * AGENTS.md §7）——黄金数据集的计费锚点不在本工程硬编码，机制版黄金数据集
 * 逐条核验待其批准后另行接入（见 regression/FEATURE-MAP.md）。
 */
/**
 * 演示凭据（安全轮令牌适配，2026-12-07）：全部为本机 dev 演示库专用，
 * 出处与种子同源，切勿用于任何真实环境。
 * - OMS 账号密码：DevSeedRunner 装载口径，见 database/seed/dev-demo-dataset.md
 *   （devcust / devcust2 共用同一密码）。
 * - QA 自动化员工：种子不建员工账号，由 bootstrap-employee.mjs 在 legacy
 *   过渡开态下经 OMP 建角色/员工自举（与后端安全轮真服务抽验同路径），
 *   凭据运行时经 /tmp/fleex-qa-employee.env 传递（lib/employee-env.ts），
 *   此处常量仅作口径记录，须与 bootstrap-employee.mjs 保持一致。
 */
export const DEMO_CREDENTIALS = {
  omsPassword: 'DevCust!2345',
  employee: {
    account: 'qaauto',
    password: 'QaAuto!2345',
    name: 'QA 自动化员工',
    roleName: 'QA自动化全权限角色',
    /** 角色权限取权限目录一级节点名（建角色时按目录级联展开为整棵子树） */
    ompPermissions: ['客户管理', '产品审核', '仓库管理'],
    wmsPermissions: ['入库', '出库', '基础数据'],
  },
} as const;

/**
 * TC-WP06-005 演示坐标（无报价方案客户门槛）。
 *
 * 出处：database/seed/dev-demo-dataset.md「TC-WP06-005 夹具坐标」表 +
 * backend/README §26（夹具客户三：无报价方案、余额 −0.1200、设备信任
 * 预置）。坐标 ID（CUSTOMER3_ID / PRODUCT_ID_SKU3 / OMS_ACCOUNT3）读种子
 * env（lib/seed-env.ts），不在此硬编码。
 * (b) 段授信动作不在种子内：现行 OMP 契约无授信调整 REST 端点，运行时
 * 经 lib/db.ts（DbTool，与种子同源手段）直写授信行——夹具操作，非 REST
 * 覆盖，feature 头部与 QA 第 20 轮报告均有如实注记。
 */
export const TC_WP06_005 = {
  /** (a) 段：余额 −0.1200、无授信 → 可下单 −0.12 ≤ 0，提交抛 ORDERABLE_INSUFFICIENT，文案含「可下单金额不足」 */
  blocked: { code: 'ORDERABLE_INSUFFICIENT', messageFragment: '可下单金额不足' },
  /** (b) 段：运行时授信 USD 10 → 可下单 = −0.12 + 10 = 9.88 > 0，无方案试算 0 不拦截 */
  creditGrantUsd: 10,
} as const;

export const D0007_SCENARIOS = {
  /** 主客户 DEV-SKU-001 ×1：试算 6.5（运费 5 + 燃油 0.5 + 操作费 1），≤ 限制 100 且 ≤ 可下单 150 → 提交成功 */
  success: { trial: '6.5' },
  /** 主客户 DEV-SKU-HEAVY ×2（70kg）：试算 112 > 限制下单金额 100 → ORDER_LIMIT_EXCEEDED，文案须明示 112 与 100 */
  limitExceeded: { code: 'ORDER_LIMIT_EXCEEDED', trial: '112', limit: '100' },
  /** 客户二 DEV-SKU-HEAVY ×1（35kg）：试算 34 > 可下单 10 → ORDERABLE_INSUFFICIENT，文案须明示 34 与 10 */
  orderableInsufficient: { code: 'ORDERABLE_INSUFFICIENT', trial: '34', orderable: '10' },
} as const;
