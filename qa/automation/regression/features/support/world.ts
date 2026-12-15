import { World, IWorldOptions, setWorldConstructor } from '@cucumber/cucumber';
import { FleexClient, type ApiResult } from '../../../lib/api-client';

/** BDD 世界对象：一个场景内共享客户端与最近一次建单/提交结果。 */
export class FleexWorld extends World {
  client = new FleexClient();
  createdOrderId?: number;
  submitResult?: ApiResult;

  // ---- WP-06 场景状态（wp06.steps.ts） ----
  /** 基线：场景开始时记录的产品库存汇总与客户费用单数（相对断言口径）。
   * 分质量字段（positiveXxx / defectiveXxx 六项）为 O-23-01 销项后的 StockSummary 扩展，
   * 老口径四字段断言不变，分项断言按需取用。 */
  stockBase?: {
    total: number;
    available: number;
    locked: number;
    inTransit: number;
    positiveTotal: number;
    positiveAvailable: number;
    positiveLocked: number;
    defectiveTotal: number;
    defectiveAvailable: number;
    defectiveLocked: number;
  };
  feeCountBase?: number;
  /** 基线对应的产品/客户（演示客户坐标）。 */
  baseProductId?: number;
  baseCustomerId?: number;
  /** 连续建单（TC-WP06-002）的订单与提交结果批。 */
  batchOrderIds: number[] = [];
  batchSubmitResults: ApiResult[] = [];
  /** 对照订单（TC-WP06-008 规则波次对照）。 */
  controlOrderId?: number;
  /** 当前订单的异常 id / 截单申请 id / 波次 id / 最近一次确认结果。 */
  exceptionId?: number;
  interceptionId?: number;
  waveId?: number;
  interceptionResult?: ApiResult;
  /** 最近一次「尝试类」动作结果（硬拦截断言用）。 */
  attemptResult?: ApiResult;
  /** 本场景是否由自动化停用过客户（After 钩子据此恢复启用）。 */
  customerDisabledByScenario = false;

  // ---- WP-05 场景状态（wp05.steps.ts） ----
  /** TC-WP05-001：按基线可用量推导的申请量（可用 + N）。 */
  requestedQty?: number;
  /** TC-WP05-004：本场景新建波次规则名（规则波次 ruleName 断言用）。 */
  ruleName?: string;
  /** TC-WP05-011：改渠道时提交的面单文件引用（保存回显断言用）。 */
  labelFileRef?: string;
  /** TC-WP05-015：可建退件类型目录与最近一次建退件单结果。 */
  returnTypes?: string[];
  returnResult?: ApiResult;
  /** TC-WP05-002：仅次品产品建单结果（提交走截断确认路径，单独保存）。 */
  defectOrderId?: number;
  defectSubmitResult?: ApiResult;
  // ---- WP-04 场景状态（wp04.steps.ts，TC-WP04-001~018） ----
  /** 本场景入库单 id / 行 id / 跟踪号 / 单号（到仓扫描三路命中断言用）。 */
  inboundId?: number;
  inboundLineId?: number;
  inboundTrackingNo?: string;
  inboundDocNo?: string;
  /** 本场景新建产品 id（TC-WP04-007 新品维护门）。 */
  newProductId?: number;
  /** 本场景认领单 id / 退件单 id / 退件行 id / 销毁申请 id。 */
  claimId?: number;
  returnId?: number;
  returnLineId?: number;
  destructionAuditId?: number;
  /** 最近一次入库链「尝试类」动作结果（拦截断言用，与 attemptResult 分开避免与 WP-05/06 场景串扰）。 */
  inboundAttempt?: ApiResult;
  /** TC-WP04-015 流转腿：手动触发认领到期的返回 expiredCount。 */
  claimExpiryCount?: number;
  /** TC-WP04-015 流转腿：先建的认领单（甲单）id，与 claimId（乙单/当前单）分开保存。 */
  claimIdFirst?: number;
  /** TC-WP04-016：本场景箱库存行 id（查询回读后落点，转换 step 用）。 */
  boxInventoryId?: number;
  /** TC-WP04-017：最近一次选箱引导查询结果 { kind, boxInventoryIds, productLocationIds }。 */
  boxFrame?: { kind: string; boxInventoryIds: number[]; productLocationIds: number[] };

  // ---- 第 34 轮 OMS 入库 real 全链场景状态（oms-inbound.steps.ts） ----
  /** 最近一次 OMS 行级详情回读 data（{ order, lines, boxes, discrepancies }）。 */
  r34Detail?: any;
  /** 本单差异 id（经 OMS 详情回读定位，确认/越权确认尝试共用）。 */
  r34DiscrepancyId?: number;
  /** 最近一次差异确认（含越权/重复尝试）结果。 */
  r34ConfirmResult?: ApiResult;
  /** 筛选隔离双单坐标（甲单提交待审核 / 乙单草稿，关键字同前缀隔离）。 */
  r34Orders?: {
    idA: number;
    docNoA: string;
    trackingA: string;
    idB: number;
    docNoB: string;
    trackingB: string;
  };

