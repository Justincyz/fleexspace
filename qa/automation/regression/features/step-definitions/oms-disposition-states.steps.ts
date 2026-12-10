import { When, Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 40 轮 · OMS 处置状态配置只读面转化 step 定义。
 * 依据：backend/README §61 + 契约 OMS v1.0.17（后端 3 例为底本）。
 * 断言口径与后端单测同源：① 两端全表代码序一致（同一服务出口：
 * sortOrder 升序、同序 id 升序）；② OMS 每行恰六字段（code/name/
 * scope/actionType/enabled/sortOrder）且与 WMS 同 code 行逐项相等；
 * ③ 运营侧五字段不出 OMS 面，对照钉 = 本场景自定义态在 WMS 面
 * billingAction 非空（非两面皆空）；④ scope 筛选两端同口径；
 * ⑤ 停用态 OMS 仍回读、enabled=false、名称与新建时一致（名称解析
 * 不断链）；⑥ 集合写 405 / 单条路径无映射 404 / 无令牌 401。
 * 相对口径：租户内他卷自定义态共存，条数只作两端互比、不钉绝对值。
 * 清理：状态不可删除，After 钩子停用本场景全部自定义态。
 */
const seed = loadSeedEnv();
const A = seed.OMS_ACCOUNT;

const RUN = Date.now().toString(36).toUpperCase();
let seq = 0;

function nextCode(kind: 'EXC' | 'RTN'): string {
  seq += 1;
  return `R40${kind}${RUN}${seq}`;
}

/** 自定义态名称由代码确定性派生（停用断链断言按同一规则复算，无需另存）。 */
function nameOf(code: string): string {
  return `R40观察-${code}`;
}

async function createState(
  world: FleexWorld,
  kind: 'EXC' | 'RTN',
): Promise<{ code: string; id: number }> {
  const code = nextCode(kind);
  const body =
    kind === 'EXC'
      ? {
          code,
          name: nameOf(code),
          actionType: 'RESTORE',
          targetPart: 'DEFECTIVE',
          scope: 'EXCEPTION_PARCEL',
          billingAction: 'R40_HOLD_QTY',
          destinationRequired: true,
          sortOrder: 840,
        }
      : {
          code,
          name: nameOf(code),
          actionType: 'RETURN_TO_MERCHANT',
          targetPart: 'DEFECTIVE',
          scope: 'RETURN_LINE',
          billingAction: 'R40_REPAIR_QTY',
          destinationRequired: true,
          sortOrder: 841,
        };
  const res = await world.client.createDispositionState(body);
  mustOk(res, `新建自定义处置状态 ${code}`);
  const id = (res.body.data as any).id as number;
  world.r40DspCodes.push(code);
  world.r40DspIds[code] = id;
  return { code, id };
}

async function wmsList(world: FleexWorld, scope?: string): Promise<any[]> {
  const res = await world.client.listDispositionStates(scope);
  mustOk(res, 'WMS 处置状态列表');
  return res.body.data as any[];
}

async function omsList(world: FleexWorld, scope?: string): Promise<any[]> {
  const res = await world.client.omsDispositionStates(A, scope);
  mustOk(res, 'OMS 处置状态列表');
  return res.body.data as any[];
}

// ------------------------------------------------------------ 造态

When('经 WMS 面新建两面自定义处置状态（带本轮唯一后缀）', async function (this: FleexWorld) {
  await createState(this, 'EXC');
  await createState(this, 'RTN');
});

When('经 WMS 面新建异常件面自定义处置状态（带本轮唯一后缀）', async function (this: FleexWorld) {
  await createState(this, 'EXC');
});

When('经 WMS 面停用本场景异常件面自定义处置状态', async function (this: FleexWorld) {
  const code = this.r40DspCodes[this.r40DspCodes.length - 1];
  assert.ok(code, '应先新建自定义处置状态');
  mustOk(
    await this.client.updateDispositionState(this.r40DspIds[code], { enabled: false }),
    '停用自定义处置状态',
  );
});

// ------------------------------------------------------------ 同源与最小披露

Then('OMS 处置状态列表与 WMS 列表代码序一致', async function (this: FleexWorld) {
  const wms = await wmsList(this);
  const oms = await omsList(this);
  assert.ok(wms.length >= 7, `WMS 列表应至少含懒种子 7 态，实际 ${wms.length}`);
  assert.deepEqual(
    oms.map((n) => n.code),
    wms.map((n) => n.code),
    '两端代码序应一致（同一服务出口）',
  );
});

Then('OMS 处置状态每行恰六字段且与 WMS 同源逐项一致', async function (this: FleexWorld) {
  const wms = await wmsList(this);
  const oms = await omsList(this);
  const wmsByCode = new Map(wms.map((n) => [n.code as string, n]));
  const SIX = ['actionType', 'code', 'enabled', 'name', 'scope', 'sortOrder'];
  for (const node of oms) {
    assert.deepEqual(
      Object.keys(node).sort(),
      SIX,
      `${node.code} OMS 回读应恰六字段，实际 ${JSON.stringify(Object.keys(node))}`,
    );
    const w = wmsByCode.get(node.code);
    assert.ok(w, `OMS 回读 code 应在 WMS 面存在：${node.code}`);
    for (const f of ['name', 'scope', 'actionType', 'enabled', 'sortOrder'] as const) {
      assert.equal(node[f], w[f], `${node.code} ${f} 两端应同源一致`);
    }
  }
});

Then(
  'OMS 处置状态回读不含运营侧五字段且 WMS 对照态计费标识非空',
  async function (this: FleexWorld) {
    const oms = await omsList(this);
    const FORBIDDEN = ['billingAction', 'destinationRequired', 'builtIn', 'targetPart', 'tenantId'];
    for (const node of oms) {
      for (const f of FORBIDDEN) {
        assert.ok(!(f in node), `${node.code} 不应出 OMS 面字段 ${f}`);
      }
    }
    // 对照钉：本场景异常件面自定义态在 WMS 面 billingAction 非空（最小披露非两面皆空）
    const excCode = this.r40DspCodes.find((c) => c.includes('EXC'));
    assert.ok(excCode, '应先新建异常件面自定义态');
    const wms = await wmsList(this);
    const w = wms.find((n) => n.code === excCode);
    assert.equal(w?.billingAction, 'R40_HOLD_QTY', 'WMS 对照态计费标识应非空且为建单值');
  },
);

Then(
  'OMS 按面别 {string} 筛选与 WMS 同口径且含本场景该面自定义态',
  async function (this: FleexWorld, scope: string) {
    const oms = await omsList(this, scope);
    const wms = await wmsList(this, scope);
    assert.deepEqual(
      oms.map((n) => n.code),
      wms.map((n) => n.code),
      `scope=${scope} 两端代码序应一致`,
    );
    for (const node of oms) assert.equal(node.scope, scope, '筛选行 scope 应全一致');
    const mine = (await wmsList(this)).find(
      (n) => this.r40DspCodes.includes(n.code) && n.scope === scope,
    );
    assert.ok(mine, `本场景应在 ${scope} 面有自定义态`);
    assert.ok(
      oms.some((n) => n.code === mine.code),
      `OMS ${scope} 筛选应含本场景自定义态 ${mine.code}`,
    );
  },
);

// ------------------------------------------------------------ 停用不断链

Then(
  'OMS 处置状态列表仍含该态且 enabled 为假、名称与新建时一致',
  async function (this: FleexWorld) {
    const code = this.r40DspCodes[this.r40DspCodes.length - 1];
    assert.ok(code, '应先新建自定义处置状态');
    const oms = await omsList(this, 'EXCEPTION_PARCEL');
    const node = oms.find((n) => n.code === code);
    assert.ok(node, `停用态 ${code} 仍应在 OMS 回读面（名称解析不断链）`);
    assert.equal(node.enabled, false, '停用态 enabled 应为 false');
    assert.equal(node.name, nameOf(code), '停用态名称应与新建时一致');
  },
);

// ------------------------------------------------------------ 只读面与鉴权

Then('OMS 处置面集合写方法全数回 405', async function (this: FleexWorld) {
  for (const method of ['POST', 'PUT', 'DELETE'] as const) {
    const res = await this.client.omsDispositionStatesWrite(A, method);
    assert.equal(res.status, 405, `集合 ${method} 应回 405，实际 ${res.status}`);
  }
});

Then('OMS 处置面单条路径全数回 404', async function (this: FleexWorld) {
  for (const method of ['GET', 'PUT', 'DELETE'] as const) {
    const res = await this.client.omsDispositionStatesWrite(A, method, 1);
    assert.equal(res.status, 404, `单条 ${method} 应回 404（无映射），实际 ${res.status}`);
  }
});

Then('无令牌访问 OMS 处置面回 401', async function (this: FleexWorld) {
  const res = await this.client.omsDispositionStatesNoToken();
  assert.equal(res.status, 401, `无令牌应回 401，实际 ${res.status}`);
});

// ------------------------------------------------------------ 清理

After({ tags: '@oms-disposition-states', timeout: 60_000 }, async function (this: FleexWorld) {
  // 处置状态无删除路径：停用本场景自定义态即为清理口径。
  for (const code of this.r40DspCodes) {
    try {
      await this.client.updateDispositionState(this.r40DspIds[code], { enabled: false });
    } catch {
      // 清理尽力而为：单条失败不掩盖场景断言结果
    }
  }
});
