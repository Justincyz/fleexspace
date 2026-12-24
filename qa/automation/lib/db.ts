import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import * as fs from 'node:fs';
import * as os from 'node:os';
import * as path from 'node:path';

/**
 * 运行时数据库辅助（仅限 dev 演示库）：经仓库 scripts/DbTool.java（与
 * scripts/dev-db.sh 同一个单文件 JDBC 工具、同一连接口径）执行 SQL。
 *
 * 历史注记（第 26 轮更新）：本层最初为 TC-WP06-005 (b) 段授信而建
 * （当时 OMP 契约无授信调整 REST 端点，经 DbTool 直写授信行）；
 * 计费侧端点补齐包落地授信 REST 读写后（backend/README §39.1⑤），
 * wp06-005 两支授信 step 已切换 REST、DbTool 直写退役，
 * setCustomerCreditLimit 自第 26 轮起无调用方、仅作历史夹具保留。
 * 本层现行用途 = 下方 WP-03 只读坐标解析与 TC-WP03-008 守卫夹具。
 *
 * 连接参数与 dev-db.sh 一致：DEV_PG_PORT（默认 15457）、DEV_PG_SOCKET
 * （默认 /tmp/.s.PGSQL.<port>）、DEV_PG_DB（默认 fleex_dev），环境已有
 * 值时透传。DbTool 的 sql 子命令走 executeQuery，故写操作一律带
 * RETURNING 子句。
 */
const execFileAsync = promisify(execFile);

const M2 = path.join(os.homedir(), '.m2', 'repository');

function jdbcClasspath(): string {
  const pgDir = path.join(M2, 'org', 'postgresql');
  // 与 dev-db.sh 的 jdbc_cp 同口径：在 org/postgresql 下递归找 postgresql-*.jar 取最新
  const found: string[] = [];
  const walk = (dir: string) => {
    for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
      const p = path.join(dir, e.name);
      if (e.isDirectory()) walk(p);
      else if (e.name.startsWith('postgresql-') && e.name.endsWith('.jar') && !e.name.includes('sources')) found.push(p);
    }
  };
  walk(pgDir);
  const pgJar = found.sort().pop();
  if (!pgJar) throw new Error(`未在 ${pgDir} 找到 pgjdbc jar（先跑过 scripts/dev-up.sh 让 Maven 拉齐依赖）`);
  return [
    pgJar,
    path.join(M2, 'com/kohlschutter/junixsocket/junixsocket-common/2.10.1/junixsocket-common-2.10.1.jar'),
    path.join(M2, 'com/kohlschutter/junixsocket/junixsocket-native-common/2.10.1/junixsocket-native-common-2.10.1.jar'),
  ].join(':');
}

/**
 * ---- WP-03 库存内核的只读坐标解析与账本核对（B4 批次登记的例外） ----
 *
 * 为什么需要这一层：库存账本行 id（inv_inventory.id）是移库建单
 * （fromInventoryId）与盘点提交（inventoryId → 实盘数）的必填入参，
 * 且锁定明细落在哪一账本行、流水类型与盘点行差异留痕是 TC-WP03-004/
 * 002/009/011 的断言对象——现行三端契约**没有**库存行列表、库存流水
 * 列表、盘点行查询端点（WMS 库存面只有汇总 stock / 箱库存 / 移库 /
 * 盘点动作端点，OMP 只有 stock 与 replay-total）。本层只做 SELECT
 * 只读解析：行坐标定位与账本/流水/留痕的回读核对；一切状态变更仍
 * 100% 走 REST（入库上架、提交锁定、移库、盘点、出库、退件处置）。
 * 这是坐标解析与只读核对，**不构成对缺失查询端点的 REST 覆盖**：
 * FEATURE-MAP B4 注记已登记该缺口，待 Backend 补库存行/流水列表
 * 端点后，本层切换为 REST 解析、断言口径不变。禁止用本层写账本
 * （与「不以 DbTool 直插 inv_inventory 造幻影库存」纪律一致）。
 */

export interface InvRow {
  id: number;
  locationId: number;
  batchNo: string;
  quality: string;
  total: number;
  available: number;
  locked: number;
  inTransit: number;
  stocktakeId: number | null;
}

const numOrNull = (v: string): number | null => (v === 'null' || v === '' ? null : Number(v));

/** 某客户 × 仓 × 产品的全部库存账本行（按 id 序）。 */
export async function inventoryRows(
  tenantId: number,
  customerId: number,
  warehouseId: number,
  productId: number,
): Promise<InvRow[]> {
  const lines = await runSql(
    `SELECT id, location_id, batch_no, quality, qty_total, qty_available, qty_locked, qty_in_transit, stocktake_id ` +
      `FROM inv_inventory WHERE tenant_id = ${tenantId} AND customer_id = ${customerId} ` +
      `AND warehouse_id = ${warehouseId} AND product_id = ${productId} ORDER BY id`,
  );
  return lines.map((l) => {
    const c = l.split(' | ');
    return {
      id: Number(c[0]),
      locationId: Number(c[1]),
      batchNo: c[2],
      quality: c[3],
      total: Number(c[4]),
      available: Number(c[5]),
      locked: Number(c[6]),
      inTransit: Number(c[7]),
      stocktakeId: numOrNull(c[8]),
    };
  });
}

export interface InvTx {
  inventoryId: number;
  type: string;
  deltaTotal: number;
  deltaAvailable: number;
  deltaLocked: number;
  docNo: string | null;
}

