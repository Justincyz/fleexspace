import { When, Then, After } from '@cucumber/cucumber';
import assert from 'node:assert/strict';
import { loadSeedEnv } from '../../../lib/seed-env';
import { omsToken } from '../../../lib/auth';
import { trustDeviceForAccountId, deleteTrustedDeviceFixture } from '../../../lib/db';
import type { FleexWorld } from '../support/world';
import { mustOk } from './wp07.steps';

/**
 * 第 41 轮 · 公告模块全链转化 step 定义。
 * 依据：P0010 定案 / 规格 §10.4 / D0012 + 契约 OMP v1.0.22 /
 * OMS v1.0.22 + backend/README §67（后端 AnnouncementEndpointsTest
 * 4 例）+ frontend/README §45（真后端抽验 19 项），断言独立复写、
 * 不引用两 Owner 自报数字下结论。
 * 口径钉：状态机全腿原文（已发布编辑 409 / 废弃终态双拦 / 重复
 * 发布 409）、DELETE 集合与单条均 405（无删除面）、废弃后 OMP
 * 可回读；附件规格四拦原文（文件名空 / 扩展名 / 10MB / 10 个）；
 * 受众定界（ALL 全见、SPECIFIC 目标外不可见、草稿与废弃不可见、
 * 子账号同见）；OMS 回读恰六展示字段（最小披露）；弹窗确认按
 * 账号维度（主/子互不代偿）、幂等（confirmedAt 毫秒级不变）、
 * 不可见 ack 404 不泄露；严格模式守卫（account 错配 403、无令牌
 * 401；未知账号 ACCOUNT_NOT_FOUND 黑盒不可达，见 feature 头）。
 * 隔离：标题带 RUN 唯一后缀、断言按本场景 id/关键字圈定；公告
 * 无删除路径，After 钩子把本场景公告一律废弃至终态 + 删除子
 * 账号设备信任夹具行。
 */
const seed = loadSeedEnv();
const A = seed.OMS_ACCOUNT;
const B = seed.OMS_ACCOUNT2;
const CUST1 = seed.CUSTOMER_ID;
const CUST2 = seed.CUSTOMER2_ID;
const DEVICE = seed.OMS_DEVICE_ID || 'dev-automation-device';
const SUB_PW = 'R41Sub!2345';

const RUN = Date.now().toString(36).toUpperCase();

function titleOf(tag: string): string {
  return `R41公告-${RUN}-${tag}`;
}

/** 场景关键字 = 本轮标题公共前缀（OMP keyword 包含匹配圈定本场景集）。 */
const RUN_KEYWORD = `R41公告-${RUN}`;

function idOf(world: FleexWorld, tag: string): number {
  const id = world.r41AnnByTag[tag];
  assert.ok(id, `应先新建标签 ${tag} 公告`);
  return id;
}

async function createAnn(
  world: FleexWorld,
  tag: string,
  body: Record<string, unknown>,
): Promise<any> {
  const res = await world.client.createAnnouncement({ title: titleOf(tag), ...body });
  mustOk(res, `新建公告 ${tag}`);
  const view = res.body.data as any;
  world.r41AnnIds.push(view.id as number);
  world.r41AnnByTag[tag] = view.id as number;
  world.r41AnnId = view.id as number;
  world.r41AnnView = view;
  return view;
}

async function publishAnn(world: FleexWorld, tag: string): Promise<any> {
  const res = await world.client.publishAnnouncement(idOf(world, tag));
  mustOk(res, `发布公告 ${tag}`);
  world.r41AnnView = res.body.data as any;
  return world.r41AnnView;
}

async function omsList(world: FleexWorld, account: string, token?: string): Promise<any[]> {
  const res = await world.client.omsAnnouncements(account, token);
  mustOk(res, `OMS 公告区列表 ${account}`);
  return res.body.data as any[];
}