  // ---- 第 37 轮盘点列表 + OMS 异常件场景状态（stocktake-list.steps.ts / oms-exception.steps.ts） ----
  /** 本场景盘点单 id 批（按创建序；列表降序断言与 After 清理钩子共用）。 */
  r37StkIds: number[] = [];
  /** 本场景隔离仓盘点单 id（仓库隔离场景；断言后取消，After 钩子兜底）。 */
  r37StkIsoId?: number;
  /** 场景时间窗起点 ISO（列表断言以 [from, to] 窗口 + 客户筛选隔离本场景单据）。 */
  r37WindowFrom?: string;
  /** 最近一次盘点列表守卫尝试结果（400 原文断言面）。 */
  r37StkAttempt?: ApiResult;
  /** 本场景登记的异常件 id 批（按登记序分段：客户一 / 客户二 / 无主，索引见 steps 内约定）。 */
  r37ExcIds: number[] = [];
  /** 本场景异常件跟踪号前缀（RUN 时间戳隔离，列表无关键字筛选、仅作造数注记）。 */
  r37ExcPrefix?: string;
  /** 最近一次 OMS 异常件详情回读 data（{ parcel, locationCode, defectiveLocationCode, actions }）。 */
  r37ExcDetail?: any;
  /** 最近一次 OMS 异常件越权/只读尝试结果（404 / 405 原文断言面）。 */
  r37ExcAttempt?: ApiResult;

  // ---- 第 38 轮汇率腿 + 报表 F4 场景状态（exchange-rates.steps.ts / report-f4.steps.ts） ----
  /** 本场景维护的汇率 id 批（After 钩子逐条删除清理，回租户汇率表基线）。 */
  r38FxIds: number[] = [];
  /** 本场景主币对的汇率 id 与最近一次维护回读（原地更新断言面）。 */
  r38FxId?: number;
  r38FxSaved?: any;
  /** 最近一次汇率「尝试类」动作结果（400 / 404 原文断言面）。 */
  r38FxAttempt?: ApiResult;
  /** 报表场景时间窗起点 ISO（期间统计以 [起点, 当前+5 分钟] 圈定本场景流水）。 */
  r38WindowFrom?: string;
  /** 本场景报表产品 id（经 wp03 既有 step 建品后取 world.wp03ProductId 落点）。 */
  r38ProductId?: number;
  /** 本场景退件单 id / 行 id（报表卷自有退件链 helper，与 wp04 卷状态分开避免串扰）。 */
  r38ReturnId?: number;
  r38ReturnLineId?: number;
  /** 最近一次期间统计回读 data（OMP 面，{ rows, totals, anomalies }）。 */
  r38Period?: any;
  /** 最近一次报表「尝试类」动作结果（窗口倒置 400 原文断言面）。 */
  r38ReportAttempt?: ApiResult;
  /** 本场景脏账夹具单号（After 钩子按 doc_no 删除清理）。 */
  r38OrphanDocNo?: string;

  // ---- 第 40 轮换标链 + OMS 处置读面场景状态（relabel-work.steps.ts / oms-disposition-states.steps.ts） ----
  /** 本场景换标作业记录 id（按创建序；After 钩子把未完成记录推进至 COMPLETED/0 清理）。 */
  r40RelabelIds: number[] = [];
  /** 最近一次换标作业详情回读。 */
  r40RelabelDetail?: any;
  /** 最近一次换标面「尝试类」动作结果（守卫状态/错误码/原文断言面）。 */
  r40RelabelAttempt?: ApiResult;
  /** 本场景在处置面新建的自定义状态代码与 id（RUN 后缀隔离；状态不可删，After 钩子停用清理）。 */
  r40DspCodes: string[] = [];
  r40DspIds: Record<string, number> = {};
  /** 最近一次 OMS 处置面尝试结果（405 / 404 / 401 断言面）。 */
  r40DspAttempt?: ApiResult;
  /** 余额中性化夹具快照（@r40balance：Before 经 DbTool 快照演示客户 USD 余额原文、After 逐分还原；与第 32 轮 @r32balance 同口径）。 */
  r40BalanceSnapshot?: string;

  // ---- 第 41 轮公告模块场景状态（announcements.steps.ts） ----
  /** 本场景所建公告 id（按创建序；公告无删除路径，标题带 RUN 唯一后缀隔离、断言按 id/标题圈定）。 */
  r41AnnIds: number[] = [];
  /** 本场景公告按场景内标签寻址（S1/S4A/S5B 等 → id；跨步引用定向/全员公告用）。 */
  r41AnnByTag: Record<string, number> = {};
  /** 当前主公告 id 与其最近一次回读视图（OMP AnnouncementView）。 */
  r41AnnId?: number;
  r41AnnView?: any;
  /** 最近一次公告面「尝试类」动作结果（守卫状态/错误码/原文断言面）。 */
  r41Attempt?: ApiResult;
  /** 最近一次尝试动作所涉公告 id（原文断言中 {id} 占位替换用）。 */
  r41AttemptAnnId?: number;
  /** 本场景为客户一所建子账号（账号名/id/本人令牌；子账号同见与 ack 互不代偿断言用）。 */
  r41SubAccount?: string;
  r41SubAccountId?: number;
  r41SubToken?: string;
  /** 本场景子账号设备信任夹具的账号 id（After 钩子删除夹具行清理）。 */
  r41TrustedAccountIds: number[] = [];
  /** 主账号首次 ack 回读（幂等断言：重复确认 confirmedAt 毫秒级不变）。 */
  r41AckFirst?: any;
  /** DELETE 集合/单条两次尝试的 HTTP 状态（无删除面 405 断言用）。 */
  r41DeleteStatuses: number[] = [];
  /** 草稿编辑步写入的新标题（回读断言复算用）。 */
  r41EditedTitle?: string;

