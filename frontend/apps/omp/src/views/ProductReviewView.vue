<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { confirmBox } from '../confirm'
import {
  approveOmpProduct,
  customerCodeDirectory,
  formatMoney,
  getApiClient,
  isRealApiMode,
  listOmpCustomers,
  listOmpProducts,
  MOCK_CUSTOMERS,
  MOCK_PRODUCTS,
  omsProductFromDto,
  productVolumetricWeightKg,
  volumetricWeightKg,
  rejectOmpProduct,
  type ProductRecord,
  pageErrorText,
} from '@fleex/shared'
import { useDirtyFormDialog, useRequestSeq } from '@fleex/ui-shell'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRealPendingSeq = useRequestSeq()

/**
 * 产品审核（主数据簇接线包 2026-12-09，契约 OMP v1.0.13，TC-WP02-004）：
 * 审核是运营侧动作（服务层审计主体 EMPLOYEE），归 OMP 面——通过
 * POST /api/omp/products/{id}/approve、驳回 POST .../reject（原因必填、空回
 * 400 原文；仅待审核可流转、其余回 409 原文）。real 模式待审队列走产品目录
 * 面 GET /api/omp/products（§110 消费 backend §139 目录尺寸重量，未维护
 * null 如实以「—」呈现不臆造；申报价不在目录面内仍「—」），客户代码经
 * 客户目录回填；审核动作回读完整产品实体，
 * 「本次已处理」以实体口径呈现。mock 模式沿既有种子与本地流转。
 */
const realMode = isRealApiMode()

interface ReviewRow {
  id: string
  sku: string
  name: string
  customerCode: string
  sizeText: string
  weightText: string
  volumeText: string
  priceText: string
  record: ProductRecord | null
}

const products = ref<ProductRecord[]>(realMode ? [] : MOCK_PRODUCTS.map((p) => ({ ...p })))
/** 深挖三十轮：real 客户名走客户目录回读映射（目录失败回落 code，不显示演示名）；mock 沿演示目录 */
const realCustomerNameByCode = ref<Map<string, string>>(new Map())
const customerName = (code: string) =>
  realMode
    ? (realCustomerNameByCode.value.get(code) ?? code)
    : (MOCK_CUSTOMERS.find((c) => c.code === code)?.name ?? code)
const exemptCodes = new Set(MOCK_CUSTOMERS.filter((c) => c.productReviewExempt).map((c) => c.code))

/** 待审核队列：仅非免审客户的产品（免审客户产品直接已审核，不入队） */
const pending = computed(() =>
  products.value.filter((p) => p.status === '待审核' && !exemptCodes.has(p.customerCode)),
)
const reviewed = ref<ProductRecord[]>([])

const realRows = ref<ReviewRow[]>([])
const loadError = ref('')

async function loadRealPending() {
  const isCurrentLoadRealPending = loadRealPendingSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  try {
    // 深挖三十轮：产品与客户目录独立加载——目录失败只回落 code+明示，不拖死队列/不显演示名
    const [productsResult, customersResult] = await Promise.allSettled([
      listOmpProducts(getApiClient()),
      listOmpCustomers(getApiClient()),
    ])
    if (!isCurrentLoadRealPending()) return
    if (productsResult.status === 'rejected') throw productsResult.reason
    const entries = productsResult.value
    const customers = customersResult.status === 'fulfilled' ? customersResult.value : []
    realCustomerNameByCode.value = new Map(customers.map((c) => [c.code, c.name]))
    const directoryError =
      customersResult.status === 'rejected'
        ? `客户目录加载失败：${pageErrorText(customersResult.reason)}（客户名回落代码显示）`
        : ''
    const codeById = customerCodeDirectory(customers)
    const dim = (v: number | string | null) => (v === null ? null : Number(v))
    realRows.value = entries
      .filter((e) => e.status === 'PENDING_REVIEW')
      .map((e) => {
        const [l, w, h, kg] = [dim(e.lengthCm), dim(e.widthCm), dim(e.heightCm), dim(e.weightKg)]
        return {
          id: String(e.id),
          sku: e.sku,
          name: e.name,
          customerCode: codeById.get(e.customerId) ?? String(e.customerId),
          sizeText: l !== null && w !== null && h !== null ? `${l}×${w}×${h}` : '—',
          weightText: kg !== null ? String(kg) : '—',
          volumeText:
            l !== null && w !== null && h !== null ? volumetricWeightKg(l, w, h).toFixed(2) : '—',
          priceText: '—',
          record: null,
        }
      })
    loadError.value = directoryError
  } catch (error) {
    if (!isCurrentLoadRealPending()) return
    const text = pageErrorText(error)
    loadError.value = `待审核队列加载失败：${text}`
  }
}

