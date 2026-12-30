import { describe, expect, it, vi } from 'vitest'
import {
  ApiError,
  createApiClient,
  createWarningRule,
  createWarningRuleLocal,
  deleteWarningRule,
  deleteWarningRuleLocal,
  filterWarningMessagesLocal,
  formatWarningConditions,
  handleWarningMessage,
  handleWarningMessageLocal,
  listWarningMessages,
  listWarningRules,
  MOCK_WARNING_QUEUE_MESSAGES,
  MOCK_WARNING_RULES,
  MOCK_WARNING_WEBHOOK_TARGET,
  setWarningRuleEnabled,
  setWarningRuleEnabledLocal,
  testPushWarningRule,
  testPushWarningRuleLocal,
  unhandleWarningMessageLocal,
  updateWarningRuleLocal,
  validateWarningRuleLocal,
  WARNING_CONDITIONS,
  WARNING_CONDITION_GROUPS,
  WARNING_DOC_TYPE_LABELS,
  warningConditionLabel,
  warningMessageToRecord,
  type FetchFn,
  type WarningMessageDto,
  type WarningRuleViewDto,
} from '../index'

/**
 * 预警规则与消息队列（P0009 / 规格 §10.3 / 契约 OMP v1.0.16 / backend §47）：
 * - 条件全集 24 项与后端 WarningCondition 枚举逐字对齐（代码/标签/阈值型/分组）；
 * - 本地校验与 WarningRuleService.validate 同源：顺序与错误原文逐字断言；
 * - 本地 CRUD/测试推送/筛选/处理闭环与服务端语义逐条对齐（含更新三态合并、
 *   处理幂等、回退清痕、时间窗 [from, to)）；
 * - API 端点函数在客户端边界断言路径/方法/参数拼装与错误原文透传。
 */

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

function ok<T>(data: T) {
  return { code: '0', message: 'ok', data }
}

const NOW = '2026-12-08T12:00:00Z'
const WEBHOOK = 'https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=abc123'

function ruleView(partial: Partial<WarningRuleViewDto> = {}): WarningRuleViewDto {
  return {
    id: 7,
    name: '测试规则',
    remindType: 'WECOM_WEBHOOK',
    remindTargetPresent: true,
    remindTargetMasked: '********',
    remindTargetLength: WEBHOOK.length,
    conditions: [{ code: 'DROPSHIP_PICKING_TIMEOUT', thresholdHours: 4 }],
    enabled: true,
    lastPushAt: null,
    createdAt: '2026-12-01T00:00:00Z',
    updatedAt: '2026-12-01T00:00:00Z',
    ...partial,
  }
}

describe('条件全集（后端 WarningCondition 枚举对齐）', () => {
  it('25 项：入库 3 / 出库超时 15 / 异常 6 / 工单 1（深挖三十七轮 SLA）；阈值型 17、事件型 8', () => {
    expect(WARNING_CONDITIONS.length).toBe(25)
    const byGroup = (g: string) => WARNING_CONDITIONS.filter((c) => c.group === g)
    expect(byGroup('INBOUND').length).toBe(3)
    expect(byGroup('OUTBOUND_TIMEOUT').length).toBe(15)
    expect(byGroup('EXCEPTION').length).toBe(6)
    expect(byGroup('TICKET').length).toBe(1)
    expect(WARNING_CONDITIONS.filter((c) => c.thresholdRequired).length).toBe(17)
    expect(WARNING_CONDITIONS.filter((c) => !c.thresholdRequired).length).toBe(8)
    expect(WARNING_CONDITION_GROUPS.map((g) => g.key)).toEqual([
      'INBOUND',
      'OUTBOUND_TIMEOUT',
      'EXCEPTION',
      'TICKET',
    ])
    // 代码不重复
    expect(new Set(WARNING_CONDITIONS.map((c) => c.code)).size).toBe(25)
  })

  it('标签原文抽查与摘要格式（阈值型带「>N 小时」）', () => {
    expect(warningConditionLabel('INBOUND_PUTAWAY_TIMEOUT')).toBe('入库上架超时')
    expect(warningConditionLabel('DROPSHIP_WAVE_TIMEOUT')).toBe('一件代发-生成波次超时')
    expect(warningConditionLabel('WAVE_PICKING_TIMEOUT')).toBe('波次单拣货超时')
    expect(warningConditionLabel('ORDER_EXCEPTION_TRANSFER')).toBe('订单异常（备货中转）')
    expect(warningConditionLabel('CHANNEL_AUDIT_TIMEOUT')).toBe('物流渠道审核超时')
    expect(warningConditionLabel('WORK_TICKET_SLA_TIMEOUT')).toBe('工单SLA超时')
    expect(warningConditionLabel('TEST')).toBe('测试消息')
    expect(WARNING_DOC_TYPE_LABELS['WAVE_ORDER']).toBe('波次单')
    expect(
      formatWarningConditions([
        { code: 'INBOUND_PUTAWAY_TIMEOUT', thresholdHours: 24 },
        { code: 'INBOUND_DISCREPANCY', thresholdHours: null },
      ]),
    ).toBe('入库上架超时（>24 小时）、入库差异异常')
  })
})

