<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  approveDefectiveDisposal,
  destroyDecide,
  destroySubmitGate,
  formatDateTimeInTimeZone,
  getApiClient,
  listDefectiveDisposals,
  listWmsLocations,
  listWmsLocationStock,
  listWmsProducts,
  locationCodeDirectory,
  MOCK_DESTROY_REQUESTS,
  pageErrorText,
  productSkuDirectory,
  rejectDefectiveDisposal,
  requestDefectiveDisposal,
  type DestroyRecord,
  type LocationDirectoryEntryDto,
  type ProductDirectoryEntryDto,
  isRealApiMode,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRealSeq = useRequestSeq()

/** §108 接线二：real 销毁走次品弃置面（申请定位次品库存行→审批执行），mock 本地同语义 */
const realMode = isRealApiMode()

/**
 * 销毁（第 3 波 · 规格 §10.2 #10 / WP-04 口径）：
 * 申请须二次确认（缺失 → DESTRUCTION_APPROVAL_REQUIRED），生成待审批审计；
 * 审批通过后执行并全程留痕（落点/数量/操作人/审批人/时间）。
 * 领星「一键销毁无确认无审批无留痕」为实测缺陷，不复刻。
 */
type DestroyRow = DestroyRecord & { id?: number }
const requests = ref<DestroyRow[]>(realMode ? [] : MOCK_DESTROY_REQUESTS.map((r) => ({ ...r })))
const loadError = ref('')
/** 深挖三十轮：库位/产品目录失败独立收集，销毁台账照常赋值、旧目录保留 */
const directoryErrors = ref<Record<string, string>>({})
const directoryError = computed(() => Object.values(directoryErrors.value).join('；'))
function setDirectoryError(key: string, message: string | null) {
  const next = { ...directoryErrors.value }
  if (message) next[key] = message
  else delete next[key]
  directoryErrors.value = next
}
const realLocations = ref<LocationDirectoryEntryDto[]>([])
const realProducts = ref<ProductDirectoryEntryDto[]>([])
const locationOptions = computed(() =>
  realMode
    ? realLocations.value.map((l) => ({
        label: `${l.code}（${l.zoneType === 'DEFECTIVE' ? '次品区' : '正品区'}）`,
        value: l.code,
      }))
    : [
        { label: 'MUSEKW02（次品区）', value: 'MUSEKW02' },
        { label: 'MUSEKW01（正品区）', value: 'MUSEKW01' },
      ],
)

