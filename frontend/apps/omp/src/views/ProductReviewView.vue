<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  formatMoney,
  MOCK_CUSTOMERS,
  MOCK_PRODUCTS,
  productVolumetricWeightKg,
  type ProductRecord,
} from '@fleex/shared'

const products = ref<ProductRecord[]>(MOCK_PRODUCTS.map((p) => ({ ...p })))
const customerName = (code: string) => MOCK_CUSTOMERS.find((c) => c.code === code)?.name ?? code
const exemptCodes = new Set(MOCK_CUSTOMERS.filter((c) => c.productReviewExempt).map((c) => c.code))

/** 待审核队列：仅非免审客户的产品（免审客户产品直接已审核，不入队） */
const pending = computed(() =>
  products.value.filter((p) => p.status === '待审核' && !exemptCodes.has(p.customerCode)),
)
const reviewed = ref<ProductRecord[]>([])

const rejectDialog = reactive({ visible: false, reason: '', target: null as ProductRecord | null })

function approve(row: ProductRecord) {
  row.status = '已审核'
  reviewed.value.unshift({ ...row })
  ElMessage.success(`产品 ${row.sku} 已审核通过`)
}

function openReject(row: ProductRecord) {
  rejectDialog.target = row
  rejectDialog.reason = ''
  rejectDialog.visible = true
}

/** 驳回必填原因且 OMS 可见（TC-WP02-004）；驳回产品不得被入库单引用 */
function confirmReject() {
  const target = rejectDialog.target
  if (!target) return
  if (!rejectDialog.reason.trim()) return ElMessage.error('驳回必须填写原因')
  const reason = rejectDialog.reason.trim()
  reviewed.value.unshift({ ...target, reviewRejectReason: reason })
  const idx = products.value.findIndex((p) => p.id === target.id)
  if (idx >= 0) products.value.splice(idx, 1)
  ElMessage.success('已驳回，原因将同步 OMS 可见')
  rejectDialog.visible = false
}

async function confirmApprove(row: ProductRecord) {
  try {
    await ElMessageBox.confirm(`确认审核通过产品 ${row.sku}？`, '产品审核')
  } catch {
    return // 取消：不通过、不改状态（confirm 取消路 reject 须吞掉，模式同 PricingView）
  }
  approve(row)
}
</script>

<template>
  <div>
    <h2 class="page-title">产品审核</h2>
    <el-card>
      <template #header>待审核产品（{{ pending.length }}）</template>
      <el-table
        :data="pending"
        border
        empty-text="暂无待审核产品"
        data-testid="omp-product-review-table"
      >
        <el-table-column prop="sku" label="SKU" min-width="160" />
        <el-table-column prop="name" label="产品名称" min-width="150" />
        <el-table-column label="所属客户" width="150">
          <template #default="{ row }">{{ customerName(row.customerCode) }}</template>
        </el-table-column>
        <el-table-column label="尺寸（cm）" width="150">
          <template #default="{ row }">
            {{ row.lengthCm }}×{{ row.widthCm }}×{{ row.heightCm }}
          </template>
        </el-table-column>
        <el-table-column label="重量（kg）" width="100">
          <template #default="{ row }">{{ row.weightKg }}</template>
        </el-table-column>
        <el-table-column label="体积重（kg）" width="110">
          <template #default="{ row }">{{ productVolumetricWeightKg(row).toFixed(2) }}</template>
        </el-table-column>
        <el-table-column label="申报价" width="110">
          <template #default="{ row }">{{ formatMoney(row.declaredPrice) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="150">
          <template #default="{ row }">
            <el-button
              link
              type="primary"
              :data-testid="`omp-product-review-row-approve-${row.sku}`"
              @click="confirmApprove(row)"
              >通过</el-button
            >
            <el-button
              link
              type="danger"
              :data-testid="`omp-product-review-row-reject-${row.sku}`"
              @click="openReject(row)"
              >驳回</el-button
            >
          </template>
        </el-table-column>
      </el-table>
      <p class="note">
        免审客户（如 MUSETEST客户）的产品提交即已审核、不进入本队列；驳回必填原因且 OMS
        可见，驳回产品不得被入库单引用（TC-WP02-004）。
      </p>
    </el-card>

    <el-card v-if="reviewed.length" class="reviewed-card">
      <template #header>本次已处理</template>
      <el-table :data="reviewed" border data-testid="omp-product-review-reviewed-table">
        <el-table-column prop="sku" label="SKU" min-width="160" />
        <el-table-column label="结果" width="120">
          <template #default="{ row }">
            <el-tag v-if="row.reviewRejectReason" type="danger">已驳回</el-tag>
            <el-tag v-else type="success">已通过</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="驳回原因" min-width="200">
          <template #default="{ row }">{{ row.reviewRejectReason ?? '-' }}</template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-dialog
      v-model="rejectDialog.visible"
      title="驳回产品"
      width="480px"
      data-testid="omp-product-review-dialog"
    >
      <el-form label-width="80px">
        <el-form-item label="驳回原因">
          <el-input
            v-model="rejectDialog.reason"
            data-testid="omp-product-review-reason-input"
            type="textarea"
            :rows="3"
            placeholder="必填，OMS 侧可见"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="omp-product-review-dialog-cancel"
          @click="rejectDialog.visible = false"
          >取消</el-button
        >
        <el-button
          type="danger"
          data-testid="omp-product-review-dialog-confirm"
          @click="confirmReject"
          >确认驳回</el-button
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
.note {
  color: #8492a6;
  font-size: 13px;
  margin-top: 10px;
}
.reviewed-card {
  margin-top: 16px;
}
</style>