/** 某客户 × 仓 × 产品的全部库存流水（按 id 序；流水表带冗余维度可直查）。 */
export async function inventoryTransactions(
  tenantId: number,
  customerId: number,
  warehouseId: number,
  productId: number,
): Promise<InvTx[]> {
  const lines = await runSql(
    `SELECT inventory_id, type, delta_total, delta_available, delta_locked, doc_no ` +
      `FROM inv_inventory_transaction WHERE tenant_id = ${tenantId} AND customer_id = ${customerId} ` +
      `AND warehouse_id = ${warehouseId} AND product_id = ${productId} ORDER BY id`,
  );
  return lines.map((l) => {
    const c = l.split(' | ');
    return {
      inventoryId: Number(c[0]),
      type: c[1],
      deltaTotal: Number(c[2]),
      deltaAvailable: Number(c[3]),
      deltaLocked: Number(c[4]),
      docNo: c[5] === 'null' ? null : c[5],
    };
  });
}

export interface InvLockRow {
  inventoryId: number;
  qty: number;
  docNo: string;
}

/** 某客户 × 仓 × 产品当前 ACTIVE 锁定明细（FIFO 落行断言用）。 */
export async function activeLocks(
  tenantId: number,
  customerId: number,
  warehouseId: number,
  productId: number,
): Promise<InvLockRow[]> {
  const lines = await runSql(
    `SELECT inventory_id, qty, doc_no FROM inv_inventory_lock WHERE tenant_id = ${tenantId} ` +
      `AND customer_id = ${customerId} AND warehouse_id = ${warehouseId} AND product_id = ${productId} ` +
      `AND status = 'ACTIVE' ORDER BY id`,
  );
  return lines.map((l) => {
    const c = l.split(' | ');
    return { inventoryId: Number(c[0]), qty: Number(c[1]), docNo: c[2] };
  });
}

export interface StocktakeLineRow {
  inventoryId: number;
  bookQty: number;
  countedQty: number | null;
  diffQty: number | null;
}

/** 某盘点单的行留痕（账面快照 / 实盘数 / 差异，TC-WP03-009 留痕断言用）。 */
export async function stocktakeLines(
  tenantId: number,
  stocktakeId: number,
): Promise<StocktakeLineRow[]> {
  const lines = await runSql(
    `SELECT inventory_id, book_qty, counted_qty, diff_qty FROM inv_stocktake_line ` +
      `WHERE tenant_id = ${tenantId} AND stocktake_id = ${stocktakeId} ORDER BY id`,
  );
  return lines.map((l) => {
    const c = l.split(' | ');
    return {
      inventoryId: Number(c[0]),
      bookQty: Number(c[1]),
      countedQty: numOrNull(c[2]),
      diffQty: numOrNull(c[3]),
    };
  });
}

/**
 * ---- TC-WP03-008 守卫夹具（第 25 轮登记的写例外，与授信夹具同先例） ----
 *
 * 库存调整的三条守卫里有两条 REST 不可造景：①「无流水幽灵行拒绝」——
 * 账本行只能经上架产生、上架必落流水，REST 路径造不出无流水的行；
 * ②「跨租户 404」—— dev 种子单租户，他租户账本行不存在。Backend 的
 * 接法（backend/README §36.3 第 3 条）明示幽灵行「经 DbTool 直落行后」
 * 验证。本层据此提供两支夹具：直落**零量**行（qty 全 0、无任何流水，
 * 调整必被守卫拒绝、永不入账），场景结束即 DELETE 清理、不留痕。
 * 这不是造可用库存（与「不直插 inv_inventory 造幻影库存」纪律的边界：
 * 零量 + 必被拒 + 即落即清），也不是接口覆盖——008 场景的调整动作与
 * 全部断言 100% 走 REST，本层只负责把守卫的触发条件摆到位。
 */
export async function insertInventoryFixtureRow(args: {
  tenantId: number;
  customerId: number;
  warehouseId: number;
  productId: number;
  locationId: number;
  /** 批次日（yyyy-mm-dd）：须与真实上架行错开，避免撞账本唯一键。 */
  batchNo: string;
  quality: 'POSITIVE' | 'DEFECTIVE';
}): Promise<number> {
  const lines = await runSql(
    `INSERT INTO inv_inventory (tenant_id, created_at, updated_at, created_by, customer_id, warehouse_id, product_id, location_id, batch_no, quality, qty_total, qty_available, qty_locked, qty_in_transit) ` +
      `VALUES (${args.tenantId}, now(), now(), 'qa-automation-fixture', ${args.customerId}, ${args.warehouseId}, ${args.productId}, ${args.locationId}, DATE '${args.batchNo}', '${args.quality}', 0, 0, 0, 0) RETURNING id`,
  );
  const id = Number(lines[0]);
  if (!id) throw new Error(`夹具行直落失败：${lines.join('; ')}`);
  return id;
}

/** 删除 insertInventoryFixtureRow 落下的夹具行（场景收尾清理，幂等）。 */
export async function deleteInventoryFixtureRow(id: number): Promise<void> {
  await runSql(`DELETE FROM inv_inventory WHERE id = ${id} RETURNING id`);
}

/**
 * ---- 第 45 轮完整性兜底卷：他租户方案编码夹具 ----
 *
 * 为什么需要这一层：方案编码唯一口径是「租户内唯一」（第十九支
 * uq_bl_pricing_plan_code (tenant_id, code) + 服务层 existsByTenantIdAndCode
 * 前置查重，backend/README §70）；其「异租户同码可建」腿在 dev 种子
 * 单租户环境下 REST 不可造景——本租户的员工令牌永远只在本租户内写
 * 方案，他租户方案行不存在。本层据此提供一支夹具：以他租户 id
 * （TENANT + 900000，同 TC-WP03-008 他租户行夹具先例）直落一行
 * DRAFT 方案（customer_id / warehouse_id 为无外键的占位值 1，该行
 * 永不被任何租户的业务面读取），场景结束即 DELETE 清理、不留痕。
 * 这不是接口覆盖——本卷场景的建方案动作与全部断言 100% 走本租户
 * REST，本层只负责把「他租户已占用同码」这一触发条件摆到位。
 */
