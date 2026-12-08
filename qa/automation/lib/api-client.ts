import { loadSeedEnv } from './seed-env';
import { employeeToken, omsToken } from './auth';

/**
 * 共享 REST 调用层：Playwright API 套件（api/）与 Cucumber step 定义
 * （regression/）共用同一份调用口径，禁止两边各写一套（AGENTS.md §6.3 同理）。
 *
 * 基于 Node 原生 fetch；Playwright 侧另在 api/ 里用其 request 上下文做
 * 套件本体（满足「Playwright request 上下文打真后端」的工程要求），
 * 本层供 Cucumber 与 Playwright 套件的造单/断言辅助共用。
 * 服务地址：FLEEX_API_BASE，默认 http://localhost:8080。
 *
 * 鉴权口径（安全轮，2026-12-07）：业务请求带 Authorization: Bearer 令牌
 * （登录拿令牌见 lib/auth.ts），不再自报 X-Tenant-Id；OMS 调用保留
 * account 参数与令牌账号核对（不一致 403）。无令牌的 request() 仅用于
 * 健康检查等公开路径。
 */
export interface ApiResult<T = any> {
  status: number;
  /** 后端统一信封 { code, message, data } 解析后的整体 JSON */
  body: { code?: string; message?: string; data?: T };
}

export class FleexClient {
  readonly base: string;
  readonly tenantId: number;

  constructor(base = process.env.FLEEX_API_BASE ?? 'http://localhost:8080') {
    this.base = base.replace(/\/$/, '');
    this.tenantId = loadSeedEnv().TENANT_ID;
  }

  async request<T = any>(
    method: string,
    path: string,
    jsonBody?: unknown,
    token?: string,
  ): Promise<ApiResult<T>> {
    const resp = await fetch(`${this.base}${path}`, {
      method,
      headers: {
        ...(token ? { Authorization: `Bearer ${token}` } : {}),
        ...(jsonBody !== undefined ? { 'Content-Type': 'application/json' } : {}),
      },
      body: jsonBody !== undefined ? JSON.stringify(jsonBody) : undefined,
    });
    const text = await resp.text();
    let body: ApiResult<T>['body'];
    try {
      body = JSON.parse(text);
    } catch {
      body = { message: text };
    }
    return { status: resp.status, body };
  }

  get<T = any>(path: string, token?: string) {
    return this.request<T>('GET', path, undefined, token);
  }
  post<T = any>(path: string, jsonBody?: unknown, token?: string) {
    return this.request<T>('POST', path, jsonBody, token);
  }

  // ---------- 领域辅助（造单口径与 scripts/dev-smoke.sh 一致） ----------

  /** OMS 建单请求体：收件人固定洛杉矶（邮编可覆盖，默认 90210 落种子方案分区 Z1）。 */
  outboundOrderBody(customerId: number, productId: number, qty: number, zip = '90210') {
    const seed = loadSeedEnv();
    return {
      customerId,
      warehouseId: seed.WAREHOUSE_ID,
      channelCode: 'USPS',
      channelType: 'WAREHOUSE_LABEL',
      recipientName: 'Tom',
      recipientCountry: 'US',
      recipientState: 'CA',
      recipientCity: 'Los Angeles',
      recipientAddress: '1 Main St',
      recipientZip: zip,
      currency: 'USD',
      lines: [{ productId, qty }],
    };
  }

  /** OMS 建单：以该账号令牌调用，account 参数与令牌账号一致（服务端核对）。 */
  async createOutboundOrder(
    account: string,
    customerId: number,
    productId: number,
    qty: number,
    zip?: string,
  ) {
    const token = await omsToken(account);
    return this.post(
      `/api/oms/outbound-orders?account=${encodeURIComponent(account)}`,
      this.outboundOrderBody(customerId, productId, qty, zip),
      token,
    );
  }

  /** OMS 提交：同上令牌口径。 */
  async submitOutboundOrder(account: string, orderId: number) {
    const token = await omsToken(account);
    return this.post(
      `/api/oms/outbound-orders/${orderId}/submit?account=${encodeURIComponent(account)}`,
      undefined,
      token,
    );
  }

  /** OMS 取消草稿单（已提交单调用会被服务端以「请走截单流程」拦截）。 */
  async cancelOutboundOrder(account: string, orderId: number) {
    const token = await omsToken(account);
    return this.post(
      `/api/oms/outbound-orders/${orderId}/cancel?account=${encodeURIComponent(account)}`,
      undefined,
      token,
    );
  }

  /** OMS 异常单改邮编（分区称重校验异常的修正路径）。 */
  async changeOutboundZip(account: string, orderId: number, newZip: string) {
    const token = await omsToken(account);
    return this.post(
      `/api/oms/outbound-orders/${orderId}/change-zip?account=${encodeURIComponent(account)}&newZip=${encodeURIComponent(newZip)}`,
      undefined,
      token,
    );
  }

  /**
   * OMS 出库单视图（订单+明细+包裹+异常）。token 可显式传入——客户停用会
   * 使其既有 OMS 会话失效，停用→恢复周期之后的读取须传新登录的令牌
   * （见 lib/auth.ts invalidateTokenCache 注记）。
   */
  async omsOrderView(account: string, orderId: number, token?: string) {
    return this.get(
      `/api/oms/outbound-orders/${orderId}?account=${encodeURIComponent(account)}`,
      token ?? (await omsToken(account)),
    );
  }

  /** OMS 本客户异常队列（仅 OPEN）。token 口径同 omsOrderView。 */
  async omsOpenExceptions(account: string, customerId: number, token?: string) {
    return this.get(
      `/api/oms/outbound-orders/exceptions?customerId=${customerId}`,
      token ?? (await omsToken(account)),
    );
  }

  // ---------- 员工令牌侧（OMP/WMS 运营与仓库口径） ----------

  async empGet<T = any>(path: string) {
    return this.get<T>(path, await employeeToken());
  }

  async empPost<T = any>(path: string, jsonBody?: unknown) {
    return this.post<T>(path, jsonBody, await employeeToken());
  }

  // ------------------------------------------------------------ 计费基础（WP-07，B5 卷）
  // 方案 / 费用项 / 试算 / 预警 / 充值审核的共享调用（契约 OMP §5/§6/§8 面）。
  // 与既有卷同口径：本层只封装调用与原文返回，不做断言（断言归 step）。

  /** 建总报价方案（草稿）；重叠等校验失败原文返回。 */
  createPricingPlan(body: Record<string, unknown>) {
    return this.empPost('/api/omp/pricing-plans', body);
  }

  listPricingPlans() {
    return this.empGet('/api/omp/pricing-plans');
  }

  getPricingPlan(id: number) {
    return this.empGet(`/api/omp/pricing-plans/${id}`);
  }

  approvePricingPlan(id: number) {
    return this.empPost(`/api/omp/pricing-plans/${id}/approve`, {});
  }

  /** 废弃方案；confirmed=false 时服务端回 CONFIRMATION_REQUIRED（二次确认流）。 */
  discardPricingPlan(id: number, confirmed: boolean) {
    return this.empPost(`/api/omp/pricing-plans/${id}/discard?confirmed=${confirmed}`, {});
  }

  /** 修改方案有效期（缩短止日未确认回 CONFIRMATION_REQUIRED）。 */
  updatePlanValidity(id: number, validFrom: string, validTo: string, confirmed: boolean) {
    return this.empPost(`/api/omp/pricing-plans/${id}/validity`, { validFrom, validTo, confirmed });
  }

  /** 方案挂费用项（含调整口径 adjustmentType/Value/Input 与 confirmed）。 */
  attachPlanFeeItem(planId: number, body: Record<string, unknown>) {
    return this.empPost(`/api/omp/pricing-plans/${planId}/fee-items`, body);
  }

  /** 调整换算预览（百分比口径倍率明示，与保存同源换算）。 */
  previewAdjustment(body: Record<string, unknown>) {
    return this.empPost('/api/omp/pricing-plans/adjustment-preview', body);
  }

  /** 无生效方案客户下拉（客户 × 仓 × 业务日）。 */
  customersWithoutActivePlan(warehouseId: number, onDate: string) {
    return this.empGet(
      `/api/omp/pricing-plans/customers-without-active-plan?warehouseId=${warehouseId}&onDate=${onDate}`,
    );
  }