describe('validateWarningRuleLocal（WarningRuleService.validate 同源）', () => {
  const base = {
    name: '规则',
    remindType: 'SYSTEM_NOTICE' as const,
    remindTarget: null,
    conditions: [{ code: 'INBOUND_DAMAGE', thresholdHours: null }],
  }

  it('校验顺序与原文：名称 → 方式 → 条件集', () => {
    expect(validateWarningRuleLocal({ ...base, name: ' ' }).message).toBe('规则名称不能为空')
    expect(validateWarningRuleLocal({ ...base, remindType: null }).message).toBe('提醒方式不能为空')
    expect(validateWarningRuleLocal({ ...base, conditions: [] }).message).toBe('推送条件不能为空')
    expect(validateWarningRuleLocal({ ...base, conditions: null }).message).toBe('推送条件不能为空')
  })

  it('条件级原文：代码空 / 重复 / 阈值缺失或非正 / 事件型带阈值', () => {
    expect(
      validateWarningRuleLocal({ ...base, conditions: [{ code: null, thresholdHours: null }] })
        .message,
    ).toBe('推送条件代码不能为空')
    expect(
      validateWarningRuleLocal({
        ...base,
        conditions: [
          { code: 'INBOUND_DAMAGE', thresholdHours: null },
          { code: 'INBOUND_DAMAGE', thresholdHours: null },
        ],
      }).message,
    ).toBe('推送条件重复: INBOUND_DAMAGE')
    expect(
      validateWarningRuleLocal({
        ...base,
        conditions: [{ code: 'INBOUND_PUTAWAY_TIMEOUT', thresholdHours: null }],
      }).message,
    ).toBe('条件「入库上架超时」须填写大于 0 的超时小时阈值')
    expect(
      validateWarningRuleLocal({
        ...base,
        conditions: [{ code: 'INBOUND_PUTAWAY_TIMEOUT', thresholdHours: 0 }],
      }).message,
    ).toBe('条件「入库上架超时」须填写大于 0 的超时小时阈值')
    expect(
      validateWarningRuleLocal({
        ...base,
        conditions: [{ code: 'INBOUND_DAMAGE', thresholdHours: 3 }],
      }).message,
    ).toBe('事件型条件「入库破损异常」不得填写超时阈值')
  })

  it('webhook 地址原文：未填 / 非 https；SYSTEM_NOTICE 归一清空地址', () => {
    const webhookBase = { ...base, remindType: 'WECOM_WEBHOOK' as const }
    expect(validateWarningRuleLocal({ ...webhookBase, remindTarget: null }).message).toBe(
      '外部群聊推送须填写 webhook 地址',
    )
    expect(validateWarningRuleLocal({ ...webhookBase, remindTarget: '  ' }).message).toBe(
      '外部群聊推送须填写 webhook 地址',
    )
    expect(
      validateWarningRuleLocal({ ...webhookBase, remindTarget: 'http://example.com/hook' }).message,
    ).toBe('webhook 地址格式不合法（须为 https 地址）')
    const okWebhook = validateWarningRuleLocal({ ...webhookBase, remindTarget: ` ${WEBHOOK} ` })
    expect(okWebhook.ok).toBe(true)
    expect(okWebhook.value?.target).toBe(WEBHOOK)
    const notice = validateWarningRuleLocal({ ...base, remindTarget: WEBHOOK })
    expect(notice.ok).toBe(true)
    expect(notice.value?.target).toBeNull()
  })
})