async function omsPending(world: FleexWorld, account: string, token?: string): Promise<any[]> {
  const res = await world.client.omsPopupPending(account, token);
  mustOk(res, `OMS 待确认集 ${account}`);
  return res.body.data as any[];
}

function containsId(rows: any[], id: number): boolean {
  return rows.some((r) => r.id === id);
}

/** 尝试类断言：状态码 + 错误码 + 文案（{id} 占位按尝试所涉公告替换）。 */
function assertAttempt(
  world: FleexWorld,
  status: number,
  code: string,
  expected: string,
  exact: boolean,
) {
  const res = world.r41Attempt;
  assert.ok(res, '应先执行尝试动作');
  assert.equal(res.status, status, `尝试应回 ${status}，实际 ${res.status} ${JSON.stringify(res.body)}`);
  assert.equal(res.body.code, code, `错误码应为 ${code}，实际 ${res.body.code}`);
  const want = expected.replace('{id}', String(world.r41AttemptAnnId ?? ''));
  const got = String(res.body.message ?? '');
  if (exact) assert.equal(got, want, '拒绝文案应逐字一致');
  else assert.ok(got.includes(want), `拒绝文案应含「${want}」，实际「${got}」`);
}

// ------------------------------------------------------------ 建单/发布/废弃

When('新建公告（全员、常驻、带一个附件）标签 {string}', async function (this: FleexWorld, tag: string) {
  await createAnn(this, tag, {
    contentHtml: '<p>R41 状态机全腿公告</p>',
    audience: 'ALL',
    permanent: true,
    attachments: [{ fileName: '截单表.xlsx', extension: 'xlsx', sizeBytes: 2048 }],
  });
});

When('新建公告（全员）标签 {string}', async function (this: FleexWorld, tag: string) {
  await createAnn(this, tag, { contentHtml: '<p>R41 公告</p>', audience: 'ALL' });
});

When(
  '新建并发布公告（全员）标签 {string}',
  async function (this: FleexWorld, tag: string) {
    await createAnn(this, tag, { contentHtml: '<p>R41 公告</p>', audience: 'ALL' });
    await publishAnn(this, tag);
  },
);

When(
  '新建并发布定向客户一公告标签 {string}',
  async function (this: FleexWorld, tag: string) {
    await createAnn(this, tag, {
      contentHtml: '<p>R41 定向客户一</p>',
      audience: 'SPECIFIC',
      targetCustomerIds: [CUST1],
    });
    await publishAnn(this, tag);
  },
);

When(
  '新建并发布定向客户二公告标签 {string}',
  async function (this: FleexWorld, tag: string) {
    await createAnn(this, tag, {
      contentHtml: '<p>R41 定向客户二</p>',
      audience: 'SPECIFIC',
      targetCustomerIds: [CUST2],
    });
    await publishAnn(this, tag);
  },
);

When('发布标签 {string} 公告', async function (this: FleexWorld, tag: string) {
  await publishAnn(this, tag);
});

When('废弃标签 {string} 公告', async function (this: FleexWorld, tag: string) {
  const res = await this.client.discardAnnouncement(idOf(this, tag));
  mustOk(res, `废弃公告 ${tag}`);
  this.r41AnnView = res.body.data as any;
});

When('编辑标签 {string} 公告的标题', async function (this: FleexWorld, tag: string) {
  const id = idOf(this, tag);
  this.r41EditedTitle = `${titleOf(tag)}（更新）`;
  const res = await this.client.updateAnnouncement(id, {
    title: this.r41EditedTitle,
    contentHtml: '<p>v2</p>',
    audience: 'ALL',
  });
  mustOk(res, '编辑草稿公告');
  this.r41AnnView = res.body.data as any;
});

// ------------------------------------------------------------ 尝试类动作

When('尝试编辑标签 {string} 公告', async function (this: FleexWorld, tag: string) {
  const id = idOf(this, tag);
  this.r41AttemptAnnId = id;
  this.r41Attempt = await this.client.updateAnnouncement(id, {
    title: '改标题尝试',
    contentHtml: '<p>x</p>',
    audience: 'ALL',
  });
});

