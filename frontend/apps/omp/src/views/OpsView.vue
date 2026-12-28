<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  claimExpiryRunLocal,
  completeCancelLocal,
  completeCancelOmpInboundOrder,
  creditExpiryRunLocal,
  customerCodeDirectory,
  dateInTimeZone,
  getApiClient,
  inboundOrderFromDto,
  isRealApiMode,
  listOmpCustomers,
  listOmpInboundOrders,
  listOmpWarehouses,
  MOCK_CLAIMS,
  MOCK_CUSTOMER_CREDIT_LIMITS,
  MOCK_OPS_EXPIRED_CLAIM,
  MOCK_OPS_INBOUND_ORDERS,
  MOCK_RENT_SETTLEMENT_PENDING,
  rentSettlementRunLocal,
  runOmpClaimExpiry,
  runOmpCreditExpiry,
  runOmpRentSettlement,
  warehouseCodeDirectory,
  type CustomerCreditLimitRecord,
  type InboundOrderRecord,
  pageErrorText,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadCancellingSeq = useRequestSeq()

/**
 * 运维处置（库存分质量对齐 + WP-04 新端点接线包 2026-12-08，契约
 * OMP v1.0.8，后端 backend/README §34②③；目录端点接线包 2026-12-08
 * 升契约 OMP v1.0.9，后端 §35）：OMP 运维面两项手动处置——认领到期
 * 手动触发（POST /api/omp/ops/claim-expiry/run）与入库单完成取消
 * （POST /api/omp/inbound-orders/{id}/complete-cancel）。
 * 菜单挂载口径：OMP 菜单骨架为实测权威枚举（一级 14 / 二级 48，
 * mock.test 钉死），不新增菜单节点；本页经任务中心（omp.tools.tasks →
 * 目录 OMP-11.1）页内入口进入，路由 /tools/ops 显式注册，权限目录对应
 * 工具组 OMP-11（如实登记于 frontend/README §19）。
 * - 认领到期触发：与定时任务同一 service 方法（expireClaims），仅待认领
 *   且仓库时区今日已过失效日的单据落 EXPIRED 并回落异常区虚拟库位；
 *   结果呈现本次到期单数 expiredCount。mock 以同口径本地规则运行
 *   （MOCK_CLAIMS + 已过失效日样例单，重复触发不重计）。
 * - 完成取消：两段式第二段，仅 CANCELLING 可完成、落终态 CANCELLED，
 *   非 CANCELLING 409 / 不存在 404 原文呈现。real 模式改拉
 *   GET /api/omp/inbound-orders?status=CANCELLING 清单做行级呈现与行级
 *   处置（§35.4 口径；§19 的单据 ID 直达过渡形态退役），客户 / 仓库代码
 *   经客户目录与仓库列表回填；mock 模式以样例清单呈现行级处置。
 * - 计费设置面接线包（2026-12-08，契约 OMP v1.0.10，后端 §39④⑤）增两卡：
 *   仓租日结手动触发（POST /api/omp/ops/rent-settlement/run，与定时任务
 *   同一 service 方法；rentDate 可空、省略 = 前一日 T+1 口径，结果呈现
 *   rentDate 与本次新生成仓租费用单数 createdCount，重复触发不重复出单）
 *   与授信到期清零手动触发（POST /api/omp/ops/credit-expiry/run，与每日
 *   00:10 定时任务同一方法；结果呈现本次清零行数 clearedCount）。
 *   mock 以同口径本地规则运行（待结样例表 / 授信行样例，重复触发幂等）。
 */
const realMode = isRealApiMode()
const warehouseTz =
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode)?.timeZone ?? 'UTC'

// ---------------------------------------------------------------------------
// 认领到期手动触发
// ---------------------------------------------------------------------------

const expiryRunning = ref(false)
const expiryError = ref('')
const expiryResult = ref('')
const mockExpiredCodes = ref<Set<string>>(new Set())

