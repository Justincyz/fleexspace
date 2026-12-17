<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  cancelExceptionOrder,
  changeExceptionChannel,
  changeExceptionZip,
  channelName,
  MOCK_CHANNELS,
  MOCK_OUTBOUND_EXCEPTIONS,
  MOCK_OUTBOUND_ORDERS,
  omsExceptionQueue,
  type ChannelTypeCode,
  type OutboundExceptionRecord,
  type OutboundOrderRecord,
} from '@fleex/shared'
import { session } from '../session'
import { useMenuGate } from '../menu-gate'

/**
 * OMS 异常订单列表（第 4 波 #26 基础版）：
 * 校验失败落点（F1：落异常、不锁定）；分区称重校验异常可改址/改渠道重提或取消；
 * OMS 只见 omsVisible 异常（仓库内部异常不在此）。
 */
const customerCode = computed(() => session.result?.profile.customerCode ?? '')
const orders = ref<OutboundOrderRecord[]>(
  MOCK_OUTBOUND_ORDERS.map((o) => ({ ...o, lines: o.lines.map((l) => ({ ...l })) })),
)
const exceptions = ref<OutboundExceptionRecord[]>(MOCK_OUTBOUND_EXCEPTIONS.map((e) => ({ ...e })))
const queue = computed(() => omsExceptionQueue(exceptions.value, customerCode.value))

function replaceException(next: OutboundExceptionRecord) {
  const idx = exceptions.value.findIndex((e) => e.id === next.id)
  if (idx >= 0) exceptions.value[idx] = next
}
function replaceOrder(next: OutboundOrderRecord) {
  const idx = orders.value.findIndex((o) => o.code === next.code)
  if (idx >= 0) orders.value[idx] = next
}

const zipDialog = reactive({ visible: false, exceptionId: '', newZip: '' })
function openZip(row: OutboundExceptionRecord) {
  zipDialog.exceptionId = row.id
  zipDialog.newZip = ''
  zipDialog.visible = true
}
function submitZip() {
  const ex = exceptions.value.find((e) => e.id === zipDialog.exceptionId)
  const order = orders.value.find((o) => o.code === ex?.outboundCode)
  if (!ex || !order) return
  const res = changeExceptionZip(order, ex, zipDialog.newZip.trim())
  replaceException(res.exception)
  replaceOrder(res.order)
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
function openChannel(row: OutboundExceptionRecord) {
  channelDialog.exceptionId = row.id
  channelDialog.channelCode = 'ch-chenshi-usps'
  channelDialog.channelType = 'WAREHOUSE_LABEL'
  channelDialog.labelFileRef = ''
  channelDialog.visible = true
}
function submitChannel() {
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
  channelDialog.visible = false
  if (res.ok) ElMessage.success(res.message)
  else ElMessage.error(res.message)
}

function doCancel(row: OutboundExceptionRecord) {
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
type="warning" show-icon :closable="false" data-testid="oms-outbound-exceptions-forbidden"
      title="当前账号角色无「小包出库单」权限：本页不可见（菜单未装配，直链同样收口）。" />
  </div>
  <div v-else>
    <h2 class="page-title">异常订单</h2>
    <p class="note">
      校验失败的出库单落在此（F1：落异常、不锁定，修正后可重提）；分区称重校验 =
      收件邮编超出物流渠道的分区范围，订单不进 WMS、无费用单、不锁库存。
    </p>
    <el-table :data="queue" border data-testid="oms-outbound-exceptions-table">
      <el-table-column prop="outboundCode" label="出库单号" width="160" />
      <el-table-column prop="type" label="异常类型" width="150" />
      <el-table-column prop="reason" label="异常原因" min-width="280" />
      <el-table-column label="当前渠道" width="190">
        <template #default="{ row }">
          {{ channelName(orders.find((o) => o.code === row.outboundCode)?.channelCode ?? '') }}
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
          @click="zipDialog.visible = false"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="oms-outbound-exceptions-zip-dialog-confirm"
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
    >
      <el-form label-width="90px">
        <el-form-item label="物流渠道">
          <el-select
            v-model="channelDialog.channelCode"
            data-testid="oms-outbound-exceptions-channel-select"
          >
            <el-option
              v-for="c in MOCK_CHANNELS.filter((x) => x.enabled)"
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
          @click="channelDialog.visible = false"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="oms-outbound-exceptions-channel-dialog-confirm"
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
  color: #8492a6;
  font-size: 13px;
  margin: 0 0 12px;
}
</style>