export async function insertForeignTenantPlanFixture(args: {
  tenantId: number;
  code: string;
}): Promise<number> {
  const lines = await runSql(
    `INSERT INTO bl_pricing_plan (tenant_id, created_at, updated_at, created_by, code, name, type, customer_id, warehouse_id, currency, valid_from, valid_to, status) ` +
      `VALUES (${args.tenantId}, now(), now(), 'qa-automation-fixture', '${args.code}', 'QA 第 45 轮他租户方案夹具', 'RECEIVABLE', 1, 1, 'USD', DATE '2027-01-01', DATE '2027-12-31', 'DRAFT') RETURNING id`,
  );
  const id = Number(lines[0]);
  if (!id) throw new Error(`他租户方案夹具直落失败：${lines.join('; ')}`);
  return id;
}

/** 删除 insertForeignTenantPlanFixture 落下的夹具行（场景收尾清理，幂等）。 */
export async function deleteForeignTenantPlanFixture(id: number): Promise<void> {
  await runSql(`DELETE FROM bl_pricing_plan WHERE id = ${id} RETURNING id`);
}

/**
 * ---- 第 32 轮费用项计费命中卷：演示客户余额快照/还原夹具 ----
 *
 * 为什么需要这一层：本卷 4 场景在隔离仓内对演示客户真实计费（合计
 * 约 51 USD），边际压低演示客户可下单金额（余额 + 授信）；全量套件
 * 中后续卷（wp05-001 截断重提的 D0007 试算覆盖校验）对可下单有
 * 前提要求，本卷的扣费成为压垮项（实证见第 32 轮报告：带本卷全量
 * 两跑 wp05-001 均红于同一断言点、对照跑（无本卷）与隔离跑（仅
 * 本卷 + wp05-001）均通过）。处置 = 余额中性化：本卷每场景 Before
 * 以 DbTool 读 md_customer_balances 的 USD amount 快照、After 逐分
 * 还原，使本卷对下游余额状态零净影响。
 * 边界：只动余额数值一行，不走充值面、不落账户流水（流水链核验
 * TC-WP09-013 只核其自身三笔的链内勾稽，锚点为其充值流水的
 * balanceAfter，不受本夹具影响）；快照/还原仅限带 @r32balance
 * 标签的本卷场景（feeitem-hit.steps.ts 钩子），其他卷场景不触发。
 * 这不是计费覆盖的替代——本卷全部计费与断言 100% 走 REST。
 */

/** 读客户某币种当前余额（十进制原文字符串，无行返回 null）。 */
export async function customerBalanceAmount(
  customerId: number,
  currency: string,
): Promise<string | null> {
  const lines = await runSql(
    `SELECT amount FROM md_customer_balances WHERE customer_id = ${customerId} AND currency = '${currency}'`,
  );
  return lines.length ? lines[0] : null;
}

/** 把客户某币种余额还原为指定值（UPDATE 优先、无行则 INSERT；金额为十进制原文字符串）。 */
export async function setCustomerBalanceAmount(
  customerId: number,
  currency: string,
  amount: string,
): Promise<void> {
  const updated = await runSql(
    `UPDATE md_customer_balances SET amount = ${amount} WHERE customer_id = ${customerId} AND currency = '${currency}' RETURNING customer_id`,
  );
  if (!updated.length) {
    await runSql(
      `INSERT INTO md_customer_balances (customer_id, currency, amount) VALUES (${customerId}, '${currency}', ${amount}) RETURNING customer_id`,
    );
  }
}

/**
 * ---- 第 30 轮预警模块：超时回拨与波次夹具（DbTool 夹具，feature 头部登记） ----
 *
 * 为什么需要这一层：预警超时扫描的起算点 = 单据最近状态时间 updated_at
 * （总控暂行口径，backend/README §47/§49），而「单据停留在某状态超过
 * N 小时」在实时回归里无法等待真实时间流逝——本层只把自建单据的
 * updated_at 回拨到过去（模拟时间流逝），单据本身的创建与状态推进
 * 100% 走 REST；扫描、评估、去重、推送的全部断言走 REST 回读。
 * 这不是接口覆盖的替代：预警扫描无手动触发 REST 端点（与认领到期/
 * 仓租日结的 ops 端点不同），触发靠调度（run-all.sh 以 warning-scan
 * 子任务开启调度启动后端），本层不碰扫描逻辑本身。
 */

/** 把指定单据的 updated_at 回拨 hoursAgo 小时（表名白名单，防注入）。 */
export async function backdateDocUpdatedAt(
  table: 'in_inbound_order' | 'out_outbound_order' | 'out_transshipment_order' | 'out_wave_order',
  id: number,
  hoursAgo: number,
): Promise<void> {
  await runSql(
    `UPDATE ${table} SET updated_at = now() - interval '${hoursAgo} hours' WHERE id = ${id} RETURNING id`,
  );
}

/**
 * 把自建认领单的 expiry_date 回拨到昨日（第 112 轮 §142 口径适配）：
 * 失效日入参校验上线后 REST 只能建 [仓时区今日, +30] 的单，
 * 「已过失效日待认领单」的到期流转/不可认领造景无法再经 REST
 * 直造——单据创建 100% 走 REST，本层只回拨自建单失效日模拟
 * 时间流逝（同 backdateDocUpdatedAt 先例），到期处理与认领
 * 拦截断言全走 REST。
 */