async function runClaimExpiry() {
  expiryError.value = ''
  expiryRunning.value = true
  try {
    if (realMode) {
      const result = await runOmpClaimExpiry(getApiClient())
      expiryResult.value = `本次触发完成：到期 ${result.expiredCount} 单（落 EXPIRED 并回落异常区虚拟库位）`
      ElMessage.success(expiryResult.value)
      return
    }
    const claims = [...MOCK_CLAIMS, MOCK_OPS_EXPIRED_CLAIM]
    const expired = claimExpiryRunLocal(
      claims,
      mockExpiredCodes.value,
      new Date().toISOString(),
      warehouseTz,
    )
    for (const code of expired) mockExpiredCodes.value.add(code)
    expiryResult.value = expired.length
      ? `本次触发完成：到期 ${expired.length} 单（${expired.join('、')}，落 EXPIRED 并回落异常区虚拟库位）`
      : '本次触发完成：到期 0 单（无已过失效日的待认领单）'
    ElMessage.success(expiryResult.value)
  } catch (error) {
    const text = pageErrorText(error)
    expiryError.value = `认领到期触发失败：${text}`
  } finally {
    expiryRunning.value = false
  }
}

// ---------------------------------------------------------------------------
// 入库单完成取消
// ---------------------------------------------------------------------------

const mockOrders = ref<InboundOrderRecord[]>(MOCK_OPS_INBOUND_ORDERS.map((o) => ({ ...o })))
const cancelError = ref('')
/** 深挖二十二轮：客户/仓库标签目录失败独立收集落取消清单错误区，刷新失败保留旧目录 */
const directoryErrors = ref<Record<string, string>>({})
const directoryError = computed(() => Object.values(directoryErrors.value).join('；'))
function setDirectoryError(key: string, message: string | null) {
  const next = { ...directoryErrors.value }
  if (message) next[key] = message
  else delete next[key]
  directoryErrors.value = next
}
const cancelCustomerDirectory = ref<Map<number, string>>(new Map())
const cancelWarehouseDirectory = ref<Map<number, string>>(new Map())
const cancelResult = ref('')

async function completeCancelMock(order: InboundOrderRecord) {
  cancelError.value = ''
  const res = completeCancelLocal(order)
  if (!res.ok || !res.order) {
    cancelError.value = `完成取消失败：${pageErrorText({ code: 'ILLEGAL_STATE_TRANSITION', message: res.message })}`
    return
  }
  mockOrders.value = mockOrders.value.map((o) =>
    o.code === res.order?.code ? (res.order as InboundOrderRecord) : o,
  )
  ElMessage.success(`入库单 ${order.code} 已完成取消（CANCELLED）`)
}

/** real 模式取消中清单（GET /api/omp/inbound-orders?status=CANCELLING） */
const realOrders = ref<InboundOrderRecord[]>([])
/** 深挖三十轮：取消中清单 total（逐页拉全后与已加载数同显，不截断丢单） */
const cancelTotal = ref(0)
/** real 模式列表 DTO 的数值 ID 索引（单号 → id，完成取消端点寻址用） */
const cancelIdByCode = ref<Map<string, number>>(new Map())

async function loadCancelling() {
  const isCurrentLoadCancelling = loadCancellingSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const client = getApiClient()
  try {
    let mainError: unknown = null
    // 深挖三十轮：逐页拉全（固定 size:50 丢 total 会截断丢单）
    const fetchAllCancelling = async () => {
      const items: Awaited<ReturnType<typeof listOmpInboundOrders>>['items'] = []
      let total = Number.POSITIVE_INFINITY
      for (let pageNo = 0; items.length < total; pageNo += 1) {
        const page = await listOmpInboundOrders(client, {
          status: 'CANCELLING',
          page: pageNo,
          size: 50,
        })
        total = page.total
        items.push(...page.items)
        if (page.items.length === 0) break
      }
      return { items, total }
    }
    const [page, customers, warehouses] = await Promise.all([
      fetchAllCancelling().catch((error: unknown) => {
        mainError = error
        return null
      }),
      listOmpCustomers(client).catch((error: unknown) => {
        setDirectoryError('customers', `客户目录加载失败：${pageErrorText(error)}`)
        return null
      }),
      listOmpWarehouses(client).catch((error: unknown) => {
        setDirectoryError('warehouses', `仓库目录加载失败：${pageErrorText(error)}`)
        return null
      }),
    ])
    if (!isCurrentLoadCancelling()) return
    if (customers) {
      cancelCustomerDirectory.value = customerCodeDirectory(customers)
      setDirectoryError('customers', null)
    }
    if (warehouses) {
      cancelWarehouseDirectory.value = warehouseCodeDirectory(warehouses)
      setDirectoryError('warehouses', null)
    }
    const customerDirectory = cancelCustomerDirectory.value
    const warehouseDirectory = cancelWarehouseDirectory.value
    if (!page) throw mainError
    cancelTotal.value = page.total
    cancelIdByCode.value = new Map(page.items.map((dto) => [dto.docNo, dto.id]))
    realOrders.value = page.items.map((dto) =>
      inboundOrderFromDto(dto, {
        warehouseCode: warehouseDirectory.get(dto.warehouseId) ?? String(dto.warehouseId),
        customerCodeById: customerDirectory,
      }),
    )
    cancelError.value = ''
  } catch (error) {
    if (!isCurrentLoadCancelling()) return
    const text = pageErrorText(error)
    cancelError.value = `取消中清单加载失败：${text}`
  }
}

