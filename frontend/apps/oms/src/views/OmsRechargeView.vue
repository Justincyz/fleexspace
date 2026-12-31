<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { onBeforeRouteLeave } from 'vue-router'
import { ElMessage } from 'element-plus'
import { confirmBox } from '../confirm'
import {
  CURRENCY_OPTIONS,
  MOCK_RECHARGES,
  RECHARGE_STATUS_LABELS,
  RECHARGE_VOUCHER_MAX_COUNT,
  RECHARGE_VOUCHER_SCAN_LABELS,
  RECHARGE_VOUCHER_STATUS_LABELS,
  appendRechargeVoucher,
  attachmentCapacityErrorHint,
  createDirtyTracker,
  createSubmitIntent,
  dirtyLeaveMessage,
  downloadOmsRechargeVoucher,
  downloadRechargeVoucherLocal,
  formatAttachmentSize,
  guardBeforeUnload,
  formatMoney,
  getApiClient,
  isRealApiMode,
  listOmsRechargeVouchers,
  getOmsRechargeVoucherSummary,
  mockRechargeVoucherSummary,
  rechargeVoucherSummaryText,
  type RechargeVoucherSummary,
  listOmsRecharges,
  listRechargeVouchersLocal,
  mockAnnouncementAttachmentBytes,
  sharedLocalRechargeVoucherStore,
  saveBlobAsDownload,
  submitOmsRecharge,
  submitRecharge,
  uploadOmsRechargeVoucher,
  uploadRechargeVoucherLocal,
  type RechargeRecord,
  type RechargeVoucherAttachment,
  pageErrorText,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
import { useMenuGate } from '../menu-gate'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRealSeq = useRequestSeq()

/**
 * OMS 充值：线下登记提交（币种必选、金额为正）→ 待 OMP 审核；驳回原因可见、不入账。
 * 幂等键前端接（backend §122，契约 OMS v1.0.36）：real 模式列表回读
 * GET /api/oms/billing/recharges，提交带 Idempotency-Key——一次提交
 * 意图一个键（createSubmitIntent）：双击/失败重试同载荷复用同键，
 * 服务端只落一单；改载荷换键；成功后清意图，同载荷再充换新键。
 * mock 本地引擎同意图生命周期（键不下发本地记录）。
 */
const realMode = isRealApiMode()
const customerCode = computed(() => session.result?.profile.customerCode ?? '')
const account = computed(() => session.result?.profile.account ?? '')
const recharges = ref<RechargeRecord[]>(realMode ? [] : structuredClone(MOCK_RECHARGES))
const mine = computed(() =>
  realMode ? recharges.value : recharges.value.filter((r) => r.customerCode === customerCode.value),
)
const listError = ref('')
const submitting = ref(false)
const intent = createSubmitIntent()

const form = reactive({ currency: '', amount: '', serialNo: '', voucherRef: '' })

/**
 * 脏表单离开提示（深挖四轮）：填了未提交离开页面先确认，刷新/关页
 * 浏览器原生提示；提交成功以当前值重设基线（同载荷再充不误报脏）。
 */
const dirtyTracker = createDirtyTracker({ ...form })
const isFormDirty = () => dirtyTracker.isDirty({ ...form })
let disposeUnloadGuard: (() => void) | undefined
onMounted(() => {
  disposeUnloadGuard = guardBeforeUnload(isFormDirty)
})
onBeforeUnmount(() => disposeUnloadGuard?.())
onBeforeRouteLeave(async () => {
  if (!isFormDirty()) return true
  try {
    await confirmBox(dirtyLeaveMessage(), '未保存修改', {
      type: 'warning',
      testId: 'oms-recharge-dirty-leave-dialog',
    })
    return true
  } catch {
    return false
  }
})

async function loadReal() {
  const isCurrentLoadReal = loadRealSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const customerId = sessionContext().customerId
  if (customerId === undefined) return
  try {
    recharges.value = await listOmsRecharges(getApiClient(), customerId)
    if (!isCurrentLoadReal()) return
    listError.value = ''
  } catch (error) {
    if (!isCurrentLoadReal()) return
    listError.value = `充值记录加载失败：${pageErrorText(error)}`
  }
}

async function runSubmit() {
  if (submitting.value) return
  // 本地校验先行（同后端币种必选/金额为正）：校验不过不生成幂等键
  if (!form.currency) {
    ElMessage.error('币种必选')
    return
  }
  const amount = Number(form.amount)
  if (!Number.isFinite(amount) || amount <= 0) {
    ElMessage.error('充值金额须大于 0')
    return
  }
  const payload = {
    currency: form.currency,
    amount: form.amount,
    serialNo: form.serialNo || null,
    // 凭证引用字符串（深挖四轮）；文件体走凭证弹窗上传（契约 v1.0.37）
    voucherRef: form.voucherRef.trim() || null,
  }
  // 意图指纹金额规范化：100.5 与 100.50 同一笔重试不换键
  const key = intent.keyFor({ ...payload, amount: amount.toFixed(4) })
  submitting.value = true
  try {
    if (realMode) {
      const customerId = sessionContext().customerId
      if (customerId === undefined) throw new Error('会话客户未装配，无法提交充值')
      const record = await submitOmsRecharge(
        getApiClient(),
        customerId,
        account.value,
        payload,
        key,
      )
      // 幂等回原单时同 id 原地更新，不重复呈现一行
      const existing = recharges.value.findIndex((r) => r.id === record.id)
      if (existing >= 0) recharges.value.splice(existing, 1, record)
      else recharges.value = [record, ...recharges.value]
    } else {
      const record = submitRecharge({
        customerCode: customerCode.value,
        currency: payload.currency,
        amount: payload.amount,
        serialNo: payload.serialNo,
        voucherRef: payload.voucherRef,
      })
      recharges.value = [record, ...recharges.value]
    }
    intent.succeed()
    // 深挖十九轮：成功后清金额/流水号/凭证引用（币种保留）——此前表单
    // 原值保留且意图键即清，快网双击第二击落在落定后即新意图新键
    // 落第二笔充值单；清表单后第二击被金额校验拦截，再充须重新填写。
    form.amount = ''
    form.serialNo = ''
    form.voucherRef = ''
    dirtyTracker.markClean({ ...form })
    ElMessage.success('充值已提交，待 OMP 审核')
  } catch (error) {
    // 失败不清意图：同载荷重试复用同键，服务端幂等兜底
    ElMessage.error(pageErrorText(error))
  } finally {
    submitting.value = false
  }
}
/**
 * 凭证附件（backend §125/§126，契约 OMS v1.0.37）：行「凭证」开弹窗——
 * 清单呈现（READY/已隔离状态明示）、待审单上传（≤10MB、最多 5 份）、
 * READY 下载代理；real 走三端点，mock 本地引擎同语义。
 */
// 深挖二十八轮：同端跨页共享单例仓（离页回页保留；跨端为 mock 限制）
const voucherStore = sharedLocalRechargeVoucherStore()
const voucherVisible = ref(false)
const voucherTarget = ref<RechargeRecord | null>(null)
const vouchers = ref<RechargeVoucherAttachment[]>([])
const voucherError = ref('')
const voucherUploading = ref(false)
// 深挖四十轮：凭证 summary 容量呈现（契约 OMS v1.0.46，本客户定界）
const voucherSummary = ref<RechargeVoucherSummary | null>(null)
const voucherFile = ref<File | null>(null)

async function openVouchers(row: RechargeRecord) {
  voucherTarget.value = row
  voucherVisible.value = true
  voucherError.value = ''
  voucherFile.value = null
  vouchers.value = []
  voucherSummary.value = null
  try {
    const rows = realMode
      ? await listOmsRechargeVouchers(getApiClient(), account.value, row.id)
      : listRechargeVouchersLocal(voucherStore, row.id)
    // 深挖三十轮：清单回读迟到时校验 target 仍为当前打开单，关 A 开 B 不串清单
    if (voucherTarget.value?.id !== row.id || !voucherVisible.value) return
    vouchers.value = rows
    voucherSummary.value = realMode
      ? await getOmsRechargeVoucherSummary(getApiClient(), account.value, row.id)
      : mockRechargeVoucherSummary(rows)
    if (voucherTarget.value?.id !== row.id || !voucherVisible.value) return
  } catch (error) {
    if (voucherTarget.value?.id !== row.id || !voucherVisible.value) return
    voucherError.value = `凭证清单加载失败：${pageErrorText(error)}`
  }
}

/**
 * 深挖三十轮：凭证弹窗关闭路——上传中不可关窗（busy 守卫）；
 * 已选未传文件关窗须确认（防误关丢已选文件）。
 */
async function requestCloseVouchers(close: () => void) {
  if (voucherUploading.value) return
  if (voucherFile.value) {
    try {
      await confirmBox('已选择凭证文件但尚未上传，关闭将丢弃已选文件，确认关闭？', '未上传凭证', {
        type: 'warning',
        testId: 'oms-recharge-voucher-dirty-close-dialog',
        confirmButtonText: '确认关闭',
        cancelButtonText: '继续上传',
      })
    } catch {
      return
    }
    voucherFile.value = null
  }
  close()
}
function voucherBeforeClose(done: () => void) {
  void requestCloseVouchers(done)
}

function onVoucherFileChange(event: Event) {
  const input = event.target as HTMLInputElement
  voucherFile.value = input.files?.[0] ?? null
}

async function runVoucherUpload() {
  const target = voucherTarget.value
  if (!target || !voucherFile.value || voucherUploading.value) return
  voucherUploading.value = true
  voucherError.value = ''
  try {
    const uploaded = realMode
      ? await uploadOmsRechargeVoucher(getApiClient(), account.value, target.id, voucherFile.value)
      : await uploadRechargeVoucherLocal(voucherStore, target, voucherFile.value, undefined, {
          announcementBytes: mockAnnouncementAttachmentBytes(),
        })
    // 深挖三十轮：append 前校验 target 仍为当前打开单——关 A 开 B 时
    // A 的上传结果不串入 B 清单（成功事实以单号明示）
    if (voucherTarget.value?.id === target.id && voucherVisible.value) {
      vouchers.value = appendRechargeVoucher(vouchers.value, uploaded)
      voucherFile.value = null
      // 深挖四十轮：上传后 summary 同步（real 回读后端汇总，mock 同源现算）
      voucherSummary.value = realMode
        ? await getOmsRechargeVoucherSummary(getApiClient(), account.value, target.id)
        : mockRechargeVoucherSummary(vouchers.value)
    }
    ElMessage.success(`凭证已上传（充值单 ${target.docNo}）`)
  } catch (error) {
    // 容量共池拒收（backend §148）：后端原文保留 + 出清提示，文件保留可重试
    const hint = attachmentCapacityErrorHint(error)
    const text = hint ? `${pageErrorText(error)}；${hint}` : pageErrorText(error)
    // 失败落弹窗内可见错误区；已切到他单时不串写他单弹窗，以单号明示
    if (voucherTarget.value?.id === target.id && voucherVisible.value) {
      voucherError.value = text
    } else {
      ElMessage.error(`充值单 ${target.docNo} 凭证上传失败：${text}`)
    }
  } finally {
    voucherUploading.value = false
  }
}

async function runVoucherDownload(att: RechargeVoucherAttachment) {
  const target = voucherTarget.value
  if (!target) return
  voucherError.value = ''
  try {
    const download = realMode
      ? await downloadOmsRechargeVoucher(getApiClient(), account.value, target.id, att.id)
      : downloadRechargeVoucherLocal(voucherStore, target.id, att.id)
    saveBlobAsDownload(download)
  } catch (error) {
    voucherError.value = pageErrorText(error)
  }
}

/** 页面呈现门（D0019 B16③）：无「充值」菜单节点整页收起，直链同样收口 */
const canAccess = useMenuGate('oms.account.recharge')

onMounted(() => {
  if (realMode && canAccess.value) void loadReal()
})
</script>

<template>
  <div v-if="!canAccess">
    <h2 class="page-title">充值</h2>
    <el-alert
      type="warning"
      show-icon
      :closable="false"
      data-testid="oms-recharge-forbidden"
      title="当前账号角色无「充值」权限：本页不可见（菜单未装配，直链同样收口）。"
    />
  </div>
  <div v-else>
    <h2>充值</h2>
    <el-alert
      v-if="listError"
      type="error"
      show-icon
      :closable="false"
      data-testid="oms-recharge-error"
      :title="listError"
      style="margin-bottom: 12px"
    />
    <el-form inline>
      <el-form-item label="币种（必选）">
        <el-select
          v-model="form.currency"
          placeholder="请选择币种"
          style="width: 140px"
          data-testid="oms-recharge-currency-select"
        >
          <el-option
            v-for="o in CURRENCY_OPTIONS"
            :key="o.value"
            :label="o.label"
            :value="o.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="金额">
        <el-input
          v-model="form.amount"
          placeholder="金额（须大于 0）"
          style="width: 150px"
          data-testid="oms-recharge-amount-input"
        />
      </el-form-item>
      <el-form-item label="流水号">
        <el-input
          v-model="form.serialNo"
          placeholder="银行流水号"
          style="width: 180px"
          data-testid="oms-recharge-serial-input"
        />
      </el-form-item>
      <el-form-item label="凭证引用">
        <el-input
          v-model="form.voucherRef"
          placeholder="凭证文件引用（如 voucher/rc-1.png）"
          style="width: 220px"
          data-testid="oms-recharge-voucher-input"
        />
      </el-form-item>
      <el-form-item>
        <el-button
          type="primary"
          data-testid="oms-recharge-submit"
          :loading="submitting"
          :disabled="submitting"
          @click="runSubmit"
          >提交充值</el-button
        >
      </el-form-item>
    </el-form>

    <h3>我的充值记录</h3>
    <el-table :data="mine" border data-testid="oms-recharge-table">
      <el-table-column prop="docNo" label="充值单号" min-width="140" />
      <el-table-column prop="currency" label="币种" width="80" />
      <el-table-column label="金额" width="120" align="right">
        <template #default="{ row }">{{ formatMoney(row.amount) }}</template>
      </el-table-column>
      <el-table-column label="状态" width="110">
        <template #default="{ row }">
          <el-tag>{{
            RECHARGE_STATUS_LABELS[row.status as keyof typeof RECHARGE_STATUS_LABELS]
          }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="voucherRef" label="凭证引用" min-width="180" />
      <el-table-column prop="auditNote" label="审核备注（驳回原因）" min-width="220" />
      <el-table-column prop="createdAtIso" label="提交时间" min-width="180" />
      <el-table-column label="操作" width="100" fixed="right">
        <template #default="{ row }">
          <el-button
            size="small"
            :data-testid="`oms-recharge-row-voucher-${row.docNo}`"
            @click="openVouchers(row)"
            >凭证</el-button
          >
        </template>
      </el-table-column>
    </el-table>

    <el-dialog
      v-model="voucherVisible"
      :title="`充值凭证 ${voucherTarget?.docNo ?? ''}`"
      width="560px"
      data-testid="oms-recharge-voucher-dialog"
      :before-close="voucherBeforeClose"
      :close-on-click-modal="!voucherUploading"
      :close-on-press-escape="!voucherUploading"
      :show-close="!voucherUploading"
    >
      <el-alert
        v-if="voucherError"
        type="error"
        show-icon
        :closable="false"
        data-testid="oms-recharge-voucher-error"
        :title="voucherError"
        style="margin-bottom: 12px"
      />
      <p v-if="voucherSummary" data-testid="oms-recharge-voucher-summary">
        {{ rechargeVoucherSummaryText(voucherSummary) }}
      </p>
      <el-table :data="vouchers" border data-testid="oms-recharge-voucher-table">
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
            <span v-if="row.status === 'REMOVED'" data-testid="oms-recharge-voucher-removed-note">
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
              :data-testid="`oms-recharge-voucher-download-${row.id}`"
              @click="runVoucherDownload(row)"
              >下载</el-button
            >
          </template>
        </el-table-column>
      </el-table>
      <el-empty v-if="vouchers.length === 0" description="暂无凭证附件" />
      <div v-if="voucherTarget?.status === 'PENDING'" style="margin-top: 16px">
        <input
          type="file"
          data-testid="oms-recharge-voucher-file-input"
          :disabled="voucherUploading"
          @change="onVoucherFileChange"
        />
        <el-button
          type="primary"
          data-testid="oms-recharge-voucher-upload"
          :loading="voucherUploading"
          :disabled="
            !voucherFile || voucherUploading || vouchers.length >= RECHARGE_VOUCHER_MAX_COUNT
          "
          @click="runVoucherUpload"
          >上传凭证（最多 {{ RECHARGE_VOUCHER_MAX_COUNT }} 份，单个 ≤10MB）</el-button
        >
      </div>
      <el-alert
        v-else
        type="info"
        show-icon
        :closable="false"
        title="只有待审充值单可上传凭证，审核后凭证定版。"
        style="margin-top: 16px"
      />
      <template #footer>
        <el-button
          data-testid="oms-recharge-voucher-dialog-close"
          :loading="voucherUploading"
          :disabled="voucherUploading"
          @click="requestCloseVouchers(() => (voucherVisible = false))"
        >
          关闭
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>
<style scoped>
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

/* OMS 客户自助：费用/余额数字等宽、时间线与状态呈现 */
.tl-step{font-weight:600;color:var(--fs-navy-900)}
.tl-arrow{color:var(--fs-navy-300)}
.anomaly-text{color:var(--fs-exception);font-weight:700}
.secret{font-variant-numeric:tabular-nums;word-break:break-all}
.codes{font-variant-numeric:tabular-nums}
.full-width{width:100%}
</style>