export async function backdateClaimExpiry(claimId: number, expiryDate: string): Promise<void> {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(expiryDate)) throw new Error(`失效日格式非法：${expiryDate}`);
  await runSql(
    `UPDATE in_claim_order SET expiry_date = DATE '${expiryDate}' WHERE id = ${claimId} RETURNING id`,
  );
}

/** 把预警规则的 last_push_at 回拨 secondsAgo 秒（60 秒推送间隔门的窗口过期模拟）。 */
export async function backdateWarningRuleLastPush(ruleId: number, secondsAgo: number): Promise<void> {
  await runSql(
    `UPDATE platform_warning_rule SET last_push_at = now() - interval '${secondsAgo} seconds' WHERE id = ${ruleId} RETURNING id`,
  );
}

/**
 * 直落波次夹具行（仅供聚合截断场景）：4096 字节聚合截断需要十余条同规则
 * 待推送消息，逐单走真实建波次链成本过高且与截断断言无关——本层直落
 * OPEN 状态、updated_at 已回拨的波次行（扫描候选的全部输入条件即此），
 * 扫描/评估/推送/截断断言全走真实链路；场景结束即按 doc_no 前缀 DELETE
 * 清理。这不是波次功能的接口覆盖（波次链覆盖在 WP-05 卷与本卷波次场景）。
 */
export async function insertWaveFixture(args: {
  tenantId: number;
  warehouseId: number;
  docNo: string;
  hoursAgo: number;
}): Promise<number> {
  const lines = await runSql(
    `INSERT INTO out_wave_order (tenant_id, created_at, updated_at, created_by, doc_no, warehouse_id, type, status) ` +
      `VALUES (${args.tenantId}, now() - interval '${args.hoursAgo} hours', now() - interval '${args.hoursAgo} hours', 'qa-automation-fixture', '${args.docNo}', ${args.warehouseId}, 'MANUAL', 'OPEN') RETURNING id`,
  );
  const id = Number(lines[0]);
  if (!id) throw new Error(`波次夹具行直落失败：${lines.join('; ')}`);
  return id;
}

/** 删除 insertWaveFixture 落下的夹具行（按 doc_no 清理，幂等）。 */
export async function deleteWaveFixture(docNo: string): Promise<void> {
  await runSql(`DELETE FROM out_wave_order WHERE doc_no = '${docNo}' RETURNING id`);
}

/** 批量直落波次夹具行（单条多值 INSERT，避免逐行 DbTool 进程开销）；语义同 insertWaveFixture。 */
export async function insertWaveFixtures(
  rows: { tenantId: number; warehouseId: number; docNo: string; hoursAgo: number }[],
): Promise<void> {
  if (!rows.length) return;
  const values = rows
    .map(
      (r) =>
        `(${r.tenantId}, now() - interval '${r.hoursAgo} hours', now() - interval '${r.hoursAgo} hours', 'qa-automation-fixture', '${r.docNo}', ${r.warehouseId}, 'MANUAL', 'OPEN')`,
    )
    .join(', ');
  await runSql(
    `INSERT INTO out_wave_order (tenant_id, created_at, updated_at, created_by, doc_no, warehouse_id, type, status) VALUES ${values} RETURNING id`,
  );
}

/** 批量删除波次夹具行（按 doc_no 清单，幂等）。 */
export async function deleteWaveFixtures(docNos: string[]): Promise<void> {
  if (!docNos.length) return;
  const list = docNos.map((d) => `'${d}'`).join(', ');
  await runSql(`DELETE FROM out_wave_order WHERE doc_no IN (${list}) RETURNING id`);
}

/** 执行一条 SQL（DbTool sql 子命令），返回逐行输出（列以 " | " 分隔）。 */
export async function runSql(sql: string): Promise<string[]> {
  const javaHome = process.env.JAVA_HOME ?? path.join(os.homedir(), 'workspace', 'tools', 'jdk21');
  const dbTool = path.resolve(__dirname, '..', '..', '..', 'scripts', 'DbTool.java');
  const port = process.env.DEV_PG_PORT ?? '15457';
  const { stdout } = await execFileAsync(
    path.join(javaHome, 'bin', 'java'),
    ['-cp', jdbcClasspath(), dbTool, 'sql', sql],
    {
      env: {
        ...process.env,
        DEV_PG_PORT: port,
        DEV_PG_SOCKET: process.env.DEV_PG_SOCKET ?? `/tmp/.s.PGSQL.${port}`,
        DEV_PG_DB: process.env.DEV_PG_DB ?? 'fleex_dev',
      },
      timeout: 60_000,
    },
  );
  return stdout.split('\n').map((l) => l.trim()).filter(Boolean);
}

/**
 * 【已退役，第 26 轮起无调用方】设定客户 × 币种授信行（与种子 setCreditLimit 同表口径）：
 * amount > 0 → INSERT ... ON CONFLICT DO UPDATE（幂等，可重跑）；
 * amount = 0 → DELETE 该行（回到「无授信行」种子基线，同样幂等）。
 * 到期日钉 2027-12-31（与种子主客户授信同口径，避免到期清零干扰）。
 */
export async function setCustomerCreditLimit(
  tenantId: number,
  customerId: number,
  currency: string,
  amount: number,
): Promise<void> {
  if (amount > 0) {
    await runSql(
      `INSERT INTO md_customer_credit_limit (tenant_id, created_at, updated_at, created_by, customer_id, currency, limit_amount, expiry_date) ` +
        `VALUES (${tenantId}, now(), now(), 'qa-automation', ${customerId}, '${currency}', ${amount}, DATE '2027-12-31') ` +
        `ON CONFLICT (tenant_id, customer_id, currency) DO UPDATE SET limit_amount = EXCLUDED.limit_amount, expiry_date = EXCLUDED.expiry_date, updated_at = now() RETURNING id`,
    );
  } else {
    await runSql(
      `DELETE FROM md_customer_credit_limit WHERE tenant_id = ${tenantId} AND customer_id = ${customerId} AND currency = '${currency}' RETURNING id`,
    );
  }
}

