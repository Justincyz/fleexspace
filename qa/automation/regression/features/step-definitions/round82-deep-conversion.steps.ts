import { Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import * as crypto from 'node:crypto';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import { inventoryRows, runSql } from '../../../lib/db';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 82 轮 · WP10 深转化 step 定义（TC-WP10-011/013/014/016；
 * 012 规则引擎无实现面登记缺口，见第 82 轮报告）。
 * 口径：规格 §11.1.3 ext_attrs / §11.1.4.1 同步窗口 /
 * §11.1.6.1 库存公式 / D0017 B1 打印模板锁藏。
 * 授权后状态黑盒不可达（无真实店铺凭证，同第 71/76 轮
 * DbTool 夹具先例）：置 AUTHORIZED + 开发占位密钥
 * （CredentialCipher.DEV_PLACEHOLDER_KEY_B64 公开常量，
 * QA 栈未注入 FLEEX_INTEGRATION_CREDENTIAL_KEY）加密的
 * 假令牌密文，使 accessToken 解密成功、公式/水位语义
 * 可判别；适配器对假店铺必然失败，断言只钉运行记录
 * 计数（excluded=临界不同步 / rejected=已尝试回写）、
 * 水位与状态呈现，不冒充真实联通。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toLowerCase();
const EMP_PW = 'R82Emp!2345';
const DEV_PLACEHOLDER_KEY_B64 = 'ZmxlZXhEZXZQbGFjZWhvbGRlcktleURvTm90VXNlMDA=';

let seq = 0;
let platToken: string | undefined;
const createdConnIds: number[] = [];

async function token(world: FleexWorld): Promise<string> {
  if (platToken) return platToken;
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await world.client.request(
    'POST',
    '/api/omp/roles',
    { name: `R82平台角色-${RUN}-${seq}`, ompPermissions: ['OMP-11.7'], wmsPermissions: [] },
    admin,
  );
  mustOk(roleRes, '建 R82 平台角色');
  const account = `r82plat${RUN}${seq}`;
  const empRes = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: 'R82平台员工', password: EMP_PW, roleId: (roleRes.body.data as any).id },
    admin,
  );
  mustOk(empRes, '建 R82 平台员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R82 员工登录 HTTP ${login.status} ${JSON.stringify(body)}`);
  platToken = body.data.token as string;
  return platToken;
}

async function omp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await token(world));
}

async function createConn(world: FleexWorld, platformCode: string, shopCode: string): Promise<any> {
  const res = await omp(world, 'POST', '/api/omp/integration/platform-connections', {
    customerId: seed.CUSTOMER_ID,
    platformCode,
    shopCode,
    shopName: `R82 ${platformCode}`,
    warehouseIds: [seed.WAREHOUSE_ID],
    directRelease: false,
    defaultChannelCode: 'USPS',
  });
  mustOk(res, `登记平台连接 ${platformCode}/${shopCode}`);
  const view = res.body.data as any;
  createdConnIds.push(view.id);
  return view;
}

async function getConn(world: FleexWorld, id: number): Promise<any> {
  const res = await omp(world, 'GET', `/api/omp/integration/platform-connections/${id}`);
  mustOk(res, '平台连接详情');
  return res.body.data as any;
}

/** 开发占位密钥 AES-256-GCM 加密假令牌（与 CredentialCipher 同形态 iv‖ct）。 */
function fakeTokenCipher(): string {
  const key = Buffer.from(DEV_PLACEHOLDER_KEY_B64, 'base64');
  const iv = crypto.randomBytes(12);
  const cipher = crypto.createCipheriv('aes-256-gcm', key, iv);
  const ct = Buffer.concat([
    cipher.update(`r82-fake-token-${RUN}`, 'utf8'),
    cipher.final(),
    cipher.getAuthTag(),
  ]);
  return Buffer.concat([iv, ct]).toString('base64');
}