onMounted(() => {
  if (realMode) void loadRealPending()
})

const rows = computed<ReviewRow[]>(() =>
  realMode
    ? realRows.value
    : pending.value.map((p) => ({
        id: p.id,
        sku: p.sku,
        name: p.name,
        customerCode: p.customerCode,
        sizeText: `${p.lengthCm}×${p.widthCm}×${p.heightCm}`,
        weightText: String(p.weightKg),
        volumeText: productVolumetricWeightKg(p).toFixed(2),
        priceText: formatMoney(p.declaredPrice),
        record: p,
      })),
)

const rejectDialog = reactive({ visible: false, reason: '', target: null as ReviewRow | null })
// 深挖二十六轮：驳回产品弹窗脏守卫（只看驳回原因，排除 visible/target）
const {
  markClean: markRejectClean,
  onClosed: onRejectClosed,
  beforeClose: rejectBeforeClose,
  saving: rejectSaving,
  runSaving: runRejectSaving,
  requestClose: requestCloseReject,
} = useDirtyFormDialog(() => (rejectDialog.visible ? { reason: rejectDialog.reason } : null), {
  leave: 'omp-product-review-reject-dirty-leave-dialog',
  close: 'omp-product-review-reject-dirty-close-dialog',
})

function errorText(error: unknown): string {
  return pageErrorText(error)
}

async function approve(row: ReviewRow) {
  if (realMode) {
    try {
      const dto = await approveOmpProduct(getApiClient(), Number(row.id))
      reviewed.value.unshift(omsProductFromDto(dto, { customerCode: row.customerCode }))
      realRows.value = realRows.value.filter((r) => r.id !== row.id)
      ElMessage.success(`产品 ${row.sku} 已审核通过`)
    } catch (error) {
      ElMessage.error(errorText(error))
    }
    return
  }
  const record = row.record
  if (!record) return
  record.status = '已审核'
  reviewed.value.unshift({ ...record })
  ElMessage.success(`产品 ${row.sku} 已审核通过`)
}

function openReject(row: ReviewRow) {
  rejectDialog.target = row
  rejectDialog.reason = ''
  rejectDialog.visible = true
  markRejectClean()
}

/** 驳回必填原因且 OMS 可见（TC-WP02-004）；驳回产品不得被入库单引用 */
// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function confirmReject(...args: Parameters<typeof confirmRejectInner>) {
  await runRejectSaving(async () => {
    await confirmRejectInner(...args)
  })
}
async function confirmRejectInner() {
  const target = rejectDialog.target
  if (!target) return
  if (!rejectDialog.reason.trim()) return ElMessage.error('驳回必须填写原因')
  const reason = rejectDialog.reason.trim()
  if (realMode) {
    try {
      const dto = await rejectOmpProduct(getApiClient(), Number(target.id), reason)
      reviewed.value.unshift(omsProductFromDto(dto, { customerCode: target.customerCode }))
      realRows.value = realRows.value.filter((r) => r.id !== target.id)
      ElMessage.success('已驳回，原因将同步 OMS 可见')
      markRejectClean()
      rejectDialog.visible = false
    } catch (error) {
      ElMessage.error(errorText(error))
    }
    return
  }
  const record = target.record
  if (!record) return
  reviewed.value.unshift({ ...record, reviewRejectReason: reason })
  const idx = products.value.findIndex((p) => p.id === target.id)
  if (idx >= 0) products.value.splice(idx, 1)
  ElMessage.success('已驳回，原因将同步 OMS 可见')
  markRejectClean()
  rejectDialog.visible = false
}