  // ---- 第 55 轮公告附件文件体场景状态（announcement-attachments.steps.ts） ----
  /** 本场景附件公告 id 集（After 废弃至终态清理；与 r41 隔离不串扰）。 */
  r55AnnIds: number[] = [];
  /** 当前附件公告 id 与最近一次上传回读（附件子资源视图）。 */
  r55AnnId?: number;
  r55AttView?: any;
  /** 本场景主附件 id 与上传字节原文（下载字节一致断言复算用）。 */
  r55AttId?: number;
  r55AttBytes?: Buffer;
  /** 最近一次附件面尝试结果（状态/错误码/原文断言面；下载尝试另存原始响应）。 */
  r55Attempt?: ApiResult;
  r55Download?: { status: number; headers: Record<string, string>; bytes: Buffer; body?: any };
  /** 本场景所建公告权限员工（别名 → 账号/令牌；权限门身份造景）。 */
  r55Employees: Record<string, { account: string; token?: string }> = {};
  /** 存量 LEGACY 夹具行 id（DbTool 造景，After 删除夹具行）。 */
  r55LegacyAttId?: number;

  // ---- 第 56 轮外部对接一期场景状态（integration-phase1.steps.ts） ----
  /** 对接管理员工令牌（OMP-11.7；qaauto 无此节点，REST 建具权限员工）。 */
  r56Token?: string;
  /** 本场景连接：别名 → id/appKey/secret/callbackSecret（secret 仅内存断言用，绝不打印）。 */
  r56Conns: Record<
    string,
    { id: number; appKey?: string; secret?: string; callbackSecret?: string; source: string }
  > = {};
  /** 最近一次推单回执 data 与池单坐标（别名 → pool id/docNo）。 */
  r56Receipt?: any;
  r56Pools: Record<string, { id?: number; docNo: string }> = {};
  /** 最近一次对接面尝试结果（状态/错误码/原文断言面）。 */
  r56Attempt?: ApiResult;
  /** 最近一次 dispatch 冲刷回执与死信消息 id。 */
  r56Dispatch?: any;
  r56DeadMsgId?: number;
  /** 未知 SKU 自动建档产品 id（审核+上架解除挂起用）。 */
  r56NewProductId?: number;
  r56NewSku?: string;

  // ---- 第 60 轮对接执行层补齐场景状态（integration-exec 卷） ----
  /** 预报池单坐标（别名 → 预报池 id/docNo）与最近一次预报回执。 */
  r60Forecasts: Record<string, { id?: number; docNo: string }> = {};
  r60ForecastReceipt?: any;
  /** 限流突发结果汇总（状态计数 + 首个 429 信封）。 */
  r60Burst?: { ok: number; limited: number; firstLimited?: any };
  /** 费用明细拉取结果与费用回传消息计数基线（重复冲刷不重复入队）。 */
  r60Fees?: any[];
  r60FeeMsgCount?: number;

  // ---- 第 43 轮仓库隔离 + 转运建单门场景状态（warehouse-isolation.steps.ts） ----
  /** 本场景自建两隔离仓坐标（甲/乙：仓库 id + 正品库位 id；场景自建、互不引用种子仓）。 */
  r43WhA?: { id: number; locationId: number };
  r43WhB?: { id: number; locationId: number };
  /** 本场景产品 id（经 wp03 既有 step 建品后取 world.wp03ProductId 落点，本卷另存防串扰）。 */
  r43ProductId?: number;
  /** 两仓各自单据 id（换标作业 / 入库单 / 出库单 / 异常件 / 转运单，按甲/乙分存）。 */
  r43RelabelA?: number;
  r43RelabelB?: number;
  r43InboundA?: number;
  r43InboundB?: number;
  r43OutboundA?: number;
  r43OutboundB?: number;
  r43ExcA?: number;
  r43ExcB?: number;
  r43TransA?: number;
  r43TransB?: number;
  /** 最近一次跨仓详情读尝试结果（404 NOT_FOUND 原文断言面）。 */
  r43Attempt?: ApiResult;
  /** 建单门矩阵：别名 → 子账号夹具（账号 / 本人令牌 / /me 回读 / 装配菜单码集）。 */
  r43Subs: Record<string, { account: string; token: string; me?: any; menuCodes?: string[] }> = {};
  /** 本场景补过设备信任夹具的账号 id（After 钩子逐条删除夹具行清理）。 */
  r43TrustedAccountIds: number[] = [];