// ---------------------------------------------------------------------------
// WP-01 子账号夹具（B8 批次登记的写例外，与 TC-WP06-005 授信行、
// TC-WP03-008 守卫夹具同先例；QA 第 24 轮转运联合复核亦用同一手法落子账号）：
// OMS 子账号/角色管理现行无 REST 端点（OmsAccountService.createSubAccount、
// OmsRoleService.createRole 仅服务层——FEATURE-MAP B8 缺口登记），而
// TC-WP01-004/005/006/007 的断言对象（范围收窄效果、直链服务端拦截、下单
// 守卫、个人中心本人回显）必须以真实子账号登录后经 REST 验证。本层据此
// 提供夹具落库：oms_role + oms_role_menu_permissions、oms_account（密码哈希
// 复制该客户管理员账号既有哈希——子账号口令因此与演示管理员同口令，登录走
// lib/auth 的 loginOms 真实链路）、oms_trusted_device（设备 id 与种子一致）、
// oms_account_warehouses。本层只造夹具、不构成子账号管理的 REST 覆盖；
// 断言 100% 走 REST。夹具以场景唯一账号名/角色名标识，场景结束即删
// （deleteOmsSubAccountFixture，见 wp01.steps 的 After 钩子）。
// ---------------------------------------------------------------------------

function sqlStr(value: string): string {
  return `'${value.replace(/'/g, "''")}'`;
}

/** 读该客户管理员账号的密码哈希（夹具子账号复制用；只读，不落任何文件/日志）。 */
export async function seedAdminPasswordHash(
  tenantId: number,
  customerId: number,
): Promise<string> {
  // DbTool sql 输出为逐行原文：单列查询每行即列值本身。
  const lines = await runSql(
    `SELECT password_hash FROM oms_account WHERE tenant_id=${tenantId} AND customer_id=${customerId} AND type='ADMIN' ORDER BY id LIMIT 1`,
  );
  const hash = lines[0];
  if (!hash) {
    throw new Error(`客户 ${customerId} 无管理员账号行，无法造子账号夹具`);
  }
  return hash;
}

/** 夹具 OMS 角色（客户维度）：落 oms_role + 菜单权限代码行，返回角色 id。 */
export async function insertOmsRoleFixture(args: {
  tenantId: number;
  customerId: number;
  name: string;
  permissions: string[];
}): Promise<number> {
  const lines = await runSql(
    `INSERT INTO oms_role (tenant_id, created_at, updated_at, created_by, customer_id, name)
     VALUES (${args.tenantId}, now(), now(), 'qa-automation-fixture', ${args.customerId}, ${sqlStr(args.name)})
     RETURNING id`,
  );
  const roleId = Number(lines[0]);
  if (!roleId) throw new Error(`夹具角色直落失败：${lines.join('; ')}`);
  for (const node of args.permissions) {
    await runSql(
      `INSERT INTO oms_role_menu_permissions (role_id, permission_node) VALUES (${roleId}, ${sqlStr(node)}) RETURNING role_id`,
    );
  }
  return roleId;
}

/**
 * 夹具 OMS 子账号：密码哈希复制管理员行（同演示口令）、设备信任指向种子设备、
 * 仓库范围按入参落行；返回账号 id。
 */
export async function insertOmsSubAccountFixture(args: {
  tenantId: number;
  customerId: number;
  account: string;
  roleId: number;
  email: string;
  phone: string;
  warehouseScopeAll: boolean;
  warehouseIds: number[];
  deviceId: string;
}): Promise<number> {
  const hash = await seedAdminPasswordHash(args.tenantId, args.customerId);
  const lines = await runSql(
    `INSERT INTO oms_account (tenant_id, created_at, updated_at, created_by, customer_id, account,
        password_hash, type, oms_role_id, email, phone, enabled, must_change_password, warehouse_scope_all)
     VALUES (${args.tenantId}, now(), now(), 'qa-automation-fixture', ${args.customerId}, ${sqlStr(args.account)},
        ${sqlStr(hash)}, 'SUB', ${args.roleId}, ${sqlStr(args.email)}, ${sqlStr(args.phone)},
        true, false, ${args.warehouseScopeAll})
     RETURNING id`,
  );
  const accountId = Number(lines[0]);
  if (!accountId) throw new Error(`夹具子账号直落失败：${lines.join('; ')}`);
  for (const wid of args.warehouseIds) {
    await runSql(
      `INSERT INTO oms_account_warehouses (account_id, warehouse_id) VALUES (${accountId}, ${wid}) RETURNING account_id`,
    );
  }
  await runSql(
    `INSERT INTO oms_trusted_device (tenant_id, created_at, updated_at, created_by, account_id, device_id)
     VALUES (${args.tenantId}, now(), now(), 'qa-automation-fixture', ${accountId}, ${sqlStr(args.deviceId)})
     RETURNING id`,
  );
  return accountId;
}

/**
 * 改夹具子账号的仓库范围（TC-WP01-004 收窄腿的「设置」动作面——
 * OmsAccountService.updateWarehouseScope 仅服务层、无 REST 端点，缺口已登记；
 * 收窄「效果」断言走 /me REST）。全量替换范围行。
 */