  /** 建费用项（category/calcVariable 等枚举非法回 400 原文）。 */
  createFeeItem(body: Record<string, unknown>) {
    return this.empPost('/api/omp/fee-items', body);
  }

  /** 改费用项（全量替换口径，含 applicableChannels 渠道绑定维护）。 */
  async updateFeeItem(id: number, body: Record<string, unknown>) {
    return this.request('PUT', `/api/omp/fee-items/${id}`, body, await employeeToken());
  }

  listFeeItems() {
    return this.empGet('/api/omp/fee-items');
  }

  getFeeItem(id: number) {
    return this.empGet(`/api/omp/fee-items/${id}`);
  }

  /** 费用单详情（含 lines 的 feeItemId/feeItemName/calcTrace）。 */
  feeDocumentDetail(id: number) {
    return this.empGet(`/api/omp/fee-documents/${id}`);
  }

  /** 费用试算（与实扣同源 BillingTrialService；lines 带 kind/name/calcTrace）。 */
  trialOutbound(body: Record<string, unknown>) {
    return this.empPost('/api/omp/freight/trial', body);
  }

  /** 预警列表（可按 customerId/warningType/handled 筛选）。 */
  listWarnings(params: Record<string, string | number | boolean>) {
    const qs = new URLSearchParams(
      Object.entries(params).map(([k, v]) => [k, String(v)]),
    ).toString();
    return this.empGet(`/api/omp/warnings${qs ? `?${qs}` : ''}`);
  }

  handleWarning(id: number) {
    return this.empPost(`/api/omp/warnings/${id}/handle`, {});
  }

  // ------------------------------------------------------------ 计费缺口面（WP-07 第 26 轮补转）
  // backend/README §39：预警余额 / 授信 / 仓租表+日结触发 / 全局计费设置。
  // 与 WP-07 段同口径：只封装调用与原文返回，断言归 step。

  /** OMP 客户详情（实体直出，含 warningBalance 字段——预警余额读面）。 */
  getCustomer(id: number) {
    return this.empGet(`/api/omp/customers/${id}`);
  }

  /** 设/清客户预警余额：warningBalance 传 null = 清除为未配置（合法终态）；负数回 400。 */
  setWarningBalance(customerId: number, warningBalance: number | null) {
    return this.empPost(`/api/omp/customers/${customerId}/warning-balance`, { warningBalance });
  }

  /** 客户授信行列表（D0006 客户 × 币种逐行；客户不存在回 404）。 */
  getCreditLimits(customerId: number) {
    return this.empGet(`/api/omp/customers/${customerId}/credit-limits`);
  }

  /** 新增或覆盖某币种授信行 { currency*, limitAmount, expiryDate }（DTO 校验非法回 400 信封）。 */
  setCreditLimit(customerId: number, body: Record<string, unknown>) {
    return this.empPost(`/api/omp/customers/${customerId}/credit-limits`, body);
  }

  /** 授信到期清零手动触发（与每日 00:10 定时任务同一 service 方法）→ { clearedCount }。 */
  runCreditExpiry() {
    return this.empPost('/api/omp/ops/credit-expiry/run', {});
  }

  /** 保存方案仓租表（整表替换）→ { table, missingMonthWarnings }；缺月不拦截、报警逐条明示。 */
  saveRentTable(planId: number, body: Record<string, unknown>) {
    return this.empPost(`/api/omp/pricing-plans/${planId}/rent-tables`, body);
  }

  /** 查方案仓租表 → { table, tiers }；方案不存在/未配表回 404 明示（不返回空壳）。 */
  getRentTable(planId: number, inventoryType: string) {
    return this.empGet(
      `/api/omp/pricing-plans/${planId}/rent-tables?inventoryType=${encodeURIComponent(inventoryType)}`,
    );
  }

  /** 仓租日结手动触发（与定时任务同一 service 方法）→ { rentDate, createdCount }；rentDate 省略 = 前一日（T+1 同口径）。 */
  runRentSettlement(rentDate?: string) {
    return this.empPost(
      '/api/omp/ops/rent-settlement/run',
      rentDate ? { rentDate } : {},
    );
  }

  /** 全局计费设置回读（未保存过回服务层默认：前置计费关、名单空）。 */
  getBillingSettings() {
    return this.empGet('/api/omp/billing-settings');
  }

  /** 设前置计费开关/名单（名单空 = 开关开启时对全客户）→ 保存后设置。 */
  setPreCharge(preChargeEnabled: boolean, preChargeCustomerIds: number[]) {
    return this.empPost('/api/omp/billing-settings/pre-charge', {
      preChargeEnabled,
      preChargeCustomerIds,
    });
  }

  /** OMS 客户提交充值（customerId 与 account 均为 query 参数；serialNo 场景内唯一）。 */
  async submitRecharge(account: string, customerId: number, body: Record<string, unknown>) {
    const token = await omsToken(account);
    return this.post(
      `/api/oms/billing/recharges?account=${encodeURIComponent(account)}&customerId=${customerId}`,
      body,
      token,
    );
  }

  pendingRecharges() {
    return this.empGet('/api/omp/recharges/pending');
  }

  approveRecharge(id: number) {
    return this.empPost(`/api/omp/recharges/${id}/approve`, {});
  }

  /** 任意 DELETE（无删除端点探针用：期望 405）。 */
  async empDelete(path: string) {
    return this.request('DELETE', path, undefined, await employeeToken());
  }

  /** 出库建单全字段体（渠道类型等场景差异字段经此入口，如自有面单 UPLOAD_LABEL）。 */
  async createOutboundOrderBody(account: string, body: Record<string, unknown>) {
    const token = await omsToken(account);
    return this.post(
      `/api/oms/outbound-orders?account=${encodeURIComponent(account)}`,
      body,
      token,
    );
  }

  /** 库存汇总（客户×仓×产品）：{ total, available, locked, inTransit }。 */
  async stockSummary(customerId: number, productId: number) {
    const seed = loadSeedEnv();
    return this.empGet(
      `/api/wms/inventory/stock?customerId=${customerId}&warehouseId=${seed.WAREHOUSE_ID}&productId=${productId}`,
    );
  }

  /** OMP 客户费用单列表（条数断言用：异常/截单路径不得新增费用单）。 */
  async feeDocuments(customerId: number) {
    return this.empGet(`/api/omp/fee-documents?customerId=${customerId}`);
  }

  /** WMS 出库单详情视图（order + customerDisabled/disabledNotice + lines/parcels）。 */
  async wmsOrderView(orderId: number) {
    const seed = loadSeedEnv();
    return this.empGet(`/api/wms/outbound-orders/${orderId}?warehouseId=${seed.WAREHOUSE_ID}`);
  }

  /** WMS 出库处理队列（在途工作集行：{ order, customerDisabled, disabledNotice }）。 */
  async processingQueue() {
    const seed = loadSeedEnv();
    return this.empGet(`/api/wms/outbound-orders/processing-queue?warehouseId=${seed.WAREHOUSE_ID}`);
  }

  /** 处置异常单（运营侧出清路径：RETURN_TO_PENDING / RELEASE_AND_CANCEL）。 */
  async disposeException(exceptionId: number, disposition: string) {
    return this.empPost(`/api/wms/outbound-exceptions/${exceptionId}/dispose`, { disposition });
  }

  /**
   * 发起截单。现行 REST 只有 WMS 侧入口（产品口径的「OMS 发起」与仓库侧
   * 共用同一 InterceptionService），自动化经员工令牌调用本入口。
   */
  async requestInterception(orderId: number, reason: string) {
    return this.empPost(
      `/api/wms/outbound-orders/${orderId}/request-interception?reason=${encodeURIComponent(reason)}`,
    );
  }

  /** WMS 截单处理队列。 */
  async interceptionQueue() {
    const seed = loadSeedEnv();
    return this.empGet(`/api/wms/interceptions/queue?warehouseId=${seed.WAREHOUSE_ID}`);
  }

  async confirmInterception(requestId: number) {
    return this.empPost(`/api/wms/interceptions/${requestId}/confirm`);
  }

  async rejectInterception(requestId: number, rejectReason: string) {
    return this.empPost(
      `/api/wms/interceptions/${requestId}/reject?rejectReason=${encodeURIComponent(rejectReason)}`,
    );
  }