async function loadReal() {
  const isCurrentLoadReal = loadRealSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const warehouseId = sessionContext().warehouseId
  if (warehouseId === undefined) {
    loadError.value = '会话上下文缺失：无当前仓 warehouseId，无法加载销毁申请'
    return
  }
  const client = getApiClient()
  let mainError: unknown = null
  const [disposals, locations, products] = await Promise.all([
    listDefectiveDisposals(client, warehouseId).catch((error: unknown) => {
      mainError = error
      return null
    }),
    listWmsLocations(client, warehouseId).catch((error: unknown) => {
      setDirectoryError('locations', `库位目录加载失败：${pageErrorText(error)}`)
      return null
    }),
    listWmsProducts(client, warehouseId).catch((error: unknown) => {
      setDirectoryError('products', `产品目录加载失败：${pageErrorText(error)}`)
      return null
    }),
  ])
  if (!isCurrentLoadReal()) return
  if (locations) {
    realLocations.value = locations
    setDirectoryError('locations', null)
  }
  if (products) {
    realProducts.value = products
    setDirectoryError('products', null)
  }
  if (!realLocations.value.some((l) => l.code === form.locationCode)) {
    form.locationCode =
      realLocations.value.find((l) => l.zoneType === 'DEFECTIVE')?.code ??
      realLocations.value[0]?.code ??
      ''
  }
  if (disposals) {
    const skuById = productSkuDirectory(realProducts.value)
    const locationById = locationCodeDirectory(realLocations.value)
    requests.value = disposals.map((d) => ({
      id: d.id,
      code: d.docNo,
      sku: skuById.get(d.productId) ?? String(d.productId),
      qty: d.qty,
      locationCode: locationById.get(d.locationId) ?? String(d.locationId),
      reason: d.remark ?? d.destination,
      status:
        d.status === 'EXECUTED'
          ? 'executed'
          : d.status === 'REJECTED'
            ? 'rejected'
            : 'pending_approval',
      requester: d.operator,
      approver: d.approver,
      requestedAtIso: d.requestedAt,
      decidedAtIso: d.executedAt,
    }))
    loadError.value = ''
  } else if (mainError) {
    loadError.value = `销毁申请加载失败：${pageErrorText(mainError)}`
  }
}
onMounted(() => {
  if (realMode) void loadReal()
})
watch(
  () => session.currentWarehouseCode,
  () => {
    if (realMode) void loadReal()
  },
)
const form = reactive({
  sku: '',
  qty: 1,
  locationCode: 'MUSEKW02',
  reason: '',
  secondConfirmed: false,
})
/** 深挖二十八轮：提交成功后清 SKU/数量/原因（落点库位保留，防残留表单重复提交） */
function clearFormAfterSuccess() {
  form.sku = ''
  form.qty = 1
  form.reason = ''
  form.secondConfirmed = false
}
const operator = session.result?.profile.displayName ?? '仓库操作员A'
const warehouseTz =
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode)?.timeZone ?? 'UTC'

async function submit() {
  const gate = destroySubmitGate(form)
  if (gate) return ElMessage.error(gate)
  if (!form.sku.trim()) return ElMessage.error('SKU 必填')
  if (form.qty <= 0) return ElMessage.error('销毁数量必须大于 0')
  if (realMode) {
    const warehouseId = sessionContext().warehouseId
    if (warehouseId === undefined) return ElMessage.error('会话上下文缺失：无当前仓 warehouseId')
    const product = realProducts.value.find((p) => p.sku === form.sku.trim())
    if (!product)
      return ElMessage.error(`SKU ${form.sku.trim()} 不在本仓产品目录，无法定位次品库存行`)
    const location = realLocations.value.find((l) => l.code === form.locationCode)
    if (!location) return ElMessage.error(`落点库位 ${form.locationCode} 不在本仓库位目录`)
    try {
      const client = getApiClient()
      // 深挖三十轮：逐页查找次品行（固定 200 截断会误判无次品行）
      let row: Awaited<ReturnType<typeof listWmsLocationStock>>['items'][number] | undefined
      let seen = 0
      let total = Number.POSITIVE_INFINITY
      for (let pageNo = 0; seen < total && !row; pageNo += 1) {
        const stock = await listWmsLocationStock(client, {
          warehouseId,
          productId: product.id,
          locationId: location.id,
          page: pageNo,
          size: 200,
        })
        total = stock.total
        seen += stock.items.length
        row = stock.items.find((r) => r.quality === 'DEFECTIVE' && r.qtyAvailable > 0)
        if (stock.items.length === 0) break
      }
      if (!row) {
        return ElMessage.error(
          `落点 ${form.locationCode} 无 ${form.sku.trim()} 次品可用库存行，销毁申请不落服务端`,
        )
      }
      await requestDefectiveDisposal(client, {
        inventoryId: row.id,
        qty: form.qty,
        destination: form.reason.trim() || '销毁',
        remark: form.reason.trim() || null,
        confirmed: true,
      })
      clearFormAfterSuccess()
      ElMessage.success('销毁申请已提交，进入待审批（未审批不得执行）')
      await loadReal()
    } catch (error) {
      loadError.value = `销毁申请提交失败：${pageErrorText(error)}`
      ElMessage.error(loadError.value)
    }
    return
  }
  requests.value.unshift({
    code: `DEST-${Date.now().toString().slice(-8)}`,
    sku: form.sku.trim(),
    qty: form.qty,
    locationCode: form.locationCode,
    reason: form.reason,
    status: 'pending_approval',
    requester: operator,
    approver: null,
    requestedAtIso: new Date().toISOString(),
    decidedAtIso: null,
  })
  clearFormAfterSuccess()
  ElMessage.success('销毁申请已提交，进入待审批（未审批不得执行）')
}

