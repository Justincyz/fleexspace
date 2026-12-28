<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { confirmBox } from '../confirm'
import {
  MOCK_CUSTOMER_BALANCES,
  MOCK_RECHARGES,
  RECHARGE_STATUS_LABELS,
  RECHARGE_VOUCHER_SCAN_LABELS,
  RECHARGE_VOUCHER_STATUS_LABELS,
  approveOmpRecharge,
  cleanupOmpVoucherRetention,
  cleanupVoucherRetentionLocal,
  approveRecharge,
  correctOmpRecharge,
  correctRecharge,
  sharedLocalRechargeVoucherStore,
  downloadOmpRechargeVoucher,
  downloadRechargeVoucherLocal,
  formatAttachmentSize,
  formatMoney,
  getApiClient,
  isRealApiMode,
  listOmpPendingRecharges,
  listOmpRechargeVouchers,
  getOmpRechargeVoucherSummary,
  mockRechargeVoucherSummary,
  rechargeVoucherSummaryText,
  type RechargeVoucherSummary,
  listRechargeVouchersLocal,
  rejectOmpRecharge,
  rejectRecharge,
  saveBlobAsDownload,
  type RechargeRecord,
  type RechargeVoucherAttachment,
  type VoucherRetentionCleanupResult,
  pageErrorText,
} from '@fleex/shared'
import { useDirtyFormDialog, useRequestSeq } from '@fleex/ui-shell'
import { session } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRealPendingSeq = useRequestSeq()

/**
 * 充值审核：待审更正（OCR 误读）→ 通过入账 / 驳回不入账（终态、无流水、
 * 余额不动）。real 待审列表/审核动作走 /api/omp/recharges 面；凭证附件
 * （backend §125/§126，契约 OMP v1.0.51）行「凭证」开弹窗——清单呈现
 * （隔离件明示不可下载）、READY 下载代理，mock 本地引擎同语义。
 */
const realMode = isRealApiMode()
const recharges = ref<RechargeRecord[]>(realMode ? [] : structuredClone(MOCK_RECHARGES))
const listError = ref('')

async function loadRealPending() {
  const isCurrentLoadRealPending = loadRealPendingSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  try {
    const pendingRows = await listOmpPendingRecharges(getApiClient())
    if (!isCurrentLoadRealPending()) return
    const processedRows = recharges.value.filter((r) => r.status !== 'PENDING')
    recharges.value = [...pendingRows, ...processedRows]
    listError.value = ''
  } catch (error) {
    if (!isCurrentLoadRealPending()) return
    listError.value = `待审充值加载失败：${pageErrorText(error)}`
  }
}

onMounted(() => {
  if (realMode) void loadRealPending()
})
const pending = computed(() => recharges.value.filter((r) => r.status === 'PENDING'))
const processed = computed(() => recharges.value.filter((r) => r.status !== 'PENDING'))

function replace(next: RechargeRecord) {
  recharges.value = recharges.value.map((r) => (r.id === next.id ? next : r))
}

const correctVisible = ref(false)
const correctForm = reactive({ amount: '', serialNo: '' })
// 深挖二十六轮：审核前更正弹窗脏守卫（tracker+离开+关闭路）
const {
  markClean: markCorrectClean,
  onClosed: onCorrectClosed,
  beforeClose: correctBeforeClose,
  saving: correctSaving,
  runSaving: runCorrectSaving,
  requestClose: requestCloseCorrect,
} = useDirtyFormDialog(() => (correctVisible.value ? { ...correctForm } : null), {
  leave: 'omp-recharge-audit-correct-dirty-leave-dialog',
  close: 'omp-recharge-audit-correct-dirty-close-dialog',
})
const active = ref<RechargeRecord | null>(null)
function openCorrect(r: RechargeRecord) {
  active.value = r
  correctForm.amount = r.amount
  correctForm.serialNo = r.serialNo ?? ''
  correctVisible.value = true
  markCorrectClean()
}
// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function runCorrect(...args: Parameters<typeof runCorrectInner>) {
  await runCorrectSaving(async () => {
    await runCorrectInner(...args)
  })
}
async function runCorrectInner() {
  if (!active.value) return
  try {
    const patch = { amount: correctForm.amount, serialNo: correctForm.serialNo || null }
    replace(
      realMode
        ? await correctOmpRecharge(getApiClient(), active.value.id, patch)
        : correctRecharge(active.value, patch),
    )
    markCorrectClean()
    correctVisible.value = false
    ElMessage.success('已更正（审核前可改金额/流水号）')
  } catch (e) {
    ElMessage.error(pageErrorText(e))
  }
}