  /** 截单回库上架单视图（order + lines，行含 qty/locationId）。 */
  async returnToStockView(requestId: number) {
    return this.empGet(`/api/wms/interceptions/${requestId}/return-to-stock`);
  }

  async manualWave(orderIds: number[]) {
    return this.empPost('/api/wms/waves/manual', orderIds);
  }

  async getWave(waveId: number) {
    return this.empGet(`/api/wms/waves/${waveId}`);
  }

  async completePicking(waveId: number) {
    return this.empPost(`/api/wms/waves/${waveId}/complete-picking`);
  }

  async createWaveRule(
    name: string,
    opts: { maxOrdersPerWave?: number; allowPartialWave?: boolean } = {},
  ) {
    const seed = loadSeedEnv();
    return this.empPost('/api/wms/wave-rules', {
      name,
      warehouseId: seed.WAREHOUSE_ID,
      maxOrdersPerWave: opts.maxOrdersPerWave ?? 100,
      allowPartialWave: opts.allowPartialWave ?? true,
    });
  }

  async generateRuleWave(ruleId: number) {
    return this.empPost(`/api/wms/wave-rules/${ruleId}/generate`);
  }

  /** 拣货清单（viewType: SUMMARY 汇总 / PER_ORDER 分拣）。 */
  async pickList(waveId: number, viewType: 'SUMMARY' | 'PER_ORDER') {
    return this.empGet(`/api/wms/waves/${waveId}/pick-list?viewType=${viewType}`);
  }

  /** 波次内标记异常（单据移出波次、挂起；波次归零自动消散）。 */
  async markAbnormalInWave(orderId: number) {
    return this.empPost(`/api/wms/waves/mark-abnormal?orderId=${orderId}`);
  }

  /** 解除波次异常标记（回待处理，可重建波次）。 */
  async removeAbnormal(orderId: number) {
    return this.empPost(`/api/wms/waves/remove-abnormal?orderId=${orderId}`);
  }

  /** 确认异常（原因必填，落 OMS 可见异常单）。reason 传空串验证必填口径。 */
  async confirmAbnormal(orderId: number, reason: string) {
    return this.empPost(
      `/api/wms/outbound-orders/${orderId}/confirm-abnormal?reason=${encodeURIComponent(reason)}`,
    );
  }

  async reviewScan(orderId: number, code: string, channel?: 'SCAN' | 'MANUAL') {
    return this.empPost(`/api/wms/outbound-orders/${orderId}/review-scan`, {
      code,
      ...(channel ? { channel } : {}),
    });
  }

  /** 复核/验货路径：整单验货通过（与包裹复核写同一 reviewed 标记）。 */
  async inspectOrder(orderId: number) {
    return this.empPost(`/api/wms/outbound-orders/${orderId}/inspect`);
  }

  /** 移除子包裹（按包裹序号）。 */
  async removeParcel(orderId: number, parcelNo: number) {
    return this.empPost(`/api/wms/outbound-orders/${orderId}/parcels/${parcelNo}/remove`);
  }

  /** OMS 确认超量截断（确认后须再次提交才按可用量成单）。 */
  async confirmTruncation(account: string, orderId: number) {
    const token = await omsToken(account);
    return this.post(
      `/api/oms/outbound-orders/${orderId}/confirm-truncation?account=${encodeURIComponent(account)}`,
      undefined,
      token,
    );
  }

  /** OMS 异常单改渠道（改上传面单渠道时 labelFileRef 必填）。 */
  async changeChannel(
    account: string,
    orderId: number,
    channelCode: string,
    channelType: string,
    labelFileRef?: string,
  ) {
    const token = await omsToken(account);
    const q = new URLSearchParams({ account, channelCode, channelType });
    if (labelFileRef !== undefined) q.set('labelFileRef', labelFileRef);
    return this.post(`/api/oms/outbound-orders/${orderId}/change-channel?${q.toString()}`, undefined, token);
  }

  /** OMS 可建退件类型目录（服务商退件不在其中：系统自动归类、无人工入口）。 */
  async omsReturnCreatableTypes(account: string) {
    const token = await omsToken(account);
    return this.get(`/api/oms/return-orders/creatable-types`, token);
  }

  /** OMS 可选品目录（仅正品可用行：{ productId, sku, availableQty }）。 */
  async selectableProducts(account: string, customerId: number) {
    const seed = loadSeedEnv();
    const token = await omsToken(account);
    return this.get(
      `/api/oms/outbound-orders/selectable-products?customerId=${customerId}&warehouseId=${seed.WAREHOUSE_ID}`,
      token,
    );
  }

  // ---------- 转运单（契约 OMS v1.0.8 / WMS v1.0.9，backend/README §30） ----------

  /** OMS 建转运单：账号定归属，body = TransshipmentCreate。 */
  async createTransshipmentOrder(account: string, body: unknown) {
    const token = await omsToken(account);
    return this.post(
      `/api/oms/transshipment-orders?account=${encodeURIComponent(account)}`,
      body,
      token,
    );
  }

  /** OMS 转运单详情视图 TransshipmentView{ order, lines[{line, boxes[]}], traces[] }。 */
  async omsTransshipmentView(account: string, orderId: number) {
    const token = await omsToken(account);
    return this.get(
      `/api/oms/transshipment-orders/${orderId}?account=${encodeURIComponent(account)}`,
      token,
    );
  }

  /** WMS 转运单详情视图（仓库维度，warehouseId 必填）。 */
  async wmsTransshipmentView(orderId: number) {
    const seed = loadSeedEnv();
    return this.empGet(
      `/api/wms/transshipment-orders/${orderId}?warehouseId=${seed.WAREHOUSE_ID}`,
    );
  }

  /** WMS 逐箱收货 { boxCount }（一次至少 1 箱）。 */
  async receiveTransshipmentBoxes(orderId: number, lineId: number, boxCount: number) {
    return this.empPost(
      `/api/wms/transshipment-orders/${orderId}/lines/${lineId}/receive-boxes`,
      { boxCount },
    );
  }

  /** WMS 按行出库/关单 { relabelQty }（未收齐 409 + SHIP_BLOCKED 留痕）。 */
  async shipTransshipmentLine(orderId: number, lineId: number, relabelQty = 0) {
    return this.empPost(`/api/wms/transshipment-orders/${orderId}/lines/${lineId}/ship-line`, {
      relabelQty,
    });
  }

  // ---------- 入库链（WP-04：预报/收货/上架/认领/退件，契约 OMS/WMS/OMP 入库面） ----------

  /** OMS 建入库预报单：body = { customerId, warehouseId, arrivalType?, trackingNo?, stagingLocationId?, lines[{productId, forecastQty}] }。 */
  async createInboundOrder(account: string, body: unknown) {
    const token = await omsToken(account);
    return this.post(`/api/oms/inbound-orders?account=${encodeURIComponent(account)}`, body, token);
  }

  async submitInboundOrder(account: string, orderId: number) {
    const token = await omsToken(account);
    return this.post(
      `/api/oms/inbound-orders/${orderId}/submit?account=${encodeURIComponent(account)}`,
      undefined,
      token,
    );
  }

  async cancelInboundOrderOms(account: string, orderId: number) {
    const token = await omsToken(account);
    return this.post(
      `/api/oms/inbound-orders/${orderId}/cancel?account=${encodeURIComponent(account)}`,
      undefined,
      token,
    );
  }

  /** OMS 侧入库单状态（与 WMS/OMP 同源 statusOf）。 */
  async omsInboundStatus(account: string, orderId: number) {
    const token = await omsToken(account);
    return this.get(`/api/oms/inbound-orders/${orderId}/status`, token);
  }

  /** OMS 客户可见差异清单（少收/超收落点，客户侧确认入口数据源）。 */
  async omsCustomerDiscrepancies(account: string, customerId: number) {
    const token = await omsToken(account);
    return this.get(`/api/oms/inbound-orders/discrepancies?customerId=${customerId}`, token);
  }

  /** OMS 客户认领单清单（待认领池中指定本客户 + 本客户已认领/已到期单）。 */
  async omsClaims(account: string, customerId: number) {
    const token = await omsToken(account);
    return this.get(`/api/oms/inbound-orders/claims?customerId=${customerId}`, token);
  }