async function decide(row: DestroyRow, decision: 'approve' | 'reject') {
  if (realMode) {
    if (row.id === undefined) return ElMessage.error('销毁申请缺服务端 id，无法审批')
    try {
      const client = getApiClient()
      if (decision === 'approve') await approveDefectiveDisposal(client, row.id)
      else await rejectDefectiveDisposal(client, row.id)
      ElMessage.success(
        decision === 'approve'
          ? '审批通过：销毁已执行，库存流水已生成（全程留痕）'
          : '已驳回：销毁不执行',
      )
      await loadReal()
    } catch (error) {
      loadError.value = `销毁审批失败：${pageErrorText(error)}`
      ElMessage.error(loadError.value)
    }
    return
  }
  const idx = requests.value.findIndex((r) => r.code === row.code)
  if (idx < 0) return
  requests.value[idx] = destroyDecide(row, decision, '仓库主管B', new Date().toISOString())
  ElMessage.success(
    decision === 'approve'
      ? '审批通过：销毁已执行，库存流水已生成（全程留痕）'
      : '已驳回：销毁不执行',
  )
}

function fmt(iso: string | null): string {
  return iso ? formatDateTimeInTimeZone(iso, warehouseTz) : '—'
}
</script>

<template>
  <div>
    <h2 class="page-title">销毁（{{ session.currentWarehouseCode }}）</h2>
    <el-alert
      v-if="loadError || directoryError"
      type="error"
      :closable="false"
      style="margin-bottom: 12px"
      data-testid="wms-destroy-error"
      :title="[loadError, directoryError].filter(Boolean).join('；')"
    />
    <el-alert
      type="warning"
      :closable="false"
      title="销毁须二次确认 + 审批后执行，全程留痕（落点/数量/操作人/审批人/时间）；无确认、无审批、无留痕的一键销毁不复刻。"
    />
    <el-form :model="form" label-width="110px" class="destroy-form">
      <el-form-item label="SKU"
        ><el-input v-model="form.sku" data-testid="wms-destroy-sku-input"
      /></el-form-item>
      <el-form-item label="数量"
        ><el-input-number v-model="form.qty" :min="1" data-testid="wms-destroy-qty-input"
      /></el-form-item>
      <el-form-item label="落点库位">
        <el-select v-model="form.locationCode" data-testid="wms-destroy-location-select">
          <el-option
            v-for="o in locationOptions"
            :key="o.value"
            :label="o.label"
            :value="o.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="销毁原因"
        ><el-input v-model="form.reason" data-testid="wms-destroy-reason-input"
      /></el-form-item>
      <el-form-item label="二次确认">
        <el-checkbox v-model="form.secondConfirmed" data-testid="wms-destroy-confirm-checkbox">
          已核对 SKU、数量与落点，确认提交销毁审批
        </el-checkbox>
      </el-form-item>
      <el-form-item>
        <el-button type="primary" data-testid="wms-destroy-submit" @click="submit"
          >提交销毁申请</el-button
        >
      </el-form-item>
    </el-form>

    <h3 class="section-title">销毁申请与审批留痕</h3>
    <el-table :data="requests" border data-testid="wms-destroy-table">
      <el-table-column prop="code" label="申请单号" width="160" />
      <el-table-column prop="sku" label="SKU" min-width="180" />
      <el-table-column prop="qty" label="数量" width="70" />
      <el-table-column prop="locationCode" label="落点" width="120" />
      <el-table-column prop="reason" label="原因" min-width="140" />
      <el-table-column prop="requester" label="操作人" width="120" />
      <el-table-column label="申请时间" width="170">
        <template #default="{ row }">{{ fmt(row.requestedAtIso) }}</template>
      </el-table-column>
      <el-table-column prop="approver" label="审批人" width="110">
        <template #default="{ row }">{{ row.approver ?? '—' }}</template>
      </el-table-column>
      <el-table-column label="审批/执行时间" width="170">
        <template #default="{ row }">{{ fmt(row.decidedAtIso) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="110">
        <template #default="{ row }">
          <el-tag
            :type="
              row.status === 'executed'
                ? 'success'
                : row.status === 'rejected'
                  ? 'danger'
                  : 'warning'
            "
          >
            {{
              { pending_approval: '待审批', executed: '已执行', rejected: '已驳回' }[
                row.status as string
              ]
            }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="审批" width="150">
        <template #default="{ row }">
          <span v-if="row.status === 'pending_approval'">
            <el-button
              size="small"
              type="primary"
              :data-testid="`wms-destroy-row-approve-${row.code}`"
              @click="decide(row, 'approve')"
              >通过并执行</el-button
            >
            <el-button
              size="small"
              :data-testid="`wms-destroy-row-reject-${row.code}`"
              @click="decide(row, 'reject')"
              >驳回</el-button
            >
          </span>
        </template>
      </el-table-column>
    </el-table>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.section-title {
  font-size: 15px;
  margin: 20px 0 10px;
}
.destroy-form {
  max-width: 480px;
  margin-top: 16px;
}

/* ui/redesign 全页收敛（2026-12-31，按 Kite 设计+设计语言，只改样式）：
   页标题深蓝加粗、次级文字统一、工具栏/筛选行距、错误与空状态呈现、
   表格数字等宽；全局元素层见 styles/tokens.css。 */
.page-title{color:var(--fs-navy-900);font-weight:800;letter-spacing:.01em}
.section-title,.guide-title,.expand-title,.cat-title{color:var(--fs-navy-900);font-weight:700}
.note,.hint,.muted,.form-note,.field-note,.formula-note,.scope-note,.fee-note,.page-note{color:var(--fs-text-secondary)}
.toolbar,.filter-row,.filter-form,.page-head{row-gap:8px}
.load-error,.dialog-error,.list-error,.submit-error,.dialog-alert,.page-alert,.warning,.notice{border-radius:var(--fs-radius-panel)}
.stat-card,.dashboard-card,.result-panel,.guide-panel,.destroy-panel{border-radius:var(--fs-radius-card)}
.tbl,.detail{font-variant-numeric:tabular-nums}
.pager{margin-top:14px}
.tag-gap{margin-left:6px}

/* WMS 扫码站（设计语言：大输入/大点击目标/结果大字，行高52） */
.station,.scan-row,.gate-form{font-size:15px}
.station .el-input__wrapper,.scan-row .el-input__wrapper,.gate-form .el-input__wrapper{min-height:52px;border-radius:14px!important}
.station .el-input__inner,.scan-row .el-input__inner{font-size:18px;font-weight:600;letter-spacing:.02em}
.station .el-button,.scan-row .el-button,.bottom-bar .el-button{min-height:48px;padding:0 24px;font-size:15px}
.progress{font-size:17px;font-weight:700;color:var(--fs-navy-900);font-variant-numeric:tabular-nums}
.result-panel{background:#e6f4ec;border:1px solid #bfe3cf;color:var(--fs-success);padding:14px 18px;font-weight:600}
.blocker{color:var(--fs-exception);font-weight:700}
.bottom-bar{position:sticky;bottom:0;background:rgb(255 255 255/92%);backdrop-filter:blur(var(--fs-glass-blur));padding:12px 0;z-index:5}
.line-location{font-weight:700;color:var(--fs-navy-900)}
</style>
