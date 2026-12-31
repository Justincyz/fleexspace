<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  claimExpiryFrom,
  claimLandingLocation,
  claimEffectiveStatus,
  dateInTimeZone,
  MOCK_CLAIMS,
  matchArrivalScan,
  validateClaimInput,
  type ArrivalMatch,
  type ClaimRecord,
  claimFromDto,
  createWmsClaim,
  customerCodeDirectory,
  getApiClient,
  isRealApiMode,
  listWmsClaims,
  listWmsCustomers,
  listWmsLocations,
  locationCodeDirectory,
  pageErrorText,
  scanWmsArrival,
  type LocationDirectoryEntryDto,
} from '@fleex/shared'
import { useDirtyFormDialog, useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadDirectoriesSeq = useRequestSeq()

/** §109 真列表：real 扫码/认领创建走服务端，台账走 GET /api/wms/claims 本仓列表面 */
const realMode = isRealApiMode()

/**
 * 到仓扫描工作站（第 3 波 #18）：
 * 扫码枪与手工录入走同一匹配（双通道同规则）；匹配顺序 跟踪号→入库单号→箱唛→退件跟踪号。
 * 全部未命中 → 识别为无预报包裹，给出认领单创建入口（一期做识别与提示，无预报认领生成留三期全量）。
 */
const warehouse = computed(() =>
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode),
)
const warehouseTz = computed(() => warehouse.value?.timeZone ?? 'UTC')

const scanCode = ref('')
const lastChannel = ref<'扫码枪' | '手工录入' | ''>('')
const match = ref<ArrivalMatch | null>(null)
/**
 * 深挖二十八轮：已扫描码快照——match 只对快照有效；输入变更（与快照不一致）
 * 或切仓即失效 match，认领单跟踪号取快照不取当前输入框。
 */
const scannedCode = ref('')
const claimBusy = ref(false)

watch(scanCode, (value) => {
  if (match.value && value.trim() !== scannedCode.value) {
    match.value = null
    scannedCode.value = ''
  }
})

const loadError = ref('')
/** 深挖三十轮：库位/客户目录失败独立收集，主队列（认领台账）照常赋值、旧目录保留 */
const directoryErrors = ref<Record<string, string>>({})
const directoryError = computed(() => Object.values(directoryErrors.value).join('；'))
function setDirectoryError(key: string, message: string | null) {
  const next = { ...directoryErrors.value }
  if (message) next[key] = message
  else delete next[key]
  directoryErrors.value = next
}
const locationDirectory = ref<Map<number, string>>(new Map())
/** §110 认领台账分页：real 服务端分页（page 0 起），mock 本地同语义切片 */
const claimsPage = ref(1)
const claimsPageSize = ref(50)
const claimsTotal = ref(0)
const realLocations = ref<LocationDirectoryEntryDto[]>([])
const customerIdByCode = ref<Map<string, number>>(new Map())
const customerDirectory = ref<Map<number, string>>(new Map())
async function loadDirectories() {
  const isCurrentLoadDirectories = loadDirectoriesSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const warehouseId = sessionContext().warehouseId
  if (warehouseId === undefined) {
    loadError.value = '会话上下文缺失：无当前仓 warehouseId，无法到仓扫描'
    return
  }
  const client = getApiClient()
  let mainError: unknown = null
  const [locations, customers, claimPage] = await Promise.all([
    listWmsLocations(client, warehouseId).catch((error: unknown) => {
      setDirectoryError('locations', `库位目录加载失败：${pageErrorText(error)}`)
      return null
    }),
    listWmsCustomers(client).catch((error: unknown) => {
      setDirectoryError('customers', `客户目录加载失败：${pageErrorText(error)}`)
      return null
    }),
    listWmsClaims(client, {
      warehouseId,
      page: claimsPage.value - 1,
      size: claimsPageSize.value,
    }).catch((error: unknown) => {
      mainError = error
      return null
    }),
  ])
  if (!isCurrentLoadDirectories()) return
  if (locations) {
    realLocations.value = locations.filter((l) => l.enabled && !l.systemVirtual)
    locationDirectory.value = locationCodeDirectory(locations)
    setDirectoryError('locations', null)
  }
  if (customers) {
    customerDirectory.value = customerCodeDirectory(customers)
    customerIdByCode.value = new Map(customers.map((c) => [c.code, c.id]))
    setDirectoryError('customers', null)
  }
  if (!realLocations.value.some((l) => l.code === claimForm.stagingLocationCode)) {
    claimForm.stagingLocationCode = realLocations.value[0]?.code ?? ''
  }
  if (claimPage) {
    claimsTotal.value = claimPage.total
    claims.value = claimPage.items.map((dto) =>
      claimFromDto(dto, {
        customerCodeById: customerDirectory.value,
        warehouseCodeById: new Map([[warehouseId, session.currentWarehouseCode]]),
        locationCodeById: locationDirectory.value,
      }),
    )
    loadError.value = ''
  } else if (mainError) {
    loadError.value = `认领台账加载失败：${pageErrorText(mainError)}`
  }
}
onMounted(() => {
  if (realMode) void loadDirectories()
})
watch(
  () => session.currentWarehouseCode,
  () => {
    // 切仓失效上一仓的匹配结果（mock/real 同口径）
    match.value = null
    scannedCode.value = ''
    if (realMode) {
      claims.value = []
      claimsPage.value = 1
      void loadDirectories()
    }
  },
)