  /** OMS 客户认领无主件。 */
  async omsClaimParcel(account: string, claimId: number, customerId: number) {
    const token = await omsToken(account);
    return this.post(
      `/api/oms/inbound-orders/claims/${claimId}/claim?customerId=${customerId}&account=${encodeURIComponent(account)}`,
      undefined,
      token,
    );
  }

  /** OMS 建产品（尺寸/重量可空——新品维护门夹具口径）。 */
  async createOmsProduct(account: string, customerId: number, body: unknown) {
    const token = await omsToken(account);
    return this.post(
      `/api/oms/products?customerId=${customerId}&account=${encodeURIComponent(account)}`,
      body,
      token,
    );
  }

  /** OMS 退件单详情（到仓状态 arrivalStatus 为 F3 口径断言面）。 */
  async omsReturnOrder(account: string, returnId: number) {
    const token = await omsToken(account);
    return this.get(`/api/oms/return-orders/${returnId}`, token);
  }

  /** OMS 退件行（清点正/次品数与处置标记）。 */
  async omsReturnLines(account: string, returnId: number) {
    const token = await omsToken(account);
    return this.get(`/api/oms/return-orders/${returnId}/lines`, token);
  }

  /** OMS 申请退货出库（仅 FBA 退件适用）。 */
  async requestReturnOutbound(account: string, returnId: number) {
    const token = await omsToken(account);
    return this.post(
      `/api/oms/return-orders/${returnId}/request-return-outbound?account=${encodeURIComponent(account)}`,
      undefined,
      token,
    );
  }

  // ----- OMP 入库监管（员工令牌） -----

  async approveInbound(orderId: number) {
    return this.empPost(`/api/omp/inbound-orders/${orderId}/approve`);
  }

  async rejectInbound(orderId: number) {
    return this.empPost(`/api/omp/inbound-orders/${orderId}/reject`);
  }

  async cancelInboundOmp(orderId: number) {
    return this.empPost(`/api/omp/inbound-orders/${orderId}/cancel`);
  }

  /**
   * OMP 完成取消（两段式第二段，backend/README §34 缺口②）：
   * CANCELLING → CANCELLED；非 CANCELLING 回 409、不存在 404。
   */
  async completeCancelInbound(orderId: number) {
    return this.empPost(`/api/omp/inbound-orders/${orderId}/complete-cancel`);
  }

  /**
   * OMP 认领到期手动触发（backend/README §34 缺口③，运维面）：
   * 与 ScheduledJobs 同一 service 方法，返回 { expiredCount }。
   */
  async runClaimExpiry() {
    return this.empPost(`/api/omp/ops/claim-expiry/run`);
  }

  async ompInboundStatus(orderId: number) {
    return this.empGet(`/api/omp/inbound-orders/${orderId}/status`);
  }

  /** OMP 单据差异清单。 */
  async ompInboundDiscrepancies(orderId: number) {
    return this.empGet(`/api/omp/inbound-orders/${orderId}/discrepancies`);
  }

  /** OMP 待补收队列（客户维度，少收差异落点）。 */
  async ompTopupQueue(customerId: number) {
    return this.empGet(`/api/omp/inbound-orders/topup-queue?customerId=${customerId}`);
  }

  // ----- WMS 入库作业（员工令牌） -----

  /** WMS 入库单行级详情 { order, lines[], discrepancies[] }。 */
  async wmsInboundDetail(orderId: number) {
    const seed = loadSeedEnv();
    return this.empGet(`/api/wms/inbound-orders/${orderId}?warehouseId=${seed.WAREHOUSE_ID}`);
  }

  /** WMS 到仓扫描（跟踪号/入库单号/箱唛号三路命中 + 无预报回 canCreateClaim）。 */
  async arrivalScan(barcode: string) {
    const seed = loadSeedEnv();
    return this.empPost(
      `/api/wms/arrival-scans?warehouseId=${seed.WAREHOUSE_ID}&barcode=${encodeURIComponent(barcode)}`,
    );
  }

  /** WMS 按行收货 { orderId, lines[{lineId, qty}], confirmOverReceipt }。 */
  async receiveInbound(orderId: number, lines: { lineId: number; qty: number }[], confirmOverReceipt = false) {
    return this.empPost('/api/wms/inbound-orders/receive', { orderId, lines, confirmOverReceipt });
  }

  /** WMS 分箱收货（boxMarkNo 箱唛；asBox=true 时整箱以箱库存形态上架）。 */
  async receiveBox(
    orderId: number,
    boxMarkNo: string,
    productId: number,
    qty: number,
    opts: { confirmOverReceipt?: boolean; boxBarcode?: string; asBox?: boolean } = {},
  ) {
    return this.empPost('/api/wms/inbound-orders/receive-box', {
      orderId,
      boxMarkNo,
      productId,
      qty,
      confirmOverReceipt: opts.confirmOverReceipt ?? false,
      ...(opts.boxBarcode !== undefined ? { boxBarcode: opts.boxBarcode } : {}),
      asBox: opts.asBox ?? false,
    });
  }

  async finishReceiving(orderId: number) {
    return this.empPost(`/api/wms/inbound-orders/${orderId}/finish-receiving`);
  }

  /** WMS 补收（少收差异闭环路径，返回补收上架单）。 */
  async receiveTopup(orderId: number, lineId: number, qty: number) {
    return this.empPost(`/api/wms/inbound-orders/${orderId}/topup?lineId=${lineId}&qty=${qty}`);
  }

  /** 入库单的上架单列表（分箱 = 每箱一张）。 */
  async putawayOrders(inboundOrderId: number) {
    return this.empGet(`/api/wms/inbound-orders/${inboundOrderId}/putaway-orders`);
  }

  async putawayLines(putawayOrderId: number) {
    return this.empGet(`/api/wms/putaway-orders/${putawayOrderId}/lines`);
  }

  /** 完成一行上架（落 locationId 库位）。 */
  async completePutawayLine(putawayOrderId: number, lineId: number, locationId: number, qty: number) {
    return this.empPost(`/api/wms/putaway-orders/${putawayOrderId}/complete-line`, {
      lineId,
      locationId,
      qty,
    });
  }

  /**
   * WMS 入库设置读（backend/README §34 缺口①）：{ warehouseId, allowOverReceipt }，
   * 无设置行默认关。
   */
  async inboundSettings() {
    const seed = loadSeedEnv();
    return this.empGet(`/api/wms/inbound-settings?warehouseId=${seed.WAREHOUSE_ID}`);
  }

  /** WMS 超收开关设置（仓库维度；开启后超收仍须收货二次确认，双闸不变）。 */
  async setOverReceipt(allowOverReceipt: boolean) {
    const seed = loadSeedEnv();
    return this.empPost('/api/wms/inbound-settings/over-receipt', {
      warehouseId: seed.WAREHOUSE_ID,
      allowOverReceipt,
    });
  }

  /**
   * WMS 箱库存查询（backend/README §34 缺口④）：客户×仓×产品维度，
   * 只回尚有箱数的行（BoxInventory：qtyBoxes / qtyPerBox / boxBarcode / status）。
   */
  async boxInventory(customerId: number, productId: number) {
    const seed = loadSeedEnv();
    return this.empGet(
      `/api/wms/inventory/boxes?customerId=${customerId}&warehouseId=${seed.WAREHOUSE_ID}&productId=${productId}`,
    );
  }

  /** WMS 拆箱转产品（整箱扣减箱库存，件数 = 箱数 × 每箱件数入产品库存；越界 400、行不存在 404）。 */
  async convertBox(boxId: number, boxes: number) {
    return this.empPost(`/api/wms/inventory/boxes/${boxId}/convert`, { boxes });
  }

  /**
   * WMS 转运选箱引导（backend/README §34 缺口⑤）：
   * { kind: BOX_FRAME | LOOSE_PRODUCT_GUIDANCE | NONE, boxInventoryIds, productLocationIds }。
   */
  async transshipmentBoxFrame(customerId: number, productId: number) {
    const seed = loadSeedEnv();
    return this.empGet(
      `/api/wms/transshipment/box-frame?customerId=${customerId}&warehouseId=${seed.WAREHOUSE_ID}&productId=${productId}`,
    );
  }

  /** WMS 新品维护队列（本仓待入库/收货中单据内未维护产品）。 */
  async pendingNewProducts() {
    const seed = loadSeedEnv();
    return this.empGet(`/api/wms/new-products/pending?warehouseId=${seed.WAREHOUSE_ID}`);
  }