async function confirmApprove(row: ReviewRow) {
  try {
    await confirmBox(`确认审核通过产品 ${row.sku}？`, '产品审核', {
      testId: 'omp-product-review-approve-dialog',
    })
  } catch {
    return // 取消：不通过、不改状态（confirm 取消路 reject 须吞掉，模式同 PricingView）
  }
  await approve(row)
}
</script>

<template>
  <div>
    <h2 class="page-title">产品审核</h2>
    <el-card>
      <template #header>待审核产品（{{ rows.length }}）</template>
      <el-alert
        v-if="loadError"
        type="error"
        :closable="false"
        :title="loadError"
        data-testid="omp-product-review-load-error"
        class="load-error"
      />
      <el-table
        :data="rows"
        border
        empty-text="暂无待审核产品"
        data-testid="omp-product-review-table"
      >
        <el-table-column prop="sku" label="SKU" min-width="160" / empty-text="暂无符合条件的数据">
        <el-table-column prop="name" label="产品名称" min-width="150" / empty-text="暂无符合条件的数据">
        <el-table-column label="所属客户" width="150" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ customerName(row.customerCode) }}</template>
        </el-table-column>
        <el-table-column label="尺寸（cm）" width="150" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ row.sizeText }}</template>
        </el-table-column>
        <el-table-column label="重量（kg）" width="100" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ row.weightText }}</template>
        </el-table-column>
        <el-table-column label="体积重（kg）" width="110" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ row.volumeText }}</template>
        </el-table-column>
        <el-table-column label="申报价" width="110" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ row.priceText }}</template>
        </el-table-column>
        <el-table-column label="操作" width="150" empty-text="暂无符合条件的数据">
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
      <p v-if="realMode" class="note">
        real
        模式队列走产品目录面：尺寸/重量/体积重由目录字段呈现（未维护以「—」呈现），申报价不在目录面内以「—」呈现；审核动作回读完整实体后在下方「本次已处理」呈现。
      </p>
    </el-card>

    <el-card v-if="reviewed.length" class="reviewed-card">
      <template #header>本次已处理</template>
      <el-table :data="reviewed" border data-testid="omp-product-review-reviewed-table" empty-text="暂无符合条件的数据">
        <el-table-column prop="sku" label="SKU" min-width="160" / empty-text="暂无符合条件的数据">
        <el-table-column label="结果" width="120" empty-text="暂无符合条件的数据">
          <template #default="{ row }">
            <el-tag v-if="row.reviewRejectReason" type="danger">已驳回</el-tag>
            <el-tag v-else type="success">已通过</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="驳回原因" min-width="200" empty-text="暂无符合条件的数据">
          <template #default="{ row }">{{ row.reviewRejectReason ?? '-' }}</template>
        </el-table-column>
      </el-table>
    </el-card>

    <el-dialog
      v-model="rejectDialog.visible"
      title="驳回产品"
      width="480px"
      data-testid="omp-product-review-dialog"
      :before-close="rejectBeforeClose"
      @closed="onRejectClosed"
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
          @click="requestCloseReject(() => (rejectDialog.visible = false))"
          >取消</el-button
        >
        <el-button
          type="danger"
          data-testid="omp-product-review-dialog-confirm"
          :loading="rejectSaving"
          :disabled="rejectSaving"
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
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin-top: 10px;
}
.load-error {
  margin-bottom: 12px;
}
.reviewed-card {
  margin-top: 16px;
}

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