  // ---- 第 44 轮 OMS 出库多行建单场景状态（outbound-multiline.steps.ts） ----
  /** 两产品库存基线（按 productId 存；相对断言口径，与 stockBase 单产品口径分开）。 */
  r44StockBase: Record<number, { total: number; available: number; locked: number }> = {};
  /** 本场景多行出库单 id 与最近一次建单/尝试结果。 */
  r44OrderId?: number;
  r44Attempt?: ApiResult;
  /** 演示客户出库单数量基线（重复行「整单不落」断言面，经 OMS 列表回读）。 */
  r44OrderCountBase?: number;
  /** 本场景自建隔离仓 id / 正品库位 id（截断聚合两场景专用）。 */
  r44WhId?: number;
  r44WhLocationId?: number;
  /** 截断聚合场景产品 id（经 wp03 建品 step 落 wp03ProductId 后转存本卷字段防串扰）。 */
  r44AggProductId?: number;
  r44ZeroProductId?: number;
  /** DbTool 直造出库单 id（截断聚合两场景各一）。 */
  r44DirectOrderId?: number;
  /** 直造出库单的产品 id（截断明细 productId 断言面）。 */
  r44DirectProductId?: number;
  /** 直造出库单的产品 SKU 字面（与 feature 建品 step 入参一致，夹具行 sku 列原文）。 */
  r44DirectSku?: string;
  /** 行数上限场景批量新建的产品 id 批（恰 100 行建单入参）。 */
  r44BulkProductIds: number[] = [];

  // ---- 第 45 轮完整性兜底场景状态（integrity-guards.steps.ts） ----
  /** 本场景所建方案 id（按方案编码存；查重/废弃/仓租腿跨步引用）。 */
  r45Plans: Record<string, number> = {};
  /** 他租户方案编码夹具行 id（DbTool 直落、场景收尾删除清理）。 */
  r45ForeignPlanId?: number;
  /** 本场景直建物流费 id（省州重复腿的附加费挂载面）。 */
  r45FreightId?: number;
  /** 本场景盘点单 id 与行回读（负数实盘腿：提交尝试后仍 IN_PROGRESS 断言面）。 */
  r45StocktakeId?: number;

  // ---- 第 47 轮 P0011 责任面场景状态（p0011-responsibility.steps.ts） ----
  /** 本场景所建员工（别名 → id/account/令牌缓存）。 */
  p11Employees: Record<string, { id: number; account: string; token?: string }> = {};
  /** 本场景所建客户（别名 → id/code）。 */
  p11Customers: Record<string, { id: number; code: string }> = {};
  /** 最近一次停用预览/停用确认/紧急停用/绑定/上级等动作的原始结果。 */
  p11Preview?: any;
  p11Result?: ApiResult;
  /** 唯一可见造景时被收窄的存量员工原数据范围（After 钩子逐人恢复）。 */
  p11ScopeBackup: Array<{ id: number; wms: number[]; omp: number[]; customers: number[] }> = [];
  /** 在途入库单 DbTool 夹具行 id（场景收尾删除）。 */
  p11InboundFixtureId?: number;
  /** 本场景是否改过兜底责任管理员（After 钩子复位 qaauto，防污染后续卷）。 */
  p11FallbackTouched = false;

  // ---- 转运单场景状态（wp05-transshipment.steps.ts，TC-WP05-012/013/014） ----
  /** 本场景转运单 id 与行 id 列表（按建单行序）。 */
  transOrderId?: number;
  transLineIds: number[] = [];
  /** 最近一次转运动作结果（收货/出库尝试断言用）。 */
  transResult?: ApiResult;

  // ---- WP-03 场景状态（wp03.steps.ts，TC-WP03-001~012） ----
  /** 本场景专用产品 id（OMS 新建 + WMS 维护后入账，与种子产品隔离）。 */
  wp03ProductId?: number;
  /** 本场景 FIFO 造数新建的正品库区/库位 id（TC-WP03-004）。 */
  wp03ZoneId?: number;
  wp03LocationId?: number;
  /** TC-WP03-004 隔离造数自建仓库 id 与第二库位 id（甲/乙两库位）。 */
  wp03WarehouseId?: number;
  wp03LocationId2?: number;
  /** 本场景移库单 id 与最近一次移库结果。 */
  transferId?: number;
  transferResult?: ApiResult;
  /** 本场景盘点单 id 与最近一次盘点动作结果（开始/提交尝试）。 */
  stocktakeId?: number;
  stocktakeResult?: ApiResult;
  /** 本场景出库单的单号（锁定流水 doc_no 对照断言用）。 */
  wp03OrderDocNo?: string;
  /** 本场景全部出库单 id（按创建序；010 清理首张单、004 双单清理用）。 */
  wp03OrderIds: number[] = [];
  /** 场景开始时该产品某流水类型的基线 { 笔数, deltaTotal 合计, deltaLocked 合计 }（相对断言）。 */
  txBase?: Record<string, { count: number; deltaTotal: number; deltaLocked: number }>;
  /** TC-WP03-008：经库位库存列表解析出的场景产品账本行 id 与最近一次调整尝试结果。 */
  wp03RowId?: number;
  adjustResult?: ApiResult;
  /** TC-WP03-008 守卫夹具行 id（DbTool 直落、场景内清理）：本租户幽灵行 / 他租户行。 */
  wp03GhostRowId?: number;
  wp03ForeignRowId?: number;