  /** WMS 新品维护（补实测尺寸/重量，放行收货门）。 */
  async maintainProduct(
    productId: number,
    dims: { lengthCm: number; widthCm: number; heightCm: number; weightKg: number },
  ) {
    return this.empPost(`/api/wms/new-products/${productId}/maintain`, dims);
  }

  // ----- WMS 认领（员工令牌） -----

  /** WMS 建认领单：body = { warehouseId, trackingNo, operationType?, customerId?, stagingLocationId?, remark?, imageUrls?, expiryDate? }。 */
  async createClaim(body: unknown) {
    return this.empPost('/api/wms/claims', body);
  }

  async getClaim(claimId: number) {
    return this.empGet(`/api/wms/claims/${claimId}`);
  }

  async convertClaimToReturn(claimId: number) {
    return this.empPost(`/api/wms/claims/${claimId}/convert-to-return`);
  }

  async convertClaimToFbaInbound(claimId: number) {
    return this.empPost(`/api/wms/claims/${claimId}/convert-to-fba-inbound`);
  }

  // ----- WMS 退件作业（员工令牌） -----

  async registerReturnArrival(returnId: number) {
    return this.empPost(`/api/wms/return-orders/${returnId}/register-arrival`);
  }

  /** 退件清点（一行一次登记正/次品数）。 */
  async countReturn(returnId: number, lineId: number, goodQty: number, defectiveQty: number) {
    return this.empPost(`/api/wms/return-orders/${returnId}/count`, { lineId, goodQty, defectiveQty });
  }

  /** 结束清点（confirm=false 应被「须确认」拦截）。 */
  async closeReturnCounting(returnId: number, confirm: boolean) {
    return this.empPost(`/api/wms/return-orders/${returnId}/close-counting?confirm=${confirm}`);
  }

  /** 处理正品部分（上架正品区库位）。 */
  async processReturnGood(returnId: number, lineId: number, locationId: number) {
    return this.empPost(`/api/wms/return-orders/${returnId}/process-good`, { lineId, locationId });
  }

  /** 处理次品部分（disposition: PUTAWAY_DEFECTIVE 上架次品区 / DESTROY 走销毁申请）。 */
  async processReturnDefective(
    returnId: number,
    lineId: number,
    disposition: string,
    locationId: number,
  ) {
    return this.empPost(`/api/wms/return-orders/${returnId}/process-defective`, {
      lineId,
      disposition,
      locationId,
    });
  }

  /** 销毁申请（confirmed=false 应回 DESTRUCTION_APPROVAL_REQUIRED 口径拦截）。 */
  async requestDestruction(returnId: number, lineId: number, locationId: number, confirmed: boolean) {
    return this.empPost(`/api/wms/return-orders/${returnId}/request-destruction`, {
      lineId,
      locationId,
      confirmed,
    });
  }

  async approveDestruction(auditId: number) {
    return this.empPost(`/api/wms/destruction-audits/${auditId}/approve`);
  }

  async rejectDestruction(auditId: number) {
    return this.empPost(`/api/wms/destruction-audits/${auditId}/reject`);
  }

  /**
   * 种子次品库位 id：经 OMP 仓库→库区→库位目录按「次品区 + 非虚拟库位」
   * 解析（种子口径 DEVWH01-ZC / DEVWH01-KW02，不硬编码数字 id）。
   */
  async seedDefectiveLocationId(): Promise<number> {
    const seed = loadSeedEnv();
    const zones = await this.empGet(`/api/omp/warehouses/${seed.WAREHOUSE_ID}/zones`);
    const defective = (zones.body.data as any[]).find((z) => z.type === 'DEFECTIVE' && !z.systemVirtual);
    if (!defective) throw new Error('种子仓未找到次品库区');
    const locations = await this.empGet(`/api/omp/zones/${defective.id}/locations`);
    const loc = (locations.body.data as any[]).find((l) => !l.systemVirtual && l.enabled);
    if (!loc) throw new Error('种子次品库区未找到可用库位');
    return loc.id as number;
  }

  // ---------- 库存内核（WP-03：移库 / 盘点 / 流水重演 / 主数据目录） ----------

  /** OMP 建库区（FIFO 多行造数用：场景自建正品库区，避免动种子库区结构）。 */
  async createZone(warehouseId: number, code: string, type: 'POSITIVE' | 'DEFECTIVE') {
    return this.empPost(`/api/omp/warehouses/${warehouseId}/zones`, { code, type });
  }

  /** OMP 仓库库区目录。 */
  async listZones(warehouseId: number) {
    return this.empGet(`/api/omp/warehouses/${warehouseId}/zones`);
  }

  /** OMP 建库位（systemVirtual=false 普通库位）。 */
  async createLocation(zoneId: number, code: string) {
    return this.empPost(`/api/omp/zones/${zoneId}/locations`, { code, systemVirtual: false });
  }

  /** OMP 库区库位目录。 */
  async listLocations(zoneId: number) {
    return this.empGet(`/api/omp/zones/${zoneId}/locations`);
  }

  /**
   * WMS 建移库单（两段式第一步）：源行总量/可用即时扣出、在途量由移库单
   * 承载（不进任何账本行）；返回 TransferOrder{ status: IN_TRANSIT, ... }。
   */
  async createTransfer(fromInventoryId: number, toLocationId: number, qty: number, docNo?: string) {
    return this.empPost('/api/wms/inventory/transfers', {
      fromInventoryId,
      toLocationId,
      qty,
      ...(docNo !== undefined ? { docNo } : {}),
    });
  }

  /** WMS 完成移库（第二步）：落目标库位行，目标质量按目标库区类型定死。 */
  async completeTransfer(transferId: number) {
    return this.empPost(`/api/wms/inventory/transfers/${transferId}/complete`);
  }

  /** WMS 发起盘点（scopeType: PRODUCT / LOCATION；有锁定库存也允许开始，行即时冻结）。 */
  async startStocktake(
    customerId: number,
    scopeType: 'PRODUCT' | 'LOCATION',
    productId?: number,
    locationId?: number,
  ) {
    const seed = loadSeedEnv();
    return this.empPost('/api/wms/inventory/stocktakes', {
      customerId,
      warehouseId: seed.WAREHOUSE_ID,
      scopeType,
      ...(productId !== undefined ? { productId } : {}),
      ...(locationId !== undefined ? { locationId } : {}),
    });
  }

  /** WMS 提交盘点（入参 inventoryId → 实盘数 映射；差异即时落账）。 */
  async submitStocktake(stocktakeId: number, countedByInventoryId: Record<number, number>) {
    return this.empPost(`/api/wms/inventory/stocktakes/${stocktakeId}/submit`, countedByInventoryId);
  }

  /** WMS 取消盘点（解冻全部范围内行，不落账）。 */
  async cancelStocktake(stocktakeId: number) {
    return this.empPost(`/api/wms/inventory/stocktakes/${stocktakeId}/cancel`);
  }

  /** OMP 流水重演总量（某库存行 Σdelta_total，与账本 qty_total 对账）。 */
  async replayTotal(inventoryId: number) {
    return this.empGet(`/api/omp/inventory/replay-total?inventoryId=${inventoryId}`);
  }

  // ---------- 库存查询/调整面（WMS v1.0.12/v1.0.13；backend/README §35/§36） ----------

  /** WMS 库位库存列表（账本行粒度；warehouseId 必填，余筛选可选，分页 {items,total,page,size}）。 */
  async locationStock(
    warehouseId: number,
    opts: { customerId?: number; productId?: number; locationId?: number; page?: number; size?: number } = {},
  ) {
    const q = new URLSearchParams({ warehouseId: String(warehouseId) });
    if (opts.customerId !== undefined) q.set('customerId', String(opts.customerId));
    if (opts.productId !== undefined) q.set('productId', String(opts.productId));
    if (opts.locationId !== undefined) q.set('locationId', String(opts.locationId));
    if (opts.page !== undefined) q.set('page', String(opts.page));
    if (opts.size !== undefined) q.set('size', String(opts.size));
    return this.empGet(`/api/wms/inventory/location-stock?${q}`);
  }