async function onClaimsPageChange() {
  if (realMode) await loadDirectories()
}
async function onClaimsSizeChange() {
  claimsPage.value = 1
  if (realMode) await loadDirectories()
}

async function doScan(channel: '扫码枪' | '手工录入') {
  const code = scanCode.value.trim()
  if (!code) return ElMessage.error('扫描/录入码不能为空，请扫描或录入跟踪号后再匹配')
  lastChannel.value = channel
  if (realMode) {
    const warehouseId = sessionContext().warehouseId
    if (warehouseId === undefined) {
      loadError.value = '会话上下文缺失：无当前仓 warehouseId'
      return
    }
    try {
      const r = await scanWmsArrival(getApiClient(), warehouseId, code)
      // 扫描期间输入已变更：响应对应旧码，丢弃不落 match
      if (scanCode.value.trim() !== code) return
      scannedCode.value = code
      match.value = r.found
        ? {
            kind:
              r.matchType === 'RETURN_TRACKING' || r.returnOrderId !== null ? 'return' : 'inbound',
            refCode: `单据ID:${r.inboundOrderId ?? r.returnOrderId ?? ''}`,
            canCreateClaim: false,
          }
        : { kind: 'none', refCode: '', canCreateClaim: r.canCreateClaim }
      loadError.value = ''
    } catch (error) {
      loadError.value = `到仓扫描失败：${pageErrorText(error)}`
      return
    }
  } else {
    scannedCode.value = code
    match.value = matchArrivalScan(code)
  }
  if (match.value.kind === 'none' && match.value.canCreateClaim) {
    ElMessage.warning('未匹配到任何单据：疑似无预报包裹，可创建认领单')
  } else if (match.value.kind !== 'none') {
    ElMessage.success(`已匹配${kindLabel(match.value.kind)} ${match.value.refCode}`)
  }
}

function kindLabel(kind: ArrivalMatch['kind']): string {
  return { inbound: '入库单', return: '退件单', transshipment: '转运单', none: '无' }[kind]
}

// --- 认领单创建（未命中入口） ---------------------------------------------------
const claims = ref<ClaimRecord[]>(realMode ? [] : MOCK_CLAIMS.map((c) => ({ ...c })))
/** 表格行：real 为服务端当页，mock 本地分页切片（同语义） */
const pagedClaims = computed(() =>
  realMode
    ? claims.value
    : claims.value.slice(
        (claimsPage.value - 1) * claimsPageSize.value,
        claimsPage.value * claimsPageSize.value,
      ),
)
const displayClaimsTotal = computed(() => (realMode ? claimsTotal.value : claims.value.length))
const claimDialog = ref(false)
const claimForm = reactive({
  trackingNo: '',
  opType: '直接创建' as ClaimRecord['opType'],
  customerCode: '',
  stagingLocationCode: realMode ? '' : 'MUSEKW01',
  remark: '',
  imageCount: 0,
})
// 深挖二十六轮：创建认领单弹窗脏守卫（tracker+离开+关闭路）
const {
  markClean: markClaimClean,
  onClosed: onClaimClosed,
  beforeClose: claimBeforeClose,
  requestClose: requestCloseClaim,
} = useDirtyFormDialog(
  () => (claimDialog.value ? { ...claimForm } : null),
  {
    leave: 'wms-arrival-scan-claim-dirty-leave-dialog',
    close: 'wms-arrival-scan-claim-dirty-close-dialog',
  },
  // 深挖三十一轮：既有 claimBusy 接入关窗守卫（保存中不关窗）
  { busy: () => claimBusy.value },
)
const todayWarehouse = computed(() => dateInTimeZone(new Date().toISOString(), warehouseTz.value))
const defaultExpiry = computed(() => claimExpiryFrom(todayWarehouse.value))

function openClaim() {
  if (!scannedCode.value) return ElMessage.error('请先扫描未命中包裹后再创建认领单')
  // 跟踪号取已扫描码快照，不取当前输入框（防改输入后串码建单）
  claimForm.trackingNo = scannedCode.value
  claimDialog.value = true
  markClaimClean()
}

