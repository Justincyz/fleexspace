<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  claimEffectiveStatus,
  claimLandingLocation,
  MOCK_CLAIMS,
  MOCK_WAREHOUSE_RECORDS,
  type ClaimRecord,
} from '@fleex/shared'
import { session } from '../session'
import { useMenuGate } from '../menu-gate'

/**
 * 入库认领（OMS 客户视图）：与 WMS 到仓扫描页同源。
 * 失效日期单字段呈现（仓库时区，不双标）；到期件落点为异常区且客户可见；
 * 已认领/已转单不再到期。
 */
const customerCode = computed(() => session.result?.profile.customerCode ?? '')
/** 页面呈现门（D-48-01 收口）：无「入库认领」菜单节点整页收起（见 menu-gate.ts 口径） */
const canAccess = useMenuGate('oms.warehouse-service.claims')
const claims = ref<ClaimRecord[]>(MOCK_CLAIMS.map((c) => ({ ...c })))
const myClaims = computed(() => claims.value.filter((c) => c.customerCode === customerCode.value))

function warehouseTzOf(c: ClaimRecord): string {
  return MOCK_WAREHOUSE_RECORDS.find((w) => w.code === c.warehouseCode)?.timeZone ?? 'UTC'
}
function effectiveStatus(c: ClaimRecord) {
  return claimEffectiveStatus(c, new Date().toISOString(), warehouseTzOf(c))
}
function landing(c: ClaimRecord) {
  return claimLandingLocation(c, effectiveStatus(c))
}

function claimIt(row: ClaimRecord) {
  row.status = 'claimed'
  ElMessage.success('认领成功：包裹将转入库单处理；已认领件不再到期')
}
</script>

<template>
  <div>
    <h2 class="page-title">入库认领</h2>
    <!-- 无菜单节点直链处置（D-48-01）：整页收起 + 无权限提示（仿 AccountsView 管理面先例），
         列表/新建入口/下单表单均不渲染；授权边界仍在服务端 -->
    <template v-if="!canAccess">
      <el-alert
        type="warning"
        show-icon
        :closable="false"
        data-testid="oms-claims-forbidden"
        title="当前账号角色无「入库认领」权限：本页不可见（菜单未装配，直链同样收口）。"
      />
      <p class="note">
        如需认领包裹，请联系本客户管理员账号为当前角色开通「仓储服务 / 入库认领」权限。
      </p>
    </template>
    <template v-else>
      <el-table :data="myClaims" border data-testid="oms-claims-table">
        <el-table-column prop="code" label="认领单号" width="150" />
        <el-table-column prop="trackingNo" label="跟踪号" min-width="170" />
        <el-table-column prop="opType" label="操作类型" width="100" />
        <el-table-column prop="expiryDate" label="失效日期" width="110" />
        <el-table-column label="落点" min-width="180">
          <template #default="{ row }">{{ landing(row) }}</template>
        </el-table-column>
        <el-table-column prop="remark" label="备注" min-width="150" />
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
        <el-table-column label="操作" width="110">
          <template #default="{ row }">
            <el-button
              v-if="effectiveStatus(row) === 'pending' || effectiveStatus(row) === 'expired'"
              size="small"
              type="primary"
              :data-testid="`oms-claims-row-claim-${row.code}`"
              @click="claimIt(row)"
            >
              认领
            </el-button>
          </template>
        </el-table-column>
      </el-table>
      <p class="note">
        失效日期为单字段（仓库时区日历日），与 WMS 显示一致、不双标；到期后包裹移异常区
        Virtual_Location 留置，仍可认领（落点永不为空）；认领本身不收费。
      </p>
    </template>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.note {
  color: #8492a6;
  font-size: 13px;
  margin-top: 10px;
}
</style>
