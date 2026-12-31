<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  cancelExceptionOrder,
  cancelOmsOutboundOrder,
  changeExceptionChannel,
  changeExceptionZip,
  changeOmsOutboundChannel,
  changeOmsOutboundZip,
  channelFromDto,
  listOmsLogisticsChannels,
  channelName,
  getApiClient,
  isRealApiMode,
  listOmsOutboundExceptions,
  MOCK_CHANNELS,
  MOCK_OUTBOUND_EXCEPTIONS,
  MOCK_OUTBOUND_ORDERS,
  omsExceptionQueue,
  pageErrorText,
  type ChannelTypeCode,
  type OutboundExceptionRecord,
  type OutboundOrderRecord,
} from '@fleex/shared'
import { useDirtyFormDialog, useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
import { useMenuGate } from '../menu-gate'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRealExceptionsSeq = useRequestSeq()

/**
 * OMS 异常订单列表（第 4 波 #26 基础版）：
 * 校验失败落点（F1：落异常、不锁定）；分区称重校验异常可改址/改渠道重提或取消；
 * OMS 只见 omsVisible 异常（仓库内部异常不在此）。
 */
const customerCode = computed(() => session.result?.profile.customerCode ?? '')
/**
 * mock-only 页接线（§102 登记）：real 异常队列走契约
 * GET /outbound-orders/exceptions（仅 OPEN），处置走改址/改渠道/
 * 取消端点（account 定归属）后回读刷新，不再呈演示异常；
 * mock 本地引擎同语义不变。真实行 outboundCode 呈现异常单号，
 * 处置以 outboundOrderId 为准（orderIdByException 映射）。
 */
const realMode = isRealApiMode()
const orders = ref<OutboundOrderRecord[]>(
  realMode
    ? []
    : MOCK_OUTBOUND_ORDERS.map((o) => ({ ...o, lines: o.lines.map((l) => ({ ...l })) })),
)
const exceptions = ref<OutboundExceptionRecord[]>(
  realMode ? [] : MOCK_OUTBOUND_EXCEPTIONS.map((e) => ({ ...e })),
)
const orderIdByException = ref(new Map<string, number>())
const loadError = ref('')
/** 深挖三十四轮：real 渠道目录（启用渠道下发，改渠道重提选项真源） */
const realChannels = ref<Array<{ code: string; name: string; kind: string }>>([])
const queue = computed(() =>
  realMode ? exceptions.value : omsExceptionQueue(exceptions.value, customerCode.value),
)

async function loadRealExceptions() {
  const isCurrentLoadRealExceptions = loadRealExceptionsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const customerId = sessionContext().customerId
  if (customerId === undefined) {
    loadError.value = '会话上下文缺失：会话装配无 customerId（请重新登录），无法加载异常队列'
    return
  }
  try {
    const dtos = await listOmsOutboundExceptions(getApiClient(), customerId)
    if (!isCurrentLoadRealExceptions()) return
    orderIdByException.value = new Map(dtos.map((d) => [String(d.id), d.outboundOrderId]))
    exceptions.value = dtos.map((d) => ({
      id: String(d.id),
      outboundCode: d.docNo ?? String(d.outboundOrderId),
      customerCode: customerCode.value,
      type: d.type,
      reason: d.reason,
      status: (d.status === 'OPEN' ? 'OPEN' : 'RESOLVED') as OutboundExceptionRecord['status'],
      omsVisible: d.omsVisible,
      createdAtIso: d.createdAt ?? '',
    }))
    loadError.value = ''
  } catch (error) {
    if (!isCurrentLoadRealExceptions()) return
    loadError.value = `异常队列加载失败：${pageErrorText(error)}`
  }
}

async function loadRealChannels() {
  try {
    const dtos = await listOmsLogisticsChannels(getApiClient())
    realChannels.value = dtos.map((d) => {
      const c = channelFromDto(d)
      return { code: c.code, name: c.name, kind: c.kind }
    })
  } catch (error) {
    loadError.value = `渠道目录加载失败：${pageErrorText(error)}`
  }
}

onMounted(() => {
  if (realMode) {
    void loadRealExceptions()
    void loadRealChannels()
  }
})

function realOrderId(exceptionId: string): number | null {
  const id = orderIdByException.value.get(exceptionId)
  if (id === undefined) {
    ElMessage.error('异常行缺出库单映射，请刷新后重试')
    return null
  }
  return id
}

function replaceException(next: OutboundExceptionRecord) {
  const idx = exceptions.value.findIndex((e) => e.id === next.id)
  if (idx >= 0) exceptions.value[idx] = next
}
function replaceOrder(next: OutboundOrderRecord) {
  const idx = orders.value.findIndex((o) => o.code === next.code)
  if (idx >= 0) orders.value[idx] = next
}

const zipDialog = reactive({ visible: false, exceptionId: '', newZip: '' })
// 深挖二十六轮：改址重提弹窗脏守卫（snapshot 排除 visible/exceptionId）
const {
  markClean: markZipClean,
  onClosed: onZipClosed,
  beforeClose: zipBeforeClose,
  saving: zipSaving,
  runSaving: runZipSaving,
  requestClose: requestCloseZip,
} = useDirtyFormDialog(() => (zipDialog.visible ? { newZip: zipDialog.newZip } : null), {
  leave: 'oms-outbound-exceptions-zip-dirty-leave-dialog',
  close: 'oms-outbound-exceptions-zip-dirty-close-dialog',
})
function openZip(row: OutboundExceptionRecord) {
  zipDialog.exceptionId = row.id
  zipDialog.newZip = ''
  zipDialog.visible = true
  markZipClean()
}
// 深挖三十一轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitZip() {
  await runZipSaving(async () => {
    await submitZipInner()
  })
}
async function submitZipInner() {
  if (realMode) {
    const orderId = realOrderId(zipDialog.exceptionId)
    if (orderId === null) return
    try {
      await changeOmsOutboundZip(
        getApiClient(),
        session.result?.profile.account ?? '',
        orderId,
        zipDialog.newZip.trim(),
      )
      markZipClean()
      zipDialog.visible = false
      ElMessage.success('已改址重提校验，异常队列已刷新')
      await loadRealExceptions()
    } catch (error) {
      ElMessage.error(pageErrorText(error))
    }
    return
  }
  const ex = exceptions.value.find((e) => e.id === zipDialog.exceptionId)
  const order = orders.value.find((o) => o.code === ex?.outboundCode)
  if (!ex || !order) return
  const res = changeExceptionZip(order, ex, zipDialog.newZip.trim())
  replaceException(res.exception)
  replaceOrder(res.order)
  markZipClean()
  zipDialog.visible = false
  ElMessage.success('已改址，异常出清，订单回待提交（重提时再走提交校验）')
}