When('尝试再次发布标签 {string} 公告', async function (this: FleexWorld, tag: string) {
  const id = idOf(this, tag);
  this.r41AttemptAnnId = id;
  this.r41Attempt = await this.client.publishAnnouncement(id);
});

When('尝试再次废弃标签 {string} 公告', async function (this: FleexWorld, tag: string) {
  const id = idOf(this, tag);
  this.r41AttemptAnnId = id;
  this.r41Attempt = await this.client.discardAnnouncement(id);
});

When(
  '尝试删除标签 {string} 公告与公告集合',
  async function (this: FleexWorld, tag: string) {
    const single = await this.client.deleteAnnouncementAttempt(idOf(this, tag));
    const coll = await this.client.deleteAnnouncementAttempt();
    this.r41DeleteStatuses = [single.status, coll.status];
  },
);

const CREATE_ATTEMPTS: Record<string, Record<string, unknown>> = {
  名称为空: { title: '', contentHtml: '<p>x</p>', audience: 'ALL' },
  正文为空: { title: 'R41校验', contentHtml: '', audience: 'ALL' },
  指定客户但目标集为空: {
    title: 'R41校验',
    contentHtml: '<p>x</p>',
    audience: 'SPECIFIC',
    targetCustomerIds: [],
  },
  目标客户不存在: {
    title: 'R41校验',
    contentHtml: '<p>x</p>',
    audience: 'SPECIFIC',
    targetCustomerIds: [999999],
  },
  附件扩展名在白名单外: {
    title: 'R41校验',
    contentHtml: '<p>x</p>',
    audience: 'ALL',
    attachments: [{ fileName: 'a.exe', extension: 'exe', sizeBytes: 10 }],
  },
  附件单个超过: {
    title: 'R41校验',
    contentHtml: '<p>x</p>',
    audience: 'ALL',
    attachments: [{ fileName: 'big.pdf', extension: 'pdf', sizeBytes: 10485761 }],
  },
  附件文件名为空: {
    title: 'R41校验',
    contentHtml: '<p>x</p>',
    audience: 'ALL',
    attachments: [{ fileName: '', extension: 'pdf', sizeBytes: 10 }],
  },
};

When('尝试新建公告：名称为空', async function (this: FleexWorld) {
  this.r41Attempt = await this.client.createAnnouncement(CREATE_ATTEMPTS['名称为空']);
});

When('尝试新建公告：正文为空', async function (this: FleexWorld) {
  this.r41Attempt = await this.client.createAnnouncement(CREATE_ATTEMPTS['正文为空']);
});

When('尝试新建公告：指定客户但目标集为空', async function (this: FleexWorld) {
  this.r41Attempt = await this.client.createAnnouncement(CREATE_ATTEMPTS['指定客户但目标集为空']);
});

When('尝试新建公告：目标客户不存在', async function (this: FleexWorld) {
  this.r41Attempt = await this.client.createAnnouncement(CREATE_ATTEMPTS['目标客户不存在']);
});

When('尝试新建公告：附件扩展名在白名单外', async function (this: FleexWorld) {
  this.r41Attempt = await this.client.createAnnouncement(CREATE_ATTEMPTS['附件扩展名在白名单外']);
});

When('尝试新建公告：附件单个超过 10MB', async function (this: FleexWorld) {
  this.r41Attempt = await this.client.createAnnouncement(CREATE_ATTEMPTS['附件单个超过']);
});

When('尝试新建公告：附件 11 个', async function (this: FleexWorld) {
  const attachments = Array.from({ length: 11 }, (_, i) => ({
    fileName: `f${i}.pdf`,
    extension: 'pdf',
    sizeBytes: 1,
  }));
  this.r41Attempt = await this.client.createAnnouncement({
    title: 'R41校验',
    contentHtml: '<p>x</p>',
    audience: 'ALL',
    attachments,
  });
});