/** DbTool 夹具置授权后状态（黑盒不可达登记，见文件头）。 */
async function authorizeFixture(id: number, authorizedAtIso?: string): Promise<void> {
  const wm = authorizedAtIso
    ? `, authorized_at='${authorizedAtIso}', order_watermark='${new Date(
        new Date(authorizedAtIso).getTime() - 5 * 24 * 3600 * 1000,
      ).toISOString()}'`
    : '';
  await runSql(
    `UPDATE int_platform_connection SET status='AUTHORIZED', auth_method='CUSTOM_TOKEN', ` +
      `access_token_cipher='${fakeTokenCipher()}'${wm} WHERE id=${id} RETURNING id`,
  );
}

After(async function (this: FleexWorld) {
  if (!platToken) return;
  for (const id of createdConnIds.splice(0)) {
    await this.client
      .request('POST', `/api/omp/integration/platform-connections/${id}/disconnect`, undefined, platToken)
      .catch(() => undefined);
  }
});

// ------------------------------------------------------------ R82-01 TC-WP10-011

Then(
  '七平台登记默认口径与 ext_attrs 承载正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    const platforms: Array<{ code: string; shop: string; ext: Record<string, string> }> = [
      {
        code: 'shopify',
        shop: `r82-${RUN}-shopify.myshopify.com`,
        ext: { shopDomain: `r82-${RUN}-shopify.myshopify.com`, inventorySync: 'off' },
      },
      {
        code: 'tiktok_shop',
        shop: `r82shop${RUN}`,
        ext: {
          site: 'US',
          syncOrderStatus: 'AWAITING_SHIPMENT',
          warehouseCodes: 'WH-A\nWH-B',
        },
      },
      {
        code: 'ebay',
        shop: `r82seller${RUN}`,
        ext: { authExpiresAt: '2027-06-30T00:00:00Z' },
      },
      {
        code: 'amazon',
        shop: `r82sellerid${RUN}`,
        ext: { region: 'NA', sellingPartnerId: `A${RUN.toUpperCase()}` },
      },
      {
        code: 'walmart',
        shop: `r82partner${RUN}`,
        ext: { authPath: 'SOLUTION_PROVIDER', partnerId: `P${RUN.toUpperCase()}` },
      },
      {
        code: 'temu',
        shop: `r82mall${RUN}`,
        ext: { site: 'US', syncOrderScope: 'ALL_ORDERS', mallId: `M${RUN.toUpperCase()}` },
      },
      {
        code: 'shopline',
        shop: `r82${RUN}.shopline-fake.example`,
        ext: { shopDomain: `r82${RUN}.shopline-fake.example` },
      },
    ];

    for (const p of platforms) {
      // 登记口径：待授权、库存同步默认关（Shopify 开关默认关同口径）、
      // 比例默认 100 / RATIO / 临界 0 / 兜底同步系统库存、授权到期
      // 字段在册未授权为空（eBay 列表授权到期列的数据面）、水位为空。
      const view = await createConn(this, p.code, p.shop);
      assert.equal(view.platformCode, p.code, JSON.stringify(view));
      assert.equal(view.status, 'PENDING_AUTHORIZATION', `${p.code} 登记应待授权`);
      assert.equal(view.inventorySyncEnabled, false, `${p.code} 库存同步默认关`);
      assert.equal(view.inventoryMode, 'RATIO', `${p.code} 同步方式默认固定比例`);
      assert.equal(view.syncRatioPercent, 100, `${p.code} 同步比例默认 100%`);
      assert.equal(view.fixedQty, 0, `${p.code} 固定值默认 0`);
      assert.equal(view.thresholdQty, 0, `${p.code} 临界阈值默认 0`);
      assert.equal(view.thresholdAction, 'SYNC_SYSTEM', `${p.code} 临界兜底默认同步系统库存`);
      assert.equal(view.tokenExpiresAt ?? null, null, `${p.code} 未授权授权到期为空`);
      assert.equal(view.authorizedAt ?? null, null, `${p.code} 未授权授权时间为空`);
      assert.equal(view.orderWatermark ?? null, null, `${p.code} 未授权水位为空`);
      assert.ok(!('accessTokenCipher' in view), `${p.code} 视图不得回显令牌密文`);

      // 来源维度在册（统一维度，新增平台只加行）：同码已存在回 409 亦可。
      const src = await this.client.createSourcePlatform({
        code: p.code,
        name: `R82 ${p.code}`,
        sourceType: 'PLATFORM',
        adapterId: p.code,
        authorizable: true,
      });
      assert.ok(
        src.status === 200 || src.status === 409,
        `来源 ${p.code} 登记 HTTP ${src.status} ${JSON.stringify(src.body)}`,
      );

      // 平台特有字段进 ext_attrs 承载往返（店铺主数据面）：建档回读
      // 逐键无损，含多行文本（TikTok 店铺仓库代码）与平台专属键。
      const storeRes = await this.client.createStore(seed.OMS_ACCOUNT, {
        customerId: seed.CUSTOMER_ID,
        sourceCode: p.code,
        shopCode: `R82-${p.code}-${RUN}`.toUpperCase(),
        name: `R82 ${p.code} 店铺`,
        siteRegion: p.ext.site ?? p.ext.region ?? null,
        extAttrs: p.ext,
        inventorySyncEnabled: false,
      });
      mustOk(storeRes, `建 ${p.code} 店铺`);
      const store = storeRes.body.data as any;
      assert.deepEqual(store.extAttrs, p.ext, `${p.code} ext_attrs 建档往返`);
      assert.equal(store.inventorySyncEnabled, false, `${p.code} 店铺库存同步默认关`);
      assert.equal(store.authStatus, 'UNAUTHORIZED', `${p.code} 店铺未授权`);

      const detail = await this.client.getStore(seed.OMS_ACCOUNT, seed.CUSTOMER_ID, store.id);
      mustOk(detail, `${p.code} 店铺详情`);
      assert.deepEqual((detail.body.data as any).extAttrs, p.ext, `${p.code} ext_attrs 详情往返`);
    }

    // 可扩展性：新增未知平台特有键不改表结构即可承载（更新整组替换）。
    const list = await this.client.listStores(seed.OMS_ACCOUNT, seed.CUSTOMER_ID);
    mustOk(list, '店铺列表');
    const rows = (list.body.data?.content ?? list.body.data ?? []) as any[];
    const amazonStore = rows.find((r) => r.shopCode === `R82-AMAZON-${RUN}`.toUpperCase());
    assert.ok(amazonStore, '店铺列表应含本轮 Amazon 店铺');
    const extended = {
      ...amazonStore.extAttrs,
      region: 'EU_AE_SA',
      brandNewPlatformKey: `v-${RUN}`,
    };
    const upd = await this.client.updateStore(seed.OMS_ACCOUNT, seed.CUSTOMER_ID, amazonStore.id, {
      extAttrs: extended,
    });
    mustOk(upd, '更新 ext_attrs 新增键');
    assert.deepEqual((upd.body.data as any).extAttrs, extended, '新增 ext 键应无损承载');
  },
);

