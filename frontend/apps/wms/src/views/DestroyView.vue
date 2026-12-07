<script setup lang="ts">
import { reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  destroyDecide,
  destroySubmitGate,
  formatDateTimeInTimeZone,
  MOCK_DESTROY_REQUESTS,
  type DestroyRecord,
} from '@fleex/shared'
import { session } from '../session'

/**
 * 销毁（第 3 波 · 规格 §10.2 #10 / WP-04 口径）：
 * 申请须二次确认（缺失 → DESTRUCTION_APPROVAL_REQUIRED），生成待审批审计；
 * 审批通过后执行并全程留痕（落点/数量/操作人/审批人/时间）。
 * 领星「一键销毁无确认无审批无留痕」为实测缺陷，不复刻。
 */
const requests = ref<DestroyRecord[]>(MOCK_DESTROY_REQUESTS.map((r) => ({ ...r })))
const form = reactive({
  sku: '',
  qty: 1,
  locationCode: 'MUSEKW02',
  reason: '',
  secondConfirmed: false,
})
const operator = session.result?.profile.displayName ?? '仓库操作员A'
const warehouseTz =
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode)?.timeZone ?? 'UTC'

function submit() {
  const gate = destroySubmitGate(form)
  if (gate) return ElMessage.error(gate)
  if (!form.sku.trim()) return ElMessage.error('SKU 必填')
  if (form.qty <= 0) return ElMessage.error('销毁数量必须大于 0')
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
  form.secondConfirmed = false
  ElMessage.success('销毁申请已提交，进入待审批（未审批不得执行）')
}

function decide(row: DestroyRecord, decision: 'approve' | 'reject') {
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
          <el-option label="MUSEKW02（次品区）" value="MUSEKW02" />
          <el-option label="MUSEKW01（正品区）" value="MUSEKW01" />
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
</style>