When('尝试新建公告：附件文件名为空', async function (this: FleexWorld) {
  this.r41Attempt = await this.client.createAnnouncement(CREATE_ATTEMPTS['附件文件名为空']);
});

When('以倒置创建时间窗搜索公告', async function (this: FleexWorld) {
  this.r41Attempt = await this.client.listAnnouncements({
    createdFrom: '2027-01-02T00:00:00Z',
    createdTo: '2027-01-01T00:00:00Z',
  });
});

// ------------------------------------------------------------ 子账号夹具

let subSeq = 0;

When('为客户一新建子账号并登录', async function (this: FleexWorld) {
  // 角色名/账号名须逐次唯一：RUN 为模块加载时刻、同轮多场景共用，
  // 仅以 RUN 命名会同客户重名 409（本轮首跑实证，QA 侧夹具缺陷、
  // 非产品问题）——追加进程内序号区分每次建号。
  subSeq += 1;
  const roleRes = await this.client.omsCreateRole(A, {
    name: `R41子账号角色-${RUN}-${subSeq}`,
    menuPermissions: ['OMS-2.4'],
  });
  mustOk(roleRes, '建 OMS 角色（子账号用）');
  const roleId = (roleRes.body.data as any).id as number;
  const account = `r41sub${RUN.toLowerCase()}${subSeq}`;
  const accRes = await this.client.omsCreateAccount(A, {
    account,
    password: SUB_PW,
    omsRoleId: roleId,
    email: `${account}@example.com`,
  });
  mustOk(accRes, '建客户一子账号');
  this.r41SubAccount = account;
  this.r41SubAccountId = (accRes.body.data as any).id as number;
  // 设备信任夹具：REST 建号不在种子信任名单（见 feature 头登记）
  await trustDeviceForAccountId({
    tenantId: seed.TENANT_ID,
    accountId: this.r41SubAccountId,
    deviceId: DEVICE,
  });
  this.r41TrustedAccountIds.push(this.r41SubAccountId);
  const login = await this.client.omsLoginWithPassword(account, SUB_PW, DEVICE);
  mustOk(login, '子账号登录');
  const data = login.body.data as any;
  assert.equal(data?.stage, 'SUCCESS', `子账号登录应直达 SUCCESS，实际 ${JSON.stringify(data)}`);
  this.r41SubToken = data.token as string;
});

// ------------------------------------------------------------ 弹窗确认动作

When('客户一确认标签 {string} 公告', async function (this: FleexWorld, tag: string) {
  const id = idOf(this, tag);
  const res = await this.client.omsAckAnnouncement(A, id);
  mustOk(res, '客户一确认公告');
  this.r41AckFirst = res.body.data as any;
  this.r41AttemptAnnId = id;
});

When('客户一重复确认标签 {string} 公告', async function (this: FleexWorld, tag: string) {
  const id = idOf(this, tag);
  const res = await this.client.omsAckAnnouncement(A, id);
  mustOk(res, '客户一重复确认公告');
  this.r41AnnView = res.body.data as any;
});

When('客户一尝试确认标签 {string} 公告', async function (this: FleexWorld, tag: string) {
  const id = idOf(this, tag);
  this.r41AttemptAnnId = id;
  this.r41Attempt = await this.client.omsAckAnnouncement(A, id);
});

When('客户一尝试确认不存在的公告 {int}', async function (this: FleexWorld, id: number) {
  this.r41AttemptAnnId = id;
  this.r41Attempt = await this.client.omsAckAnnouncement(A, id);
});

// ------------------------------------------------------------ 状态机断言