// ------------------------------------------------------------ R82-02 TC-WP10-013

Then(
  '库存同步配置与公式边界判别正确',
  { timeout: 240000 },
  async function (this: FleexWorld) {
    const shop = `r82-${RUN}-sync.myshopify.com`;
    const conn = await createConn(this, 'shopify', shop);
    const id = conn.id as number;
    const base = `/api/omp/integration/platform-connections/${id}`;

    // 配对决定来源：SKU 映射（平台 SKU↔系统产品）+ 位置映射
    // （平台仓↔系统仓）先行，公式只对已配对项执行。
    mustOk(
      await omp(this, 'PUT', `${base}/sku-mappings`, {
        platformSku: 'DEV-SKU-001',
        platformProductId: 'r82-prod',
        platformVariantId: 'r82-var',
        platformInventoryItemId: 'r82-inv-item',
        productId: seed.PRODUCT_ID_SKU,
      }),
      'SKU 映射维护',
    );
    mustOk(
      await omp(this, 'PUT', `${base}/location-mappings`, {
        platformLocationId: 'gid://shopify/Location/R82',
        warehouseId: seed.WAREHOUSE_ID,
      }),
      '位置映射维护',
    );

    // 未启用：手动回写明示 SKIPPED，不假报已同步。
    const skipped = await omp(this, 'POST', `${base}/push-inventory`);
    mustOk(skipped, '未启用库存回写触发');
    assert.equal((skipped.body.data as any).status, 'SKIPPED', JSON.stringify(skipped.body.data));
    assert.ok(String((skipped.body.data as any).errorMessage).includes('未启用'));

    // 可售量造景：种子产品正品可用调至奇数 ≥21（真实库存调整面），
    // 比例 50% 时 floor 与四舍五入可判别（A=2k+1 → floor=k）。
    const rows = await inventoryRows(
      seed.TENANT_ID,
      seed.CUSTOMER_ID,
      seed.WAREHOUSE_ID,
      seed.PRODUCT_ID_SKU,
    );
    const row = rows.find((r) => r.quality !== 'DEFECTIVE' && r.available > 0) ?? rows[0];
    assert.ok(row, '种子产品应有库存账本行');
    let stock = await this.client.stockSummary(seed.CUSTOMER_ID, seed.PRODUCT_ID_SKU);
    mustOk(stock, '库存汇总');
    let available = (stock.body.data as any).positiveAvailable as number;
    const targetAvailable = Math.max(21, available % 2 === 1 ? available : available + 1);
    if (targetAvailable !== available) {
      mustOk(
        await this.client.adjustInventory(
          row.id,
          targetAvailable - available,
          `R82-ADJ-${RUN}`,
        ),
        '库存调整至奇数可售',
      );
      stock = await this.client.stockSummary(seed.CUSTOMER_ID, seed.PRODUCT_ID_SKU);
      mustOk(stock, '库存汇总复读');
      available = (stock.body.data as any).positiveAvailable as number;
    }
    assert.equal(available % 2, 1, `可售量应为奇数以判别向下取整，实际 ${available}`);
    const scaled = Math.floor((available * 50) / 100);

    await authorizeFixture(id);

    async function pushWith(
      world: FleexWorld,
      settings: Record<string, unknown>,
    ): Promise<any> {
      const saved = await omp(world, 'PUT', `${base}/sync-settings`, {
        inventorySyncEnabled: true,
        ...settings,
      });
      mustOk(saved, `同步设置 ${JSON.stringify(settings)}`);
      const push = await omp(world, 'POST', `${base}/push-inventory`);
      mustOk(push, '库存回写触发');
      return push.body.data as any;
    }

    // 临界兜底「不同步」：scaled == 阈值即触发（≤ 口径）→ excluded，
    // 不尝试回写。此腿同时钉 floor：若按四舍五入 scaled+1 > 阈值
    // 将尝试回写（rejected），与 excluded 可判别。
    let run = await pushWith(this, {
      inventoryMode: 'RATIO',
      syncRatioPercent: 50,
      thresholdQty: scaled,
      thresholdAction: 'SKIP',
      fixedQty: 7,
    });
    assert.equal(run.fetched, 1, JSON.stringify(run));
    assert.equal(run.excluded, 1, `临界不同步应 excluded：${JSON.stringify(run)}`);
    assert.equal(run.rejected, 0, '临界不同步不得尝试回写');
    assert.equal(run.accepted, 0);

    // 阈值降 1（scaled > 阈值不触发兜底）：按比例量尝试回写，
    // 假店铺必然失败 → rejected + 异常落点（结果回看面）。
    run = await pushWith(this, {
      inventoryMode: 'RATIO',
      syncRatioPercent: 50,
      thresholdQty: scaled - 1,
      thresholdAction: 'SKIP',
      fixedQty: 7,
    });
    assert.equal(run.excluded, 0, JSON.stringify(run));
    assert.equal(run.rejected, 1, `比例量应尝试回写并失败落点：${JSON.stringify(run)}`);
    assert.equal(run.status, 'PARTIAL', JSON.stringify(run));

    // 临界兜底「同步系统库存」：scaled ≤ 阈值仍尝试回写（推未乘
    // 比例的可售量），不 excluded。
    run = await pushWith(this, {
      inventoryMode: 'RATIO',
      syncRatioPercent: 50,
      thresholdQty: scaled,
      thresholdAction: 'SYNC_SYSTEM',
      fixedQty: 7,
    });
    assert.equal(run.excluded, 0, JSON.stringify(run));
    assert.equal(run.rejected, 1, `同步系统库存兜底应尝试回写：${JSON.stringify(run)}`);

    // 临界兜底「同步固定值」：同上尝试回写固定值。
    run = await pushWith(this, {
      inventoryMode: 'RATIO',
      syncRatioPercent: 50,
      thresholdQty: scaled,
      thresholdAction: 'SYNC_FIXED',
      fixedQty: 7,
    });
    assert.equal(run.excluded, 0, JSON.stringify(run));
    assert.equal(run.rejected, 1, `同步固定值兜底应尝试回写：${JSON.stringify(run)}`);

    // 固定值模式：不随实际库存、临界兜底不适用（规格 §11.1.6.1
    // 仅固定比例模式）——阈值拉满 + SKIP 仍尝试回写固定值。
    run = await pushWith(this, {
      inventoryMode: 'FIXED',
      syncRatioPercent: 50,
      thresholdQty: 999999,
      thresholdAction: 'SKIP',
      fixedQty: 7,
    });
    assert.equal(run.excluded, 0, JSON.stringify(run));
    assert.equal(run.rejected, 1, `固定值模式应尝试回写：${JSON.stringify(run)}`);

    // 结果回看：同步记录逐轮在册、最近同步时间落值、异常队列有
    // 库存回写失败落点（在线商品三列回看的运行记录数据面）。
    const runsRes = await omp(this, 'GET', `${base}/sync-runs`);
    mustOk(runsRes, '同步运行记录');
    const runs = (runsRes.body.data as any[]).filter((r) => r.runType === 'INVENTORY_PUSH');
    assert.ok(runs.length >= 6, `库存回写记录应 ≥6 轮，实际 ${runs.length}`);
    const view = await getConn(this, id);
    assert.ok(view.lastInventorySyncAt, '最近库存同步时间应落值');
    const excRes = await omp(this, 'GET', '/api/omp/integration/exceptions?status=OPEN');
    mustOk(excRes, '接口异常列表');
    assert.ok(
      (excRes.body.data as any[]).some((e) => String(e.reason ?? '').includes('库存回写失败')),
      '库存回写失败应在接口异常队列登记落点',
    );
  },
);

