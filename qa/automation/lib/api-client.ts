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

  /** OMS 出库单列表（客户维度由账号归属定；行形 { order, waveCode }，契约 OMS v1.0.19+）。 */
  async omsOutboundList(account: string) {
    const token = await omsToken(account);
    return this.get(
      `/api/oms/outbound-orders?account=${encodeURIComponent(account)}`,
      token,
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

  /** OMS 充值带 Idempotency-Key（backend §122，契约 OMS v1.0.36；第 89 轮）。 */
  async submitRechargeIdempotent(
    account: string, customerId: number, body: Record<string, unknown>, key?: string,
  ) {
    const token = await omsToken(account);
    const resp = await fetch(
      `${this.base}/api/oms/billing/recharges?account=${encodeURIComponent(account)}&customerId=${customerId}`,
      {
        method: 'POST',
        headers: {
          Authorization: `Bearer ${token}`,
          'Content-Type': 'application/json',
          ...(key !== undefined ? { 'Idempotency-Key': key } : {}),
        },
        body: JSON.stringify(body),
      },
    );
    const text = await resp.text();
    let parsed: any;
    try { parsed = JSON.parse(text); } catch { parsed = { message: text }; }
    return { status: resp.status, body: parsed };
  }

  // ----- 充值凭证文件体（backend §125，契约 OMS v1.0.37 / OMP v1.0.51；第 92 轮） -----

  /** OMS 上传充值凭证（multipart 单文件 file，账号定归属）。 */
  async uploadRechargeVoucher(account: string, rechargeId: number, fileName: string, bytes: Buffer) {
    const form = new FormData();
    form.append('file', new Blob([new Uint8Array(bytes)]), fileName);
    const resp = await fetch(
      `${this.base}/api/oms/billing/recharges/${rechargeId}/voucher?account=${encodeURIComponent(account)}`,
      { method: 'POST', headers: { Authorization: `Bearer ${await omsToken(account)}` }, body: form },
    );
    const text = await resp.text();
    let body: any;
    try { body = JSON.parse(text); } catch { body = { message: text }; }
    return { status: resp.status, body };
  }

  /** OMS 本客户凭证清单。 */
  async listRechargeVouchersOms(account: string, rechargeId: number) {
    return this.get(
      `/api/oms/billing/recharges/${rechargeId}/voucher?account=${encodeURIComponent(account)}`,
      await omsToken(account),
    );
  }

  /** OMP 审核面凭证清单。 */
  listRechargeVouchersOmp(rechargeId: number) {
    return this.empGet(`/api/omp/recharges/${rechargeId}/voucher`);
  }

  /** 凭证下载原始响应（OMS 本客户面 / OMP 审核面共用，二进制不走信封）。 */
  async downloadRechargeVoucherRaw(path: string, token: string) {
    const resp = await fetch(`${this.base}${path}`, {
      headers: { Authorization: `Bearer ${token}` },
    });
    const bytes = Buffer.from(await resp.arrayBuffer());
    const headers: Record<string, string> = {};
    resp.headers.forEach((v, k) => { headers[k.toLowerCase()] = v; });
    let body: any;
    try { body = JSON.parse(bytes.toString('utf8')); } catch { body = undefined; }
    return { status: resp.status, headers, bytes, body };
  }

  // ----- PDA 设备与扫码面（backend §127/§128，契约 WMS v1.0.27 / OMP v1.0.52；第 93 轮） -----

  /** OMP 签发一次性绑定令牌（明文仅回一次）。 */
  issuePdaBindToken(warehouseId: number) {
    return this.empPost('/api/omp/pda/bind-tokens', { warehouseId });
  }

  /** OMP 设备列表（仓库/启停筛选、分页）。 */
  listPdaDevices(params: Record<string, string | number | boolean> = {}) {
    const qs = new URLSearchParams(
      Object.entries(params).map(([k, v]) => [k, String(v)]),
    ).toString();
    return this.empGet(`/api/omp/pda/devices${qs ? `?${qs}` : ''}`);
  }

  disablePdaDevice(id: number) {
    return this.empPost(`/api/omp/pda/devices/${id}/disable`, {});
  }

  enablePdaDevice(id: number) {
    return this.empPost(`/api/omp/pda/devices/${id}/enable`, {});
  }

  /** WMS PDA 面原始调用：员工令牌 + 可选设备双因子头（守卫探针可传错/缺凭证）。 */
  async pdaRequest(
    method: string,
    path: string,
    jsonBody?: unknown,
    device?: { deviceId?: number; credential?: string },
  ) {
    const resp = await fetch(`${this.base}${path}`, {
      method,
      headers: {
        Authorization: `Bearer ${await employeeToken()}`,
        ...(jsonBody !== undefined ? { 'Content-Type': 'application/json' } : {}),
        ...(device?.deviceId !== undefined
          ? { 'X-Pda-Device-Id': String(device.deviceId) }
          : {}),
        ...(device?.credential !== undefined
          ? { 'X-Pda-Device-Credential': device.credential }
          : {}),
      },
      body: jsonBody !== undefined ? JSON.stringify(jsonBody) : undefined,
    });
    const text = await resp.text();
    let body: any;
    try { body = JSON.parse(text); } catch { body = { message: text }; }
    return { status: resp.status, body };
  }

  /** 设备注册（一次性绑定令牌换设备凭证，凭证仅回一次）。 */
  registerPdaDevice(body: Record<string, unknown>) {
    return this.pdaRequest('POST', '/api/wms/pda/devices/register', body);
  }

  pdaHeartbeat(device: { deviceId?: number; credential?: string }, body: Record<string, unknown>) {
    return this.pdaRequest('POST', '/api/wms/pda/devices/heartbeat', body, device);
  }

  pdaResolve(device: { deviceId?: number; credential?: string }, body: Record<string, unknown>) {
    return this.pdaRequest('POST', '/api/wms/pda/scan/resolve', body, device);
  }

  pdaSubmitAction(device: { deviceId?: number; credential?: string }, body: Record<string, unknown>) {
    return this.pdaRequest('POST', '/api/wms/pda/scan/actions', body, device);
  }

  pdaBatchSync(device: { deviceId?: number; credential?: string }, actions: unknown[]) {
    return this.pdaRequest('POST', '/api/wms/pda/sync/batch', { actions }, device);
  }

  pdaNextTasks(device: { deviceId?: number; credential?: string }, warehouseId: number, limit?: number) {
    const qs = limit !== undefined ? `&limit=${limit}` : '';
    return this.pdaRequest('GET', `/api/wms/pda/tasks/next?warehouseId=${warehouseId}${qs}`, undefined, device);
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

  /** WMS 截单处理队列（省略 warehouseId = 种子仓；隔离仓造景显式传仓）。 */
  async interceptionQueue(warehouseId?: number) {
    const seed = loadSeedEnv();
    return this.empGet(
      `/api/wms/interceptions/queue?warehouseId=${warehouseId ?? seed.WAREHOUSE_ID}`,
    );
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

  /** WMS 波次真列表（backend §139，含空波次，行 {wave, orderCount}）。 */
  async listWmsWaves(warehouseId: number, status?: string) {
    const qs = status ? `&status=${encodeURIComponent(status)}` : '';
    return this.empGet(`/api/wms/waves?warehouseId=${warehouseId}${qs}`);
  }

  /** WMS 认领单真列表（backend §139，本仓定界分页）。 */
  async listWmsClaims(params: {
    warehouseId: number;
    status?: string;
    keyword?: string;
    page?: number;
    size?: number;
  }) {
    const qs = new URLSearchParams(
      Object.entries(params)
        .filter(([, v]) => v !== undefined)
        .map(([k, v]) => [k, String(v)]),
    ).toString();
    return this.empGet(`/api/wms/claims?${qs}`);
  }

  /** WMS 按仓上架单真列表（backend §139，行含 inboundDocNo/customerId）。 */
  async listWmsPutawayOrdersByWarehouse(warehouseId: number, status?: string) {
    const qs = status ? `&status=${encodeURIComponent(status)}` : '';
    return this.empGet(`/api/wms/putaway-orders?warehouseId=${warehouseId}${qs}`);
  }

  /** WMS 产品目录（backend §139 增尺寸重量四字段，未维护 null）。 */
  async wmsProductDirectory(warehouseId: number, customerId?: number) {
    const qs = customerId !== undefined ? `&customerId=${customerId}` : '';
    return this.empGet(`/api/wms/products?warehouseId=${warehouseId}${qs}`);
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
    return this.get(`/api/oms/inbound-orders/${orderId}/status?account=${encodeURIComponent(account)}`, token);
  }

  /** OMS 客户可见差异清单（少收/超收落点，客户侧确认入口数据源）。 */
  async omsCustomerDiscrepancies(account: string, customerId: number) {
    const token = await omsToken(account);
    return this.get(`/api/oms/inbound-orders/discrepancies?customerId=${customerId}`, token);
  }

  /**
   * OMS 入库单列表（客户维度，契约 OMS v1.0.14）：范围由账号归属客户在
   * 服务端定死，不接受自报 customerId；extra 仅供越权场景验证「自报参数
   * 被服务端忽略」（如自报他人 customerId 不得扩围）。
   */
  async omsInboundList(
    account: string,
    params: {
      status?: string;
      warehouseId?: number;
      keyword?: string;
      createdFrom?: string;
      createdTo?: string;
      page?: number;
      size?: number;
      extra?: Record<string, string | number>;
    } = {},
  ) {
    const token = await omsToken(account);
    const q = new URLSearchParams({ account });
    for (const [k, v] of Object.entries(params)) {
      if (k === 'extra' || v === undefined) continue;
      q.set(k, String(v));
    }
    if (params.extra) {
      for (const [k, v] of Object.entries(params.extra)) q.set(k, String(v));
    }
    return this.get(`/api/oms/inbound-orders?${q.toString()}`, token);
  }

  /** OMS 入库单行级详情（契约 OMS v1.0.14）：单头 + 行三量 + 箱明细 + 差异行；他人单据 404。 */
  async omsInboundDetail(account: string, orderId: number) {
    const token = await omsToken(account);
    return this.get(
      `/api/oms/inbound-orders/${orderId}?account=${encodeURIComponent(account)}`,
      token,
    );
  }

  /** OMS 差异客户确认（契约 OMS v1.0.14）：PENDING_CONFIRM → CONFIRMED；他人差异 404、重复确认 409。 */
  async omsConfirmDiscrepancy(account: string, discrepancyId: number) {
    const token = await omsToken(account);
    return this.post(
      `/api/oms/inbound-orders/discrepancies/${discrepancyId}/confirm?account=${encodeURIComponent(account)}`,
      undefined,
      token,
    );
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

  /** OMS 退件单详情（到仓状态 arrivalStatus 为 F3 口径断言面）。
   * 契约 OMS v1.0.19（后端 §64 定界收口）起详情须下发 account 定界，他人单 404。 */
  async omsReturnOrder(account: string, returnId: number) {
    const token = await omsToken(account);
    return this.get(
      `/api/oms/return-orders/${returnId}?account=${encodeURIComponent(account)}`,
      token,
    );
  }

  /** OMS 退件行（清点正/次品数与处置标记）。account 定界同详情（契约 OMS v1.0.19）。 */
  async omsReturnLines(account: string, returnId: number) {
    const token = await omsToken(account);
    return this.get(
      `/api/oms/return-orders/${returnId}/lines?account=${encodeURIComponent(account)}`,
      token,
    );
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

  /**
   * 处理次品部分（D0010 数据化口径，契约 WMS v1.0.15）：按 dispositionCode
   * 解析处置状态配置并执行其落点动作——PUTAWAY_DEFECTIVE 类状态须带
   * locationId（次品区库位）、RETURN_TO_MERCHANT / DISPOSE 等去向必填状态
   * 须带 destination；DISPOSE 直执回 400 指向 request-destruction 三段链；
   * 状态不存在/已停用回 400 原文。原 disposition 写死枚举入参已废止。
   */
  async processReturnDefective(
    returnId: number,
    lineId: number,
    dispositionCode: string,
    opts: { locationId?: number; destination?: string } = {},
  ) {
    return this.empPost(`/api/wms/return-orders/${returnId}/process-defective`, {
      lineId,
      dispositionCode,
      ...(opts.locationId !== undefined ? { locationId: opts.locationId } : {}),
      ...(opts.destination !== undefined ? { destination: opts.destination } : {}),
    });
  }

  // ----- 核查处置状态配置面（D0010，契约 WMS v1.0.15） -----

  /** 处置状态列表（首访懒种子三内置态；sortOrder 升序）。scope 可选筛选（v1.0.17 两面）。 */
  async listDispositionStates(scope?: string) {
    return this.empGet(`/api/wms/disposition-states${scope ? `?scope=${scope}` : ''}`);
  }

  /** 新增自定义处置状态（code 大写蛇形、租户内唯一；动作/适用部分建后不可变）。 */
  async createDispositionState(body: unknown) {
    return this.empPost('/api/wms/disposition-states', body);
  }

  /** 修改处置状态可变字段（name/billingAction/destinationRequired/sortOrder/enabled）。 */
  async updateDispositionState(id: number, body: unknown) {
    return this.empPut(`/api/wms/disposition-states/${id}`, body);
  }

  // ----- OMS 处置状态配置只读面（backend/README §61，契约 OMS v1.0.17；第 40 轮转化） -----

  /**
   * OMS 处置状态列表（客户可见六字段子集：code/name/scope/actionType/
   * enabled/sortOrder；运营侧字段不出面）。本面无 account 参数，靠 OMS
   * 令牌鉴权（与令牌账号无关，任一演示客户令牌可读）。
   */
  async omsDispositionStates(account: string, scope?: string) {
    const token = await omsToken(account);
    return this.get(`/api/oms/disposition-states${scope ? `?scope=${scope}` : ''}`, token);
  }

  /** OMS 处置面写方法/单条路径原文尝试（集合写 405、单条路径无映射 404 断言用）。 */
  async omsDispositionStatesWrite(
    account: string,
    method: 'POST' | 'PUT' | 'DELETE' | 'GET',
    id?: number,
  ) {
    const token = await omsToken(account);
    const path = id === undefined ? '/api/oms/disposition-states' : `/api/oms/disposition-states/${id}`;
    return this.request(method, path, method === 'DELETE' || method === 'GET' ? undefined : {}, token);
  }

  /** 无令牌直打 OMS 处置面（严格模式 401 断言用）。 */
  async omsDispositionStatesNoToken() {
    return this.get('/api/oms/disposition-states');
  }

  // ----- 公告模块（P0010 / 规格 §10.4，契约 OMP v1.0.22 / OMS v1.0.22；第 41 轮转化） -----
  // 发布面 = OMP 员工令牌口径；展示面 = OMS 账号令牌口径（account 定归属
  // 客户、令牌账号须与 account 一致，严格模式过滤器先行核对）。租户头由
  // 令牌会话注入（TokenAuthFilter），本层不自报。

  /** OMP 新建公告（落草稿；名称/正文 BV、受众与附件规格校验失败原文返回）。 */
  async createAnnouncement(body: unknown) {
    return this.empPost('/api/omp/announcements', body);
  }

  /** OMP 公告详情（废弃后仍可回读：废弃 ≠ 删除）。 */
  async getAnnouncement(id: number) {
    return this.empGet(`/api/omp/announcements/${id}`);
  }

  /** OMP 公告搜索（状态/名称关键字/创建时间窗均可选，创建时间倒序）。 */
  async listAnnouncements(
    params: { status?: string; keyword?: string; createdFrom?: string; createdTo?: string } = {},
  ) {
    const qs = new URLSearchParams();
    if (params.status) qs.set('status', params.status);
    if (params.keyword) qs.set('keyword', params.keyword);
    if (params.createdFrom) qs.set('createdFrom', params.createdFrom);
    if (params.createdTo) qs.set('createdTo', params.createdTo);
    const q = qs.toString();
    return this.empGet(`/api/omp/announcements${q ? `?${q}` : ''}`);
  }

  /** OMP 编辑公告（仅草稿；已发布/已废弃回 409 ILLEGAL_STATE_TRANSITION 原文）。 */
  async updateAnnouncement(id: number, body: unknown) {
    return this.empPut(`/api/omp/announcements/${id}`, body);
  }

  /** OMP 发布公告（仅草稿；publishedAt = 发布动作时刻）。 */
  async publishAnnouncement(id: number) {
    return this.empPost(`/api/omp/announcements/${id}/publish`);
  }

  /** OMP 废弃公告（草稿/已发布可废弃；已废弃为终态、重复废弃 409）。 */
  async discardAnnouncement(id: number) {
    return this.empPost(`/api/omp/announcements/${id}/discard`);
  }

  /** OMP 删除面尝试（无删除面断言用：集合/单条 DELETE 均应回 405）。 */
  async deleteAnnouncementAttempt(id?: number) {
    const token = await employeeToken();
    const path = id === undefined ? '/api/omp/announcements' : `/api/omp/announcements/${id}`;
    return this.request('DELETE', path, undefined, token);
  }

  /** OMS 公告区列表（本客户可见的已发布公告；token 可显式传入支撑子账号/错配断言）。 */
  async omsAnnouncements(account: string, token?: string) {
    return this.get(
      `/api/oms/announcements?account=${encodeURIComponent(account)}`,
      token ?? (await omsToken(account)),
    );
  }

  /** OMS 弹窗待确认集（可见集 − 本账号 ack 集）。 */
  async omsPopupPending(account: string, token?: string) {
    return this.get(
      `/api/oms/announcements/popup-pending?account=${encodeURIComponent(account)}`,
      token ?? (await omsToken(account)),
    );
  }

  /** OMS 弹窗确认回写（账号维度落痕、重复确认幂等；不可见/不存在回 404）。 */
  async omsAckAnnouncement(account: string, id: number, token?: string) {
    return this.post(
      `/api/oms/announcements/${id}/ack?account=${encodeURIComponent(account)}`,
      undefined,
      token ?? (await omsToken(account)),
    );
  }

  /** 无令牌直打 OMS 公告面（严格模式 401 断言用）。 */
  async omsAnnouncementsNoToken(account: string) {
    return this.get(`/api/oms/announcements?account=${encodeURIComponent(account)}`);
  }

  // ----- 公告附件文件体（D0014，契约 OMP/OMS v1.0.26；第 55 轮转化） -----
  // 上传/移除/追溯下载为服务端真权限校验面（OMP-7.2.3/7.2.6、7.2.1），
  // qaauto 角色无 OMP-7 节点——调用方须显式传具公告权限员工令牌。

  /** OMP 草稿附件上传（multipart 单文件 file；token 缺省 qaauto）。 */
  async uploadAnnouncementAttachment(
    announcementId: number,
    fileName: string,
    bytes: Buffer,
    token?: string,
  ): Promise<ApiResult> {
    const form = new FormData();
    form.append('file', new Blob([new Uint8Array(bytes)]), fileName);
    const resp = await fetch(`${this.base}/api/omp/announcements/${announcementId}/attachments`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${token ?? (await employeeToken())}` },
      body: form,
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

  /** OMP 草稿附件移除（行留痕 REMOVED；已发布/已废弃 409）。 */
  async removeAnnouncementAttachment(
    announcementId: number,
    attachmentId: number,
    token?: string,
  ): Promise<ApiResult> {
    return this.request(
      'DELETE',
      `/api/omp/announcements/${announcementId}/attachments/${attachmentId}`,
      undefined,
      token ?? (await employeeToken()),
    );
  }

  /** 附件下载原始响应（OMP 追溯 / OMS 受众面共用；二进制不走信封）。 */
  async downloadAnnouncementAttachmentRaw(
    path: string,
    token: string,
  ): Promise<{ status: number; headers: Record<string, string>; bytes: Buffer; body?: any }> {
    const resp = await fetch(`${this.base}${path}`, {
      headers: { Authorization: `Bearer ${token}` },
    });
    const bytes = Buffer.from(await resp.arrayBuffer());
    const headers: Record<string, string> = {};
    resp.headers.forEach((v, k) => {
      headers[k.toLowerCase()] = v;
    });
    let body: any;
    try {
      body = JSON.parse(bytes.toString('utf8'));
    } catch {
      body = undefined;
    }
    return { status: resp.status, headers, bytes, body };
  }

  // ----- 换标工作记录（TC-WP07-013，backend/README §66，契约 WMS v1.0.20 / OMS v1.0.21；第 40 轮转化） -----

  /** WMS 建立换标作业记录（退件单须 COUNTED；守卫原文见 §66）。 */
  async createRelabelWork(body: unknown) {
    return this.empPost('/api/wms/relabel-work-records', body);
  }

  /** WMS 换标作业队列（warehouseId 必填 + status 页签筛选，省略 status = 全部）。 */
  async relabelQueue(warehouseId: number, status?: string) {
    return this.empGet(
      `/api/wms/relabel-work-records?warehouseId=${warehouseId}${status ? `&status=${status}` : ''}`,
    );
  }

  /** WMS 换标作业详情。 */
  async relabelDetail(id: number) {
    return this.empGet(`/api/wms/relabel-work-records/${id}`);
  }

  /** WMS 按退件单回查换标作业记录（不限状态）。 */
  async relabelByReturnOrder(returnOrderId: number) {
    return this.empGet(`/api/wms/relabel-work-records/by-return-order/${returnOrderId}`);
  }

  /** 推进：确认并开始处理（PENDING → TO_PICK）。 */
  async startRelabel(id: number) {
    return this.empPost(`/api/wms/relabel-work-records/${id}/start`);
  }

  /** 推进：拣货确认（TO_PICK → PROCESSING）。 */
  async pickRelabel(id: number) {
    return this.empPost(`/api/wms/relabel-work-records/${id}/pick`);
  }

  /** 推进：完成（PROCESSING → COMPLETED，录实际件数；0 = 核销完成不产生换标计费事实）。 */
  async completeRelabel(id: number, completedQty: number) {
    return this.empPost(`/api/wms/relabel-work-records/${id}/complete`, { completedQty });
  }

  /** OMS 换标作业只读列表（account 定归属客户，仅本人记录）。 */
  async omsRelabelRecords(account: string) {
    const token = await omsToken(account);
    return this.get(`/api/oms/relabel-work-records?account=${encodeURIComponent(account)}`, token);
  }

  /** OMS 换标作业只读详情（他人/不存在一律 404）。 */
  async omsRelabelDetail(account: string, id: number) {
    const token = await omsToken(account);
    return this.get(
      `/api/oms/relabel-work-records/${id}?account=${encodeURIComponent(account)}`,
      token,
    );
  }

  /** OMS 换标面写方法原文尝试（只读面 405 断言用：列表/详情路径写方法均回 405）。 */
  async omsRelabelWrite(account: string, method: 'POST' | 'PUT' | 'DELETE', id?: number) {
    const token = await omsToken(account);
    const path =
      id === undefined
        ? `/api/oms/relabel-work-records?account=${encodeURIComponent(account)}`
        : `/api/oms/relabel-work-records/${id}?account=${encodeURIComponent(account)}`;
    return this.request(method, path, method === 'DELETE' ? undefined : {}, token);
  }

  // ----- 仓库隔离面（第 43 轮转化：backend/README §68 + frontend/README §47/§48/§49） -----

  /** WMS 入库单列表（仓库维度；status 可选筛选，契约 WMS v1.0.20）。 */
  async wmsInboundList(warehouseId: number, status?: string) {
    return this.empGet(
      `/api/wms/inbound-orders?warehouseId=${warehouseId}${status ? `&status=${status}` : ''}`,
    );
  }

  /** WMS 出库处理队列（显式仓库版；行形状 { order, customerDisabled, disabledNotice, waveCode }）。 */
  async processingQueueIn(warehouseId: number) {
    return this.empGet(`/api/wms/outbound-orders/processing-queue?warehouseId=${warehouseId}`);
  }

  /** WMS 转运单列表（仓库维度台账；status 可选筛选，契约 WMS v1.0.20）。 */
  async wmsTransshipmentList(warehouseId: number, status?: string) {
    return this.empGet(
      `/api/wms/transshipment-orders?warehouseId=${warehouseId}${status ? `&status=${status}` : ''}`,
    );
  }

  /** WMS 转运单详情（显式仓库版：单据不属入参仓库回 404 NOT_FOUND「转运单不存在」）。 */
  async wmsTransshipmentViewIn(orderId: number, warehouseId: number) {
    return this.empGet(`/api/wms/transshipment-orders/${orderId}?warehouseId=${warehouseId}`);
  }

  /** OMS 当前账号菜单装配（凭令牌；管理员直通全量、子账号按角色菜单权限集过滤，契约 OMS v1.0.22）。 */
  async omsMenusWithToken(token: string) {
    return this.get('/api/oms/auth/menus', token);
  }

  // ----- 次品弃置单（D0010 已入账弃置链，契约 WMS v1.0.15） -----

  /** 弃置申请（confirmed=false 回 DESTRUCTION_APPROVAL_REQUIRED；去向必填、仅次品行、量不超可用）。 */
  async requestDefectiveDisposal(body: unknown) {
    return this.empPost('/api/wms/inventory/defective-disposals', body);
  }

  /** 弃置审批执行（出仓落 DEFECTIVE_DISPOSE 流水 + 生成弃置费用单回填 feeDocNo）。 */
  async approveDefectiveDisposal(id: number) {
    return this.empPost(`/api/wms/inventory/defective-disposals/${id}/approve`);
  }

  /** 弃置审批驳回（单据落 REJECTED 终态，库存不动）。 */
  async rejectDefectiveDisposal(id: number) {
    return this.empPost(`/api/wms/inventory/defective-disposals/${id}/reject`);
  }

  /** 弃置单详情。 */
  async getDefectiveDisposal(id: number) {
    return this.empGet(`/api/wms/inventory/defective-disposals/${id}`);
  }

  /** 弃置单列表（仓库维度，id 降序；status 可选筛选，待审批列表即弃置队列）。 */
  async listDefectiveDisposals(warehouseId: number, status?: string) {
    const q = new URLSearchParams({ warehouseId: String(warehouseId) });
    if (status !== undefined) q.set('status', status);
    return this.empGet(`/api/wms/inventory/defective-disposals?${q}`);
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

  /** WMS 移库单按仓列表（backend §142，契约 WMS v1.0.29；status 省略 = 全部，id 降序）。 */
  async listTransfers(warehouseId: number, status?: string, olderThanHours?: number) {
    const qs = status ? `&status=${encodeURIComponent(status)}` : '';
    const older = olderThanHours !== undefined ? `&olderThanHours=${olderThanHours}` : '';
    return this.empGet(`/api/wms/inventory/transfers?warehouseId=${warehouseId}${qs}${older}`);
  }

  /** WMS 取消在途移库（backend §143，契约 WMS v1.0.30）：在途量全量退回源行，终态 CANCELLED。 */
  async cancelTransfer(transferId: number) {
    return this.empPost(`/api/wms/inventory/transfers/${transferId}/cancel`);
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

  /** WMS 发起盘点（显式仓库版：隔离仓造景用；种子仓版见 startStocktake）。 */
  async startStocktakeIn(
    customerId: number,
    warehouseId: number,
    scopeType: 'PRODUCT' | 'LOCATION',
    productId?: number,
    locationId?: number,
  ) {
    return this.empPost('/api/wms/inventory/stocktakes', {
      customerId,
      warehouseId,
      scopeType,
      ...(productId !== undefined ? { productId } : {}),
      ...(locationId !== undefined ? { locationId } : {}),
    });
  }

  /**
   * WMS 盘点单列表（契约 WMS v1.0.19；backend/README §59）：warehouseId 必填
   * 维度（仓库隔离口径），status / scopeType / customerId / 创建时间窗
   * from/to 可选筛选，page 0 起、size 1~200 服务端分页，id 降序回
   * { items, total, page, size } 单头集（行明细走详情端点）。
   */
  async listStocktakes(
    warehouseId: number,
    opts: {
      status?: string;
      scopeType?: string;
      customerId?: number;
      from?: string;
      to?: string;
      page?: number;
      size?: number;
    } = {},
  ) {
    const q = new URLSearchParams({ warehouseId: String(warehouseId) });
    if (opts.status !== undefined) q.set('status', opts.status);
    if (opts.scopeType !== undefined) q.set('scopeType', opts.scopeType);
    if (opts.customerId !== undefined) q.set('customerId', String(opts.customerId));
    if (opts.from !== undefined) q.set('from', opts.from);
    if (opts.to !== undefined) q.set('to', opts.to);
    if (opts.page !== undefined) q.set('page', String(opts.page));
    if (opts.size !== undefined) q.set('size', String(opts.size));
    return this.empGet(`/api/wms/inventory/stocktakes?${q.toString()}`);
  }

  /** WMS 盘点单列表原文请求（守卫面回读：缺 warehouseId / 分页非法等，查询串原样下发）。 */
  async listStocktakesRaw(queryString: string) {
    return this.empGet(`/api/wms/inventory/stocktakes${queryString}`);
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

  /** 分区方案列表（契约缺口三面 backend §135，OMP v1.0.53：租户维度 id 升序）。 */
  listZoneSchemes() {
    return this.empGet('/api/omp/freight/zone-schemes');
  }

  /** 运费模板列表（契约缺口三面 backend §135：租户维度 id 升序）。 */
  listFreightTemplates() {
    return this.empGet('/api/omp/freight/templates');
  }

  /** 燃油费率表列表（契约缺口三面 backend §135：租户维度 id 升序）。 */
  listFuelRateTables() {
    return this.empGet('/api/omp/freight/fuel-rate-tables');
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

  /** 模板段表回读（剩余契约面 backend §136：按分区聚合；不存在/他租户回 400）。 */
  getTemplateBands(id: number) {
    return this.empGet(`/api/omp/freight/templates/${id}/bands`);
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

  /** 附加费按 id 回读（剩余契约面 backend §136：本体 + 窗口 + 省州费率；不存在/他租户回 400）。 */
  getSurcharge(id: number) {
    return this.empGet(`/api/omp/freight/surcharges/${id}`);
  }

  /** 附加费按 id 编辑（原地更新不新建；freightId 不可迁挂、子行全量替换）。 */
  updateSurcharge(id: number, body: Record<string, unknown>) {
    return this.empPost(`/api/omp/freight/surcharges/${id}`, body);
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

  /** 生成账单（生成即费用单转 POSTED 出账；调整金额在此时合并过账）。
   * generateDate 可选（契约 OMP v1.0.29，规格 §9.1）：省略 = 服务端
   * 当日，允许选今日，未来日 400；落库后读面回读。 */
  createBill(customerId: number, feeDocIds: number[], generateDate?: string) {
    return this.empPost('/api/omp/bills', {
      customerId,
      feeDocIds,
      ...(generateDate ? { generateDate } : {}),
    });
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

  /**
   * OMS 资金流水单页（backend §120 分页视图 {items,total,page,size}，
   * 与 OMP 同读 bl_balance_flow 一表，逐项同源）。
   * page/size/currency 不传时不带参，验后端默认口径。
   */
  async omsFlowsPage(
    account: string,
    customerId: number,
    opts: { page?: number; size?: number; currency?: string } = {},
  ) {
    const token = await omsToken(account);
    const q = new URLSearchParams({ customerId: String(customerId) });
    if (opts.currency !== undefined) q.set('currency', opts.currency);
    if (opts.page !== undefined) q.set('page', String(opts.page));
    if (opts.size !== undefined) q.set('size', String(opts.size));
    return this.get(`/api/oms/billing/flows?${q}`, token);
  }

  /**
   * OMS 资金流水全量（第 86 轮适配 §120 分页契约）：逐页拉齐
   * 拼接为数组 data，既有卷「全量流水」语义不变、不静默截断。
   */
  async omsFlows(account: string, customerId: number) {
    return this.allFlowPages((page) =>
      this.omsFlowsPage(account, customerId, { page, size: 200 }));
  }

  /** OMP 客户余额（按币种，默认 USD）。 */
  ompBalance(customerId: number, currency = 'USD') {
    return this.empGet(`/api/omp/balances?customerId=${customerId}&currency=${currency}`);
  }

  /** OMP 客户资金流水单页（§120 分页视图；行级 4 位舍入，D0008）。 */
  ompFlowsPage(
    customerId: number,
    opts: { page?: number; size?: number; currency?: string } = {},
  ) {
    const q = new URLSearchParams({ customerId: String(customerId) });
    if (opts.currency !== undefined) q.set('currency', opts.currency);
    if (opts.page !== undefined) q.set('page', String(opts.page));
    if (opts.size !== undefined) q.set('size', String(opts.size));
    return this.empGet(`/api/omp/balances/flows?${q}`);
  }

  /** OMP 客户资金流水全量（逐页拉齐拼接，语义同 omsFlows）。 */
  async ompFlows(customerId: number) {
    return this.allFlowPages((page) =>
      this.ompFlowsPage(customerId, { page, size: 200 }));
  }

  /** 流水分页逐页拉齐：以 total 为准收满为止，任一页失败原样返回。 */
  private async allFlowPages(
    fetchPage: (page: number) => Promise<{ status: number; body: any }>,
  ) {
    const first = await fetchPage(0);
    const data = first.body?.data;
    if (!data || !Array.isArray(data.items)) return first;
    const items = [...data.items];
    const total = Number(data.total);
    for (let page = 1; items.length < total; page += 1) {
      const res = await fetchPage(page);
      const pageData = res.body?.data;
      if (!pageData || !Array.isArray(pageData.items) || pageData.items.length === 0) {
        return res;
      }
      items.push(...pageData.items);
    }
    return { ...first, body: { ...first.body, data: items } };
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

  /** OMP 角色详情回读（契约缺口三面 backend §135：{id,name,ompPermissions[],wmsPermissions[]} 级联展开集）。 */
  getPlatformRole(id: number) {
    return this.empGet(`/api/omp/roles/${id}`);
  }

  /** OMP 角色更新（backend §135：null 维不改、非 null 权限集全量替换级联展开；重名 409/他租户 404 原文返回）。 */
  updatePlatformRole(id: number, body: Record<string, unknown>) {
    return this.empPost(`/api/omp/roles/${id}`, body);
  }

  /** OMP 建客户：系统生成代码 + 同步建 OMS 管理员账号；管理员账号重复等拦截原文返回。 */
  createCustomer(body: Record<string, unknown>) {
    return this.empPost('/api/omp/customers', body);
  }

  // ------------------------------------------------------------ 主数据（WP-02，B9 卷）
  // 仓库 / 客户 / 产品 / 库区库位主数据面的共享调用（契约 OMP §1/§2、
  // OMS §2 面）。与既有卷同口径：只封装调用与原文返回，断言归 step。
  // 注：B9 时点产品 update/delete/retire/approve/reject/combo、箱型、店铺
  // 只有服务层、无 REST 端点（FEATURE-MAP B9 缺口登记）；主数据 REST 面
  // 补齐包（契约 OMP v1.0.13 / OMS v1.0.13 / WMS v1.0.15）落地后，补转
  // 调用面见下方「主数据（WP-02 收官补转）」节。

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

  // ------------------------------------------------------------ 主数据（WP-02 收官补转）
  // 主数据 REST 面补齐包（backend/README §44.5 接法）落地后的补转调用面：
  // 产品动作面 / 箱型 / 店铺 / 来源 / 仓库业务面 / API Key 查询面。
  // 与既有卷同口径：只封装调用与原文返回，断言归 step。

  /** OMS 令牌 PUT（产品改码 / 箱型更新等 PUT 面）。 */
  async omsPut(account: string, path: string, body: unknown) {
    const token = await omsToken(account);
    return this.request('PUT', path, body, token);
  }

  /** OMS 令牌 DELETE（产品 / 箱型删除面）。 */
  async omsDelete(account: string, path: string) {
    const token = await omsToken(account);
    return this.request('DELETE', path, undefined, token);
  }

  /** OMP 仓库业务下拉（TC-WP02-001：仅启用仓）。 */
  ompBusinessWarehouses() {
    return this.empGet('/api/omp/warehouses/business');
  }

  /** OMS 仓库业务下拉（TC-WP02-001：仅启用仓，与 OMP 面同源）。 */
  async omsBusinessWarehouses(account: string) {
    const token = await omsToken(account);
    return this.get('/api/oms/warehouses/business', token);
  }

  /** OMS 更新产品（TC-WP02-003 改码腿：改 SKU 撞同客户已有回 409）。 */
  updateOmsProduct(account: string, customerId: number, id: number, body: unknown) {
    return this.omsPut(
      account,
      `/api/oms/products/${id}?customerId=${customerId}&account=${encodeURIComponent(account)}`,
      body,
    );
  }

  /** OMS 删除产品（TC-WP02-003：被库存引用回 400 仅可废弃）。 */
  deleteOmsProduct(account: string, customerId: number, id: number) {
    return this.omsDelete(
      account,
      `/api/oms/products/${id}?customerId=${customerId}&account=${encodeURIComponent(account)}`,
    );
  }

  /** OMS 废弃/恢复产品（TC-WP02-003 停用腿）。 */
  async retireOmsProduct(account: string, customerId: number, id: number, retired: boolean) {
    const token = await omsToken(account);
    return this.post(
      `/api/oms/products/${id}/retire?customerId=${customerId}&account=${encodeURIComponent(account)}`,
      { retired },
      token,
    );
  }

  /** OMP 产品审核通过（TC-WP02-004：仅待审核可流转，其余 409）。 */
  approveProduct(id: number) {
    return this.empPost(`/api/omp/products/${id}/approve`);
  }

  /** OMP 产品审核驳回（TC-WP02-004：{ reason } 必填，空回 400）。 */
  rejectProduct(id: number, reason: string) {
    return this.empPost(`/api/omp/products/${id}/reject`, { reason });
  }

  /** OMS 入库可选产品面（TC-WP02-004：仅已审核且未废弃）。 */
  async approvableProducts(account: string, customerId: number) {
    const token = await omsToken(account);
    return this.get(`/api/oms/products/approvable-for-inbound?customerId=${customerId}`, token);
  }

  /** OMS 新建组合产品（TC-WP02-005：components=[{componentProductId, qtyPerCombo}]）。 */
  async createComboProduct(account: string, customerId: number, body: unknown) {
    const token = await omsToken(account);
    return this.post(
      `/api/oms/products/combo?customerId=${customerId}&account=${encodeURIComponent(account)}`,
      body,
      token,
    );
  }

  /** OMS 组合展开（TC-WP02-005：qty 件 → 子件 id → 所需总量；普通产品恒等展开）。 */
  async expandProduct(account: string, customerId: number, id: number, qty: number) {
    const token = await omsToken(account);
    return this.get(`/api/oms/products/${id}/expand?customerId=${customerId}&qty=${qty}`, token);
  }

  /** OMS 客户 API Key 查询面（TC-WP02-002 转正：secret 只回长度 + 固定掩码）。 */
  async omsApiKeys(account: string, customerId: number) {
    const token = await omsToken(account);
    return this.get(`/api/oms/api-keys?customerId=${customerId}`, token);
  }

  /** OMS 新建箱型（TC-WP02-008：条码客户内唯一，撞码 409）。 */
  async createBoxType(account: string, customerId: number, body: unknown) {
    const token = await omsToken(account);
    return this.post(
      `/api/oms/box-types?customerId=${customerId}&account=${encodeURIComponent(account)}`,
      body,
      token,
    );
  }

  /** OMS 箱型列表（客户维度）。 */
  async listBoxTypes(account: string, customerId: number) {
    const token = await omsToken(account);
    return this.get(`/api/oms/box-types?customerId=${customerId}`, token);
  }

  /** OMS 更新箱型（TC-WP02-008：改条码撞码 409、不属该客户 404）。 */
  updateBoxType(account: string, customerId: number, id: number, body: unknown) {
    return this.omsPut(
      account,
      `/api/oms/box-types/${id}?customerId=${customerId}&account=${encodeURIComponent(account)}`,
      body,
    );
  }

  /** OMS 删除箱型（TC-WP02-008：不属该客户 404）。 */
  deleteBoxType(account: string, customerId: number, id: number) {
    return this.omsDelete(
      account,
      `/api/oms/box-types/${id}?customerId=${customerId}&account=${encodeURIComponent(account)}`,
    );
  }

  /** OMP 新建来源平台/ERP（TC-WP02-010 / TC-WP01-016：代码租户内唯一）。 */
  createSourcePlatform(body: unknown) {
    return this.empPost('/api/omp/source-platforms', body);
  }

  /** OMP 来源列表（sourceType 分面：PLATFORM / ERP）。 */
  listSourcePlatforms(sourceType: 'PLATFORM' | 'ERP') {
    return this.empGet(`/api/omp/source-platforms?sourceType=${sourceType}`);
  }

  /** OMS 新建店铺（TC-WP02-010：credentialRef 只存保险库引用，回读掩码）。 */
  async createStore(account: string, body: unknown) {
    const token = await omsToken(account);
    return this.post(`/api/oms/stores?account=${encodeURIComponent(account)}`, body, token);
  }

  /** OMS 店铺列表（客户维度，StoreView 掩码回读）。 */
  async listStores(account: string, customerId: number) {
    const token = await omsToken(account);
    return this.get(`/api/oms/stores?customerId=${customerId}`, token);
  }

  /** OMS 店铺详情（StoreView；不属该客户 404）。 */
  async getStore(account: string, customerId: number, id: number) {
    const token = await omsToken(account);
    return this.get(`/api/oms/stores/${id}?customerId=${customerId}`, token);
  }

  /** OMS 更新店铺（TC-WP02-010：shopCode 异值回 400 IMMUTABLE_FIELD）。 */
  updateStore(account: string, customerId: number, id: number, body: unknown) {
    return this.omsPut(
      account,
      `/api/oms/stores/${id}?customerId=${customerId}&account=${encodeURIComponent(account)}`,
      body,
    );
  }

  /** OMP 删除库区（TC-WP02-009：系统虚拟区回 409 SYSTEM_OBJECT_PROTECTED）。 */
  deleteZone(zoneId: number) {
    return this.empDelete(`/api/omp/zones/${zoneId}`);
  }

  /** OMP 删除库位（TC-WP02-009：系统虚拟位回 409 SYSTEM_OBJECT_PROTECTED）。 */
  deleteLocation(locationId: number) {
    return this.empDelete(`/api/omp/locations/${locationId}`);
  }

  /** OMP 业务可选库位（TC-WP02-009：排除系统虚拟位）。 */
  zoneBusinessLocations(zoneId: number) {
    return this.empGet(`/api/omp/zones/${zoneId}/locations/business`);
  }

  /** WMS 业务可选库位（TC-WP02-009：与 OMP 面同源，排除系统虚拟位）。 */
  wmsBusinessLocations(zoneId: number) {
    return this.empGet(`/api/wms/locations/business?zoneId=${zoneId}`);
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

  /** OMS 逐产品全量库存行（契约缺口三面 backend §135，OMS v1.0.38：仓×产品可用/锁定/总/在途/次品/主库位；warehouseId 可选收窄）。 */
  async omsProductStockRows(account: string, warehouseId?: number) {
    const token = await omsToken(account);
    const wh = warehouseId === undefined ? '' : `&warehouseId=${warehouseId}`;
    return this.get(
      `/api/oms/report/stock/products?account=${encodeURIComponent(account)}${wh}`,
      token,
    );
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

  // ------------------------------------------------------------ OMS 账号/角色管理面（WP-01 B8/B9 补转）
  // backend/README §41：权限树枚举 / OMS 角色 CRUD / 子账号管理 / OMP 代管重置 /
  // SSO 发起 / 客户软删 / 员工数据范围与状态 / 审计日志查询
  // （契约 OMS v1.0.12、OMP v1.0.12）。管理面口径：操作者 = 客户管理员账号
  // （account 参数与令牌账号一致、服务端核对）；子账号操作员调管理面回
  // 403 FORBIDDEN 定案原文；跨客户角色/账号一律 404 不泄露存在性。

  /** OMS 原始认证 POST（分阶段登录面：begin / change-password；公开路径带租户头定位）。 */
  private async rawOmsAuthPost(path: string, body: Record<string, unknown>): Promise<ApiResult> {
    const resp = await fetch(`${this.base}${path}`, {
      method: 'POST',
      headers: {
        'X-Tenant-Id': String(this.tenantId),
        'Content-Type': 'application/json',
      },
      body: JSON.stringify(body),
    });
    const text = await resp.text();
    let parsed: ApiResult['body'];
    try {
      parsed = JSON.parse(text);
    } catch {
      parsed = { message: text };
    }
    return { status: resp.status, body: parsed };
  }

  /** OMS 分阶段登录·第一步原文（阶段断言面：MUST_CHANGE_PASSWORD / VERIFICATION_REQUIRED / SUCCESS）。 */
  omsLoginBeginRaw(
    account: string,
    password: string,
    deviceId?: string,
  ) {
    return this.rawOmsAuthPost('/api/oms/auth/login/begin', {
      account,
      password,
      ...(deviceId ? { deviceId } : {}),
    });
  }

  /** OMS 分阶段登录·强制改密原文（密码规则拦截 PASSWORD_POLICY_VIOLATION 断言面）。 */
  omsChangePasswordRaw(
    account: string,
    oldPassword: string,
    newPassword: string,
    deviceId?: string,
  ) {
    return this.rawOmsAuthPost('/api/oms/auth/login/change-password', {
      account,
      oldPassword,
      newPassword,
      ...(deviceId ? { deviceId } : {}),
    });
  }

  /** OMS 单步登录原文（自备密码 + 设备：REST 建号子账号以本人密码登录取令牌用）。 */
  omsLoginWithPassword(account: string, password: string, deviceId?: string) {
    return this.rawOmsAuthPost('/api/oms/auth/login', {
      account,
      password,
      ...(deviceId ? { deviceId } : {}),
    });
  }

  /** 以指定令牌原件调 OMS 管理面（子账号操作员 403 守卫断言专用：操作员令牌非演示口令签发，不走账号令牌缓存）。 */
  omsManageWithToken(
    token: string,
    method: 'GET' | 'POST',
    path: string,
    body?: unknown,
  ) {
    return this.request(method, path, body, token);
  }

  /** OMS 权限树全量枚举（348 节点定案计数面）：任一 OMS 账号令牌可调、无 account 参数。 */
  async omsPermissionTree(account: string) {
    const token = await omsToken(account);
    return this.get('/api/oms/permissions/tree', token);
  }

  /** OMS 本客户角色列表（管理面：操作者须为客户管理员，下同）。 */
  async omsListRoles(operator: string) {
    const token = await omsToken(operator);
    return this.get(`/api/oms/roles?account=${encodeURIComponent(operator)}`, token);
  }

  /** 建 OMS 角色 { name, menuPermissions }（同客户重名回 409 DUPLICATE_CODE）。 */
  async omsCreateRole(operator: string, body: Record<string, unknown>) {
    const token = await omsToken(operator);
    return this.post(`/api/oms/roles?account=${encodeURIComponent(operator)}`, body, token);
  }

  /** 读 OMS 角色详情（跨客户 404）。 */
  async omsGetRole(operator: string, id: number) {
    const token = await omsToken(operator);
    return this.get(`/api/oms/roles/${id}?account=${encodeURIComponent(operator)}`, token);
  }

  /** 改 OMS 角色（name / menuPermissions 为 null 不动；改名撞名回 409）。 */
  async omsUpdateRole(operator: string, id: number, body: Record<string, unknown>) {
    const token = await omsToken(operator);
    return this.post(`/api/oms/roles/${id}?account=${encodeURIComponent(operator)}`, body, token);
  }

  /** OMS 本客户账号列表（管理员 + 子账号；视图不含 passwordHash）。 */
  async omsListAccounts(operator: string) {
    const token = await omsToken(operator);
    return this.get(`/api/oms/accounts?account=${encodeURIComponent(operator)}`, token);
  }

  /** 建子账号（omsRoleId 缺失时服务层回 ROLE_REQUIRED「角色不能为空」，DTO 不先行遮蔽）。 */
  async omsCreateAccount(operator: string, body: Record<string, unknown>) {
    const token = await omsToken(operator);
    return this.post(`/api/oms/accounts?account=${encodeURIComponent(operator)}`, body, token);
  }

  /** 读账号详情（跨客户 404 ACCOUNT_NOT_FOUND）。 */
  async omsGetAccount(operator: string, target: string) {
    const token = await omsToken(operator);
    return this.get(
      `/api/oms/accounts/${encodeURIComponent(target)}?account=${encodeURIComponent(operator)}`,
      token,
    );
  }

  /** OMS 自助面重置账号密码 → mustChangePassword=true、强制改密链生效。 */
  async omsResetAccountPassword(operator: string, target: string, newPassword: string) {
    const token = await omsToken(operator);
    return this.post(
      `/api/oms/accounts/${encodeURIComponent(target)}/reset-password?account=${encodeURIComponent(operator)}`,
      { newPassword },
      token,
    );
  }

  /** 设子账号仓库范围 { scopeAll, warehouseIds }（TC-WP01-004 设置腿）。 */
  async omsSetAccountWarehouseScope(
    operator: string,
    target: string,
    body: Record<string, unknown>,
  ) {
    const token = await omsToken(operator);
    return this.post(
      `/api/oms/accounts/${encodeURIComponent(target)}/warehouse-scope?account=${encodeURIComponent(operator)}`,
      body,
      token,
    );
  }

  /** 停用/启用账号 { enabled }（经本面停用管理员自身回 400 明示）。 */
  async omsSetAccountStatus(operator: string, target: string, enabled: boolean) {
    const token = await omsToken(operator);
    return this.post(
      `/api/oms/accounts/${encodeURIComponent(target)}/status?account=${encodeURIComponent(operator)}`,
      { enabled },
      token,
    );
  }

  /** OMP 代管重置客户名下 OMS 账号密码（账号不属该客户回 404 ACCOUNT_NOT_FOUND）。 */
  ompResetOmsAccountPassword(customerId: number, account: string, newPassword: string) {
    return this.empPost(
      `/api/omp/customers/${customerId}/oms-accounts/${encodeURIComponent(account)}/reset-password`,
      { newPassword },
    );
  }

  /** OMP SSO 发起 → { account, sessionToken, bearerToken, stage }（停用客户回 403 ACCOUNT_DISABLED）。 */
  ompSsoLogin(customerId: number) {
    return this.empPost(`/api/omp/customers/${customerId}/sso-login`, {});
  }

  /** OMP 客户软删（幂等）→ 软删后实体（deleted=true）；业务列表不可见、代码不复用。 */
  async ompDeleteCustomer(id: number) {
    return this.request('DELETE', `/api/omp/customers/${id}`, undefined, await employeeToken());
  }

  /** OMP 客户业务列表（软删客户不可见）。 */
  listCustomers() {
    return this.empGet('/api/omp/customers');
  }

  /** OMP 建员工（响应为实体直出——§41.7 观察项，本层只取 id 用）。 */
  createEmployee(body: Record<string, unknown>) {
    return this.empPost('/api/omp/employees', body);
  }

  /** OMP 员工详情回读（EmployeeView，不含 passwordHash）。 */
  getEmployee(id: number) {
    return this.empGet(`/api/omp/employees/${id}`);
  }

  /** OMP 员工三维数据范围设置（wmsVisibleWarehouseIds / ompVisibleWarehouseIds / visibleCustomerIds，null 维度不动）。 */
  setEmployeeDataScope(id: number, body: Record<string, unknown>) {
    return this.empPost(`/api/omp/employees/${id}/data-scope`, body);
  }

  /** OMP 员工禁用/启用 { status: 'DISABLED' | 'ENABLED' }。 */
  setEmployeeStatus(id: number, status: 'DISABLED' | 'ENABLED') {
    return this.empPost(`/api/omp/employees/${id}/status`, { status });
  }

  /** OMP 审计日志查询（targetType / targetId / action / actorAccount / from / to 组合筛选 + 分页）→ { total, items }。 */
  listAuditLogs(params: Record<string, string | number>) {
    const qs = new URLSearchParams(
      Object.entries(params).map(([k, v]) => [k, String(v)]),
    ).toString();
    return this.empGet(`/api/omp/audit-logs${qs ? `?${qs}` : ''}`);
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

  // ---------- 预警模块（P0009 / D0011，契约 OMP v1.0.16 起；第 30 轮转化） ----------

  /** 预警规则列表（视图只出掩码 + 长度，永不回明文）。 */
  async listWarningRules() {
    return this.empGet('/api/omp/warning-rules');
  }

  /** 新建预警规则：body = WarningRuleSave（remindTarget 省略 = 未提供）。 */
  async createWarningRule(body: Record<string, unknown>) {
    return this.empPost('/api/omp/warning-rules', body);
  }

  /** 预警规则详情。 */
  async getWarningRule(id: number) {
    return this.empGet(`/api/omp/warning-rules/${id}`);
  }

  /** 更新预警规则：remindTarget null/缺省 = 保留、"" = 清空、非空 = 换新。 */
  async updateWarningRule(id: number, body: Record<string, unknown>) {
    const token = await employeeToken();
    return this.request('PUT', `/api/omp/warning-rules/${id}`, body, token);
  }

  /** 删除预警规则（已产生消息保留、不随删）。 */
  async deleteWarningRule(id: number) {
    return this.empDelete(`/api/omp/warning-rules/${id}`);
  }

  /** 启停预警规则。 */
  async setWarningRuleEnabled(id: number, enabled: boolean) {
    return this.empPost(`/api/omp/warning-rules/${id}/enabled`, { enabled });
  }

  /** 测试推送（WEBHOOK 按 errcode 判定原文返回；SYSTEM_NOTICE 入队回 warningMessageId）。 */
  async testPushWarningRule(id: number) {
    return this.empPost(`/api/omp/warning-rules/${id}/test-push`);
  }

  /** 预警消息队列：按契约筛选面组合查询（空参不出参数）。 */
  async listWarningMessages(params: Record<string, string | number> = {}) {
    const qs = new URLSearchParams(
      Object.entries(params).map(([k, v]) => [k, String(v)]),
    ).toString();
    return this.empGet(`/api/omp/warning-messages${qs ? `?${qs}` : ''}`);
  }

  /** 预警消息详情。 */
  async getWarningMessage(id: number) {
    return this.empGet(`/api/omp/warning-messages/${id}`);
  }

  /** 标记已处理（处理人 = 当前员工令牌身份；重复标记幂等）。 */
  async handleWarningMessage(id: number) {
    return this.empPost(`/api/omp/warning-messages/${id}/handle`);
  }

  /** 回退待处理（清空处理人/处理时间）。 */
  async unhandleWarningMessage(id: number) {
    return this.empPost(`/api/omp/warning-messages/${id}/unhandle`);
  }

  /** WMS 异常件登记（破损带客户 → INBOUND_DAMAGE 预警钩子）。 */
  async registerExceptionParcel(body: Record<string, unknown>) {
    return this.empPost('/api/wms/exception-parcels', body);
  }

  /** WMS 异常件队列（仓库维度；status 缺省 OPEN，CLOSED/ALL 查关闭行；契约 WMS v1.0.17）。 */
  async exceptionParcelQueue(warehouseId: number, status?: string) {
    return this.empGet(
      `/api/wms/exception-parcels?warehouseId=${warehouseId}${status ? `&status=${status}` : ''}`,
    );
  }

  /** WMS 异常件详情（单据实体 + 处理留痕 actions；实体带 dispositionCode/dispositionDestination）。 */
  async exceptionParcelDetail(id: number) {
    return this.empGet(`/api/wms/exception-parcels/${id}`);
  }

  /** 确认异常处置并关闭（数据驱动：dispositionCode 按 EXCEPTION_PARCEL 面解析；原文返回拦截）。 */
  async confirmExceptionDisposition(id: number, body: Record<string, unknown>) {
    return this.empPost(`/api/wms/exception-parcels/${id}/confirm-disposition`, body);
  }

  /** 异常件移入异常区（落点转本仓系统虚拟库位，状态仍为待处理；留痕 MOVE_TO_ABNORMAL_ZONE）。 */
  async moveExceptionParcelToAbnormalZone(id: number, remark?: string) {
    return this.empPost(
      `/api/wms/exception-parcels/${id}/move-to-abnormal-zone`,
      remark !== undefined ? { remark } : {},
    );
  }

  /**
   * OMS 异常件列表（客户维度只读面，契约 OMS v1.0.16；backend/README §60）：
   * 客户范围由服务端按账号归属定死，不接受自报 customerId；status / type /
   * warehouseId / 创建时间窗 createdFrom/createdTo 可选筛选，page 0 起、
   * size 1~200 服务端分页，id 降序回队列行集（落点 locationId/locationCode
   * 恒呈现）。
   */
  async omsExceptionParcels(
    account: string,
    params: {
      status?: string;
      type?: string;
      warehouseId?: number;
      createdFrom?: string;
      createdTo?: string;
      page?: number;
      size?: number;
    } = {},
  ) {
    const token = await omsToken(account);
    const q = new URLSearchParams({ account });
    for (const [k, v] of Object.entries(params)) {
      if (v === undefined) continue;
      q.set(k, String(v));
    }
    return this.get(`/api/oms/exception-parcels?${q.toString()}`, token);
  }

  /** OMS 异常件详情（客户维度）：单据本体 + 落点编码 + 处置留痕；他人/无主/不存在一律 404 不泄露存在性。 */
  async omsExceptionParcelDetail(account: string, id: number) {
    const token = await omsToken(account);
    return this.get(
      `/api/oms/exception-parcels/${id}?account=${encodeURIComponent(account)}`,
      token,
    );
  }

  /** OMS 异常件写方法原文尝试（只读面 405 断言用：控制器只有两个 GET，写方法应回 405）。 */
  async omsExceptionParcelWrite(account: string, method: 'POST' | 'PUT' | 'DELETE', id?: number) {
    const token = await omsToken(account);
    const path =
      id === undefined
        ? `/api/oms/exception-parcels?account=${encodeURIComponent(account)}`
        : `/api/oms/exception-parcels/${id}?account=${encodeURIComponent(account)}`;
    return this.request(method, path, method === 'DELETE' ? undefined : {}, token);
  }

  /** 异常件销毁申请（confirmed=false 回 DESTRUCTION_APPROVAL_REQUIRED）。 */
  async requestExceptionDestruction(id: number, confirmed: boolean) {
    return this.empPost(`/api/wms/exception-parcels/${id}/request-destruction`, { confirmed });
  }

  /** 异常件销毁审批通过（以异常件面 DISPOSE 启用态回填关闭）。 */
  async approveExceptionDestruction(id: number) {
    return this.empPost(`/api/wms/exception-parcels/${id}/approve-destruction`, {});
  }

  /** 种子仓可用库位（异常件登记的物理落点解析：异常区优先、否则任一非虚拟启用库位）。 */
  async seedWarehouseLocationId(): Promise<number> {
    const seed = loadSeedEnv();
    const res = await this.empGet(`/api/wms/locations?warehouseId=${seed.WAREHOUSE_ID}`);
    const locs = (res.body.data as any[]).filter((l) => !l.systemVirtual && l.enabled !== false);
    if (!locs.length) throw new Error('种子仓未找到可用库位');
    return locs[0].id as number;
  }

  // ---------- 汇率管理（TC-WP01-014 汇率腿，契约 OMP v1.0.20；backend/README §62；第 38 轮转化） ----------
  // 服务层口径：同币对重复维护即原地更新（upsert），新增/编辑同走 POST；
  // updatedAt 即上次更新时间留痕，与审计 EXCHANGE_RATE_UPDATED 双锚；
  // 删除 = 物理删除 + 审计 EXCHANGE_RATE_DELETED，不存在（含他租户）回 404。

  /** 汇率列表搜索：keyword 按币种代码不分大小写包含匹配，缺省全量。 */
  listExchangeRates(keyword?: string) {
    const qs = keyword !== undefined ? `?keyword=${encodeURIComponent(keyword)}` : '';
    return this.empGet(`/api/omp/exchange-rates${qs}`);
  }

  /** 汇率维护（upsert 原文返回，校验 400 断言面）。 */
  saveExchangeRate(body: { fromCurrency?: string; toCurrency?: string; rate?: number | null }) {
    return this.empPost('/api/omp/exchange-rates', body);
  }

  /** 汇率删除（物理删除；不存在回 404「汇率不存在: {id}」）。 */
  deleteExchangeRate(id: number) {
    return this.empDelete(`/api/omp/exchange-rates/${id}`);
  }

  /** 汇率操作日志（固定 targetType=ExchangeRate 的审计回读面）→ { items, total, page, size }。 */
  exchangeRateOperationLogs(params: Record<string, string | number> = {}) {
    const qs = new URLSearchParams(
      Object.entries(params).map(([k, v]) => [k, String(v)]),
    ).toString();
    return this.empGet(`/api/omp/exchange-rates/operation-logs${qs ? `?${qs}` : ''}`);
  }

  // ---------- 报表 F4（TC-WP10-005 ★，契约 OMP v1.0.21 / OMS v1.0.18；backend/README §63；第 38 轮转化） ----------
  // 库存分析（期间统计）+ 库龄分析：明细行按 客户 × 仓 × 产品 × 质量 分行
  // （次品单独列行），totals 由后端逐列相加生成（恒等于明细之和），负统计值
  // 行带 anomaly + anomalyReasons 并汇入 anomalies 清单，数值照实呈现。

  /** OMP 库存分析（期间统计）：from/to 必填（ISO DATE_TIME），其余筛选可选（缺省全租户）。 */
  ompPeriodAnalysis(params: {
    from: string;
    to: string;
    customerId?: number;
    warehouseId?: number;
    productId?: number;
  }) {
    const q = new URLSearchParams();
    for (const [k, v] of Object.entries(params)) if (v !== undefined) q.set(k, String(v));
    return this.empGet(`/api/omp/report/inventory-analysis?${q.toString()}`);
  }

  /** OMP 库龄分析：asOf 可选（缺省当日 UTC，YYYY-MM-DD），筛选可选。 */
  ompAgeAnalysis(
    params: { asOf?: string; customerId?: number; warehouseId?: number; productId?: number } = {},
  ) {
    const q = new URLSearchParams();
    for (const [k, v] of Object.entries(params)) if (v !== undefined) q.set(k, String(v));
    const qs = q.toString();
    return this.empGet(`/api/omp/report/age-analysis${qs ? `?${qs}` : ''}`);
  }

  /** OMS 库存分析：客户范围由 account 归属定界，不接受自报 customerId。 */
  async omsPeriodAnalysis(
    account: string,
    params: { from: string; to: string; warehouseId?: number; productId?: number },
  ) {
    const token = await omsToken(account);
    const q = new URLSearchParams({ account });
    for (const [k, v] of Object.entries(params)) if (v !== undefined) q.set(k, String(v));
    return this.get(`/api/oms/report/inventory-analysis?${q.toString()}`, token);
  }

  /** OMS 库龄分析：客户范围由 account 归属定界。 */
  async omsAgeAnalysis(
    account: string,
    params: { asOf?: string; warehouseId?: number; productId?: number } = {},
  ) {
    const token = await omsToken(account);
    const q = new URLSearchParams({ account });
    for (const [k, v] of Object.entries(params)) if (v !== undefined) q.set(k, String(v));
    return this.get(`/api/oms/report/age-analysis?${q.toString()}`, token);
  }
}