export async function updateOmsSubAccountScope(args: {
  accountId: number;
  scopeAll: boolean;
  warehouseIds: number[];
}): Promise<void> {
  await runSql(
    `UPDATE oms_account SET warehouse_scope_all=${args.scopeAll}, updated_at=now() WHERE id=${args.accountId} RETURNING id`,
  );
  await runSql(
    `DELETE FROM oms_account_warehouses WHERE account_id=${args.accountId} RETURNING account_id`,
  );
  for (const wid of args.warehouseIds) {
    await runSql(
      `INSERT INTO oms_account_warehouses (account_id, warehouse_id) VALUES (${args.accountId}, ${wid}) RETURNING account_id`,
    );
  }
}

/** 删除子账号夹具全套行（设备信任/范围/账号/角色权限/角色），场景结束清理。 */
export async function deleteOmsSubAccountFixture(args: {
  accountId?: number;
  roleId?: number;
}): Promise<void> {
  if (args.accountId !== undefined) {
    await runSql(
      `DELETE FROM oms_trusted_device WHERE account_id=${args.accountId} RETURNING id`,
    );
    await runSql(
      `DELETE FROM oms_account_warehouses WHERE account_id=${args.accountId} RETURNING account_id`,
    );
    await runSql(`DELETE FROM oms_account WHERE id=${args.accountId} RETURNING id`);
  }
  if (args.roleId !== undefined) {
    await runSql(
      `DELETE FROM oms_role_menu_permissions WHERE role_id=${args.roleId} RETURNING role_id`,
    );
    await runSql(`DELETE FROM oms_role WHERE id=${args.roleId} RETURNING id`);
  }
}

/**
 * 操作日志留痕只读回读（TC-WP01-015）：platform_audit_log 现行无查询端点
 * （FEATURE-MAP B8 缺口登记），按 B4 只读回读先例以 DbTool SELECT 核对
 * 指定对象的动作序列；只读、不写、不改。
 */
export async function auditActionsFor(
  tenantId: number,
  targetType: string,
  targetId: number,
): Promise<string[]> {
  // 单列查询：DbTool 逐行输出即 action 值本身。
  return runSql(
    `SELECT action FROM platform_audit_log WHERE tenant_id=${tenantId} AND target_type=${sqlStr(targetType)} AND target_id=${sqlStr(String(targetId))} ORDER BY id`,
  );
}

// ---------------------------------------------------------------------------
// ---- WP-02 主数据（B9 批次）：自动产物只读回读 + 管理员设备信任夹具 ----
//
// ① TC-WP02-002 的建客户自动产物（API Key）现行无 REST 查询端点
// （CustomerService.listApiKeys 仅服务层，FEATURE-MAP B9 缺口登记）：
// 本层以 DbTool **只读**回读核对产物存在性与字段完整性。secret 为密钥
// 本体，只取长度与非空标志，绝不把原文带进断言/日志/报告。
// ② 隔离客户的 OMS 管理员账号在设备信任名单外，单步登录会停在
// VERIFICATION_REQUIRED 阶段（安全轮口径）；本层给该管理员账号补一行
// oms_trusted_device（设备 id 与种子一致，与 WP-01 子账号夹具同先例），
// 使其能经 lib/auth 的 loginOms 真实链路登录。夹具只补「信任」一行，
// 登录与全部断言走 REST，不构成账号管理的 REST 覆盖；场景结束即删
// （deleteTrustedDeviceFixture，见 wp02.steps 的 After 钩子）。
// ---------------------------------------------------------------------------

export interface CustomerApiKeySummary {
  appKey: string;
  secretLength: number;
  remarkPresent: boolean;
  createdBy: string;
  createdAtPresent: boolean;
}

/** 只读回读某客户的 API Key 产物行（secret 只回长度，见上方口径）。 */
export async function customerApiKeySummaries(
  tenantId: number,
  customerId: number,
): Promise<CustomerApiKeySummary[]> {
  const lines = await runSql(
    `SELECT app_key || '|' || length(app_secret) || '|' || (remark IS NOT NULL AND remark <> '') || '|' || created_by || '|' || (created_at IS NOT NULL) FROM md_customer_api_key WHERE tenant_id=${tenantId} AND customer_id=${customerId} ORDER BY id`,
  );
  return lines.filter(Boolean).map((line) => {
    const [appKey, secretLength, remarkPresent, createdBy, createdAtPresent] = line.split('|');
    return {
      appKey,
      secretLength: Number(secretLength),
      remarkPresent: remarkPresent === 'true',
      createdBy,
      createdAtPresent: createdAtPresent === 'true',
    };
  });
}

/**
 * 给某客户的 OMS 管理员账号（type='ADMIN'）补设备信任行，返回账号 id。
 * 已有同设备信任行时不重复插入（RETURNING 无行则回读既有账号 id）。
 */
export async function trustDeviceForAdminAccount(args: {
  tenantId: number;
  customerId: number;
  deviceId: string;
}): Promise<number> {
  const idLines = await runSql(
    `SELECT id FROM oms_account WHERE tenant_id=${args.tenantId} AND customer_id=${args.customerId} AND type='ADMIN' ORDER BY id LIMIT 1`,
  );
  const accountId = Number(idLines[0]);
  if (!accountId) {
    throw new Error(`客户 ${args.customerId} 无 OMS 管理员账号行，无法补设备信任夹具`);
  }
  await runSql(
    `INSERT INTO oms_trusted_device (tenant_id, created_at, updated_at, created_by, account_id, device_id)
     SELECT ${args.tenantId}, now(), now(), 'qa-automation-fixture', ${accountId}, ${sqlStr(args.deviceId)}
     WHERE NOT EXISTS (SELECT 1 FROM oms_trusted_device WHERE account_id=${accountId} AND device_id=${sqlStr(args.deviceId)})
     RETURNING id`,
  );
  return accountId;
}