Then('公告回读为草稿且字段集与建单一致', function (this: FleexWorld) {
  const v = this.r41AnnView;
  assert.ok(v, '应先新建公告');
  assert.equal(v.status, 'DRAFT', '新建应落草稿');
  assert.equal(v.pushSystem, 'OMS', '推送系统固定 OMS');
  assert.equal(v.audience, 'ALL');
  assert.equal(v.permanent, true, '常驻标记应落值');
  assert.equal(v.publishedAt ?? null, null, '草稿无发布时间');
  assert.equal(v.createdBy, 'omp-operator', '创建人落痕（REST 过渡口径）');
  assert.deepEqual(
    v.attachments,
    [{ fileName: '截单表.xlsx', extension: 'xlsx', sizeBytes: 2048 }],
    '附件元数据回读应与建单一致',
  );
});

Then('公告回读标题已更新且仍为草稿', function (this: FleexWorld) {
  assert.equal(this.r41AnnView?.title, this.r41EditedTitle, '草稿编辑后标题应更新');
  assert.equal(this.r41AnnView?.status, 'DRAFT', '编辑后仍为草稿');
});

Then('公告回读为已发布且发布时间落值不早于创建时间', function (this: FleexWorld) {
  const v = this.r41AnnView;
  assert.equal(v?.status, 'PUBLISHED', '发布后状态应为 PUBLISHED');
  assert.ok(v?.publishedAt, 'publishedAt 应落值（仅立即发布）');
  assert.ok(
    new Date(v.publishedAt).getTime() >= new Date(v.createdAt).getTime(),
    '发布时间不应早于创建时间',
  );
});

Then('公告回读为已废弃', function (this: FleexWorld) {
  assert.equal(this.r41AnnView?.status, 'DISCARDED', '废弃后状态应为 DISCARDED');
});

Then(
  '标签 {string} 公告详情仍可回读且为已废弃',
  async function (this: FleexWorld, tag: string) {
    const res = await this.client.getAnnouncement(idOf(this, tag));
    mustOk(res, '废弃后回读公告详情');
    assert.equal(
      (res.body.data as any).status,
      'DISCARDED',
      '废弃 ≠ 删除：记录保留、状态 DISCARDED 可查',
    );
  },
);

Then('删除尝试均回 405', function (this: FleexWorld) {
  assert.deepEqual(
    this.r41DeleteStatuses,
    [405, 405],
    `单条/集合 DELETE 应均回 405（无删除面），实际 ${JSON.stringify(this.r41DeleteStatuses)}`,
  );
});

// ------------------------------------------------------------ 尝试断言（通用）

Then(
  '公告尝试被以 {int} 与错误码 {string} 拒绝且文案为 {string}',
  function (this: FleexWorld, status: number, code: string, message: string) {
    assertAttempt(this, status, code, message, true);
  },
);

Then(
  '公告尝试被以 {int} 与错误码 {string} 拒绝且文案含 {string}',
  function (this: FleexWorld, status: number, code: string, message: string) {
    assertAttempt(this, status, code, message, false);
  },
);

Then(
  '公告尝试被以 {int} 与错误码 {string} 拒绝',
  function (this: FleexWorld, status: number, code: string) {
    const res = this.r41Attempt;
    assert.ok(res, '应先执行尝试动作');
    assert.equal(res.status, status, `尝试应回 ${status}，实际 ${res.status}`);
    assert.equal(res.body.code, code, `错误码应为 ${code}，实际 ${res.body.code}`);
  },
);

// ------------------------------------------------------------ OMP 列表筛选断言

Then(
  '以状态 {string} 加本场景关键字搜索恰含标签 {string} 公告且不含标签 {string} 公告',
  async function (this: FleexWorld, status: string, inTag: string, outTag: string) {
    const res = await this.client.listAnnouncements({ status, keyword: RUN_KEYWORD });
    mustOk(res, 'OMP 公告状态+关键字搜索');
    const rows = res.body.data as any[];
    assert.ok(containsId(rows, idOf(this, inTag)), `状态 ${status} 搜索应含标签 ${inTag}`);
    assert.ok(!containsId(rows, idOf(this, outTag)), `状态 ${status} 搜索不应含标签 ${outTag}`);
    for (const r of rows) assert.equal(r.status, status, '筛选行状态应全一致');
  },
);