async function completeCancelRealRow(order: InboundOrderRecord) {
  cancelError.value = ''
  cancelResult.value = ''
  const id = cancelIdByCode.value.get(order.code)
  if (id === undefined) {
    cancelError.value = `完成取消失败：未找到入库单 ${order.code} 的服务端 ID`
    return
  }
  try {
    const dto = await completeCancelOmpInboundOrder(getApiClient(), id)
    cancelResult.value = `入库单 ${dto.docNo} 已完成取消（${dto.status}）`
    ElMessage.success(cancelResult.value)
    await loadCancelling()
  } catch (error) {
    const text = pageErrorText(error)
    cancelError.value = `完成取消失败：${text}`
  }
}

// ---------------------------------------------------------------------------
// 仓租日结手动触发（计费设置面接线包，契约 OMP v1.0.10）
// ---------------------------------------------------------------------------

const rentDateInput = ref('')
const rentRunning = ref(false)
const rentError = ref('')
const rentResult = ref('')
const mockSettledRentDates = ref<Set<string>>(new Set())

/** YYYY-MM-DD 的前一日（纯日期运算，与时区无关） */
function previousDate(date: string): string {
  const d = new Date(`${date}T00:00:00Z`)
  d.setUTCDate(d.getUTCDate() - 1)
  return d.toISOString().slice(0, 10)
}

async function runRentSettlement() {
  rentError.value = ''
  rentResult.value = ''
  rentRunning.value = true
  try {
    if (realMode) {
      const result = await runOmpRentSettlement(getApiClient(), rentDateInput.value || undefined)
      rentResult.value = `本次触发完成：仓租日 ${result.rentDate}，新生成仓租费用单 ${result.createdCount} 单`
      ElMessage.success(rentResult.value)
      return
    }
    const rentDate =
      rentDateInput.value || previousDate(dateInTimeZone(new Date().toISOString(), warehouseTz))
    const result = rentSettlementRunLocal(
      MOCK_RENT_SETTLEMENT_PENDING,
      mockSettledRentDates.value,
      rentDate,
    )
    mockSettledRentDates.value.add(rentDate)
    rentResult.value = `本次触发完成：仓租日 ${result.rentDate}，新生成仓租费用单 ${result.createdCount} 单`
    ElMessage.success(rentResult.value)
  } catch (error) {
    const text = pageErrorText(error)
    rentError.value = `仓租日结触发失败：${text}`
  } finally {
    rentRunning.value = false
  }
}

// ---------------------------------------------------------------------------
// 授信到期清零手动触发（计费设置面接线包，契约 OMP v1.0.10）
// ---------------------------------------------------------------------------

const creditRunning = ref(false)
const creditError = ref('')
const creditResult = ref('')
const mockCreditRows = ref<CustomerCreditLimitRecord[]>(
  MOCK_CUSTOMER_CREDIT_LIMITS.map((r) => ({ ...r })),
)