async function submitClaim() {
  if (claimBusy.value) return
  claimBusy.value = true
  try {
    await submitClaimInner()
  } finally {
    claimBusy.value = false
  }
}

async function submitClaimInner() {
  const errors = validateClaimInput(claimForm)
  if (errors.length) return ElMessage.error(errors.join('；'))
  if (realMode) {
    const warehouseId = sessionContext().warehouseId
    const location = realLocations.value.find((l) => l.code === claimForm.stagingLocationCode)
    const customerId = claimForm.customerCode.trim()
      ? customerIdByCode.value.get(claimForm.customerCode.trim())
      : undefined
    if (warehouseId === undefined || !location) return ElMessage.error('暂存库位须选本仓真实库位')
    if (claimForm.customerCode.trim() && customerId === undefined)
      return ElMessage.error(`指定客户 ${claimForm.customerCode} 不在本仓客户目录`)
    try {
      await createWmsClaim(getApiClient(), {
        warehouseId,
        trackingNo: claimForm.trackingNo.trim(),
        operationType: claimForm.opType === '拆包清点' ? 'UNPACK_COUNT' : 'DIRECT_CREATE',
        customerId,
        stagingLocationId: location.id,
        remark: claimForm.remark.trim() || undefined,
        imageUrls: [],
        expiryDate: defaultExpiry.value,
      })
      markClaimClean()
      claimDialog.value = false
      claimsPage.value = 1
      // 深挖三十轮：写成功与刷新分账——成功先报，刷新失败明示不被清错吞
      ElMessage.success('认领单已创建并落服务端')
      await loadDirectories()
      if (loadError.value) {
        loadError.value = `认领单已落服务端、列表刷新失败请手动刷新（${loadError.value}）`
      }
    } catch (error) {
      loadError.value = `认领单创建失败：${pageErrorText(error)}`
    }
    return
  }
  claimsPage.value = 1
  claims.value.unshift({
    code: `IC${Date.now().toString().slice(-8)}`,
    trackingNo: claimForm.trackingNo.trim(),
    opType: claimForm.opType,
    customerCode: claimForm.customerCode || null,
    expiryDate: defaultExpiry.value,
    stagingLocationCode: claimForm.stagingLocationCode,
    status: 'pending',
    createdDate: todayWarehouse.value,
    remark: claimForm.remark,
    imageCount: claimForm.imageCount,
    warehouseCode: session.currentWarehouseCode,
  })
  markClaimClean()
  claimDialog.value = false
  ElMessage.success('认领单已创建（认领本身不收费）；失效日期为建单日 +30 天，单字段三端同显')
}

function effectiveStatus(c: ClaimRecord) {
  return claimEffectiveStatus(c, new Date().toISOString(), warehouseTz.value)
}
function landing(c: ClaimRecord) {
  return claimLandingLocation(c, effectiveStatus(c))
}
</script>