  // ---- WP-03 处置新面场景状态（wp03-disposition.steps.ts，D0010 / P0007 落地） ----
  /** 本场景最近一次处置面「尝试类」动作结果（拦截断言用）。 */
  dspAttempt?: ApiResult;
  /** 本场景新建的自定义处置状态（代码 / id / 计费动作标识，RUN 后缀隔离）。 */
  dspStateCode?: string;
  dspStateId?: number;
  dspBillingAction?: string;
  /** 本场景最近一次处置状态列表回读（配置面断言用）。 */
  dspStates?: any[];
  /** 本场景弃置单 id / 单号 / 最近一次弃置动作结果。 */
  dspDisposalId?: number;
  dspDisposalDocNo?: string;
  dspDisposalResult?: ApiResult;
  /** 本场景解析出的账本行 id（弃置申请入参；正品行守卫场景与次品行共用落点）。 */
  dspDefectiveRowId?: number;
  /** 处置计费场景：隔离仓/库区/库位、方案与费用项 id（场景自建、独立于种子仓）。 */
  dspWarehouseId?: number;
  dspPositiveLocationId?: number;
  dspDefectiveLocationId?: number;
  dspPlanId?: number;
  dspFeeItemId?: number;

  // ---- 第 35 轮异常件处置数据驱动场景状态（exception-disposition.steps.ts，D0010 / WMS v1.0.17） ----
  /** 本场景登记的异常件 id / 单号批（按登记序；单件场景取第 1 件）。 */
  excParcelIds: number[] = [];
  excParcelDocNos: string[] = [];
  /** 本场景最近一次异常件处置面「尝试类」动作结果（拦截断言用）。 */
  excAttempt?: ApiResult;
  /** 本场景新建的异常件面自定义处置状态（代码 / id / 计费动作标识，RUN 后缀隔离）。 */
  excStateCode?: string;
  excStateId?: number;
  excBillingAction?: string;
  /** 异常件面状态列表回读（配置面断言用）。 */
  excStates?: any[];
  /** 场景产品次品总量基线（转次品落点相对断言用）。 */
  excDefectiveBase?: number;
  /** 计费场景：隔离仓/正品库位、方案与费用项 id（场景自建、独立于种子仓）。 */
  excWarehouseId?: number;
  excPositiveLocationId?: number;
  excPlanId?: number;
  excFeeItemId?: number;

  // ---- WP-07 场景状态（wp07.steps.ts，TC-WP07-001~025） ----
  /** 本场景隔离计费仓库 id / 正品库位 id（场景自建、独立于种子仓）。 */
  wp07WarehouseId?: number;
  wp07LocationId?: number;
  /** 本场景当前方案 id（建方案 step 落点；多方案场景以具名字段另存）。 */
  wp07PlanId?: number;
  /** 本场景方案 id（按方案编码存，多方案对照场景用）。 */
  wp07Plans: Record<string, number> = {};
  /** 本场景第二隔离仓库 id（TC-WP07-003 双方案对照用）。 */
  wp07WarehouseId2?: number;
  /** 本场景费用项 id（按场景内别名键存：如 '处理费' / '换标费'）。 */
  wp07FeeItems: Record<string, number> = {};
  /** 本场景费用项请求体（按别名键存；渠道绑定改绑等全量更新腿回放用）。 */
  wp07FeeItemBodies: Record<string, Record<string, unknown>> = {};
  /** 本场景产品 id（按 SKU 存，含场景自建的不同重量/尺寸产品）。 */
  wp07Products: Record<string, number> = {};
  /** 本场景产品尺寸重量（按 SKU 存，打包称重口径回放用）。 */
  wp07Dims: Record<string, { weightKg: number; lengthCm: number; widthCm: number; heightCm: number }> = {};
  /** 本场景出库单 id 列表（按创建序；费用单逐单对照用）。 */
  wp07OrderIds: number[] = [];
  /** 本场景入库单 id 列表（按创建序）。 */
  wp07InboundIds: number[] = [];
  /** 本场景最近一次方案/费用项动作的原文结果（预览/挂载回读断言用）。 */
  wp07Result?: ApiResult;
  /** 本场景最近一次费用单详情（lines 断言用）。 */
  wp07FeeDoc?: any;
  /** 第 32 轮（feeitem-hit.steps.ts）：场景 Before 的演示客户 USD 余额快照（After 逐分还原，余额中性化夹具）。 */
  r32BalanceSnapshot?: string;
  // ---- 第 42 轮场景状态（feeitem-scalars.steps.ts，费用项五标量 + 箱重实扣链） ----
  /** 本场景费用项五标量保存载荷（按别名键存；PUT 改值/清空/省略腿回放与逐项断言用）。 */
  r42FeeItemBodies: Record<string, Record<string, unknown>> = {};
  /** 本场景最近一次五标量试算结果（TrialResult：lines 带 kind/name/amount/calcTrace）。 */
  r42Trial?: any;
  /** 本场景多箱入库单 id（逐箱收货造景落点；费用单按来源回查用）。 */
  r42InboundId?: number;
  /** 本场景试算结果（022 无包材行断言用）。 */
  wp07Trial?: any;
  /** TC-WP07-023：场景内处理掉的种子预警 id（还原不在此列：预警为业务记录，只断增量）。 */
  wp07HandledWarningIds: number[] = [];
  /** 第 26 轮补转（wp07-gaps.steps.ts）：最近一次建入库单的回执实体（loadingType 回读断言面）。 */
  wp07LastInbound?: any;
  /** 第 26 轮补转：仓租场景中场景产品在隔离仓的批次日期（locationStock 回读，逐日触发的锚）。 */
  wp07BatchDate?: string;
  /** 第 26 轮补转：最近一次仓租日结/授信到期触发的回执计数（createdCount / clearedCount）。 */
  wp07RentCreated?: number;
  wp07CreditCleared?: number;