// ------------------------------------------------------------ R82-03 TC-WP10-014

Then(
  '同步窗口水位与状态映射呈现正确',
  { timeout: 180000 },
  async function (this: FleexWorld) {
    const shop = `r82-${RUN}-window.myshopify.com`;
    const conn = await createConn(this, 'shopify', shop);
    const id = conn.id as number;
    const base = `/api/omp/integration/platform-connections/${id}`;

    // 授权前：水位/授权时间为空，状态待授权（首次窗口未起算）。
    assert.equal(conn.status, 'PENDING_AUTHORIZATION');
    assert.equal(conn.orderWatermark ?? null, null);
    assert.equal(conn.authorizedAt ?? null, null);

    // 授权后状态夹具（真实授权回调/custom token 校验成功路无
    // 真实凭证不可达，登记见报告）：授权时刻 T、水位 T−5 天
    // （规格 §11.1.4.1 授权当天同步 5 天内），详情原样呈现且
    // 差值恰 5 天。
    const authorizedAt = new Date();
    authorizedAt.setMilliseconds(0);
    await authorizeFixture(id, authorizedAt.toISOString());
    const view = await getConn(this, id);
    assert.equal(view.status, 'AUTHORIZED', JSON.stringify(view));
    const authMs = new Date(view.authorizedAt).getTime();
    const wmMs = new Date(view.orderWatermark).getTime();
    assert.equal(authMs, authorizedAt.getTime(), '授权时间呈现应与落值一致');
    assert.equal(authMs - wmMs, 5 * 24 * 3600 * 1000, '首次水位应为授权减 5 天');

    // 拉单失败（假店铺）：运行记录 FAILED、watermarkFrom = 首次
    // 水位、watermarkTo 不落、水位不推进（失败整轮不推进，
    // 重拉同窗）；连接状态不因拉单失败被改写。
    for (let i = 0; i < 2; i++) {
      const pull = await omp(this, 'POST', `${base}/pull-orders`);
      mustOk(pull, '手动拉单触发');
      const run = pull.body.data as any;
      assert.equal(run.runType, 'ORDER_PULL');
      assert.equal(run.status, 'FAILED', JSON.stringify(run));
      assert.equal(
        new Date(run.watermarkFrom).getTime(),
        wmMs,
        `第 ${i + 1} 轮拉单应自首次水位起拉`,
      );
      assert.equal(run.watermarkTo ?? null, null, '失败轮不得落 watermarkTo');
      assert.ok(run.errorMessage, '失败轮应明示错误');
      const after = await getConn(this, id);
      assert.equal(
        new Date(after.orderWatermark).getTime(),
        wmMs,
        '拉单失败水位不得推进',
      );
      assert.equal(after.status, 'AUTHORIZED', '拉单失败不得改写授权状态');
    }

    // 状态映射呈现：同步记录列表状态/类型原样在册（全部/异常
    // 页签的数据面）；连接列表同状态呈现一致。
    const runsRes = await omp(this, 'GET', `${base}/sync-runs`);
    mustOk(runsRes, '同步运行记录');
    const pullRuns = (runsRes.body.data as any[]).filter((r) => r.runType === 'ORDER_PULL');
    assert.equal(pullRuns.length, 2, JSON.stringify(pullRuns));
    for (const r of pullRuns) {
      assert.equal(r.status, 'FAILED');
      assert.ok(r.finishedAt, '运行记录应落 finishedAt');
    }
    const listRes = await omp(this, 'GET', '/api/omp/integration/platform-connections');
    mustOk(listRes, '平台连接列表');
    const inList = (listRes.body.data as any[]).find((c) => c.id === id);
    assert.ok(inList, '连接列表应含本连接');
    assert.equal(inList.status, view.status, '列表与详情状态呈现一致');
    assert.equal(
      new Date(inList.orderWatermark).getTime(),
      wmMs,
      '列表与详情水位呈现一致',
    );
  },
);