/**
 * 给指定 OMS 账号 id 补设备信任行（B8/B9 补转，TC-WP01-008 设备信任腿）：
 * REST 建号的子账号不在种子设备信任名单内，而二次验证的验证码为随机码、
 * 只存哈希且明文绝不落日志（LoggingVerificationCodeSender 口径），黑盒
 * 无从取得验证码完成 verify——设备信任以夹具补行代偿，改密/登录/会话
 * 装配断言全走 REST。清理同 deleteTrustedDeviceFixture（按账号删夹具行）。
 */
export async function trustDeviceForAccountId(args: {
  tenantId: number;
  accountId: number;
  deviceId: string;
}): Promise<void> {
  await runSql(
    `INSERT INTO oms_trusted_device (tenant_id, created_at, updated_at, created_by, account_id, device_id)
     SELECT ${args.tenantId}, now(), now(), 'qa-automation-fixture', ${args.accountId}, ${sqlStr(args.deviceId)}
     WHERE NOT EXISTS (SELECT 1 FROM oms_trusted_device WHERE account_id=${args.accountId} AND device_id=${sqlStr(args.deviceId)})
     RETURNING id`,
  );
}

/** 删除设备信任夹具行（按账号），场景结束清理。 */
export async function deleteTrustedDeviceFixture(accountId: number): Promise<void> {
  await runSql(
    `DELETE FROM oms_trusted_device WHERE account_id=${accountId} AND created_by='qa-automation-fixture' RETURNING id`,
  );
}

/**
 * 直落「无源出库」脏账流水夹具（第 38 轮，TC-WP10-005 负值腿）：报表负值
 * 场景须以脏账造景——真实业务链有守卫拦截，不可能产生「流水指向的账本
 * 行不存在」的损坏数据，故按 backend/README §63 后端单测同法直落一条
 * DEDUCT_OUT 流水：inventory_id 指向不存在的账本行（无 FK 约束，直落
 * 可行），before 三维为 0、after = before + delta（负值）。报表服务口径
 * 为「不静默丢弃、按流水维度成行、质量回落 POSITIVE、期末为负触发
 * anomaly」——本夹具只负责造出这条脏流水，报表回读与 anomaly 断言全
 * 走真实 REST。这不是库存流水功能的接口覆盖（流水覆盖在 WP-03 卷）；
 * 场景结束以 deleteOrphanTxFixture 按 doc_no 删除清理。
 */
export async function insertOrphanTxFixture(args: {
  tenantId: number;
  customerId: number;
  warehouseId: number;
  productId: number;
  /** 指向不存在账本行的 inventory_id（调用方取一个大额未用 id）。 */
  orphanInventoryId: number;
  /** 出库量（正数，内部取负落 delta）。 */
  qty: number;
  docNo: string;
}): Promise<number> {
  const d = -Math.abs(args.qty);
  const lines = await runSql(
    `INSERT INTO inv_inventory_transaction ` +
      `(tenant_id, created_at, updated_at, created_by, inventory_id, customer_id, warehouse_id, product_id, ` +
      `type, doc_type, doc_no, delta_total, delta_available, delta_locked, ` +
      `before_total, before_available, before_locked, after_total, after_available, after_locked, ` +
      `operator, remark, occurred_at, warehouse_local_time) VALUES ` +
      `(${args.tenantId}, now(), now(), 'qa-automation-fixture', ${args.orphanInventoryId}, ${args.customerId}, ` +
      `${args.warehouseId}, ${args.productId}, 'DEDUCT_OUT', NULL, '${args.docNo}', ${d}, ${d}, 0, ` +
      `0, 0, 0, ${d}, ${d}, 0, 'qa-automation', '第38轮脏账夹具：无源出库流水（账本行不存在）', now(), now()) RETURNING id`,
  );
  const id = Number(lines[0]);
  if (!id) throw new Error(`脏账流水夹具直落失败：${lines.join('; ')}`);
  return id;
}

/** 删除 insertOrphanTxFixture 落下的脏账流水（按 doc_no 清理，幂等）。 */
export async function deleteOrphanTxFixture(docNo: string): Promise<void> {
  await runSql(
    `DELETE FROM inv_inventory_transaction WHERE doc_no = '${docNo}' AND created_by = 'qa-automation-fixture' RETURNING id`,
  );
}

// ---------------------------------------------------------------------------
// ---- 第 44 轮 OMS 出库多行建单：直造同品多行出库单夹具 ----
//
// 为什么需要这一层：提交截断的「按产品聚合」口径（backend/README §69）
// 只对**同单同产品多行**数据生效，而建单面已按定案口径拦截同单同 SKU
// 重复行——REST 路径造不出同品多行单（这正是后端单测
// MultiLineOutboundTest 以实体直造两行的原因：模拟存量/其他来源数据）。
// 本层据此直落一张 PENDING_SUBMIT 出库单 + 同品两行（requested =
// confirmed = 申请量、reviewed 0，与后端单测直造形状一致），单据其后
// 的提交 / 截断确认 / 再提交 / 详情回读 / 库存断言 **100% 走 REST**。
// 这不是建单接口的覆盖（建单覆盖在多行卷的 REST 场景与后端 8 例），
// 夹具只负责把聚合口径的触发数据摆到位；夹具单据落场景自建隔离仓 +
// 自有产品，提交后即为真实业务单据，不删除清理（零跨卷影响）。
// ---------------------------------------------------------------------------

/**
 * 直落同品多行出库单（单头 + 按入参顺序的同品行），返回订单 id。
 * 第 56 轮适配迁移第二十三支双标记列（source_type/execution_type/
 * settlement_mode NOT NULL 无默认值）：夹具按存量回填口径落
 * OMS_MANUAL/SELF_OPERATED_WAREHOUSE/PLATFORM_SETTLED（与迁移
 * 回填值一致），断言口径不变。
 */