const channelDialog = reactive({
  visible: false,
  exceptionId: '',
  channelCode: 'ch-chenshi-usps',
  channelType: 'WAREHOUSE_LABEL' as ChannelTypeCode,
  labelFileRef: '',
})
// 深挖二十六轮：改渠道重提弹窗脏守卫（snapshot 排除 visible/exceptionId/选项源）
const {
  markClean: markChannelClean,
  onClosed: onChannelClosed,
  beforeClose: channelBeforeClose,
  saving: channelSaving,
  runSaving: runChannelSaving,
  requestClose: requestCloseChannel,
} = useDirtyFormDialog(
  () =>
    channelDialog.visible
      ? {
          channelCode: channelDialog.channelCode,
          channelType: channelDialog.channelType,
          labelFileRef: channelDialog.labelFileRef,
        }
      : null,
  {
    leave: 'oms-outbound-exceptions-channel-dirty-leave-dialog',
    close: 'oms-outbound-exceptions-channel-dirty-close-dialog',
  },
)
function openChannel(row: OutboundExceptionRecord) {
  // 深挖三十四轮：real 渠道选项走服务端目录（启用渠道），无目录明示不下发演示码
  if (realMode && !realChannels.value.length) {
    ElMessage.error('渠道目录为空或未加载完成，无法改渠道重提，请刷新后重试')
    return
  }
  channelDialog.exceptionId = row.id
  channelDialog.channelCode = realMode ? realChannels.value[0].code : 'ch-chenshi-usps'
  channelDialog.channelType = 'WAREHOUSE_LABEL'
  channelDialog.labelFileRef = ''
  channelDialog.visible = true
  markChannelClean()
}
// 深挖三十一轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function submitChannel() {
  await runChannelSaving(async () => {
    await submitChannelInner()
  })
}
async function submitChannelInner() {
  if (realMode) {
    const orderId = realOrderId(channelDialog.exceptionId)
    if (orderId === null) return
    if (!channelDialog.channelCode) return ElMessage.error('请选择物流渠道')
    if (channelDialog.channelType === 'UPLOAD_LABEL' && !channelDialog.labelFileRef.trim())
      return ElMessage.error('上传物流面单须填写面单文件')
    try {
      await changeOmsOutboundChannel(
        getApiClient(),
        session.result?.profile.account ?? '',
        orderId,
        {
          channelCode: channelDialog.channelCode,
          channelType: channelDialog.channelType,
          labelFileRef: channelDialog.labelFileRef.trim() || undefined,
        },
      )
      markChannelClean()
      channelDialog.visible = false
      ElMessage.success('已改渠道重提校验，异常队列已刷新')
      await loadRealExceptions()
    } catch (error) {
      ElMessage.error(pageErrorText(error))
    }
    return
  }
  const ex = exceptions.value.find((e) => e.id === channelDialog.exceptionId)
  const order = orders.value.find((o) => o.code === ex?.outboundCode)
  if (!ex || !order) return
  const res = changeExceptionChannel(order, ex, {
    channelCode: channelDialog.channelCode,
    channelType: channelDialog.channelType,
    labelFileRef: channelDialog.labelFileRef.trim() || null,
  })
  replaceException(res.exception)
  replaceOrder(res.order)
  markChannelClean()
  channelDialog.visible = false
  if (res.ok) ElMessage.success(res.message)
  else ElMessage.error(res.message)
}