  /** WMS 库存流水列表（warehouseId 必填；productId/docNo/type/时间窗可选，id 降序分页）。 */
  async inventoryTransactionsList(
    warehouseId: number,
    opts: { productId?: number; docNo?: string; type?: string; page?: number; size?: number } = {},
  ) {
    const q = new URLSearchParams({ warehouseId: String(warehouseId) });
    if (opts.productId !== undefined) q.set('productId', String(opts.productId));
    if (opts.docNo !== undefined) q.set('docNo', opts.docNo);
    if (opts.type !== undefined) q.set('type', opts.type);
    if (opts.page !== undefined) q.set('page', String(opts.page));
    if (opts.size !== undefined) q.set('size', String(opts.size));
    return this.empGet(`/api/wms/inventory/transactions?${q}`);
  }

  /** WMS 库存调整提交（TC-WP03-008；docNo 省略时服务端生成）。 */
  async adjustInventory(inventoryId: number, delta: number, docNo?: string) {
    return this.empPost('/api/wms/inventory/adjustments', {
      inventoryId,
      delta,
      ...(docNo !== undefined ? { docNo } : {}),
    });
  }

  /** WMS 调整记录列表（流水 type=ADJUST 子集；warehouseId 必填，productId/docNo 可选）。 */
  async listAdjustments(
    warehouseId: number,
    opts: { productId?: number; docNo?: string; page?: number; size?: number } = {},
  ) {
    const q = new URLSearchParams({ warehouseId: String(warehouseId) });
    if (opts.productId !== undefined) q.set('productId', String(opts.productId));
    if (opts.docNo !== undefined) q.set('docNo', opts.docNo);
    if (opts.page !== undefined) q.set('page', String(opts.page));
    if (opts.size !== undefined) q.set('size', String(opts.size));
    return this.empGet(`/api/wms/inventory/adjustments?${q}`);
  }

  /** WMS 盘点单详情（{ order, lines[] }：bookQty/countedQty/diffQty 留痕；不存在/跨租户 404）。 */
  async stocktakeDetail(stocktakeId: number) {
    return this.empGet(`/api/wms/inventory/stocktakes/${stocktakeId}`);
  }

  /** WMS 产品目录（按仓可见客户范围；warehouseId 必填，customerId 可选，范围外回空列）。 */
  async wmsProducts(warehouseId: number, customerId?: number) {
    const q = new URLSearchParams({ warehouseId: String(warehouseId) });
    if (customerId !== undefined) q.set('customerId', String(customerId));
    return this.empGet(`/api/wms/products?${q}`);
  }

  /** WMS 库位目录（按仓扁平目录，含系统虚拟库位；warehouseId 必填）。 */
  async wmsLocations(warehouseId: number) {
    return this.empGet(`/api/wms/locations?warehouseId=${warehouseId}`);
  }

  /** OMP 入库单列表（租户维度；status/customerId/warehouseId 可选筛选，分页 {items,total,page,size}）。 */
  async ompInboundOrders(
    opts: { status?: string; customerId?: number; warehouseId?: number; page?: number; size?: number } = {},
  ) {
    const q = new URLSearchParams();
    if (opts.status !== undefined) q.set('status', opts.status);
    if (opts.customerId !== undefined) q.set('customerId', String(opts.customerId));
    if (opts.warehouseId !== undefined) q.set('warehouseId', String(opts.warehouseId));
    if (opts.page !== undefined) q.set('page', String(opts.page));
    if (opts.size !== undefined) q.set('size', String(opts.size));
    const qs = q.toString();
    return this.empGet(`/api/omp/inbound-orders${qs ? `?${qs}` : ''}`);
  }

  /** OMP 产品目录（租户维度轻量目录；customerId 可选，不存在/跨租户 404）。 */
  async ompProducts(customerId?: number) {
    const qs = customerId !== undefined ? `?customerId=${customerId}` : '';
    return this.empGet(`/api/omp/products${qs}`);
  }

  /** OMP 建仓库（TC-WP03-004 隔离造数：FIFO 多行场景自建仓，避免动种子仓目录结构）。 */
  async createWarehouse(body: {
    code: string;
    name: string;
    currency: string;
    timezone: string;
    address?: string;
  }) {
    return this.empPost('/api/omp/warehouses', body);
  }

  /** WMS 入库单行级详情（显式仓库版：非种子仓单据用）。 */
  async wmsInboundDetailIn(orderId: number, warehouseId: number) {
    return this.empGet(`/api/wms/inbound-orders/${orderId}?warehouseId=${warehouseId}`);
  }

  /** 库存汇总（显式仓库版：非种子仓断言用）。 */
  async stockSummaryIn(customerId: number, warehouseId: number, productId: number) {
    return this.empGet(
      `/api/wms/inventory/stock?customerId=${customerId}&warehouseId=${warehouseId}&productId=${productId}`,
    );
  }

  /** OMS 建单（显式仓库版：出库单体 warehouseId 覆盖种子仓）。 */
  async createOutboundOrderIn(
    account: string,
    customerId: number,
    warehouseId: number,
    productId: number,
    qty: number,
  ) {
    const token = await omsToken(account);
    const body = { ...this.outboundOrderBody(customerId, productId, qty), warehouseId };
    return this.post(
      `/api/oms/outbound-orders?account=${encodeURIComponent(account)}`,
      body,
      token,
    );
  }

  /** OMS 新建退件单（type=PROVIDER 应被 MANUAL_CREATE_FORBIDDEN 拦截）。 */
  async createReturnOrder(account: string, body: unknown) {
    const token = await omsToken(account);
    return this.post(
      `/api/oms/return-orders?account=${encodeURIComponent(account)}`,
      body,
      token,
    );
  }

  async weighOrder(orderId: number, actualWeightKg: number) {
    return this.empPost(`/api/wms/outbound-orders/${orderId}/weigh`, { actualWeightKg });
  }

  async packOrder(orderId: number, parcels: unknown[]) {
    return this.empPost(`/api/wms/outbound-orders/${orderId}/pack`, parcels);
  }

  async completeOutbound(orderId: number) {
    return this.empPost(`/api/wms/outbound-orders/${orderId}/complete`);
  }

  async quickCompleteOutbound(orderId: number) {
    return this.empPost(`/api/wms/outbound-orders/${orderId}/quick-complete`);
  }

  /** OMP 客户状态流转（target: ACTIVE / DISABLED）。 */
  async setCustomerStatus(customerId: number, target: 'ACTIVE' | 'DISABLED') {
    return this.empPost(`/api/omp/customers/${customerId}/status`, { target });
  }

  // ------------------------------------------------------------ 物流费引擎（WP-08，B6 卷）
  // 分区方案 / 运费模板 / 物流费快照 / 段表导入 / 附加费 / 外挂燃油费率表的共享调用
  // （契约 OMP freight 面）。与既有卷同口径：只封装调用与原文返回，断言归 step。
  // 注：方案↔物流费关联 / 分区参数 / OMS 试算在 B6 时点只有服务层、无 REST
  // 端点（缺口①②③）；已随物流费端点补齐包落地（backend/README §40），
  // 对应方法在本段末尾「物流费端点补齐（第 27 轮补转）」。

  /** 保存分区方案（全量替换分区行）→ { scheme, warnings }（空邮编行保存报警在 warnings）。 */
  saveZoneScheme(body: Record<string, unknown>) {
    return this.empPost('/api/omp/freight/zone-schemes', body);
  }

  /** 分区方案快速导入（行口径经控制器拼为文本后由服务层解析）→ { scheme, warnings }。 */
  quickImportZoneScheme(body: Record<string, unknown>) {
    return this.empPost('/api/omp/freight/zone-schemes/quick-import', body);
  }

  /** 分区方案行列表。 */
  listZoneSchemeRows(schemeId: number) {
    return this.empGet(`/api/omp/freight/zone-schemes/${schemeId}/rows`);
  }

  /** 保存运费模板（templateId 空 = 新建）→ 模板实体。 */
  saveFreightTemplate(body: Record<string, unknown>) {
    return this.empPost('/api/omp/freight/templates', body);
  }

  /** 运费模板详情（实体直出：method/unitSystem/divisor/carryStep 等配置回读面）。 */
  getFreightTemplate(id: number) {
    return this.empGet(`/api/omp/freight/templates/${id}`);
  }

  /** 模板段表导入（整文件原子校验）→ { rowsWritten, bandsWritten }；失败原文返回。 */
  importTemplateBands(id: number, body: Record<string, unknown>) {
    return this.empPost(`/api/omp/freight/templates/${id}/bands/import`, body);
  }