async function runApprove(r: RechargeRecord) {
  // 深挖二十八轮：通过入账二次确认（入账即动余额，防误点）
  try {
    await confirmBox(
      `确认通过充值单 ${r.docNo} 并入账？入账后客户余额立即增加，终态不可撤销。`,
      '通过入账确认',
      {
        type: 'warning',
        testId: 'omp-recharge-audit-approve-dialog',
        confirmButtonText: '确认入账',
      },
    )
  } catch {
    return
  }
  try {
    if (realMode) {
      replace(await approveOmpRecharge(getApiClient(), r.id))
      ElMessage.success('已入账')
      return
    }
    const tail =
      MOCK_CUSTOMER_BALANCES.find(
        (b) => b.customerCode === r.customerCode && b.currency === r.currency,
      )?.balance ?? '0.000000'
    const { recharge, flow } = approveRecharge(
      r,
      tail,
      session.result?.profile.account ?? 'omp-admin',
    )
    replace(recharge)
    ElMessage.success(`已入账：流水 ${flow.refDocNo}，入账后余额 ${formatMoney(flow.balanceAfter)}`)
  } catch (e) {
    ElMessage.error(pageErrorText(e))
  }
}

const rejectVisible = ref(false)
const rejectNote = ref('')
// 深挖二十六轮：驳回充值弹窗脏守卫（只看驳回原因；voucher 清单不接）
const {
  markClean: markRejectClean,
  onClosed: onRejectClosed,
  beforeClose: rejectBeforeClose,
  saving: rejectSaving,
  runSaving: runRejectSaving,
  requestClose: requestCloseReject,
} = useDirtyFormDialog(() => (rejectVisible.value ? { note: rejectNote.value } : null), {
  leave: 'omp-recharge-audit-reject-dirty-leave-dialog',
  close: 'omp-recharge-audit-reject-dirty-close-dialog',
})
function openReject(r: RechargeRecord) {
  active.value = r
  rejectNote.value = ''
  rejectVisible.value = true
  markRejectClean()
}
// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function runReject(...args: Parameters<typeof runRejectInner>) {
  await runRejectSaving(async () => {
    await runRejectInner(...args)
  })
}
async function runRejectInner() {
  if (!active.value) return
  try {
    replace(
      realMode
        ? await rejectOmpRecharge(getApiClient(), active.value.id, rejectNote.value)
        : rejectRecharge(active.value, rejectNote.value),
    )
    markRejectClean()
    rejectVisible.value = false
    ElMessage.success('已驳回：不入账、无流水')
  } catch (e) {
    ElMessage.error(pageErrorText(e))
  }
}

/** 审核面凭证弹窗：清单 + READY 下载，隔离件呈现状态不可下载 */
// 深挖二十八轮：同端跨页共享单例仓（离页回页保留；跨端为 mock 限制）
const voucherStore = sharedLocalRechargeVoucherStore()
const voucherVisible = ref(false)
const voucherTarget = ref<RechargeRecord | null>(null)
const vouchers = ref<RechargeVoucherAttachment[]>([])
const voucherError = ref('')
// 深挖四十轮：凭证 summary 容量呈现（契约 OMP v1.0.65，maxCount=5）
const voucherSummary = ref<RechargeVoucherSummary | null>(null)