<template>
  <div>
    <h2 class="page-title">到仓扫描（{{ session.currentWarehouseCode }}）</h2>
    <el-alert
      v-if="loadError || directoryError"
      type="error"
      :closable="false"
      style="margin-bottom: 12px"
      data-testid="wms-arrival-scan-error"
      :title="[loadError, directoryError].filter(Boolean).join('；')"
    />
    <el-form inline>
      <el-form-item label="扫描/录入">
        <el-input
          v-model="scanCode"
          data-testid="wms-arrival-scan-scan-input"
          placeholder="跟踪号 / 入库单号 / 箱唛 / 退件跟踪号"
          style="width: 320px"
          @keyup.enter="doScan('扫码枪')"
        />
      </el-form-item>
      <el-form-item>
        <el-button
          type="primary"
          data-testid="wms-arrival-scan-scan-submit"
          @click="doScan('扫码枪')"
          >扫码枪通道</el-button
        >
        <el-button data-testid="wms-arrival-scan-manual-submit" @click="doScan('手工录入')"
          >手工录入通道</el-button
        >
      </el-form-item>
    </el-form>
    <p class="note">
      双通道同规则：扫码枪与手工录入触发同一匹配（顺序：跟踪号 → 入库单号 → 箱唛 →
      退件跟踪号）。<span v-if="lastChannel">上次通道：{{ lastChannel }}</span>
    </p>

    <el-alert
      v-if="match && match.kind !== 'none'"
      type="success"
      :closable="false"
      :title="`匹配到${kindLabel(match.kind)}：${match.refCode}，请前往对应作业页处理`"
    />
    <div v-else-if="match && match.canCreateClaim" class="claim-entry">
      <el-alert
        type="warning"
        :closable="false"
        title="全部未命中：该包裹无预报记录。可创建认领单留置（暂存库位落点），等待客户认领"
      />
      <el-button
        type="primary"
        class="claim-btn"
        data-testid="wms-arrival-scan-create-claim"
        @click="openClaim"
        >创建认领单</el-button
      >
    </div>

    <h3 class="section-title">本仓认领单</h3>
    <el-table
      :data="pagedClaims"
      border
      empty-text="暂无认领单"
      data-testid="wms-arrival-scan-table"
    >
      <el-table-column prop="code" label="认领单号" width="150" />
      <el-table-column prop="trackingNo" label="跟踪号" min-width="170" />
      <el-table-column prop="opType" label="操作类型" width="100" />
      <el-table-column label="指定客户" width="110">
        <template #default="{ row }">{{ row.customerCode ?? '未指定' }}</template>
      </el-table-column>
      <el-table-column prop="expiryDate" label="失效日期" width="110" />
      <el-table-column label="落点" min-width="170">
        <template #default="{ row }">{{ landing(row) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="100">
        <template #default="{ row }">
          <el-tag
            :type="
              effectiveStatus(row) === 'expired'
                ? 'danger'
                : effectiveStatus(row) === 'pending'
                  ? 'warning'
                  : 'success'
            "
          >
            {{
              { pending: '待认领', claimed: '已认领', converted: '已转单', expired: '已到期' }[
                effectiveStatus(row)
              ]
            }}
          </el-tag>
        </template>
      </el-table-column>
    </el-table>
    <el-pagination
      v-model:current-page="claimsPage"
      v-model:page-size="claimsPageSize"
      :total="displayClaimsTotal"
      :page-sizes="[10, 20, 50, 100]"
      layout="total, sizes, prev, pager, next"
      style="margin-top: 12px"
      data-testid="wms-arrival-scan-claims-pagination"
      @current-change="onClaimsPageChange"
      @size-change="onClaimsSizeChange"
    />
    <p class="note">
      失效日期 = 建单日（仓库时区）+30 天，单字段存储、三端同显；到期件自动移异常区
      Virtual_Location，落点永不为空。
    </p>

    <el-dialog
      v-model="claimDialog"
      title="创建认领单"
      width="520px"
      data-testid="wms-arrival-scan-claim-dialog"
      :before-close="claimBeforeClose"
      @closed="onClaimClosed"
    >
      <el-form :model="claimForm" label-width="100px">
        <el-form-item label="跟踪号">
          <el-input
            v-model="claimForm.trackingNo"
            data-testid="wms-arrival-scan-claim-tracking-input"
          />
        </el-form-item>
        <el-form-item label="操作类型">
          <el-select v-model="claimForm.opType" data-testid="wms-arrival-scan-claim-type-select">
            <el-option label="直接创建" value="直接创建" />
            <el-option label="拆包清点" value="拆包清点" />
          </el-select>
        </el-form-item>
        <el-form-item label="指定客户">
          <el-input
            v-model="claimForm.customerCode"
            placeholder="可空，认领时指定"
            data-testid="wms-arrival-scan-claim-customer-input"
          />
        </el-form-item>
        <el-form-item label="失效日期">
          <el-input
            :model-value="defaultExpiry"
            disabled
            data-testid="wms-arrival-scan-claim-expiry-input"
          />
          <span class="note">默认建单日 +30 天</span>
        </el-form-item>
        <el-form-item label="暂存库位">
          <el-select
            v-model="claimForm.stagingLocationCode"
            data-testid="wms-arrival-scan-claim-location-select"
          >
            <template v-if="realMode">
              <el-option v-for="l in realLocations" :key="l.id" :label="l.code" :value="l.code" />
            </template>
            <template v-else>
              <el-option label="MUSEKW01" value="MUSEKW01" />
              <el-option label="Virtual_Location（异常区）" value="Virtual_Location" />
            </template>
          </el-select>
        </el-form-item>
        <el-form-item label="图片数量">
          <el-input-number
            v-model="claimForm.imageCount"
            :min="0"
            :max="10"
            :disabled="realMode"
            data-testid="wms-arrival-scan-claim-image-count-input"
          />
          <span v-if="realMode" class="note" data-testid="wms-arrival-scan-claim-image-real-note">
            图片数量未接通服务端（认领载荷不含图片），真实模式不录入
          </span>
          <span v-else class="note">最多 10 张</span>
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="claimForm.remark" data-testid="wms-arrival-scan-claim-remark-input" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="wms-arrival-scan-dialog-cancel"
          @click="requestCloseClaim(() => (claimDialog = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="wms-arrival-scan-dialog-confirm"
          :loading="claimBusy"
          :disabled="claimBusy"
          @click="submitClaim"
          >创建</el-button
        >
      </template>
    </el-dialog>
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
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin-top: 10px;
}
.claim-btn {
  margin-top: 12px;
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