Then('以本场景关键字搜索两条均在且创建时间倒序', async function (this: FleexWorld) {
  const res = await this.client.listAnnouncements({ keyword: RUN_KEYWORD });
  mustOk(res, 'OMP 公告关键字搜索');
  const rows = res.body.data as any[];
  const mine = rows.filter((r) => this.r41AnnIds.includes(r.id));
  assert.equal(mine.length, 2, `本场景关键字应恰命中本场景两条，实际 ${mine.length}`);
  const times = mine.map((r) => new Date(r.createdAt).getTime());
  assert.ok(times[0] >= times[1], '列表应创建时间倒序');
});

// ------------------------------------------------------------ 受众定界断言

Then(
  '客户一公告区含标签 {string} 与 {string} 公告且不含标签 {string} 公告',
  async function (this: FleexWorld, t1: string, t2: string, tOut: string) {
    const rows = await omsList(this, A);
    assert.ok(containsId(rows, idOf(this, t1)), `客户一应见标签 ${t1}`);
    assert.ok(containsId(rows, idOf(this, t2)), `客户一应见标签 ${t2}`);
    assert.ok(!containsId(rows, idOf(this, tOut)), `客户一不应见标签 ${tOut}（草稿不可见）`);
  },
);

Then(
  '客户二公告区含标签 {string} 公告且不含标签 {string} 公告',
  async function (this: FleexWorld, tIn: string, tOut: string) {
    const rows = await omsList(this, B);
    assert.ok(containsId(rows, idOf(this, tIn)), `客户二应见标签 ${tIn}`);
    assert.ok(!containsId(rows, idOf(this, tOut)), `客户二不应见标签 ${tOut}（定向外不可见）`);
  },
);

Then('客户一公告区每行恰六个展示字段且无运营字段', async function (this: FleexWorld) {
  const rows = await omsList(this, A);
  assert.ok(rows.length > 0, '客户一公告区应非空');
  const SIX = ['attachments', 'contentHtml', 'id', 'permanent', 'publishedAt', 'title'];
  const FORBIDDEN = ['createdBy', 'status', 'audience', 'targetCustomerIds', 'pushSystem', 'tenantId'];
  for (const row of rows) {
    assert.deepEqual(
      Object.keys(row).sort(),
      SIX,
      `OMS 回读应恰六展示字段，实际 ${JSON.stringify(Object.keys(row))}`,
    );
    for (const f of FORBIDDEN) assert.ok(!(f in row), `OMS 面不应出运营字段 ${f}`);
  }
});

Then(
  '子账号公告区含标签 {string} 与 {string} 公告',
  async function (this: FleexWorld, t1: string, t2: string) {
    assert.ok(this.r41SubAccount && this.r41SubToken, '应先建子账号并登录');
    const rows = await omsList(this, this.r41SubAccount!, this.r41SubToken);
    assert.ok(containsId(rows, idOf(this, t1)), `子账号应见标签 ${t1}（客户内全账号同见）`);
    assert.ok(containsId(rows, idOf(this, t2)), `子账号应见标签 ${t2}`);
  },
);

Then(
  '客户一公告区不再含标签 {string} 公告',
  async function (this: FleexWorld, tag: string) {
    const rows = await omsList(this, A);
    assert.ok(!containsId(rows, idOf(this, tag)), `废弃后客户一不应再见标签 ${tag}`);
  },
);

// ------------------------------------------------------------ 弹窗确认断言

Then(
  '客户一待确认集含标签 {string} 公告且不含标签 {string} 公告',
  async function (this: FleexWorld, tIn: string, tOut: string) {
    const rows = await omsPending(this, A);
    assert.ok(containsId(rows, idOf(this, tIn)), `客户一待确认集应含标签 ${tIn}`);
    assert.ok(!containsId(rows, idOf(this, tOut)), `客户一待确认集不应含标签 ${tOut}（定向外）`);
  },
);