describe('规则本地 CRUD（WarningRuleService 同源）', () => {
  it('新建：掩码 + 长度回显、明文只走侧表值；校验失败原文透传', () => {
    const created = createWarningRuleLocal(
      [],
      {
        name: ' 新规则 ',
        remindType: 'WECOM_WEBHOOK',
        remindTarget: WEBHOOK,
        conditions: [{ code: 'DROPSHIP_PICKING_TIMEOUT', thresholdHours: 4 }],
      },
      { nextId: 9, nowIso: NOW },
    )
    expect(created.ok).toBe(true)
    expect(created.value?.rule.name).toBe('新规则')
    expect(created.value?.rule.remindTargetMasked).toBe('********')
    expect(created.value?.rule.remindTargetLength).toBe(WEBHOOK.length)
    expect(created.value?.rule.enabled).toBe(true)
    expect(created.value?.targetPlain).toBe(WEBHOOK)
    // 视图对象不带明文字段
    expect(JSON.stringify(created.value?.rule)).not.toContain('key=abc123')

    const failed = createWarningRuleLocal(
      [],
      { name: '', remindType: 'SYSTEM_NOTICE', conditions: [] },
      { nextId: 9, nowIso: NOW },
    )
    expect(failed.ok).toBe(false)
    expect(failed.code).toBe('VALIDATION_FAILED')
    expect(failed.message).toBe('规则名称不能为空')
  })

  it('更新三态：留空保留 / 填入换新 / 切系统提示清空 / 显式清空被必填校验拦截', () => {
    const existing = ruleView()
    const keep = updateWarningRuleLocal(
      [existing],
      7,
      {
        name: '改名',
        remindType: 'WECOM_WEBHOOK',
        conditions: [{ code: 'DROPSHIP_PICKING_TIMEOUT', thresholdHours: 6 }],
      },
      WEBHOOK,
      { nowIso: NOW },
    )
    expect(keep.ok).toBe(true)
    expect(keep.value?.targetPlain).toBe(WEBHOOK)
    expect(keep.value?.rule.remindTargetLength).toBe(WEBHOOK.length)
    expect(keep.value?.rule.conditions[0]?.thresholdHours).toBe(6)

    const replaced = updateWarningRuleLocal(
      [existing],
      7,
      {
        name: '改名',
        remindType: 'WECOM_WEBHOOK',
        remindTarget: `${WEBHOOK}22`,
        conditions: [{ code: 'DROPSHIP_PICKING_TIMEOUT', thresholdHours: 6 }],
      },
      WEBHOOK,
      { nowIso: NOW },
    )
    expect(replaced.value?.targetPlain).toBe(`${WEBHOOK}22`)
    expect(replaced.value?.rule.remindTargetLength).toBe(WEBHOOK.length + 2)

    const toNotice = updateWarningRuleLocal(
      [existing],
      7,
      {
        name: '改名',
        remindType: 'SYSTEM_NOTICE',
        conditions: [{ code: 'INBOUND_DAMAGE', thresholdHours: null }],
      },
      WEBHOOK,
      { nowIso: NOW },
    )
    expect(toNotice.ok).toBe(true)
    expect(toNotice.value?.targetPlain).toBeNull()
    expect(toNotice.value?.rule.remindTargetPresent).toBe(false)
    expect(toNotice.value?.rule.remindTargetMasked).toBeNull()

    const cleared = updateWarningRuleLocal(
      [existing],
      7,
      {
        name: '改名',
        remindType: 'WECOM_WEBHOOK',
        remindTarget: '',
        conditions: [{ code: 'DROPSHIP_PICKING_TIMEOUT', thresholdHours: 6 }],
      },
      WEBHOOK,
      { nowIso: NOW },
    )
    expect(cleared.ok).toBe(false)
    expect(cleared.message).toBe('外部群聊推送须填写 webhook 地址')

    const missing = updateWarningRuleLocal(
      [],
      99,
      {
        name: 'x',
        remindType: 'SYSTEM_NOTICE',
        conditions: [{ code: 'INBOUND_DAMAGE', thresholdHours: null }],
      },
      null,
      { nowIso: NOW },
    )
    expect(missing.code).toBe('NOT_FOUND')
    expect(missing.message).toBe('预警规则不存在: 99')
  })

  it('启停与删除：NOT_FOUND 原文；删除不动消息', () => {
    const existing = ruleView()
    const off = setWarningRuleEnabledLocal([existing], 7, false, { nowIso: NOW })
    expect(off.value?.enabled).toBe(false)
    expect(setWarningRuleEnabledLocal([existing], 99, true, { nowIso: NOW }).message).toBe(
      '预警规则不存在: 99',
    )
    expect(deleteWarningRuleLocal([existing], 7).ok).toBe(true)
    expect(deleteWarningRuleLocal([existing], 99).message).toBe('预警规则不存在: 99')
  })
})