export async function insertDirectOutboundOrderFixture(args: {
  tenantId: number;
  customerId: number;
  warehouseId: number;
  productId: number;
  sku: string;
  docNo: string;
  /** 两行以上的申请量（按行序）。 */
  lineQtys: number[];
}): Promise<number> {
  const lines = await runSql(
    `INSERT INTO out_outbound_order (tenant_id, created_at, updated_at, created_by, updated_by, doc_no, ` +
      `customer_id, warehouse_id, channel_code, channel_type, recipient_name, recipient_country, ` +
      `recipient_state, recipient_city, recipient_address, recipient_zip, currency, oms_status, ` +
      `wms_status, interception_status, reviewed, truncation_confirmed, ` +
      `source_type, execution_type, settlement_mode) VALUES ` +
      `(${args.tenantId}, now(), now(), 'qa-automation-fixture', 'qa-automation-fixture', '${args.docNo}', ` +
      `${args.customerId}, ${args.warehouseId}, 'USPS', 'WAREHOUSE_LABEL', 'Tom', 'US', ` +
      `'CA', 'Los Angeles', '1 Main St', '90210', 'USD', 'PENDING_SUBMIT', ` +
      `'NOT_SYNCED', 'NONE', false, false, ` +
      `'OMS_MANUAL', 'SELF_OPERATED_WAREHOUSE', 'PLATFORM_SETTLED') RETURNING id`,
  );
  const orderId = Number(lines[0]);
  if (!orderId) throw new Error(`直造出库单夹具失败：${lines.join('; ')}`);
  for (const qty of args.lineQtys) {
    await runSql(
      `INSERT INTO out_outbound_line (tenant_id, created_at, updated_at, created_by, updated_by, ` +
        `outbound_order_id, product_id, sku, requested_qty, confirmed_qty, reviewed_qty) VALUES ` +
        `(${args.tenantId}, now(), now(), 'qa-automation-fixture', 'qa-automation-fixture', ` +
        `${orderId}, ${args.productId}, '${args.sku}', ${qty}, ${qty}, 0) RETURNING id`,
    );
  }
  return orderId;
}

/**
 * ---- 第 47 轮 P0011 责任卷：在途入库单夹具 ----
 *
 * 为什么需要这一层：停用预览的「转交目标仓库维可达」判定读绑定客户
 * 在途单据所在仓（P0011 §五.4，按单据主队列端维）；本卷绑定客户为
 * 场景内新建的隔离客户，其 OMS 管理员账号无种子设备信任、黑盒登录
 * 只回 VERIFICATION_REQUIRED，OMS 建入库单不可达。本层据此直落一行
 * SUBMITTED 入库单（在途状态集内、仓 = 种子仓），只负责把「该客户
 * 有一张在途单据在某仓」这一触发条件摆到位；绑定/预览/转交/拦截
 * 断言 100% 走 REST。场景结束即 DELETE 清理、不留痕。
 */
export async function insertInFlightInboundFixture(args: {
  tenantId: number;
  customerId: number;
  warehouseId: number;
  docNo: string;
}): Promise<number> {
  const lines = await runSql(
    `INSERT INTO in_inbound_order (tenant_id, created_at, updated_at, created_by, updated_by, doc_no, ` +
      `customer_id, warehouse_id, arrival_type, status, has_abnormal) VALUES ` +
      `(${args.tenantId}, now(), now(), 'qa-automation-fixture', 'qa-automation-fixture', '${args.docNo}', ` +
      `${args.customerId}, ${args.warehouseId}, 'EXPRESS_PARCEL', 'SUBMITTED', false) RETURNING id`,
  );
  const id = Number(lines[0]);
  if (!id) throw new Error(`在途入库单夹具直落失败：${lines.join('; ')}`);
  return id;
}

/** 删除 insertInFlightInboundFixture 落下的夹具行（场景收尾清理，幂等）。 */
export async function deleteInFlightInboundFixture(id: number): Promise<void> {
  await runSql(`DELETE FROM in_inbound_order WHERE id = ${id} RETURNING id`);
}

/**
 * ---- 第 61 轮 A8 候选全量夹具 ----
 * 候选端点全量下发须以 >200 名员工实证不截断；经 REST 建 205 名
 * 启用员工会污染后续唯一可见收窄卷（逐人收窄存量员工），且建号
 * 哈希成本与断言对象无关。故同 backend §87 单测口径直落夹具行
 * （password_hash 占位、不可登录），断言 100% 走 REST 候选端点，
 * 场景内即 DELETE 清理（After 兜底同前缀删除，幂等）。
 * 首名 DISABLED、其余 ENABLED，供 status 收窄判别。
 */
export async function insertCandidateEmployeesFixture(args: {
  tenantId: number;
  accountPrefix: string;
  count: number;
}): Promise<void> {
  await runSql(
    `INSERT INTO platform_employee (tenant_id, created_at, updated_at, created_by, account, name, password_hash, status) ` +
      `SELECT ${args.tenantId}, now(), now(), 'qa-automation-fixture', ` +
      `'${args.accountPrefix}' || lpad(g::text, 3, '0'), 'R61候选员工' || g, 'x', ` +
      `CASE WHEN g = 0 THEN 'DISABLED' ELSE 'ENABLED' END ` +
      `FROM generate_series(0, ${args.count - 1}) AS g RETURNING id`,
  );
}

/** 删除 insertCandidateEmployeesFixture 落下的夹具行（按账号前缀，幂等）。 */
export async function deleteCandidateEmployeesFixture(accountPrefix: string): Promise<void> {
  await runSql(
    `DELETE FROM platform_employee WHERE account LIKE '${accountPrefix}%' RETURNING id`,
  );
}