async function openVouchers(row: RechargeRecord) {
  voucherTarget.value = row
  voucherVisible.value = true
  voucherError.value = ''
  vouchers.value = []
  voucherSummary.value = null
  try {
    vouchers.value = realMode
      ? await listOmpRechargeVouchers(getApiClient(), row.id)
      : listRechargeVouchersLocal(voucherStore, row.id)
    if (voucherTarget.value?.id !== row.id || !voucherVisible.value) return
    voucherSummary.value = realMode
      ? await getOmpRechargeVoucherSummary(getApiClient(), row.id)
      : mockRechargeVoucherSummary(vouchers.value)
  } catch (error) {
    voucherError.value = `凭证清单加载失败：${pageErrorText(error)}`
  }
}

async function runVoucherDownload(att: RechargeVoucherAttachment) {
  const target = voucherTarget.value
  if (!target) return
  voucherError.value = ''
  try {
    const download = realMode
      ? await downloadOmpRechargeVoucher(getApiClient(), target.id, att.id)
      : downloadRechargeVoucherLocal(voucherStore, target.id, att.id)
    saveBlobAsDownload(download)
  } catch (error) {
    voucherError.value = pageErrorText(error)
  }
}

/**
 * 凭证保留期手动清理面（backend §153，契约 OMP v1.0.58）：保留天数
 * 显式填写（不预填隐藏默认，年限待 Justin 定）；先 dry-run 预览候选，
 * 天数与预览一致才可真清，真清二次确认；待审单凭证永不清。
 */
const retentionDaysInput = ref('')
const retentionPreview = ref<VoucherRetentionCleanupResult | null>(null)
const retentionPreviewDays = ref<number | null>(null)
const retentionResult = ref('')
const retentionBusy = ref(false)
const retentionCanCleanup = computed(
  () =>
    retentionPreview.value !== null &&
    retentionPreviewDays.value !== null &&
    Number(retentionDaysInput.value) === retentionPreviewDays.value &&
    retentionPreview.value.candidates > 0,
)

async function runRetention(dryRun: boolean) {
  const days = Number(retentionDaysInput.value)
  if (!Number.isInteger(days) || days < 1 || days > 36500) {
    ElMessage.error('凭证保留天数须为 1~36500 的整数（显式给出，不取隐藏默认）')
    return
  }
  if (!dryRun) {
    try {
      await confirmBox(
        `确认真清保留 ${days} 天以外的终态单凭证？候选 ${retentionPreview.value?.candidates ?? 0} 份，文件体删除不可恢复，记录留痕标已清理。`,
        '凭证保留期真清确认',
        {
          type: 'warning',
          testId: 'omp-recharge-audit-retention-cleanup-dialog',
          confirmButtonText: '确认真清',
        },
      )
    } catch {
      return
    }
  }
  retentionBusy.value = true
  try {
    const r = realMode
      ? await cleanupOmpVoucherRetention(getApiClient(), days, dryRun)
      : cleanupVoucherRetentionLocal(voucherStore, recharges.value, days, dryRun)
    if (dryRun) {
      retentionPreview.value = r
      retentionPreviewDays.value = days
      retentionResult.value = `预览（dry-run，未删除）：保留 ${r.retentionDays} 天，候选 ${r.candidates} 份`
    } else {
      retentionPreview.value = null
      retentionPreviewDays.value = null
      retentionResult.value = `真清完成：候选 ${r.candidates} 份，已清理 ${r.removed} 份，释放 ${formatAttachmentSize(r.removedBytes)}，删文件失败 ${r.deleteFailures} 份（归孤儿对账）`
      ElMessage.success('凭证保留期清理完成')
    }
  } catch (e) {
    ElMessage.error(pageErrorText(e))
  } finally {
    retentionBusy.value = false
  }
}
</script>