Then('确认回读公告 id 一致且确认时刻落值', function (this: FleexWorld) {
  const ack = this.r41AckFirst;
  assert.ok(ack, '应先确认公告');
  assert.equal(ack.announcementId, this.r41AttemptAnnId, '确认回读公告 id 应一致');
  assert.equal(ack.account, A, '确认落痕账号应为主账号');
  assert.ok(ack.confirmedAt, 'confirmedAt 应落值');
});

Then(
  '客户一待确认集不再含标签 {string} 公告而公告区仍含',
  async function (this: FleexWorld, tag: string) {
    const id = idOf(this, tag);
    const pending = await omsPending(this, A);
    assert.ok(!containsId(pending, id), '确认后应退出待确认集');
    const list = await omsList(this, A);
    assert.ok(containsId(list, id), '确认后公告区仍在（常驻靠列表）');
  },
);

Then(
  '子账号待确认集仍含标签 {string} 公告',
  async function (this: FleexWorld, tag: string) {
    assert.ok(this.r41SubAccount && this.r41SubToken, '应先建子账号并登录');
    const rows = await omsPending(this, this.r41SubAccount!, this.r41SubToken);
    assert.ok(
      containsId(rows, idOf(this, tag)),
      '主账号确认不代偿子账号：子账号待确认集应仍含该公告',
    );
  },
);

Then(
  '客户二待确认集含标签 {string} 与 {string} 公告',
  async function (this: FleexWorld, t1: string, t2: string) {
    const rows = await omsPending(this, B);
    assert.ok(containsId(rows, idOf(this, t1)), `客户二待确认集应含标签 ${t1}（他人确认不代偿）`);
    assert.ok(containsId(rows, idOf(this, t2)), `客户二待确认集应含标签 ${t2}`);
  },
);

Then('确认时刻与首次毫秒级一致', function (this: FleexWorld) {
  const first = this.r41AckFirst?.confirmedAt as string;
  const again = (this.r41AnnView as any)?.confirmedAt as string;
  assert.ok(first && again, '两次确认回读应齐备');
  assert.equal(
    new Date(again).getTime(),
    new Date(first).getTime(),
    '重复确认幂等：confirmedAt 应保留首次时刻（毫秒级）',
  );
});

Then('以客户一令牌错配客户二账号访问公告区回 403', async function (this: FleexWorld) {
  const tokenA = await omsToken(A);
  const res = await this.client.omsAnnouncements(B, tokenA);
  assert.equal(res.status, 403, `令牌与 account 错配应回 403，实际 ${res.status}`);
  assert.equal(res.body.code, 'FORBIDDEN', `错误码应为 FORBIDDEN，实际 ${res.body.code}`);
});

Then('无令牌访问客户一公告区回 401', async function (this: FleexWorld) {
  const res = await this.client.omsAnnouncementsNoToken(A);
  assert.equal(res.status, 401, `无令牌应回 401，实际 ${res.status}`);
});

// ------------------------------------------------------------ 清理

After({ tags: '@announcements', timeout: 60_000 }, async function (this: FleexWorld) {
  // 公告无删除路径：本场景公告一律废弃至终态（OMS 不再可见、OMP
  // 留痕可查），避免已发布公告残留污染后续卷的客户面。
  for (const id of this.r41AnnIds) {
    try {
      const res = await this.client.getAnnouncement(id);
      if ((res.body.data as any)?.status !== 'DISCARDED') {
        await this.client.discardAnnouncement(id);
      }
    } catch {
      // 清理尽力而为：单条失败不掩盖场景断言结果
    }
  }
  for (const accountId of this.r41TrustedAccountIds) {
    try {
      await deleteTrustedDeviceFixture(accountId);
    } catch {
      // 同上
    }
  }
});
