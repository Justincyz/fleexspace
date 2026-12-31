<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  claimEffectiveStatus,
  claimFromDto,
  claimLandingLocation,
  claimOmsClaim,
  getApiClient,
  isRealApiMode,
  listOmsClaims,
  MOCK_CLAIMS,
  MOCK_WAREHOUSE_RECORDS,
  pageErrorText,
  type ClaimRecord,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
import { useMenuGate } from '../menu-gate'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRealClaimsSeq = useRequestSeq()

/**
 * 入库认领（OMS 客户视图）：与 WMS 到仓扫描页同源。
 * 失效日期单字段呈现（仓库时区，不双标）；到期件落点为异常区且客户可见；
 * 已认领/已转单不再到期。深挖十一轮 real 接线：此前纯 mock（real 呈现
 * 演示认领单、认领假成功），现列表/认领走契约 OMS claims 面；
 * mock 本地同语义不变。
 */
const customerCode = computed(() => session.result?.profile.customerCode ?? '')
/** 页面呈现门（D-48-01 收口）：无「入库认领」菜单节点整页收起（见 menu-gate.ts 口径） */
const canAccess = useMenuGate('oms.warehouse-service.claims')
const realMode = isRealApiMode()
const claims = ref<ClaimRecord[]>(realMode ? [] : MOCK_CLAIMS.map((c) => ({ ...c })))
const loadError = ref('')
const myClaims = computed(() =>
  realMode ? claims.value : claims.value.filter((c) => c.customerCode === customerCode.value),
)

function claimCtx() {
  return {
    customerCodeById: new Map(
      (session.result?.customers ?? [])
        .filter((c) => c.id !== undefined)
        .map((c) => [c.id as number, c.code] as const),
    ),
    warehouseCodeById: new Map(
      (session.result?.warehouses ?? [])
        .filter((w) => w.id !== undefined)
        .map((w) => [w.id as number, w.code] as const),
    ),
  }
}

async function loadRealClaims() {
  const isCurrentLoadRealClaims = loadRealClaimsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const customerId = sessionContext().customerId
  if (customerId === undefined) {
    loadError.value = '会话上下文缺失：会话装配无 customerId（请重新登录），无法加载认领单'
    return
  }
  try {
    const dtos = await listOmsClaims(getApiClient(), customerId)
    if (!isCurrentLoadRealClaims()) return
    claims.value = dtos.map((dto) => claimFromDto(dto, claimCtx()))
    loadError.value = ''
  } catch (error) {
    if (!isCurrentLoadRealClaims()) return
    loadError.value = `认领单加载失败：${pageErrorText(error)}`
  }
}

onMounted(() => {
  if (realMode && canAccess.value) void loadRealClaims()
})

function warehouseTzOf(c: ClaimRecord): string {
  const fromSession = session.result?.warehouses.find((w) => w.code === c.warehouseCode)?.timeZone
  return (
    fromSession ?? MOCK_WAREHOUSE_RECORDS.find((w) => w.code === c.warehouseCode)?.timeZone ?? 'UTC'
  )
}
function effectiveStatus(c: ClaimRecord) {
  return claimEffectiveStatus(c, new Date().toISOString(), warehouseTzOf(c))
}
function landing(c: ClaimRecord) {
  return claimLandingLocation(c, effectiveStatus(c))
}

async function claimIt(row: ClaimRecord) {
  if (realMode) {
    const customerId = sessionContext().customerId
    const account = session.result?.profile.account ?? ''
    if (customerId === undefined || row.id === undefined) {
      return ElMessage.error('会话上下文缺失，无法认领（请重新登录）')
    }
    try {
      const dto = await claimOmsClaim(getApiClient(), row.id, customerId, account)
      Object.assign(row, claimFromDto(dto, claimCtx()))
      ElMessage.success('认领成功：包裹将转入库单处理；已认领件不再到期')
    } catch (error) {
      ElMessage.error(pageErrorText(error))
    }
    return
  }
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
      <el-alert
        v-if="loadError"
        type="error"
        :closable="false"
        :title="loadError"
        data-testid="oms-claims-error"
        class="load-error"
      />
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
.load-error {
  margin-bottom: 12px;
}
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin-top: 10px;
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