describe('testPushWarningRuleLocal（WarningRuleService.testPush 同源）', () => {
  it('系统提示：生成 TEST 消息入队（落点为空、推送状态 NOT_REQUIRED）', () => {
    const rule = ruleView({
      remindType: 'SYSTEM_NOTICE',
      remindTargetPresent: false,
      remindTargetMasked: null,
      remindTargetLength: null,
    })
    const result = testPushWarningRuleLocal(rule, null, { nextMessageId: 501, nowIso: NOW })
    expect(result.ok).toBe(true)
    expect(result.value?.outcome).toEqual({
      remindType: 'SYSTEM_NOTICE',
      success: true,
      errcode: null,
      message: '测试消息已入预警队列',
      warningMessageId: 501,
    })
    const message = result.value?.message
    expect(message?.warningType).toBe('TEST')
    expect(message?.docNo).toBe('TEST')
    expect(message?.docType).toBe('TEST')
    expect(message?.warehouseId).toBeNull()
    expect(message?.customerId).toBeNull()
    expect(message?.summary).toBe('规则「测试规则」系统提示测试消息')
    expect(message?.pushStatus).toBe('NOT_REQUIRED')
    expect(message?.status).toBe('PENDING')
  })

  it('webhook：未填回原文拦截；已填本地模拟成功（errcode 0）', () => {
    const rule = ruleView()
    const noTarget = testPushWarningRuleLocal(rule, null, { nextMessageId: 501, nowIso: NOW })
    expect(noTarget.ok).toBe(false)
    expect(noTarget.code).toBe('VALIDATION_FAILED')
    expect(noTarget.message).toBe('webhook 地址未填，测试不可用')
    const sent = testPushWarningRuleLocal(rule, WEBHOOK, { nextMessageId: 501, nowIso: NOW })
    expect(sent.ok).toBe(true)
    expect(sent.value?.outcome.success).toBe(true)
    expect(sent.value?.outcome.errcode).toBe(0)
    expect(sent.value?.outcome.message).toBe('测试推送成功')
    expect(sent.value?.message).toBeNull()
  })
})

