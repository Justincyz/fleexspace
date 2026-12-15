import { Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { employeeToken } from '../../../lib/auth';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 67 轮 · 六平台适配器 step 定义（D0017 B2 序列 2–7，
 * Shopify 已于第 64/66 轮核验）。口径：backend/README
 * §98 TikTok（shop id、custom token 不支持、信封载荷体
 * type/shop_id + Authorization 头）/ §99 eBay（卖家用户名、
 * 不支持、信封 metadata/notification + x-ebay-signature）/
 * §100 Amazon（sellingPartnerId、不支持、信封 Message 内
 * NotificationType/SellerId + SNS MessageId）/ §101 Walmart
 * （partnerId、卖家凭证 clientId:clientSecret 录入、信封
 * eventType/partnerId）/ §102 Temu（mallId、卖家 token
 * 录入、信封 eventType/mallId）/ §103 Shopline（店铺域名、
 * private token 录入、标准头 + HMAC 验签）。
 * 造景：QA 栈不注入六平台应用凭证——未配置明示拒绝
 * （PLATFORM_NOT_CONFIGURED，Walmart 为 Solution Provider
 * OAuth 未启动明示）、信封坏签名 fail-closed 401 + 异常
 * 落点（D-64-01 独立事务口径逐平台实证）、未授权手动
 * 触发守卫。真实联通成功路待凭证交付另包，不冒充已联通。
 * 主体 = REST 建具 OMP-11.7 权限员工（同第 64 轮先例）；
 * 店铺标识 RUN 后缀隔离，After 解绑至终态。
 */
const seed = loadSeedEnv();
const RUN = Date.now().toString(36).toLowerCase();
const EMP_PW = 'R67Emp!2345';

let seq = 0;
let platToken: string | undefined;
const createdConnIds: number[] = [];

interface PlatformSpec {
  code: string;
  /** 登记 shopCode 口径（§98–§103）；小写形态，登记时以大写输入验归一。 */
  shop: () => string;
  /** begin-authorization 未配置拒绝文案应含片段。 */
  notConfiguredHint: string;
  supportsCustomToken: boolean;
}

const PLATFORMS: PlatformSpec[] = [
  {
    code: 'tiktok_shop',
    shop: () => `r67shop${RUN}${++seq}`,
    notConfiguredHint: 'TikTok Shop 应用凭证未配置',
    supportsCustomToken: false,
  },
  {
    code: 'ebay',
    shop: () => `r67seller${RUN}${++seq}`,
    notConfiguredHint: 'eBay 应用凭证未配置',
    supportsCustomToken: false,
  },
  {
    code: 'amazon',
    shop: () => `r67sellerid${RUN}${++seq}`,
    notConfiguredHint: 'Amazon 应用凭证未配置',
    supportsCustomToken: false,
  },
  {
    code: 'walmart',
    shop: () => `r67partner${RUN}${++seq}`,
    notConfiguredHint: 'Solution Provider App Store OAuth 申请未启动',
    supportsCustomToken: true,
  },
  {
    code: 'temu',
    shop: () => `r67mall${RUN}${++seq}`,
    notConfiguredHint: 'Temu 应用凭证未配置',
    supportsCustomToken: true,
  },
  {
    code: 'shopline',
    shop: () => `r67${RUN}${++seq}.shopline-fake.example`,
    notConfiguredHint: 'Shopline 应用凭证未配置',
    supportsCustomToken: true,
  },
];

async function token(world: FleexWorld): Promise<string> {
  if (platToken) return platToken;
  seq += 1;
  const admin = await employeeToken();
  const roleRes = await world.client.request(
    'POST',
    '/api/omp/roles',
    { name: `R67平台角色-${RUN}-${seq}`, ompPermissions: ['OMP-11.7'], wmsPermissions: [] },
    admin,
  );
  mustOk(roleRes, '建 R67 平台角色');
  const account = `r67plat${RUN}${seq}`;
  const empRes = await world.client.request(
    'POST',
    '/api/omp/employees',
    { account, name: 'R67平台员工', password: EMP_PW, roleId: (roleRes.body.data as any).id },
    admin,
  );
  mustOk(empRes, '建 R67 平台员工');
  const login = await fetch(`${world.client.base}/api/omp/auth/login`, {
    method: 'POST',
    headers: { 'X-Tenant-Id': String(seed.TENANT_ID), 'Content-Type': 'application/json' },
    body: JSON.stringify({ account, password: EMP_PW }),
  });
  const body = (await login.json()) as any;
  assert.equal(login.status, 200, `R67 员工登录 HTTP ${login.status} ${JSON.stringify(body)}`);
  platToken = body.data.token as string;
  return platToken;
}

async function omp(world: FleexWorld, method: string, path: string, body?: unknown) {
  return world.client.request(method, path, body, await token(world));
}

async function createConn(
  world: FleexWorld,
  spec: PlatformSpec,
  shopInput?: string,
): Promise<any> {
  const res = await omp(world, 'POST', '/api/omp/integration/platform-connections', {
    customerId: seed.CUSTOMER_ID,
    platformCode: spec.code,
    shopCode: shopInput ?? spec.shop(),
    shopName: `R67 ${spec.code}`,
    warehouseIds: [seed.WAREHOUSE_ID],
    directRelease: false,
    defaultChannelCode: 'USPS',
  });
  mustOk(res, `登记 ${spec.code} 平台连接`);
  const view = res.body.data as any;
  createdConnIds.push(view.id);
  return view;
}

async function getConn(world: FleexWorld, id: number): Promise<any> {
  const res = await omp(world, 'GET', `/api/omp/integration/platform-connections/${id}`);
  mustOk(res, '平台连接详情');
  return res.body.data as any;
}

After(async function (this: FleexWorld) {
  if (!platToken) return;
  for (const id of createdConnIds.splice(0)) {
    await this.client
      .request('POST', `/api/omp/integration/platform-connections/${id}/disconnect`, undefined, platToken)
      .catch(() => undefined);
  }
});

// ------------------------------------------------------------ R67-01

Then(
  '六平台登记与未配置明示拒绝正确',
  async function (this: FleexWorld) {
    for (const spec of PLATFORMS) {
      const shop = spec.shop();
      // 登记：大写输入归一小写、待授权、OAuth 接入方式、无 secret、
      // backing 已建、令牌密文字段不回显。
      const created = await createConn(this, spec, shop.toUpperCase());
      assert.equal(created.platformCode, spec.code, JSON.stringify(created));
      assert.equal(created.shopCode, shop, `${spec.code} 店铺标识应归一小写`);
      assert.equal(created.status, 'PENDING_AUTHORIZATION', JSON.stringify(created));
      assert.equal(created.authMethod, 'OAUTH', JSON.stringify(created));
      assert.equal(created.hasWebhookSecret, false, JSON.stringify(created));
      assert.ok(created.integrationConnectionId > 0, `${spec.code} 应建 backing 连接`);
      assert.ok(
        !('accessTokenCipher' in created) && !('refreshTokenCipher' in created)
          && !('webhookSecretCipher' in created),
        `${spec.code} 连接视图不得回显令牌密文字段`,
      );
      const id = created.id as number;

      // 未配置应用凭证发起授权 → 400 PLATFORM_NOT_CONFIGURED 明示
      // （Walmart 为 OAuth 未启动明示并指引卖家凭证录入），
      // 且状态不残留 AUTHORIZING。
      const begin = await omp(
        this, 'POST', `/api/omp/integration/platform-connections/${id}/begin-authorization`);
      assert.equal(begin.status, 400,
        `${spec.code} 未配置发起授权 HTTP ${begin.status} ${JSON.stringify(begin.body)}`);
      assert.equal(begin.body.code, 'PLATFORM_NOT_CONFIGURED', JSON.stringify(begin.body));
      assert.ok(String(begin.body.message).includes(spec.notConfiguredHint),
        `${spec.code} 拒绝文案应明示未配置口径：${JSON.stringify(begin.body)}`);
      if (spec.code === 'walmart') {
        assert.ok(String(begin.body.message).includes('clientId:clientSecret'),
          'Walmart 拒绝文案应指引卖家凭证录入格式');
      }
      const afterBegin = await getConn(this, id);
      assert.equal(afterBegin.status, 'PENDING_AUTHORIZATION',
        `${spec.code} 未配置拒绝后状态不得残留 AUTHORIZING`);

      // OAuth 回调坏 state → 401 AUTH_FAILED 明示（state 哈希校验）。
      const cb = await fetch(
        `${this.client.base}/openapi/v1/platform-oauth/${spec.code}/callback` +
          `?code=r67-code&state=wrong-state&shop=${encodeURIComponent(shop)}`);
      const cbBody = (await cb.json().catch(() => ({}))) as any;
      assert.equal(cb.status, 401, `${spec.code} 坏 state 回调 HTTP ${cb.status}`);
      assert.equal(cbBody.code, 'AUTH_FAILED', JSON.stringify(cbBody));
      assert.ok(String(cbBody.message).includes('state'), JSON.stringify(cbBody));
    }

    // 未知平台（七平台收官后虚构码）明示未实现并带排期说明。
    const unknown = await omp(this, 'POST', '/api/omp/integration/platform-connections', {
      customerId: seed.CUSTOMER_ID,
      platformCode: 'unknown_platform',
      shopCode: `r67unknown${RUN}`,
      warehouseIds: [seed.WAREHOUSE_ID],
    });
    assert.equal(unknown.status, 400, `未知平台 HTTP ${unknown.status}`);
    assert.ok(String(unknown.body.message).includes('平台适配器未实现'),
      JSON.stringify(unknown.body));
    assert.ok(String(unknown.body.message).includes('Shopline'),
      '拒绝文案应带完整排期说明');
  },
);

// ------------------------------------------------------------ R67-02

Then(
  '六平台 custom token 支持矩阵正确',
  async function (this: FleexWorld) {
    for (const spec of PLATFORMS) {
      const conn = await createConn(this, spec);
      const id = conn.id as number;
      const path = `/api/omp/integration/platform-connections/${id}/connect-custom-token`;

      if (!spec.supportsCustomToken) {
        // 不支持平台录入 → 400 明示走 OAuth，状态不动。
        const res = await omp(this, 'POST', path, { accessToken: 'r67-bad-token' });
        assert.equal(res.status, 400,
          `${spec.code} 不支持 custom token HTTP ${res.status} ${JSON.stringify(res.body)}`);
        assert.ok(String(res.body.message).includes('不支持 custom app token 接入'),
          JSON.stringify(res.body));
        assert.ok(String(res.body.message).includes('OAuth'), JSON.stringify(res.body));
      } else if (spec.code === 'walmart') {
        // 卖家凭证格式错误（无冒号）→ 401 校验失败明示格式，
        // 不发请求、不落库（§101）。
        const res = await omp(this, 'POST', path, { accessToken: 'r67-no-colon' });
        assert.equal(res.status, 401,
          `walmart 格式错误凭证 HTTP ${res.status} ${JSON.stringify(res.body)}`);
        assert.equal(res.body.code, 'AUTH_FAILED', JSON.stringify(res.body));
        assert.ok(String(res.body.message).includes('clientId:clientSecret'),
          JSON.stringify(res.body));
        assert.ok(!String(res.body.message).includes('r67-no-colon'),
          '拒绝文案不得回显凭证原文');
      } else if (spec.code === 'temu') {
        // 应用凭证未配置 → 探活校验明示拒绝（未配置口径透传），不落库。
        const res = await omp(this, 'POST', path, { accessToken: 'r67-bad-token' });
        assert.equal(res.status, 401,
          `temu 坏 token HTTP ${res.status} ${JSON.stringify(res.body)}`);
        assert.equal(res.body.code, 'AUTH_FAILED', JSON.stringify(res.body));
        assert.ok(String(res.body.message).includes('校验失败'), JSON.stringify(res.body));
        assert.ok(String(res.body.message).includes('未配置'), JSON.stringify(res.body));
      } else {
        // shopline private token 回读店铺档案校验：登记域名不可达
        // → 401 校验失败明示，不落库（成功路待真实店铺另包）。
        const res = await omp(this, 'POST', path, { accessToken: 'r67-bad-token' });
        assert.equal(res.status, 401,
          `shopline 坏 token HTTP ${res.status} ${JSON.stringify(res.body)}`);
        assert.equal(res.body.code, 'AUTH_FAILED', JSON.stringify(res.body));
        assert.ok(String(res.body.message).includes('校验失败'), JSON.stringify(res.body));
        assert.ok(!String(res.body.message).includes('r67-bad-token'),
          '拒绝文案不得回显 token 原文');
      }

      // 拒绝后状态不动：仍待授权、OAuth 方式、无 secret、到期字段空。
      const after = await getConn(this, id);
      assert.equal(after.status, 'PENDING_AUTHORIZATION',
        `${spec.code} 录入拒绝后状态不得变更`);
      assert.equal(after.authMethod, 'OAUTH', JSON.stringify(after));
      assert.equal(after.hasWebhookSecret, false, JSON.stringify(after));
      assert.equal(after.tokenExpiresAt ?? null, null);
    }

    // 支持平台校验失败异常落点（walmart/temu/shopline 各一条，
    // 独立事务登记，同 D-64-01 口径）。
    const excRes = await omp(this, 'GET', '/api/omp/integration/exceptions?status=OPEN');
    mustOk(excRes, '接口异常列表');
    const reasons = (excRes.body.data as any[]).map((e) => String(e.reason ?? ''));
    for (const code of ['walmart', 'temu', 'shopline']) {
      assert.ok(
        reasons.some((r) => r.includes(`平台 custom app token 校验失败（${code}/`)),
        `${code} token 校验失败应在接口异常队列登记落点`,
      );
    }
  },
);

// ------------------------------------------------------------ R67-03

interface EnvelopeCase {
  spec: PlatformSpec;
  topic: string;
  headers: Record<string, string>;
  body: (shop: string) => string;
}

function envelopeCases(): EnvelopeCase[] {
  const byCode = (code: string) => PLATFORMS.find((p) => p.code === code)!;
  return [
    {
      spec: byCode('tiktok_shop'),
      topic: 'ORDER_STATUS_CHANGE',
      headers: { Authorization: 'bad-signature' },
      body: (shop) => JSON.stringify({ type: 'ORDER_STATUS_CHANGE', shop_id: shop }),
    },
    {
      spec: byCode('ebay'),
      topic: 'ORDER_CONFIRMATION',
      headers: { 'x-ebay-signature': 'bad-signature' },
      body: (shop) => JSON.stringify({
        metadata: { topic: 'ORDER_CONFIRMATION' },
        notification: { notificationId: `r67-ebay-${RUN}`, data: { username: shop } },
      }),
    },
    {
      spec: byCode('amazon'),
      topic: 'ORDER_CHANGE',
      headers: {},
      body: (shop) => JSON.stringify({
        Type: 'Notification',
        MessageId: `r67-amazon-${RUN}`,
        Message: JSON.stringify({ NotificationType: 'ORDER_CHANGE', SellerId: shop }),
      }),
    },
    {
      spec: byCode('walmart'),
      topic: 'PO_CREATED',
      headers: { 'x-platform-signature': 'bad-signature' },
      body: (shop) => JSON.stringify({
        eventType: 'PO_CREATED', partnerId: shop, eventId: `r67-walmart-${RUN}`,
      }),
    },
    {
      spec: byCode('temu'),
      topic: 'ORDER_CREATED',
      headers: { 'x-platform-signature': 'bad-signature' },
      body: (shop) => JSON.stringify({
        eventType: 'ORDER_CREATED', mallId: shop, eventId: `r67-temu-${RUN}`,
      }),
    },
    {
      spec: byCode('shopline'),
      topic: 'orders/create',
      headers: { 'x-platform-signature': 'bad-signature' },
      body: () => JSON.stringify({ id: 67001 }),
    },
  ];
}

Then(
  '六平台信封 webhook 坏签名落点正确',
  async function (this: FleexWorld) {
    for (const c of envelopeCases()) {
      const conn = await createConn(this, c.spec);
      const shop = conn.shopCode as string;
      const headers: Record<string, string> = {
        'Content-Type': 'application/json',
        ...c.headers,
      };
      if (c.spec.code === 'shopline') {
        // Shopline 无载荷信封：标准头组定位店铺/主题/事件。
        headers['x-platform-shop'] = shop;
        headers['x-platform-topic'] = c.topic;
        headers['x-platform-event-id'] = `r67-shopline-${RUN}`;
      }
      const resp = await fetch(
        `${this.client.base}/openapi/v1/platform-webhooks/${c.spec.code}`,
        { method: 'POST', headers, body: c.body(shop) },
      );
      const parsed = (await resp.json().catch(() => ({}))) as any;
      // 信封解析定位到登记店铺后验签 fail-closed → 401（未配置
      // 凭证/无连接 secret 一律不放行），不进池不静默吞。
      assert.equal(resp.status, 401,
        `${c.spec.code} 坏签名 webhook HTTP ${resp.status} ${JSON.stringify(parsed)}`);
      assert.equal(parsed.code, 'AUTH_FAILED', JSON.stringify(parsed));
      assert.ok(String(parsed.message).includes('签名'), JSON.stringify(parsed));
    }

    // 异常落点逐平台登记：reason 含平台码与信封主题，证明信封
    // 解析（店铺/主题）与独立事务登记（D-64-01）逐平台成立。
    const excRes = await omp(this, 'GET', '/api/omp/integration/exceptions?status=OPEN');
    mustOk(excRes, '接口异常列表');
    const reasons = (excRes.body.data as any[]).map((e) => String(e.reason ?? ''));
    for (const c of envelopeCases()) {
      assert.ok(
        reasons.some((r) => r.includes(
          `平台 webhook 验签失败（${c.spec.code}/${c.topic}）`)),
        `${c.spec.code} 坏签名应在接口异常队列登记落点（主题 ${c.topic}）`,
      );
    }

    // 未知店铺 webhook → 404 明示连接不存在（信封定位不到登记）。
    const ghost = await fetch(`${this.client.base}/openapi/v1/platform-webhooks/tiktok_shop`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: 'bad-signature' },
      body: JSON.stringify({ type: 'ORDER_STATUS_CHANGE', shop_id: `r67ghost${RUN}` }),
    });
    const ghostBody = (await ghost.json().catch(() => ({}))) as any;
    assert.equal(ghost.status, 404, `未知店铺 webhook HTTP ${ghost.status}`);
    assert.ok(String(ghostBody.message).includes('平台连接不存在'),
      JSON.stringify(ghostBody));
  },
);