  // ---- WP-08 场景状态（wp08.steps.ts，TC-WP08-001~041 + 跨卷 TC-WP07-010） ----
  /** 本场景分区方案 / 运费模板 / 物流费 id（按场景内别名键存）。 */
  wp08Schemes: Record<string, number> = {};
  wp08Templates: Record<string, number> = {};
  wp08Freights: Record<string, number> = {};
  /** 本场景最近一次物流费配置面动作的原文结果（导入失败/保存报警/同步状态断言用）。 */
  wp08Result?: ApiResult;
  /** 本场景最近一次试算结果（TrialResult：lines 带 kind/name/calcTrace）。 */
  wp08Trial?: any;
  /** 本场景最近一次回读的物流费段表（Map<zoneCode, bands>）。 */
  wp08Bands?: Record<string, any[]>;
  /** 本场景在种子仓完成的出库单 id 列表（按创建序；费用单逐单对照用）。 */
  wp08OrderIds: number[] = [];
  /** 本场景最近一张出库费用单详情（物流费行痕迹断言用）。 */
  wp08FeeDoc?: any;
  /** 本场景外挂燃油费率表 id。 */
  wp08FuelTableId?: number;

  // ---- WP-08 第 27 轮补转场景状态（wp08-gaps.steps.ts） ----
  /** 本场景隔离计费仓 / 正品库位 id（场景自建、独立于种子仓；二号仓供跨方案共享腿）。 */
  wp08WarehouseId?: number;
  wp08WarehouseId2?: number;
  wp08LocationId?: number;
  /** 本场景方案 id（按方案编码存；与 wp07Plans 同步登记以便复用 wp07 挂费用项 step）。 */
  wp08Plans: Record<string, number> = {};
  /** 本场景外挂燃油费率表 id（按别名存；与 wp08FuelTableId 同步设置）。 */
  wp08FuelTables: Record<string, number> = {};
  /** 最近一次 OMS 他人客户试算尝试结果（403 范围断言用）。 */
  wp08OmsTrialAttempt?: ApiResult;
  /** TC-WP08-030/032 相对断言：先前一次试算的物流费行金额（只比大小、不钉值）。 */
  wp08PrevFreightAmount?: number;

  // ---- 预警模块场景状态（warning.steps.ts，第 30 轮转化） ----
  /** 本场景创建的预警规则 id 清单（After 钩子据此逐条删除，消息为历史记录保留）。 */
  warnRuleIds: number[] = [];
  /** 按别名存的规则 id（多规则对照场景用，如 '规则一'）。 */
  warnRules: Record<string, number> = {};
  /** 最近一次规则/消息动作的原始结果（校验原文断言面）。 */
  warnAttempt?: ApiResult;
  warnLastRule?: any;
  warnLastMessage?: any;
  /** 本场景关键单据号（消息按 docNo 回查的锚）。 */
  warnDocNo?: string;
  warnDocNos: string[] = [];
  /** 本场景直落的波次夹具 docNo 清单（After 钩子据此清理）。 */
  warnWaveFixtures: string[] = [];

  // ---- WP-09 场景状态（wp09.steps.ts，TC-WP09-001~015） ----
  /** 本场景隔离收口仓库 / 正品库位 id（场景自建、独立于种子仓）。 */
  wp09WarehouseId?: number;
  wp09LocationId?: number;
  /** 本场景应收/应付方案 id（按别名存：'应收' / '应付'）。 */
  wp09Plans: Record<string, number> = {};
  /** 本场景物流费 id（按别名存）。 */
  wp09Freights: Record<string, number> = {};
  /** 本场景产品 id（按 SKU 存）与尺寸重量。 */
  wp09Products: Record<string, number> = {};
  wp09Dims: Record<string, { weightKg: number; lengthCm: number; widthCm: number; heightCm: number }> = {};
  /** 本场景最近一张入库/出库费用单详情（lines/双面断言面）。 */
  wp09InboundFeeDoc?: any;
  wp09OutboundFeeDoc?: any;
  /** 本场景最近一次试算结果（试算=实扣相对恒等断言面）。 */
  wp09Trial?: any;
  /** 本场景账单 id（按别名存：'主' / '旁'）与最近一次账单动作结果。 */
  wp09Bills: Record<string, number> = {};
  wp09BillResult?: ApiResult;
  /** 本场景客户余额基线（场景开始/关键时点记录，相对断言口径）。 */
  wp09BalanceBase?: number;
  /** 本场景充值单 id（按别名存）与最近一次充值动作结果。 */
  wp09Recharges: Record<string, number> = {};
  wp09Serials: Record<string, string> = {};
  wp09RechargeResult?: ApiResult;
  /** 本场景任务记录（导出/重算任务断言面）。 */
  wp09Task?: any;
  wp09RentDate?: string;