// ------------------------------------------------------------ R82-04 TC-WP10-016

Then(
  '打印模板权限节点保留正确',
  { timeout: 120000 },
  async function (this: FleexWorld) {
    // B1 口径数据面：权限节点 OMP-7.9 保留——可授予角色、
    // 员工 /me 权限集含该节点、菜单目录下发含打印模板节点
    // （code/path/permissionCode 在册）；页面菜单不展示 +
    // 直达明示未开放归 E2E omp-round82。
    const admin = await employeeToken();
    seq += 1;
    const roleRes = await this.client.request(
      'POST',
      '/api/omp/roles',
      { name: `R82打印角色-${RUN}-${seq}`, ompPermissions: ['OMP-7.9'], wmsPermissions: [] },
      admin,
    );
    mustOk(roleRes, '建持 OMP-7.9 角色');
    const account = `r82print${RUN}${seq}`;
    const empRes = await this.client.request(
      'POST',
      '/api/omp/employees',
      { account, name: 'R82打印员工', password: EMP_PW, roleId: (roleRes.body.data as any).id },
      admin,
    );
    mustOk(empRes, '建 R82 打印员工');
    const login = await fetch(`${this.client.base}/api/omp/auth/login`, {
      method: 'POST',
      headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
      body: JSON.stringify({ account, password: EMP_PW }),
    });
    const loginBody = (await login.json()) as any;
    assert.equal(login.status, 200, `R82 打印员工登录 HTTP ${login.status}`);
    const tok = loginBody.data.token as string;

    const me = await this.client.request('GET', '/api/omp/auth/me', undefined, tok);
    mustOk(me, '员工 /me');
    assert.ok(
      JSON.stringify(me.body.data).includes('OMP-7.9'),
      `/me 权限集应含 OMP-7.9：${JSON.stringify(me.body.data).slice(0, 400)}`,
    );

    const menus = await this.client.request('GET', '/api/omp/auth/menus', undefined, tok);
    mustOk(menus, '员工菜单目录');
    const flat = JSON.stringify(menus.body.data);
    assert.ok(flat.includes('omp.system.print-templates'), '菜单目录应保留打印模板节点 code');
    assert.ok(flat.includes('/system/print-templates'), '菜单目录应保留打印模板路径');
    assert.ok(flat.includes('OMP-7.9'), '菜单目录节点应绑权限 OMP-7.9');
  },
);