// ------------------------------------------------------------ R67-04

Then(
  '六平台未授权手动触发守卫正确',
  async function (this: FleexWorld) {
    for (const spec of PLATFORMS) {
      const conn = await createConn(this, spec);
      const id = conn.id as number;
      const base = `/api/omp/integration/platform-connections/${id}`;

      // 未授权拉单 → FAILED 运行记录明示未授权，不假报成功。
      const pull = await omp(this, 'POST', `${base}/pull-orders`);
      mustOk(pull, `${spec.code} 手动拉单触发`);
      const pullRun = pull.body.data as any;
      assert.equal(pullRun.runType, 'ORDER_PULL');
      assert.equal(pullRun.status, 'FAILED', JSON.stringify(pullRun));
      assert.ok(String(pullRun.errorMessage).includes('未授权'), JSON.stringify(pullRun));

      // 库存未启用回写 → SKIPPED 明示开关未启用。
      const skipped = await omp(this, 'POST', `${base}/push-inventory`);
      mustOk(skipped, `${spec.code} 手动库存回写触发`);
      const skipRun = skipped.body.data as any;
      assert.equal(skipRun.runType, 'INVENTORY_PUSH');
      assert.equal(skipRun.status, 'SKIPPED', JSON.stringify(skipRun));
      assert.ok(String(skipRun.errorMessage).includes('未启用'), JSON.stringify(skipRun));

      // 同步记录两轮齐备，六计数为数值且 finishedAt 落值。
      const runsRes = await omp(this, 'GET', `${base}/sync-runs`);
      mustOk(runsRes, `${spec.code} 同步运行记录`);
      const runs = runsRes.body.data as any[];
      assert.ok(runs.length >= 2, `${spec.code} 同步记录应 ≥2 轮，实际 ${runs.length}`);
      for (const r of runs) {
        for (const k of ['fetched', 'accepted', 'duplicates', 'held', 'rejected', 'excluded']) {
          assert.equal(typeof r[k], 'number', `${spec.code} 运行 ${r.id} 六计数 ${k} 应为数值`);
        }
        assert.ok(r.finishedAt, `${spec.code} 运行 ${r.id} 应落 finishedAt`);
      }

      // 解绑清令牌 → DISABLED，到期字段清零；解绑后拉单仍 FAILED。
      const disc = await omp(this, 'POST', `${base}/disconnect`);
      mustOk(disc, `${spec.code} 解绑平台连接`);
      assert.equal((disc.body.data as any).status, 'DISABLED');
      assert.equal((disc.body.data as any).tokenExpiresAt ?? null, null);
      assert.equal((disc.body.data as any).refreshExpiresAt ?? null, null);
      const pullAfter = await omp(this, 'POST', `${base}/pull-orders`);
      mustOk(pullAfter, `${spec.code} 解绑后拉单触发`);
      assert.equal((pullAfter.body.data as any).status, 'FAILED');
    }
  },
);