  // ---- WP-01 场景状态（wp01.steps.ts，B8 卷） ----
  /** 本场景平台角色创建结果（权限展开断言面）。 */
  wp01RoleResult?: ApiResult;
  /** 本场景隔离客户：别名 → id / 系统生成代码。 */
  wp01Customers: Record<string, number> = {};
  wp01CustomerCodes: Record<string, string> = {};
  /** 本场景子账号夹具清单（After 钩子据此逐条删除夹具行）。 */
  wp01Fixtures: { account: string; accountId: number; roleId: number }[] = [];
  /** 「当前」子账号（步骤间传递）。 */
  wp01SubAccount?: string;
  wp01SubAccountId?: number;
  /** 最近一次 OMS /me 装配结果（data）。 */
  wp01Me?: any;
  /** 收窄前的 /me 装配快照（TC-WP01-004 相对断言基线：仓库集/权限/客户视图）。 */
  wp01MeBefore?: any;
  /** 本场景第二仓 / EUR 仓（TC-WP01-004 / 013 场景内新建）。 */
  wp01SecondWarehouseId?: number;
  wp01SecondWarehouseCode?: string;
  wp01EurWarehouseId?: number;
  /** 子账号夹具本人的邮箱/电话（TC-WP01-007 回显断言面）。 */
  wp01SubEmail?: string;
  wp01SubPhone?: string;
  /** 最近一次 OMS 个人中心结果（data）。 */
  wp01Profile?: any;
  /** 最近一次方案动作结果（data，TC-WP01-013 审核断言面）。 */
  wp01Plan?: any;
  /** 最近一次 OMS 登录原文尝试结果（停用拦截断言面）。 */
  wp01LoginAttempt?: ApiResult;
  /** 停用前签发的 OMS 令牌原件（会话失效断言面，不走缓存）。 */
  wp01RawToken?: string;
  /** 本场景停用过种子客户二（After 钩子必须恢复 ACTIVE 并失效令牌缓存）。 */
  wp01Customer2Disabled = false;

  // ---- WP-01 B8/B9 补转场景状态（wp01-followup.steps.ts） ----
  /** 本场景隔离客户：别名 → id / 管理员账号 / 系统生成代码（REST 建号面造景）。 */
  wp01fCustomers: Record<string, number> = {};
  wp01fAdminAccounts: Record<string, string> = {};
  wp01fCustomerCodes: Record<string, string> = {};
  /** 本场景经 REST 建的 OMS 角色 id / 子账号名与 id（按场景内别名存）。 */
  wp01fRoleId?: number;
  wp01fSubAccount?: string;
  wp01fSubAccountId?: number;
  /** 本场景第二仓（TC-WP01-004 设置腿场景内新建）。 */
  wp01fSecondWarehouseId?: number;
  wp01fSecondWarehouseCode?: string;
  /** 本场景新建员工 id（TC-WP01-002 员工腿）。 */
  wp01fEmployeeId?: number;
  /** 本场景补过设备信任夹具的账号 id（After 钩子据此逐条删除夹具行）。 */
  wp01fTrustedAccountIds: number[] = [];
  /** 最近一次权限树 / SSO / 会话装配结果（data）。 */
  wp01fTree?: any;
  wp01fSso?: any;
  wp01fSubMe?: any;
  wp01fSubMeBefore?: any;
  /** 建子账号响应原文（passwordHash 不回显断言面）与范围设置响应（data）。 */
  wp01fLastCreateRaw?: string;
  wp01fScopeView?: any;
  /** 强制改密结果 StageView（data）与软删响应实体（data）。 */
  wp01fChangeResult?: any;
  wp01fDeleteView?: any;
  /** 软删后新建客户的系统生成代码（代码不复用断言面）。 */
  wp01fNewCustomerCode?: string;
  /** 子账号本人令牌原件（范围守卫场景：以子账号身份调管理面断 403）。 */
  wp01fSubToken?: string;
  /** 跨客户读角色/账号的原文结果（范围守卫 404 断言面）。 */
  wp01fForeignRoleResult?: ApiResult;
  wp01fForeignAccountResult?: ApiResult;