describe('消息本地筛选与处理闭环（WarningMessageService 同源）', () => {
  const messages = MOCK_WARNING_QUEUE_MESSAGES.map((m) => ({ ...m }))

  it('种子筛选：状态/类型/落点/规则精确匹配，单据号精确（部分不命中）', () => {
    expect(filterWarningMessagesLocal(messages, { status: 'PENDING' }).map((m) => m.id)).toEqual([
      106, 107, 101, 102, 104,
    ])
    expect(
      filterWarningMessagesLocal(messages, { warningType: 'INBOUND_DISCREPANCY' }).map((m) => m.id),
    ).toEqual([102])
    expect(filterWarningMessagesLocal(messages, { warehouseId: 22 }).map((m) => m.id)).toEqual([
      105,
    ])
    expect(filterWarningMessagesLocal(messages, { customerId: 12 }).map((m) => m.id)).toEqual([
      103, 105,
    ])
    expect(filterWarningMessagesLocal(messages, { handlerId: 31 }).map((m) => m.id)).toEqual([103])
    expect(filterWarningMessagesLocal(messages, { ruleId: 2 }).map((m) => m.id)).toEqual([107, 101, 103])
    expect(
      filterWarningMessagesLocal(messages, { docNo: 'OUT20261208001' }).map((m) => m.id),
    ).toEqual([101])
    expect(filterWarningMessagesLocal(messages, { docNo: 'OUT2026' })).toEqual([])
  })

  it('时间窗 [from, to)：from 含、to 不含；排序预警时间倒序 + id 倒序', () => {
    const windowed = filterWarningMessagesLocal(messages, {
      warnedFrom: '2026-12-07T09:30:00Z',
      warnedTo: '2026-12-08T03:05:00Z',
    })
    // 104 恰在 from（含）、101 恰在 to（不含）
    expect(windowed.map((m) => m.id)).toEqual([102, 103, 104])
    const all = filterWarningMessagesLocal(messages, {})
    expect(all.map((m) => m.id)).toEqual([106, 107, 101, 102, 103, 104, 105])
  })

  it('波次单消息（契约 v1.0.17）：客户为空属正常口径、仓库落点仍绑定', () => {
    const wave = messages.find((m) => m.id === 106) as WarningMessageDto
    expect(wave.docType).toBe('WAVE_ORDER')
    expect(wave.docNo).toBe('WAV20261208002')
    expect(wave.customerId).toBeNull()
    expect(wave.warehouseId).toBe(21)
    // 客户筛选不命中波次消息（customer_id 为空、精确匹配语义）
    expect(filterWarningMessagesLocal(messages, { customerId: 11 }).map((m) => m.id)).toEqual([
      107, 101, 102,
    ])
    // 记录转换：客户编号为空（页面占位呈现）、仓库编号与波次单标签正常回填
    const record = warningMessageToRecord(wave, {
      ruleNameById: new Map([[4, '波次拣货超时预警']]),
      warehouseCodeById: new Map([[21, 'MUSEZIYING']]),
      customerCodeById: new Map([[11, '5PAE001']]),
    })
    expect(record.customerCode).toBeNull()
    expect(record.warehouseCode).toBe('MUSEZIYING')
    expect(record.ruleName).toBe('波次拣货超时预警')
  })

  it('处理闭环：标记落处理人/时间、重复标记幂等、回退清痕、NOT_FOUND 原文', () => {
    const handled = handleWarningMessageLocal(
      messages,
      101,
      { id: 31, name: '平台管理员' },
      { nowIso: NOW },
    )
    expect(handled.ok).toBe(true)
    expect(handled.value?.status).toBe('HANDLED')
    expect(handled.value?.handlerName).toBe('平台管理员')
    expect(handled.value?.handledAt).toBe(NOW)
    const again = handleWarningMessageLocal(
      [handled.value as WarningMessageDto],
      101,
      { id: 32, name: '运营专员' },
      { nowIso: '2026-12-09T00:00:00Z' },
    )
    expect(again.value?.handlerId).toBe(31)
    expect(again.value?.handledAt).toBe(NOW)
    const reverted = unhandleWarningMessageLocal([handled.value as WarningMessageDto], 101)
    expect(reverted.value?.status).toBe('PENDING')
    expect(reverted.value?.handlerId).toBeNull()
    expect(reverted.value?.handlerName).toBeNull()
    expect(reverted.value?.handledAt).toBeNull()
    expect(
      handleWarningMessageLocal(messages, 999, { id: 31, name: 'x' }, { nowIso: NOW }).message,
    ).toBe('预警消息不存在: 999')
    expect(unhandleWarningMessageLocal(messages, 999).code).toBe('NOT_FOUND')
  })

  it('记录转换：目录回填仓库/客户编号与规则名，未命中回落数值', () => {
    const dto = messages.find((m) => m.id === 101) as WarningMessageDto
    const record = warningMessageToRecord(dto, {
      ruleNameById: new Map([[2, '出库超时群推送']]),
      warehouseCodeById: new Map([[21, 'MUSEZIYING']]),
      customerCodeById: new Map([[11, '5PAE001']]),
    })
    expect(record.ruleName).toBe('出库超时群推送')
    expect(record.warehouseCode).toBe('MUSEZIYING')
    expect(record.customerCode).toBe('5PAE001')
    const testRecord = warningMessageToRecord(
      messages.find((m) => m.id === 104) as WarningMessageDto,
      {},
    )
    expect(testRecord.warehouseCode).toBeNull()
    expect(testRecord.ruleName).toBeNull()
  })

  it('mock 种子自洽：规则 2 的掩码长度与本地保管明文一致', () => {
    const rule2 = MOCK_WARNING_RULES.find((r) => r.id === 2)
    expect(rule2?.remindTargetMasked).toBe('********')
    expect(rule2?.remindTargetLength).toBe(MOCK_WARNING_WEBHOOK_TARGET.length)
  })
})