async function runCreditExpiry() {
  creditError.value = ''
  creditResult.value = ''
  creditRunning.value = true
  try {
    if (realMode) {
      const result = await runOmpCreditExpiry(getApiClient())
      creditResult.value = `本次触发完成：清零授信行 ${result.clearedCount} 行（到期行额度清零并清空到期日，其余币种行不动）`
      ElMessage.success(creditResult.value)
      return
    }
    const today = dateInTimeZone(new Date().toISOString(), warehouseTz)
    const result = creditExpiryRunLocal(mockCreditRows.value, today)
    mockCreditRows.value = result.rows
    creditResult.value = `本次触发完成：清零授信行 ${result.clearedCount} 行（到期行额度清零并清空到期日，其余币种行不动）`
    ElMessage.success(creditResult.value)
  } catch (error) {
    const text = pageErrorText(error)
    creditError.value = `授信到期清零触发失败：${text}`
  } finally {
    creditRunning.value = false
  }
}

onMounted(() => {
  if (realMode) void loadCancelling()
})

const CANCEL_STATUS_LABELS: Record<string, string> = {
  cancelling: '取消中',
  cancelled: '已取消',
}
</script>

<template>
  <div>
    <h2 class="page-title">运维处置</h2>

    <el-card shadow="never" class="ops-card">
      <template #header>认领到期手动触发</template>
      <p class="note">
        对当前租户执行一次认领到期流转（与定时任务同一口径）：仅待认领且仓库时区今日已过失效日的
        单据落 EXPIRED 并回落异常区虚拟库位（落点永不为空）。生产调度配置不变，本入口只供运营
        处置与到期口径验证。
      </p>
      <el-button
        type="primary"
        data-testid="omp-ops-claim-expiry-run"
        :loading="expiryRunning"
        @click="runClaimExpiry"
        >立即触发到期流转</el-button
      >
      <el-alert
        v-if="expiryError"
        type="error"
        :closable="false"
        :title="expiryError"
        data-testid="omp-ops-claim-expiry-error"
        class="result-alert"
      />
      <p v-if="expiryResult" class="result-text" data-testid="omp-ops-claim-expiry-result">
        {{ expiryResult }}
      </p>
    </el-card>

    <el-card shadow="never" class="ops-card">
      <template #header>仓租日结手动触发</template>
      <p class="note">
        对当前租户执行一次仓租日结（与定时任务同一口径，重复触发不重复出单）：仓租日省略 =
        前一日（T+1），显式选择日期供运营补结与口径验证。生产调度配置不变。
      </p>
      <el-form inline>
        <el-form-item label="仓租日">
          <!-- el-date-picker 不透传 data-testid 到根元素，外包 div 承载标记（§53 口径） -->
          <div data-testid="omp-ops-rent-date-picker">
            <el-date-picker
              v-model="rentDateInput"
              type="date"
              value-format="YYYY-MM-DD"
              placeholder="省略 = 前一日"
            />
          </div>
        </el-form-item>
        <el-form-item>
          <el-button
            type="primary"
            data-testid="omp-ops-rent-run"
            :loading="rentRunning"
            @click="runRentSettlement"
            >立即触发仓租日结</el-button
          >
        </el-form-item>
      </el-form>
      <el-alert
        v-if="rentError"
        type="error"
        :closable="false"
        :title="rentError"
        data-testid="omp-ops-rent-error"
        class="result-alert"
      />
      <p v-if="rentResult" class="result-text" data-testid="omp-ops-rent-result">
        {{ rentResult }}
      </p>
    </el-card>

    <el-card shadow="never" class="ops-card">
      <template #header>授信到期清零手动触发</template>
      <p class="note">
        对当前租户执行一次授信到期清零（与每日 00:10 定时任务同一口径）：到期日已过的授信行
        逐行清零（额度清零并清空到期日），未到期行与其它币种行不动（D0006 客户 × 币种）。
        生产调度配置不变。
      </p>
      <el-button
        type="primary"
        data-testid="omp-ops-credit-expiry-run"
        :loading="creditRunning"
        @click="runCreditExpiry"
        >立即触发授信清零</el-button
      >
      <el-alert
        v-if="creditError"
        type="error"
        :closable="false"
        :title="creditError"
        data-testid="omp-ops-credit-expiry-error"
        class="result-alert"
      />
      <p v-if="creditResult" class="result-text" data-testid="omp-ops-credit-expiry-result">
        {{ creditResult }}
      </p>
    </el-card>

    <el-card shadow="never" class="ops-card">
      <template #header>入库单完成取消</template>
      <p class="note">
        取消为两段式：cancel 落取消中（CANCELLING）、完成取消落终态（CANCELLED）；非取消中状态 回
        409、单据不存在回 404，原文在下方呈现。
      </p>
      <template v-if="realMode">
        <el-form inline>
          <el-form-item>
            <el-button data-testid="omp-ops-cancel-refresh" @click="loadCancelling"
              >刷新取消中清单</el-button
            >
          </el-form-item>
        </el-form>
        <el-table :data="realOrders" border data-testid="omp-ops-cancel-table" empty-text="暂无符合条件的数据">
          <el-table-column prop="code" label="入库单号" width="150" / empty-text="暂无符合条件的数据">
          <el-table-column prop="customerCode" label="客户" width="110" / empty-text="暂无符合条件的数据">
          <el-table-column prop="warehouseCode" label="仓库" width="130" / empty-text="暂无符合条件的数据">
          <el-table-column prop="trackingNo" label="跟踪号" min-width="170" / empty-text="暂无符合条件的数据">
          <el-table-column label="状态" width="100" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              {{ CANCEL_STATUS_LABELS[row.status] ?? row.status }}
            </template>
          </el-table-column>
          <el-table-column label="操作" width="120" empty-text="暂无符合条件的数据">
            <template #default="{ row }">
              <el-button
                size="small"
                type="primary"
                :disabled="row.status !== 'cancelling'"
                :data-testid="`omp-ops-cancel-row-complete-${row.code}`"
                @click="completeCancelRealRow(row)"
                >完成取消</el-button
              >
            </template>
          </el-table-column>
        </el-table>
        <el-empty v-if="realOrders.length === 0" description="暂无取消中入库单" />
        <p class="note" data-testid="omp-ops-cancel-total">
          共 {{ cancelTotal }} 单，已加载 {{ realOrders.length }} 单{{
            realOrders.length < cancelTotal ? '（清单截断，请刷新重试）' : ''
          }}
        </p>
        <p class="note">
          清单来自 GET /api/omp/inbound-orders?status=CANCELLING（租户维度，行级处置；
          处置成功后自动重拉清单）。
        </p>
      </template>
      <el-table v-else :data="mockOrders" border data-testid="omp-ops-cancel-table" empty-text="暂无符合条件的数据">
        <el-table-column prop="code" label="入库单号" width="150" / empty-text="暂无符合条件的数据">
        <el-table-column prop="customerCode" label="客户" width="110" / empty-text="暂无符合条件的数据">
        <el-table-column prop="warehouseCode" label="仓库" width="130" / empty-text="暂无符合条件的数据">
        <el-table-column prop="trackingNo" label="跟踪号" min-width="170" / empty-text="暂无符合条件的数据">
        <el-table-column label="状态" width="100" empty-text="暂无符合条件的数据">
          <template #default="{ row }">
            {{ CANCEL_STATUS_LABELS[row.status] ?? row.status }}
          </template>
        </el-table-column>
        <el-table-column label="操作" width="120" empty-text="暂无符合条件的数据">
          <template #default="{ row }">
            <el-button
              size="small"
              type="primary"
              :disabled="row.status !== 'cancelling'"
              :data-testid="`omp-ops-cancel-row-complete-${row.code}`"
              @click="completeCancelMock(row)"
              >完成取消</el-button
            >
          </template>
        </el-table-column>
      </el-table>
      <el-alert
        v-if="cancelError || directoryError"
        type="error"
        :closable="false"
        :title="[cancelError, directoryError].filter(Boolean).join('；')"
        data-testid="omp-ops-cancel-error"
        class="result-alert"
      />
      <p v-if="cancelResult" class="result-text" data-testid="omp-ops-cancel-result">
        {{ cancelResult }}
      </p>
    </el-card>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.ops-card {
  max-width: 860px;
  margin-bottom: 16px;
}
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin: 0 0 12px;
}
.result-alert {
  margin-top: 12px;
}
.result-text {
  margin: 12px 0 0;
  color: var(--fs-text-on-light);
  font-size: 14px;
}

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