<template>
  <div>
    <h2>充值审核</h2>
    <el-alert
      v-if="listError"
      type="error"
      show-icon
      :closable="false"
      data-testid="omp-recharge-audit-error"
      :title="listError"
      style="margin-bottom: 12px"
    />

    <el-card shadow="never" style="margin-bottom: 16px" data-testid="omp-recharge-audit-retention">
      <template #header>凭证保留期手动清理（终态单超期凭证删文件体留痕，待审永不清）</template>
      <div style="display: flex; gap: 12px; align-items: center; flex-wrap: wrap">
        <el-input
          v-model="retentionDaysInput"
          placeholder="保留天数（显式填写）"
          style="width: 200px"
          data-testid="omp-recharge-audit-retention-days"
        />
        <el-button
          :loading="retentionBusy"
          data-testid="omp-recharge-audit-retention-dry-run"
          @click="runRetention(true)"
        >
          预览候选（dry-run）
        </el-button>
        <el-button
          type="danger"
          :loading="retentionBusy"
          :disabled="!retentionCanCleanup"
          data-testid="omp-recharge-audit-retention-cleanup"
          @click="runRetention(false)"
        >
          真清
        </el-button>
        <span v-if="retentionResult" data-testid="omp-recharge-audit-retention-result">
          {{ retentionResult }}
        </span>
      </div>
    </el-card>
    <h3>待审核</h3>
    <el-table :data="pending" border data-testid="omp-recharge-audit-pending-table" empty-text="暂无符合条件的数据">
      <el-table-column prop="docNo" label="充值单号" min-width="140" />
      <el-table-column prop="customerCode" label="客户" width="100" />
      <el-table-column label="币种" width="80">
        <template #default="{ row }">{{ row.currency }}</template>
      </el-table-column>
      <el-table-column label="金额" width="120" align="right">
        <template #default="{ row }">{{ formatMoney(row.amount) }}</template>
      </el-table-column>
      <el-table-column prop="serialNo" label="流水号" min-width="200" />
      <el-table-column prop="createdAtIso" label="提交时间" min-width="180" />
      <el-table-column label="操作" width="310" fixed="right">
        <template #default="{ row }">
          <el-button
            size="small"
            :data-testid="`omp-recharge-audit-row-voucher-${row.docNo}`"
            @click="openVouchers(row)"
            >凭证</el-button
          >
          <el-button
            size="small"
            :data-testid="`omp-recharge-audit-row-correct-${row.docNo}`"
            @click="openCorrect(row)"
            >更正</el-button
          >
          <el-button
            size="small"
            type="primary"
            :data-testid="`omp-recharge-audit-row-approve-${row.docNo}`"
            @click="runApprove(row)"
            >通过入账</el-button
          >
          <el-button
            size="small"
            type="danger"
            :data-testid="`omp-recharge-audit-row-reject-${row.docNo}`"
            @click="openReject(row)"
            >驳回</el-button
          >
        </template>
      </el-table-column>
    </el-table>
    <el-empty v-if="pending.length === 0" description="暂无待审核充值" />

    <h3 style="margin-top: 24px">已处理</h3>
    <el-table :data="processed" border data-testid="omp-recharge-audit-processed-table" empty-text="暂无符合条件的数据">
      <el-table-column prop="docNo" label="充值单号" min-width="140" />
      <el-table-column prop="customerCode" label="客户" width="100" />
      <el-table-column label="金额" width="120" align="right">
        <template #default="{ row }">{{ formatMoney(row.amount) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="110">
        <template #default="{ row }">
          <el-tag :type="row.status === 'APPROVED' ? 'success' : 'danger'">
            {{ RECHARGE_STATUS_LABELS[row.status as keyof typeof RECHARGE_STATUS_LABELS] }}
          </el-tag>
          <span v-if="row.status === 'REJECTED'">（未入账）</span>
        </template>
      </el-table-column>
      <el-table-column prop="auditedBy" label="审核人" width="120" />
      <el-table-column prop="auditNote" label="审核备注" min-width="200" />
      <el-table-column label="操作" width="100" fixed="right">
        <template #default="{ row }">
          <el-button
            size="small"
            :data-testid="`omp-recharge-audit-row-voucher-${row.docNo}`"
            @click="openVouchers(row)"
            >凭证</el-button
          >
        </template>
      </el-table-column>
    </el-table>

    <el-dialog
      v-model="correctVisible"
      title="审核前更正"
      width="460px"
      data-testid="omp-recharge-audit-correct-dialog"
      :before-close="correctBeforeClose"
      @closed="onCorrectClosed"
    >
      <el-form label-width="80px">
        <el-form-item label="金额">
          <el-input v-model="correctForm.amount" data-testid="omp-recharge-audit-amount-input" />
        </el-form-item>
        <el-form-item label="流水号">
          <el-input v-model="correctForm.serialNo" data-testid="omp-recharge-audit-serial-input" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="omp-recharge-audit-correct-dialog-cancel"
          @click="requestCloseCorrect(() => (correctVisible = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="omp-recharge-audit-correct-dialog-confirm"
          :loading="correctSaving"
          :disabled="correctSaving"
          @click="runCorrect"
          >保存更正</el-button
        >
      </template>
    </el-dialog>

    <el-dialog
      v-model="rejectVisible"
      title="驳回充值"
      width="420px"
      data-testid="omp-recharge-audit-reject-dialog"
      :before-close="rejectBeforeClose"
      @closed="onRejectClosed"
    >
      <el-input
        v-model="rejectNote"
        placeholder="驳回原因（如 凭证不清晰）"
        data-testid="omp-recharge-audit-reject-note-input"
      />
      <template #footer>
        <el-button
          data-testid="omp-recharge-audit-reject-dialog-cancel"
          @click="requestCloseReject(() => (rejectVisible = false))"
          >取消</el-button
        >
        <el-button
          type="danger"
          data-testid="omp-recharge-audit-reject-dialog-confirm"
          :loading="rejectSaving"
          :disabled="rejectSaving"
          @click="runReject"
          >确认驳回</el-button
        >
      </template>
    </el-dialog>

    <el-dialog
      v-model="voucherVisible"
      :title="`充值凭证 ${voucherTarget?.docNo ?? ''}`"
      width="560px"
      data-testid="omp-recharge-audit-voucher-dialog"
    >
      <el-alert
        v-if="voucherError"
        type="error"
        show-icon
        :closable="false"
        data-testid="omp-recharge-audit-voucher-error"
        :title="voucherError"
        style="margin-bottom: 12px"
      />
      <p v-if="voucherSummary" data-testid="omp-recharge-audit-voucher-summary">
        {{ rechargeVoucherSummaryText(voucherSummary) }}
      </p>
      <el-table :data="vouchers" border data-testid="omp-recharge-audit-voucher-table" empty-text="暂无符合条件的数据">
        <el-table-column prop="fileName" label="文件名" min-width="180" />
        <el-table-column label="大小" width="100">
          <template #default="{ row }">{{ formatAttachmentSize(row.sizeBytes) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="150">
          <template #default="{ row }">
            <el-tag
              :type="
                row.status === 'READY' ? 'success' : row.status === 'REMOVED' ? 'info' : 'danger'
              "
            >
              {{
                RECHARGE_VOUCHER_STATUS_LABELS[
                  row.status as keyof typeof RECHARGE_VOUCHER_STATUS_LABELS
                ]
              }}
            </el-tag>
            <span
              v-if="row.status === 'REMOVED'"
              data-testid="omp-recharge-audit-voucher-removed-note"
            >
              已清理（保留期），文件体已删除不可下载
            </span>
            <span v-else>
              {{
                RECHARGE_VOUCHER_SCAN_LABELS[
                  row.scanStatus as keyof typeof RECHARGE_VOUCHER_SCAN_LABELS
                ]
              }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="90">
          <template #default="{ row }">
            <el-button
              v-if="row.downloadable"
              size="small"
              :data-testid="`omp-recharge-audit-voucher-download-${row.id}`"
              @click="runVoucherDownload(row)"
              >下载</el-button
            >
          </template>
        </el-table-column>
      </el-table>
      <el-empty v-if="vouchers.length === 0" description="暂无凭证附件" />
      <template #footer>
        <el-button
          data-testid="omp-recharge-audit-voucher-dialog-close"
          @click="voucherVisible = false"
        >
          关闭
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>
<style scoped>
/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