describe('预警 API 端点函数（客户端边界）', () => {
  it('规则列表/启停/测试推送/删除：路径与方法逐条对齐契约', async () => {
    const calls: { url: string; method: string; body: unknown }[] = []
    const fetchFn = vi.fn<FetchFn>(async (url, init) => {
      calls.push({
        url: String(url),
        method: init?.method ?? 'GET',
        body: init?.body ? JSON.parse(String(init.body)) : null,
      })
      if (String(url).endsWith('/test-push')) {
        return jsonResponse(
          ok({
            remindType: 'WECOM_WEBHOOK',
            success: false,
            errcode: 93000,
            message: 'errcode 93000: invalid webhook key',
            warningMessageId: null,
          }),
        )
      }
      if (init?.method === 'DELETE') return jsonResponse(ok(null))
      return jsonResponse(ok(ruleView()))
    })
    const client = createApiClient({ baseUrl: 'http://api.test', tenantId: '1', fetchFn })
    await listWarningRules(client)
    await setWarningRuleEnabled(client, 7, false)
    const outcome = await testPushWarningRule(client, 7)
    await deleteWarningRule(client, 7)
    expect(calls.map((c) => `${c.method} ${c.url}`)).toEqual([
      'GET http://api.test/api/omp/warning-rules',
      'POST http://api.test/api/omp/warning-rules/7/enabled',
      'POST http://api.test/api/omp/warning-rules/7/test-push',
      'DELETE http://api.test/api/omp/warning-rules/7',
    ])
    expect(calls[1]?.body).toEqual({ enabled: false })
    // 失败结果原文透传（success=false 是业务结果、非异常）
    expect(outcome.success).toBe(false)
    expect(outcome.errcode).toBe(93000)
    expect(outcome.message).toBe('errcode 93000: invalid webhook key')
  })

  it('新建规则：remindTarget 省略时不下发该键（保留语义在更新同理）', async () => {
    let body: Record<string, unknown> | null = null
    const fetchFn = vi.fn<FetchFn>(async (_url, init) => {
      body = init?.body ? (JSON.parse(String(init.body)) as Record<string, unknown>) : null
      return jsonResponse(ok(ruleView({ remindType: 'SYSTEM_NOTICE' })))
    })
    const client = createApiClient({ baseUrl: 'http://api.test', tenantId: '1', fetchFn })
    await createWarningRule(client, {
      name: '系统提示规则',
      remindType: 'SYSTEM_NOTICE',
      conditions: [{ code: 'INBOUND_DAMAGE', thresholdHours: null }],
    })
    expect(body).not.toBeNull()
    expect(Object.prototype.hasOwnProperty.call(body, 'remindTarget')).toBe(false)
    expect(body).toMatchObject({ name: '系统提示规则', remindType: 'SYSTEM_NOTICE' })
  })

  it('消息列表：筛选参数拼装（空值跳过）与 400 原文透传', async () => {
    const fetchFn = vi.fn<FetchFn>(async () => jsonResponse(ok([{ id: 101 }])))
    const client = createApiClient({ baseUrl: 'http://api.test', tenantId: '1', fetchFn })
    await listWarningMessages(client, {
      status: 'PENDING',
      warehouseId: 21,
      docNo: 'OUT20261208001',
      warnedFrom: '2026-12-08T00:00:00+08:00',
    })
    const [url] = fetchFn.mock.calls[0]!
    expect(String(url)).toBe(
      'http://api.test/api/omp/warning-messages?status=PENDING&warehouseId=21&docNo=OUT20261208001&warnedFrom=2026-12-08T00%3A00%3A00%2B08%3A00',
    )

    const failing = createApiClient({
      fetchFn: vi.fn<FetchFn>(async () =>
        jsonResponse(
          { code: 'VALIDATION_FAILED', message: 'webhook 地址未填，测试不可用', data: null },
          400,
        ),
      ),
    })
    const error = await testPushWarningRule(failing, 7).catch((e) => e)
    expect(error).toBeInstanceOf(ApiError)
    expect((error as ApiError).code).toBe('VALIDATION_FAILED')
    expect((error as ApiError).message).toBe('webhook 地址未填，测试不可用')
    // handle 端点路径断言
    const handleFetch = vi.fn<FetchFn>(async () => jsonResponse(ok({ id: 101, status: 'HANDLED' })))
    const handleClient = createApiClient({
      baseUrl: 'http://api.test',
      tenantId: '1',
      fetchFn: handleFetch,
    })
    await handleWarningMessage(handleClient, 101)
    expect(String(handleFetch.mock.calls[0]![0])).toBe(
      'http://api.test/api/omp/warning-messages/101/handle',
    )
    expect(handleFetch.mock.calls[0]![1]?.method).toBe('POST')
  })
})