  /** 从模板生成物流费（深拷贝快照）→ 物流费实体（含 sourceTemplateId）。 */
  createFreightFromTemplate(body: Record<string, unknown>) {
    return this.empPost('/api/omp/freight/freights/from-template', body);
  }

  /** 直建物流费 → 物流费实体。 */
  createFreightDirect(body: Record<string, unknown>) {
    return this.empPost('/api/omp/freight/freights', body);
  }

  /** 物流费详情（实体直出：method/unitSystem/divisor/weightCarry/carryStep/minBillingWeight 等）。 */
  getFreight(id: number) {
    return this.empGet(`/api/omp/freight/freights/${id}`);
  }

  /** 替换物流费分区行快照（不回写分区方案）→ { freight, affectedPlanCodes }。 */
  replaceFreightZoneRows(id: number, rows: Record<string, unknown>[]) {
    return this.empPost(`/api/omp/freight/freights/${id}/zone-rows`, rows);
  }

  /** 物流费段表（按分区聚合）→ Map<zoneCode, FreightBand[]>。 */
  getFreightBands(id: number) {
    return this.empGet(`/api/omp/freight/freights/${id}/bands`);
  }

  /** 物流费段表导入（同模板导入口径）→ { rowsWritten, bandsWritten }；失败原文返回。 */
  importFreightBands(id: number, body: Record<string, unknown>) {
    return this.empPost(`/api/omp/freight/freights/${id}/bands/import`, body);
  }

  /** 与来源模板的同步状态 → { status: SYNCED/OUT_OF_SYNC/NO_TEMPLATE, summary }。 */
  freightSyncStatus(id: number) {
    return this.empGet(`/api/omp/freight/freights/${id}/sync-status`);
  }

  /** 从模板一键同步 → { freight, affectedPlanCodes }。 */
  syncFreightFromTemplate(id: number) {
    return this.empPost(`/api/omp/freight/freights/${id}/sync-from-template`, {});
  }

  /** 保存附加费（每次新建；含日期窗/省州表/互斥组/外挂燃油字段）→ { freight, affectedPlanCodes }。 */
  saveSurcharge(body: Record<string, unknown>) {
    return this.empPost('/api/omp/freight/surcharges', body);
  }

  /** 新建外挂燃油费率表 → 费率表实体。 */
  createFuelRateTable(body: Record<string, unknown>) {
    return this.empPost('/api/omp/freight/fuel-rate-tables', body);
  }

  /** 追加费率行（只追加不改；期间重叠回 400）→ 费率行实体。 */
  appendFuelRateRow(tableId: number, body: Record<string, unknown>) {
    return this.empPost(`/api/omp/freight/fuel-rate-tables/${tableId}/rows`, body);
  }

  /** 费率行列表。 */
  listFuelRateRows(tableId: number) {
    return this.empGet(`/api/omp/freight/fuel-rate-tables/${tableId}/rows`);
  }

  // ------------------------------------------------------------ 物流费端点补齐（WP-08 第 27 轮补转）
  // backend/README §40：方案↔物流费关联 / 分区参数 / OMS 试算 / 物流费列表 /
  // 附加费回读（B6 缺口①②③销项后的 REST 面，契约 OMP v1.0.11 / OMS v1.0.11）。
  // 与既有卷同口径：只封装调用与原文返回，断言归 step。

  /** 方案挂载物流费 → PlanFreight；重复挂载/同渠道他费回 400 明示。 */
  attachPlanFreight(planId: number, freightId: number) {
    return this.empPost(`/api/omp/pricing-plans/${planId}/freights`, { freightId });
  }

  /** 方案挂载清单 → List<PlanFreight>（方案不存在回 400 明示，不以空列冒充）。 */
  listPlanFreights(planId: number) {
    return this.empGet(`/api/omp/pricing-plans/${planId}/freights`);
  }

  /** 方案解绑物流费 → 被解绑的挂载行；未挂载回 400 明示。 */
  detachPlanFreight(planId: number, freightId: number) {
    return this.empDelete(`/api/omp/pricing-plans/${planId}/freights/${freightId}`);
  }

  /** 保存模板分区参数（公式型 B/P/M、首续重 F0/首重价/续重单价；同分区 upsert）。 */
  saveTemplateZoneParam(templateId: number, body: Record<string, unknown>) {
    return this.empPost(`/api/omp/freight/templates/${templateId}/zone-params`, body);
  }

  /** 模板分区参数回读。 */
  listTemplateZoneParams(templateId: number) {
    return this.empGet(`/api/omp/freight/templates/${templateId}/zone-params`);
  }

  /** 保存物流费分区参数（口径同模板侧；从模板生成时随快照深拷贝）。 */
  saveFreightZoneParam(freightId: number, body: Record<string, unknown>) {
    return this.empPost(`/api/omp/freight/freights/${freightId}/zone-params`, body);
  }

  /** 物流费分区参数回读。 */
  listFreightZoneParams(freightId: number) {
    return this.empGet(`/api/omp/freight/freights/${freightId}/zone-params`);
  }

  /** 物流费列表（租户维度、id 升序）。 */
  listFreights() {
    return this.empGet('/api/omp/freight/freights');
  }

  /** 物流费附加费回读 → List<SurchargeView{surcharge, windows, provinceRates}>（物流费不存在回 400）。 */
  listFreightSurcharges(freightId: number) {
    return this.empGet(`/api/omp/freight/freights/${freightId}/surcharges`);
  }

  /** OMS 试算（与 OMP 试算/实扣同源 BillingTrialService；客户范围守卫：他人客户 403、账号不存在 404）。 */
  async omsTrialOutbound(account: string, body: Record<string, unknown>) {
    const token = await omsToken(account);
    return this.post(`/api/oms/billing/trial?account=${encodeURIComponent(account)}`, body, token);
  }

  // ------------------------------------------------------------ 费用单收口（WP-09，B7 卷）
  // 账单全链 / 核销同步 / 导出任务 / 充值审核修正 / 手动调整 / 重新计费 /
  // 余额流水双面同源（契约 OMP §账单面 + OMS billing 面）。
  // 与既有卷同口径：只封装调用与原文返回，断言归 step。

  /** 可出账费用单（BILLED 未出账，账单生成选单面）。 */
  billableDocuments(customerId: number) {
    return this.empGet(`/api/omp/bills/billable-documents?customerId=${customerId}`);
  }

  /** 生成账单（生成即费用单转 POSTED 出账；调整金额在此时合并过账）。 */
  createBill(customerId: number, feeDocIds: number[]) {
    return this.empPost('/api/omp/bills', { customerId, feeDocIds });
  }

  /** OMP 账单列表（含未审核，运营口径）。 */
  listBillsOmp(customerId: number) {
    return this.empGet(`/api/omp/bills?customerId=${customerId}`);
  }

  /** OMP 账单详情（状态/总额/已核销额/核销进度 writeOffState 本体）。 */
  getBill(id: number) {
    return this.empGet(`/api/omp/bills/${id}`);
  }

  /** 账单内费用单清单。 */
  billDocuments(id: number) {
    return this.empGet(`/api/omp/bills/${id}/documents`);
  }

  /** 审核账单（审核后 OMS 可见、状态转对账中）。 */
  auditBill(id: number) {
    return this.empPost(`/api/omp/bills/${id}/audit`, {});
  }

  /** 核销账单（可部分；核满转已核销，超额拦截；核销状态同步 OMS）。 */
  writeOffBill(id: number, amount: number) {
    return this.empPost(`/api/omp/bills/${id}/write-off`, { amount });
  }

  /** 废弃账单（仅未对账/对账中；费用单回滚未出账、调整过账冲回）。 */
  discardBill(id: number) {
    return this.empPost(`/api/omp/bills/${id}/discard`, {});
  }

  /** 导出账单（任务中心异步执行；响应为任务记录，成功含 fileName 与 base64 fileContent）。 */
  exportBill(id: number) {
    return this.empPost(`/api/omp/bills/${id}/export`, {});
  }

  /** OMS 账单列表（仅 OMP 审核后可见；核销状态/金额随账单本体同步）。 */
  async omsListBills(account: string, customerId: number) {
    const token = await omsToken(account);
    return this.get(`/api/oms/billing/bills?customerId=${customerId}`, token);
  }

