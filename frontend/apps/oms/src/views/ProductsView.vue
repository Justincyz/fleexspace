<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  filterProducts,
  findSkuConflict,
  formatMoney,
  MOCK_CUSTOMERS,
  MOCK_PRODUCTS,
  productVolumetricWeightKg,
  validateProduct,
  type ProductRecord,
  type ProductStatus,
} from '@fleex/shared'
import { session } from '../session'

const customerCode = computed(() => session.result?.profile.customerCode ?? '')
const reviewExempt = computed(
  () => MOCK_CUSTOMERS.find((c) => c.code === customerCode.value)?.productReviewExempt ?? false,
)

const products = ref<ProductRecord[]>(MOCK_PRODUCTS.map((p) => ({ ...p })))
const filters = reactive<{ keyword: string; status: ProductStatus | '' }>({
  keyword: '',
  status: '',
})
const filtered = computed(() =>
  filterProducts(products.value, {
    customerCode: customerCode.value,
    keyword: filters.keyword,
    status: filters.status,
  }),
)
const hasSystemProduct = computed(() => filtered.value.some((p) => p.systemGenerated))

// --- 新建 / 编辑 ---------------------------------------------------------------
const dialogVisible = ref(false)
const editingId = ref<string | null>(null)
const form = reactive({
  sku: '',
  barcode: '',
  name: '',
  lengthCm: 0,
  widthCm: 0,
  heightCm: 0,
  weightKg: 0,
  declaredPrice: '0.0000',
  origin: 'CN',
  type: '普货',
})

function openCreate() {
  editingId.value = null
  Object.assign(form, {
    sku: '',
    barcode: '',
    name: '',
    lengthCm: 0,
    widthCm: 0,
    heightCm: 0,
    weightKg: 0,
    declaredPrice: '0.0000',
    origin: 'CN',
    type: '普货',
  })
  dialogVisible.value = true
}

function openEdit(row: ProductRecord) {
  editingId.value = row.id
  Object.assign(form, {
    sku: row.sku,
    barcode: row.barcode,
    name: row.name,
    lengthCm: row.lengthCm,
    widthCm: row.widthCm,
    heightCm: row.heightCm,
    weightKg: row.weightKg,
    declaredPrice: row.declaredPrice,
    origin: row.origin,
    type: row.type,
  })
  dialogVisible.value = true
}

function saveProduct() {
  const errors = validateProduct(form)
  if (errors.length) return ElMessage.error(errors[0])
  const conflict = findSkuConflict(
    products.value,
    customerCode.value,
    form.sku.trim(),
    editingId.value ?? undefined,
  )
  if (conflict) {
    return ElMessage.error(`SKU ${form.sku} 已在本客户下存在，SKU 客户内唯一（D0006）`)
  }
  if (editingId.value === null) {
    products.value.push({
      id: `p-${Date.now()}`,
      customerCode: customerCode.value,
      ...form,
      sku: form.sku.trim(),
      // 免审客户直接已审核；非免审客户提交后进入 OMP 待审核（规格 §4.2）
      status: reviewExempt.value ? '已审核' : '待审核',
      isNewPending: false,
    })
    ElMessage.success(
      reviewExempt.value ? '产品已创建（免审，直接生效）' : '产品已提交，待 OMP 审核',
    )
  } else {
    const original = products.value.find((p) => p.id === editingId.value)
    if (original) Object.assign(original, { ...form })
    ElMessage.success('产品已保存')
  }
  dialogVisible.value = false
}

/** 被单据引用的 SKU 删除拦截、仅可停用（TC-WP02-003） */
async function removeProduct(row: ProductRecord) {
  if (row.referenced) {
    return ElMessage.error(`SKU ${row.sku} 已被单据引用，不可删除（仅可停用）`)
  }
  await ElMessageBox.confirm(`确认删除产品 ${row.sku}？`, '删除产品', { type: 'warning' })
  products.value = products.value.filter((p) => p.id !== row.id)
  ElMessage.success('产品已删除')
}
</script>