  // ---- WP-02 场景状态（wp02.steps.ts，TC-WP02-001~010） ----
  /** 本场景自建仓库 id / 编码（编码唯一与停用断言面）。 */
  wp02WarehouseId?: number;
  wp02WarehouseCode?: string;
  /** 本场景隔离客户：别名 → id / 管理员账号。 */
  wp02Customers: Record<string, number> = {};
  wp02AdminAccounts: Record<string, string> = {};
  /** 本场景补过设备信任夹具的管理员账号 id（After 钩子据此逐条删除夹具行）。 */
  wp02TrustedAccountIds: number[] = [];
  /** 本场景最近一次主数据动作的原文结果（拦截断言用）。 */
  wp02Result?: ApiResult;
  /** 本场景新建产品 id（按 SKU 存）与回读到的产品实体（状态断言面）。 */
  wp02Products: Record<string, number> = {};
  wp02ProductView?: any;
  /** 本场景 OMS 建入库单的单号（三端同源断言面）。 */
  wp02InboundDocNo?: string;
  wp02InboundId?: number;

  // ---- WP-02 收官补转场景状态（wp02-followup.steps.ts） ----
  /** 本场景箱型 id（按条码存）与最近一次箱型回读实体。 */
  wp02BoxTypes: Record<string, number> = {};
  wp02BoxTypeView?: any;
  /** 本场景来源平台/ERP：别名 → 完整代码（带 RUN 后缀）与最近一次来源列表。 */
  wp02SourceCodes: Record<string, string> = {};
  wp02SourceList?: any[];
  /** 本场景店铺 id（按客户别名存）与建店时提交的凭证引用原文（不回显否定断言面，绝不打印）。 */
  wp02StoreIds: Record<string, number> = {};
  wp02CredentialRef?: string;
  /** 本场景 API Key 查询面回读行（TC-WP02-002 转正断言面）。 */
  wp02ApiKeyRows?: any[];
  /** 本场景组合产品 id 与最近一次展开结果（子件 id → 总量）。 */
  wp02ComboId?: number;
  wp02Expand?: Record<string, number>;
  /** TC-WP02-003 库存行造数：本场景为隔离客户产品建的入库单 id。 */
  wp02StockInboundId?: number;
  /** TC-WP02-009 删除/业务可选腿：本场景解析出的虚拟位 id 与自建区/位 id。 */
  wp02VirtualLocationId?: number;
  wp02ZoneId?: number;
  wp02LocationId?: number;
  /** 补转场景自建产品的 SKU 原文（键 = 「别名:前缀」，列表回读断言面）。 */
  wp02FollowSkus: Record<string, string> = {};

  // ---- 第 51 轮 D0003 通用费用记录场景状态（generic-fee.steps.ts） ----
  /** 本场景客户别名 → id；余额基线按客户别名存（相对断言口径）。 */
  r51Customers: Record<string, number> = {};
  r51BalanceBase: Record<string, number> = {};
  /** 财务身份别名 → 令牌（四档权限门造景）。 */
  r51ActorTokens: Record<string, string> = {};
  /** 通用费用记录别名 → 最近回读视图；账单别名 → 最近回读视图。 */
  r51Records: Record<string, any> = {};
  r51Bills: Record<string, any> = {};
  /** 最近一次通用费用/账单「尝试类」动作结果（拦截原文断言面）。 */
  r51Attempt?: ApiResult;

  // ---- 第 52 轮登记清扫场景状态（round52-sweep.steps.ts） ----
  r52CustomerId?: number;
  r52Admin?: string;
  r52SecondWarehouseId?: number;
  r52SubAccount?: string;
  r52SubAccountId?: number;
  r52TrustedAccountIds: number[] = [];
  r52Before?: { stock: any; approved: number; warnRows: any[]; permissions: unknown };
  r52SubToken?: string;
  r52SourceCode?: string;
  r52ErpSourceCode?: string;
  r52Store?: any;
  r52CredentialRef?: string;
  r52Claim?: any;
  r52Bill?: any;
  r52OmpBalanceBefore?: number;
  r52OmsBalanceBefore?: number;

  // ---- 第 58 轮三端首页真实数据场景状态（home-summary.steps.ts） ----
  r58OmpBase?: any;
  r58WmsBase?: any;
  r58OmsBase?: any;
  r58CustomerId?: number;
  r58Admin?: string;
  r58ProductId?: number;
  r58InboundId?: number;
  r58TrustedAccountIds: number[] = [];

  // ---- 第 59 轮首页区间单量/费用卡场景状态（home-range.steps.ts） ----
  r59CustomerId?: number;
  r59Admin?: string;
  r59ProductId?: number;
  r59TrustedAccountIds: number[] = [];
  /** 三端区间读面基线：键 = 端:口径:区间别名（default/today/past）。 */
  r59Base: Record<string, any> = {};
  /** 本场景通用费用记录别名 → 回读视图（USD/EUR/PAST）。 */
  r59Fees: Record<string, any> = {};
  /** 最近一次区间读面尝试结果（400 原文断言面）。 */
  r59Attempt?: ApiResult;

  // ---- 第 65 轮残腿转化场景状态（round65-residual.steps.ts） ----
  r65FeeDocBase?: any;
  r65AnnToken?: string;
  r65OmsAccount?: string;
  r65CustomerId?: number;

  constructor(options: IWorldOptions) {
    super(options);
  }
}

setWorldConstructor(FleexWorld);