  /** OMS 确认账单（已对账终态、不可逆）。 */
  async omsConfirmBill(account: string, id: number) {
    const token = await omsToken(account);
    return this.post(
      `/api/oms/billing/bills/${id}/confirm?account=${encodeURIComponent(account)}`,
      undefined,
      token,
    );
  }

  /** OMS 本客户费用单列表（状态显式口径的客户侧读面）。 */
  async omsFeeDocuments(account: string, customerId: number) {
    const token = await omsToken(account);
    return this.get(`/api/oms/billing/fee-documents?customerId=${customerId}`, token);
  }

  /** OMS 余额（按币种，默认 USD）。 */
  async omsBalance(account: string, customerId: number, currency = 'USD') {
    const token = await omsToken(account);
    return this.get(
      `/api/oms/billing/balance?customerId=${customerId}&currency=${currency}`,
      token,
    );
  }

  /** OMS 资金流水（与 OMP 同读 bl_balance_flow 一表，逐项同源）。 */
  async omsFlows(account: string, customerId: number) {
    const token = await omsToken(account);
    return this.get(`/api/oms/billing/flows?customerId=${customerId}`, token);
  }

  /** OMP 客户余额（按币种，默认 USD）。 */
  ompBalance(customerId: number, currency = 'USD') {
    return this.empGet(`/api/omp/balances?customerId=${customerId}&currency=${currency}`);
  }

  /** OMP 客户资金流水（行级 4 位舍入，D0008：显示=结算=实扣）。 */
  ompFlows(customerId: number) {
    return this.empGet(`/api/omp/balances/flows?customerId=${customerId}`);
  }

  /** 费用单手动调整（仅 BILLED 可调；feeItemId 指向 VALUE_ADDED 增值项勾选，或人工增减行）。 */
  adjustFeeDocument(id: number, body: { feeItemId?: number; name: string; amount: number }) {
    return this.empPost(`/api/omp/fee-documents/${id}/adjustments`, body);
  }

  /** 费用单重新计费（任务中心异步执行；响应为任务记录，失败原因在 failureReason）。 */
  recalculateFeeDocument(id: number) {
    return this.empPost(`/api/omp/fee-documents/${id}/recalculate`, {});
  }

  /** 任务中心列表（可按 type 过滤：BILL_EXPORT / RECALCULATION）。 */
  listTasks(type?: string) {
    return this.empGet(`/api/omp/tasks${type ? `?type=${encodeURIComponent(type)}` : ''}`);
  }

  /** 任务详情（status SUCCESS / FAILED；失败原因 failureReason）。 */
  getTask(id: number) {
    return this.empGet(`/api/omp/tasks/${id}`);
  }

  /** 充值审核前修正（仅 PENDING：OCR 误读的人工修正面——改金额/流水号）。 */
  correctRecharge(id: number, body: Record<string, unknown>) {
    return this.empPost(`/api/omp/recharges/${id}/correct`, body);
  }

  /** 驳回充值（终态、不入账、无回滚动作）。 */
  rejectRecharge(id: number) {
    return this.empPost(`/api/omp/recharges/${id}/reject`, {});
  }

  // ------------------------------------------------------------ 平台地基（WP-01，B8 卷）
  // 租户/账号/权限面的共享调用（契约 OMP §1/§2、OMS §1 面）。
  // 与既有卷同口径：本层只封装调用与原文返回，不做断言（断言归 step）。

  /** OMP 建平台角色：权限入参为目录代码，服务端按权限树级联展开后落库，展开集原文返回。 */
  createPlatformRole(body: { name: string; ompPermissions?: string[]; wmsPermissions?: string[] }) {
    return this.empPost('/api/omp/roles', body);
  }

  /** OMP 建客户：系统生成代码 + 同步建 OMS 管理员账号；管理员账号重复等拦截原文返回。 */
  createCustomer(body: Record<string, unknown>) {
    return this.empPost('/api/omp/customers', body);
  }

  // ------------------------------------------------------------ 主数据（WP-02，B9 卷）
  // 仓库 / 客户 / 产品 / 库区库位主数据面的共享调用（契约 OMP §1/§2、
  // OMS §2 面）。与既有卷同口径：只封装调用与原文返回，断言归 step。
  // 注：产品 update/delete/retire/approve/reject/combo、箱型、店铺在
  // 本批时点只有服务层、无 REST 端点（FEATURE-MAP B9 缺口登记）。

  /** 员工令牌 PUT（仓库更新等 PUT 面的统一入口）。 */
  async empPut<T = any>(path: string, jsonBody?: unknown) {
    return this.request<T>('PUT', path, jsonBody, await employeeToken());
  }

  /** OMP 更新仓库（code/currency ★不可改；enabled 停用/启用走本面）。 */
  updateWarehouse(id: number, body: Record<string, unknown>) {
    return this.empPut(`/api/omp/warehouses/${id}`, body);
  }

  /** OMP 仓库全量列表（含停用仓——历史单据可查口径的数据面）。 */
  listWarehouses() {
    return this.empGet('/api/omp/warehouses');
  }

  /** OMS 本客户产品列表（实体全量：含审核状态/驳回原因/废弃标记）。 */
  async omsProducts(account: string, customerId: number) {
    const token = await omsToken(account);
    return this.get(`/api/oms/products?customerId=${customerId}`, token);
  }

  /** OMS 个人中心（F5 口径）：以账号本人令牌调用，account 参数与令牌账号一致（服务端核对）。 */
  async omsProfile(account: string) {
    const token = await omsToken(account);
    return this.get(`/api/oms/profile?account=${encodeURIComponent(account)}`, token);
  }

  /** OMS 产品库存报表（TC-WP01-005 的服务端权限校验落点：菜单隐藏 ≠ 权限）。 */
  async omsReportStock(account: string) {
    const token = await omsToken(account);
    return this.get(`/api/oms/report/stock?account=${encodeURIComponent(account)}`, token);
  }

  /** OMS 会话装配（GET /api/oms/auth/me）：账号本人 + 角色菜单权限 + 有效仓库范围 + 客户视图。 */
  async omsMe(account: string) {
    const token = await omsToken(account);
    return this.omsMeWithToken(token);
  }

  /** 以指定令牌原件调 OMS /me（停用后旧令牌失效断言专用，不走账号令牌缓存）。 */
  omsMeWithToken(token: string) {
    return this.get('/api/oms/auth/me', token);
  }

  /**
   * OMS 单步登录原文尝试（不经 lib/auth 的断言封装）：登录端点为公开路径，
   * 以 X-Tenant-Id 作租户定位（与 lib/auth.login 同口径），响应原文返回——
   * 停用拦截（403 ACCOUNT_DISABLED）与错密（401 AUTH_FAILED）断言面。
   */
  async omsLoginRaw(
    account: string,
    password: string,
    deviceId?: string,
  ): Promise<ApiResult> {
    const resp = await fetch(`${this.base}/api/oms/auth/login`, {
      method: 'POST',
      headers: {
        'X-Tenant-Id': String(this.tenantId),
        'Content-Type': 'application/json',
      },
      body: JSON.stringify({
        account,
        password,
        ...(deviceId ? { deviceId } : {}),
      }),
    });
    const text = await resp.text();
    let body: ApiResult['body'];
    try {
      body = JSON.parse(text);
    } catch {
      body = { message: text };
    }
    return { status: resp.status, body };
  }

  /**
   * 种子正品库位 id：经 OMP 仓库→库区→库位目录按「正品区 + 非虚拟库位」
   * 解析（种子口径 DEVWH01-ZP / DEVWH01-KW01，不硬编码数字 id）。
   */
  async seedPositiveLocationId(): Promise<number> {
    const seed = loadSeedEnv();
    const zones = await this.empGet(`/api/omp/warehouses/${seed.WAREHOUSE_ID}/zones`);
    const positive = (zones.body.data as any[]).find((z) => z.type === 'POSITIVE' && !z.systemVirtual);
    if (!positive) throw new Error('种子仓未找到正品库区');
    const locations = await this.empGet(`/api/omp/zones/${positive.id}/locations`);
    const loc = (locations.body.data as any[]).find((l) => !l.systemVirtual && l.enabled);
    if (!loc) throw new Error('种子正品库区未找到可用库位');
    return loc.id as number;
  }
}