<template>
  <div>
    <h2 class="page-title">产品管理</h2>
    <div class="toolbar">
      <el-input
        v-model="filters.keyword"
        placeholder="SKU / 条码 / 名称"
        clearable
        class="filter-keyword"
        data-testid="oms-products-keyword-input"
      />
      <el-select
        v-model="filters.status"
        placeholder="状态"
        clearable
        class="filter-select"
        data-testid="oms-products-status-select"
      >
        <el-option label="待审核" value="待审核" />
        <el-option label="已审核" value="已审核" />
      </el-select>
      <el-button type="primary" data-testid="oms-products-create" @click="openCreate"
        >新建产品</el-button
      >
    </div>

    <el-table :data="filtered" border data-testid="oms-products-table">
      <el-table-column prop="sku" label="SKU" min-width="170" />
      <el-table-column prop="barcode" label="条码" min-width="170" />
      <el-table-column prop="name" label="产品名称" min-width="150" />
      <el-table-column label="尺寸（cm）" width="150">
        <template #default="{ row }"
          >{{ row.lengthCm }}×{{ row.widthCm }}×{{ row.heightCm }}</template
        >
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
      <el-table-column label="状态" width="150">
        <template #default="{ row }">
          <el-tag :type="row.status === '已审核' ? 'success' : 'warning'">{{ row.status }}</el-tag>
          <el-tag v-if="row.isNewPending" type="info" class="tag-gap">待新品维护</el-tag>
          <el-tag v-if="row.systemGenerated" type="info" class="tag-gap">系统生成</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="140">
        <template #default="{ row }">
          <el-button
            link
            type="primary"
            :data-testid="`oms-products-row-edit-${row.sku}`"
            @click="openEdit(row)"
            >编辑</el-button
          >
          <el-button
            link
            type="danger"
            :data-testid="`oms-products-row-delete-${row.sku}`"
            @click="removeProduct(row)"
            >删除</el-button
          >
        </template>
      </el-table-column>
    </el-table>
    <p v-if="hasSystemProduct" class="note">
      列表含系统生成的测试产品（ceshi）：OMS「可用 SKU」口径 =
      在册已审核产品数，含系统产品，页面口径已标注（TC-WP10-004）。
    </p>
    <p class="note">体积重按公制除数 5000 计算（共享单位口径）；金额展示 4 位小数（规格 §2.3）。</p>

    <el-dialog
      v-model="dialogVisible"
      :title="editingId === null ? '新建产品' : '编辑产品'"
      width="560px"
      data-testid="oms-products-dialog"
    >
      <el-form :model="form" label-width="90px">
        <el-form-item label="SKU">
          <el-input v-model="form.sku" data-testid="oms-products-sku-input" />
        </el-form-item>
        <el-form-item label="条码">
          <el-input v-model="form.barcode" data-testid="oms-products-barcode-input" />
        </el-form-item>
        <el-form-item label="产品名称">
          <el-input v-model="form.name" data-testid="oms-products-name-input" />
        </el-form-item>
        <el-form-item label="长（cm）">
          <el-input-number
            v-model="form.lengthCm"
            :min="0"
            :precision="2"
            data-testid="oms-products-length-input"
          />
        </el-form-item>
        <el-form-item label="宽（cm）">
          <el-input-number
            v-model="form.widthCm"
            :min="0"
            :precision="2"
            data-testid="oms-products-width-input"
          />
        </el-form-item>
        <el-form-item label="高（cm）">
          <el-input-number
            v-model="form.heightCm"
            :min="0"
            :precision="2"
            data-testid="oms-products-height-input"
          />
        </el-form-item>
        <el-form-item label="重量（kg）">
          <el-input-number
            v-model="form.weightKg"
            :min="0"
            :precision="3"
            data-testid="oms-products-weight-input"
          />
        </el-form-item>
        <el-form-item label="申报价">
          <el-input v-model="form.declaredPrice" data-testid="oms-products-declared-price-input" />
        </el-form-item>
        <el-form-item label="原产地">
          <el-input v-model="form.origin" data-testid="oms-products-origin-input" />
        </el-form-item>
        <el-form-item label="类型">
          <el-select v-model="form.type" data-testid="oms-products-type-select">
            <el-option label="普货" value="普货" />
            <el-option label="带电" value="带电" />
            <el-option label="敏感货" value="敏感货" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button data-testid="oms-products-dialog-cancel" @click="dialogVisible = false"
          >取消</el-button
        >
        <el-button type="primary" data-testid="oms-products-dialog-confirm" @click="saveProduct"
          >保存</el-button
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
.toolbar {
  display: flex;
  gap: 8px;
  margin-bottom: 12px;
}
.filter-keyword {
  width: 240px;
}
.filter-select {
  width: 140px;
}
.tag-gap {
  margin-left: 4px;
}
.note {
  color: #8492a6;
  font-size: 13px;
  margin-top: 10px;
}
</style>