async function doCancel(row: OutboundExceptionRecord) {
  if (realMode) {
    const orderId = realOrderId(row.id)
    if (orderId === null) return
    try {
      await cancelOmsOutboundOrder(getApiClient(), session.result?.profile.account ?? '', orderId)
      ElMessage.success('异常订单已取消，异常队列已刷新')
      await loadRealExceptions()
    } catch (error) {
      ElMessage.error(pageErrorText(error))
    }
    return
  }
  const order = orders.value.find((o) => o.code === row.outboundCode)
  if (!order) return
  const res = cancelExceptionOrder(order, row)
  replaceException(res.exception)
  replaceOrder(res.order)
  ElMessage.success('异常订单已取消（异常出清，订单置已取消）')
}
/** 页面呈现门（D0019 B16③）：无「小包出库单」菜单节点整页收起，直链同样收口 */
const canAccess = useMenuGate('oms.warehouse-service.outbound')
</script>

<template>
  <div v-if="!canAccess">
    <h2 class="page-title">异常订单</h2>
    <el-alert
      type="warning"
      show-icon
      :closable="false"
      data-testid="oms-outbound-exceptions-forbidden"
      title="当前账号角色无「小包出库单」权限：本页不可见（菜单未装配，直链同样收口）。"
    />
  </div>
  <div v-else>
    <h2 class="page-title">异常订单</h2>
    <p class="note">
      校验失败的出库单落在此（F1：落异常、不锁定，修正后可重提）；分区称重校验 =
      收件邮编超出物流渠道的分区范围，订单不进 WMS、无费用单、不锁库存。
    </p>
    <el-alert
      v-if="realMode"
      type="info"
      :closable="false"
      style="margin-bottom: 12px"
      title="改渠道重提已接通服务端渠道目录：选项为启用渠道下发。"
      data-testid="oms-outbound-exceptions-channel-real-note"
    />
    <el-alert
      v-if="loadError"
      type="error"
      :closable="false"
      style="margin-bottom: 12px"
      :title="loadError"
      data-testid="oms-outbound-exceptions-error"
    />
    <el-table :data="queue" border data-testid="oms-outbound-exceptions-table">
      <el-table-column prop="outboundCode" label="出库单号" width="160" />
      <el-table-column prop="type" label="异常类型" width="150" />
      <el-table-column prop="reason" label="异常原因" min-width="280" />
      <el-table-column label="当前渠道" width="190">
        <template #default="{ row }">
          <!-- 深挖三十轮：异常 DTO 无渠道字段，real 明示「—」不空白误导 -->
          <span :data-testid="`oms-outbound-exceptions-row-channel-${row.outboundCode}`">{{
            realMode
              ? '—'
              : channelName(orders.find((o) => o.code === row.outboundCode)?.channelCode ?? '') ||
                '—'
          }}</span>
        </template>
      </el-table-column>
      <el-table-column prop="createdAtIso" label="产生时间" width="190" />
      <el-table-column label="处置" width="280">
        <template #default="{ row }">
          <el-button
            size="small"
            :data-testid="`oms-outbound-exceptions-row-change-zip-${row.outboundCode}`"
            @click="openZip(row)"
            >改址重提</el-button
          >
          <el-button
            size="small"
            :data-testid="`oms-outbound-exceptions-row-change-channel-${row.outboundCode}`"
            @click="openChannel(row)"
            >改渠道重提</el-button
          >
          <el-button
            size="small"
            type="danger"
            :data-testid="`oms-outbound-exceptions-row-cancel-${row.outboundCode}`"
            @click="doCancel(row)"
            >取消订单</el-button
          >
        </template>
      </el-table-column>
    </el-table>
    <el-empty v-if="queue.length === 0" description="暂无待处置异常订单" />

    <el-dialog
      v-model="zipDialog.visible"
      title="改址重提"
      width="420px"
      data-testid="oms-outbound-exceptions-zip-dialog"
      :before-close="zipBeforeClose"
      @closed="onZipClosed"
    >
      <el-form label-width="90px">
        <el-form-item label="新邮编">
          <el-input
            v-model="zipDialog.newZip"
            placeholder="如 90210（须落在渠道分区内）"
            data-testid="oms-outbound-exceptions-zip-input"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="oms-outbound-exceptions-zip-dialog-cancel"
          @click="requestCloseZip(() => (zipDialog.visible = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="oms-outbound-exceptions-zip-dialog-confirm"
          :loading="zipSaving"
          :disabled="zipSaving"
          @click="submitZip"
          >重提校验</el-button
        >
      </template>
    </el-dialog>

    <el-dialog
      v-model="channelDialog.visible"
      title="改渠道重提"
      width="460px"
      data-testid="oms-outbound-exceptions-channel-dialog"
      :before-close="channelBeforeClose"
      @closed="onChannelClosed"
    >
      <el-form label-width="90px">
        <el-form-item label="物流渠道">
          <el-select
            v-model="channelDialog.channelCode"
            data-testid="oms-outbound-exceptions-channel-select"
          >
            <el-option
              v-for="c in realMode ? realChannels : MOCK_CHANNELS.filter((x) => x.enabled)"
              :key="c.code"
              :label="c.name"
              :value="c.code"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="渠道类型">
          <el-select
            v-model="channelDialog.channelType"
            data-testid="oms-outbound-exceptions-channel-type-select"
          >
            <el-option label="仓库面单" value="WAREHOUSE_LABEL" />
            <el-option label="上传物流面单" value="UPLOAD_LABEL" />
            <el-option label="无需物流服务" value="NO_SERVICE" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="channelDialog.channelType === 'UPLOAD_LABEL'" label="面单文件">
          <el-input
            v-model="channelDialog.labelFileRef"
            placeholder="面单文件必填"
            data-testid="oms-outbound-exceptions-label-file-input"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="oms-outbound-exceptions-channel-dialog-cancel"
          @click="requestCloseChannel(() => (channelDialog.visible = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="oms-outbound-exceptions-channel-dialog-confirm"
          :loading="channelSaving"
          :disabled="channelSaving"
          @click="submitChannel"
          >重提校验</el-button
        >
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 12px;
  font-size: 20px;
}
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin: 0 0 12px;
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

/* OMS 客户自助：费用/余额数字等宽、时间线与状态呈现 */
.tl-step{font-weight:600;color:var(--fs-navy-900)}
.tl-arrow{color:var(--fs-navy-300)}
.anomaly-text{color:var(--fs-exception);font-weight:700}
.secret{font-variant-numeric:tabular-nums;word-break:break-all}
.codes{font-variant-numeric:tabular-nums}
.full-width{width:100%}
</style>
