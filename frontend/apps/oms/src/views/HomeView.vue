<script setup lang="ts">
import { computed, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessageBox } from 'element-plus'
import {
  formatDateTimeInTimeZone,
  formatMoney,
  MOCK_CUSTOMERS,
  MOCK_OUTBOUND_EXCEPTIONS,
  omsDashboard,
} from '@fleex/shared'
import { session } from '../session'

/**
 * OMS 首页仪表盘（第 4 波 #27，替换第 0 波占位）：
 * 资产卡（余额/可下单）、库存卡（OMS 口径：在库含锁定 + 在途，与 WMS 口径差明示）、
 * 异常订单卡（入口至异常队列）、余额预警弹窗（可下单金额 < 预警余额触发，OMS 实时比对）。
 */
const router = useRouter()
const customerCode = computed(() => session.result?.profile.customerCode ?? '')
const customer = computed(() => MOCK_CUSTOMERS.find((c) => c.code === customerCode.value))
const warehouse = computed(() =>
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode),
)
const nowInWarehouseTz = computed(() =>
  warehouse.value
    ? formatDateTimeInTimeZone(new Date().toISOString(), warehouse.value.timeZone)
    : '-',
)
const dash = computed(() => omsDashboard(customerCode.value, MOCK_OUTBOUND_EXCEPTIONS))

onMounted(async () => {
  if (dash.value.balanceWarning && customer.value) {
    try {
      await ElMessageBox.alert(
        `可下单金额 ${formatMoney(dash.value.orderable)} 已低于预警余额 ${formatMoney(customer.value.warningBalance)}，请及时充值。`,
        '余额预警',
        { confirmButtonText: '知道了' },
      )
    } catch {
      /* 关闭弹窗不影响页面 */
    }
  }
})
</script>

<template>
  <div>
    <h2 class="page-title">OMS 首页</h2>
    <el-alert
      v-if="dash.balanceWarning"
      type="error"
      :closable="false"
      class="warning"
      title="余额预警：可下单金额已低于预警余额（OMS 实时比对口径）"
    />
    <el-row :gutter="16">
      <el-col :span="8">
        <el-card header="账号资产">
          <p>可用余额：{{ formatMoney(dash.balance) }} {{ dash.currency }}</p>
          <p>可下单金额：{{ formatMoney(dash.orderable) }}（余额 + 授信，授信按币种）</p>
          <p>
            当前仓库：{{ warehouse?.name }}（{{ warehouse?.code }}）· 当地时间
            {{ nowInWarehouseTz }}
          </p>
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card header="库存概览（OMS 口径）">
          <p>
            在库总数：{{ dash.stockTotalOmsCaliber }}（OMS 口径 = 在库 {{ dash.stockInWarehouse }} +
            在途）
          </p>
          <p>在途：{{ dash.stockInTransit }}</p>
          <p>可用 SKU：{{ dash.availableSkuOmsCaliber }}（在册已审核产品数，含系统自动生成产品）</p>
        </el-card>
      </el-col>
      <el-col :span="8">
        <el-card header="异常订单">
          <p>待处置异常：{{ dash.openExceptionCount }} 单</p>
          <el-button
            type="primary"
            data-testid="oms-home-exceptions-button"
            @click="router.push('/service/exceptions')"
          >
            前往异常队列处置
          </el-button>
        </el-card>
      </el-col>
    </el-row>
    <p class="note">
      口径注：OMS 在库总数含在途（批次 G 证据），与 WMS 在库口径不同；可用 SKU 按在册已审核产品数
      （批次 S 证据，仓库权限只收窄数据、不收窄产品主数据口径）。
    </p>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.warning {
  margin-bottom: 12px;
}
.note {
  color: #8492a6;
  font-size: 13px;
  margin-top: 12px;
}
</style>
