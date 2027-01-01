<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { confirmBox } from '../confirm'
import {
  createOmsComboProduct,
  createOmsProduct,
  deleteOmsProduct,
  expandOmsProduct,
  filterProducts,
  findSkuConflict,
  formatMoney,
  getApiClient,
  isRealApiMode,
  listOmsProducts,
  MOCK_CUSTOMERS,
  MOCK_PRODUCTS,
  omsProductFromDto,
  productVolumetricWeightKg,
  setOmsProductRetired,
  updateOmsProduct,
  validateProduct,
  type OmsProductSavePayload,
  type ProductRecord,
  type ProductStatus,
  createDirtyTracker,
  pageErrorText,
} from '@fleex/shared'
import {
  useDirtyDialogClose,
  useDirtyFormDialog,
  useDirtyLeaveGuard,
  useRequestSeq,
} from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRealProductsSeq = useRequestSeq()

/**
 * 产品管理（主数据簇接线包 2026-12-09，契约 OMS v1.0.13 / OMP v1.0.13）：
 * 产品动作按审计主体拆分——客户侧动作（建/改/删/废弃恢复/组合建与展开）在
 * OMS 面、审核动作（通过/驳回）在 OMP 面（产品审核页）。real 模式全量接真：
 * 列表 GET /api/oms/products、改 PUT（改码撞同客户已有回 409 原文）、删 DELETE
 * （被单据/库存引用回 400「仅可废弃」原文）、废弃/恢复 POST /retire、组合
 * POST /combo 与展开 GET /expand。状态三值与后端 Product.Status 对齐：
 * 待审核 / 已审核 / 已驳回（驳回原因 OMS 可见）。mock 模式沿既有种子 + 本地
 * 同源规则（删除拦截原文与后端逐字一致）。
 */
const router = useRouter()
const realMode = isRealApiMode()
const customerCode = computed(() => session.result?.profile.customerCode ?? '')
const account = computed(() => session.result?.profile.account ?? '')
const apiContext = computed(() => sessionContext())
const reviewExempt = computed(
  () => MOCK_CUSTOMERS.find((c) => c.code === customerCode.value)?.productReviewExempt ?? false,
)

const products = ref<ProductRecord[]>(realMode ? [] : MOCK_PRODUCTS.map((p) => ({ ...p })))
const loadError = ref('')

async function loadRealProducts() {
  const isCurrentLoadRealProducts = loadRealProductsSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (apiContext.value.customerId === undefined) {
    loadError.value = '会话上下文缺失：会话装配无 customerId（请重新登录），无法加载产品列表'
    return
  }
  try {
    const dtos = await listOmsProducts(getApiClient(), apiContext.value.customerId)
    if (!isCurrentLoadRealProducts()) return
    products.value = dtos.map((dto) => omsProductFromDto(dto, { customerCode: customerCode.value }))
    loadError.value = ''
  } catch (error) {
    if (!isCurrentLoadRealProducts()) return
    const text = pageErrorText(error)
    loadError.value = `产品列表加载失败：${text}`
  }
}

onMounted(() => {
  if (realMode) void loadRealProducts()
})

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

function errorText(error: unknown): string {
  return pageErrorText(error)
}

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

const dirtyTracker = createDirtyTracker(form)
const isProductDialogDirty = () => dirtyTracker.isDirty(form)
useDirtyLeaveGuard(
  () => dialogVisible.value && isProductDialogDirty(),
  'oms-products-dirty-leave-dialog',
)
// 深挖二十四轮：关闭路（X/ESC/遮罩/取消）与离开守卫共用裸判定
const {
  beforeClose: productBeforeClose,
  saving: productSaving,
  runSaving: runProductSaving,
  requestClose: requestCloseProduct,
} = useDirtyDialogClose(isProductDialogDirty, 'oms-products-dirty-close-dialog')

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
  dirtyTracker.markClean(form)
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
  dirtyTracker.markClean(form)
}

function formPayload(): OmsProductSavePayload {
  return {
    sku: form.sku.trim(),
    barcode: form.barcode.trim() || undefined,
    name: form.name.trim(),
    lengthCm: form.lengthCm,
    widthCm: form.widthCm,
    heightCm: form.heightCm,
    weightKg: form.weightKg,
    declaredPrice: Number(form.declaredPrice) || 0,
    origin: form.origin.trim() || undefined,
    type: form.type || undefined,
  }
}

// 深挖三十一轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function saveProduct() {
  await runProductSaving(async () => {
    await saveProductInner()
  })
}
async function saveProductInner() {
  const errors = validateProduct(form)
  if (errors.length) return ElMessage.error(errors[0])
  if (realMode) {
    if (apiContext.value.customerId === undefined) {
      return ElMessage.error('会话上下文缺失：会话装配无 customerId（请重新登录），无法保存')
    }
    try {
      if (editingId.value === null) {
        const dto = await createOmsProduct(
          getApiClient(),
          apiContext.value.customerId,
          account.value,
          formPayload(),
        )
        products.value.unshift(omsProductFromDto(dto, { customerCode: customerCode.value }))
        ElMessage.success('产品已创建（状态以服务端回读为准）')
      } else {
        const dto = await updateOmsProduct(
          getApiClient(),
          Number(editingId.value),
          apiContext.value.customerId,
          account.value,
          formPayload(),
        )
        const idx = products.value.findIndex((p) => p.id === editingId.value)
        if (idx >= 0) {
          products.value[idx] = omsProductFromDto(dto, { customerCode: customerCode.value })
        }
        ElMessage.success('产品已保存')
      }
      dialogVisible.value = false
    } catch (error) {
      ElMessage.error(errorText(error))
    }
    return
  }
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

/** 删除：被单据/库存引用拦截、仅可废弃（TC-WP02-003，后端原文为最终判定） */
async function removeProduct(row: ProductRecord) {
  if (!realMode && row.referenced) {
    return ElMessage.error(`产品已被单据/库存引用，不可删除，仅可废弃（停用）: ${row.sku}`)
  }
  try {
    await confirmBox(`确认删除产品 ${row.sku}？`, '删除产品', {
      testId: 'oms-products-delete-dialog',
      type: 'warning',
    })
  } catch {
    return
  }
  if (realMode) {
    if (apiContext.value.customerId === undefined) {
      return ElMessage.error('会话上下文缺失：会话装配无 customerId（请重新登录），无法删除')
    }
    try {
      await deleteOmsProduct(
        getApiClient(),
        Number(row.id),
        apiContext.value.customerId,
        account.value,
      )
    } catch (error) {
      return ElMessage.error(errorText(error))
    }
  }
  products.value = products.value.filter((p) => p.id !== row.id)
  ElMessage.success('产品已删除')
}

/** 废弃（停用）/ 恢复：废弃后新单据不可引用、历史单据仍可查 */
async function toggleRetired(row: ProductRecord) {
  const target = !row.retired
  if (realMode) {
    if (apiContext.value.customerId === undefined) {
      return ElMessage.error('会话上下文缺失：会话装配无 customerId（请重新登录），无法操作')
    }
    try {
      const dto = await setOmsProductRetired(
        getApiClient(),
        Number(row.id),
        apiContext.value.customerId,
        account.value,
        target,
      )
      const idx = products.value.findIndex((p) => p.id === row.id)
      if (idx >= 0) {
        products.value[idx] = omsProductFromDto(dto, { customerCode: customerCode.value })
      }
    } catch (error) {
      return ElMessage.error(errorText(error))
    }
  } else {
    row.retired = target
  }
  ElMessage.success(target ? `产品 ${row.sku} 已废弃（停用）` : `产品 ${row.sku} 已恢复`)
}

// --- 组合产品（TC-WP02-005） ----------------------------------------------------
const comboDialog = ref(false)
const comboForm = reactive({
  sku: '',
  name: '',
  components: [] as { productId: string; qtyPerCombo: number }[],
})
/** mock 模式组合子件本地记录（real 模式展开走服务端 /expand 面） */
const mockComboComponents = ref<Record<string, { productId: string; qtyPerCombo: number }[]>>({})

// 深挖二十六轮：新建组合产品弹窗脏守卫（snapshot 排除 visible/选项源 products）
const {
  markClean: markComboClean,
  onClosed: onComboClosed,
  beforeClose: comboBeforeClose,
  saving: comboSaving,
  runSaving: runComboSaving,
  requestClose: requestCloseCombo,
} = useDirtyFormDialog(
  () =>
    comboDialog.value
      ? {
          sku: comboForm.sku,
          name: comboForm.name,
          components: comboForm.components.map((c) => ({ ...c })),
        }
      : null,
  {
    leave: 'oms-products-combo-dirty-leave-dialog',
    close: 'oms-products-combo-dirty-close-dialog',
  },
)

function openComboCreate() {
  comboForm.sku = ''
  comboForm.name = ''
  comboForm.components = [{ productId: '', qtyPerCombo: 1 }]
  comboDialog.value = true
  markComboClean()
}

// 深挖三十一轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function saveCombo() {
  await runComboSaving(async () => {
    await saveComboInner()
  })
}
async function saveComboInner() {
  if (!comboForm.sku.trim()) return ElMessage.error('SKU 不能为空')
  if (!comboForm.name.trim()) return ElMessage.error('产品名称不能为空')
  const components = comboForm.components.filter((c) => c.productId && c.qtyPerCombo > 0)
  if (!components.length) return ElMessage.error('组合产品必须至少包含一个子件')
  if (realMode) {
    if (apiContext.value.customerId === undefined) {
      return ElMessage.error('会话上下文缺失：会话装配无 customerId（请重新登录），无法保存')
    }
    try {
      const dto = await createOmsComboProduct(
        getApiClient(),
        apiContext.value.customerId,
        account.value,
        {
          sku: comboForm.sku.trim(),
          name: comboForm.name.trim(),
          lengthCm: 1,
          widthCm: 1,
          heightCm: 1,
          weightKg: 0.1,
          declaredPrice: 0,
          components: components.map((c) => ({
            componentProductId: Number(c.productId),
            qtyPerCombo: c.qtyPerCombo,
          })),
        },
      )
      products.value.unshift(omsProductFromDto(dto, { customerCode: customerCode.value }))
      ElMessage.success('组合产品已创建')
      markComboClean()
      comboDialog.value = false
    } catch (error) {
      ElMessage.error(errorText(error))
    }
    return
  }
  const conflict = findSkuConflict(products.value, customerCode.value, comboForm.sku.trim())
  if (conflict) {
    return ElMessage.error(`SKU ${comboForm.sku} 已在本客户下存在，SKU 客户内唯一（D0006）`)
  }
  const id = `p-combo-${Date.now()}`
  products.value.push({
    id,
    customerCode: customerCode.value,
    sku: comboForm.sku.trim(),
    barcode: '',
    name: comboForm.name.trim(),
    lengthCm: 1,
    widthCm: 1,
    heightCm: 1,
    weightKg: 0.1,
    declaredPrice: '0.0000',
    origin: 'CN',
    type: '普货',
    status: reviewExempt.value ? '已审核' : '待审核',
    isNewPending: false,
    combo: true,
  })
  mockComboComponents.value[id] = components.map((c) => ({ ...c }))
  ElMessage.success('组合产品已创建')
  markComboClean()
  comboDialog.value = false
}

// --- 组合展开预览 ----------------------------------------------------------------
const expandDialog = ref(false)
const expandTarget = ref<ProductRecord | null>(null)
const expandQty = ref(1)
const expandLines = ref<{ sku: string; qty: number }[]>([])

async function openExpand(row: ProductRecord) {
  expandTarget.value = row
  expandQty.value = 1
  expandLines.value = []
  expandDialog.value = true
  await runExpand()
}

async function runExpand() {
  const target = expandTarget.value
  if (!target) return
  if (realMode) {
    if (apiContext.value.customerId === undefined) {
      return ElMessage.error('会话上下文缺失：会话装配无 customerId（请重新登录），无法展开')
    }
    try {
      const result = await expandOmsProduct(
        getApiClient(),
        Number(target.id),
        apiContext.value.customerId,
        expandQty.value,
      )
      expandLines.value = Object.entries(result).map(([productId, qty]) => ({
        sku: products.value.find((p) => p.id === productId)?.sku ?? `#${productId}`,
        qty,
      }))
    } catch (error) {
      ElMessage.error(errorText(error))
    }
    return
  }
  const components = mockComboComponents.value[target.id]
  if (!components?.length) {
    // 普通产品恒等展开（后端同口径）
    expandLines.value = [{ sku: target.sku, qty: expandQty.value }]
    return
  }
  expandLines.value = components.map((c) => ({
    sku: products.value.find((p) => p.id === c.productId)?.sku ?? c.productId,
    qty: c.qtyPerCombo * expandQty.value,
  }))
}

function statusTagType(status: ProductStatus): 'success' | 'warning' | 'danger' {
  if (status === '已审核') return 'success'
  if (status === '已驳回') return 'danger'
  return 'warning'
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
        <el-option label="已驳回" value="已驳回" />
      </el-select>
      <el-button type="primary" data-testid="oms-products-create" @click="openCreate"
        >新建产品</el-button
      >
      <el-button data-testid="oms-products-combo-create" @click="openComboCreate"
        >新建组合产品</el-button
      >
      <el-button
        data-testid="oms-products-box-types-entry"
        @click="router.push('/products/box-types')"
        >箱型管理</el-button
      >
    </div>

    <el-alert
      v-if="loadError"
      type="error"
      :closable="false"
      :title="loadError"
      data-testid="oms-products-load-error"
      class="load-error"
    />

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
      <el-table-column label="状态" width="210">
        <template #default="{ row }">
          <el-tag :type="statusTagType(row.status)">{{ row.status }}</el-tag>
          <el-tag v-if="row.retired" type="info" class="tag-gap">已废弃</el-tag>
          <el-tag v-if="row.combo" type="primary" class="tag-gap">组合</el-tag>
          <el-tag v-if="row.isNewPending" type="info" class="tag-gap">待新品维护</el-tag>
          <el-tag v-if="row.systemGenerated" type="info" class="tag-gap">系统生成</el-tag>
          <div v-if="row.status === '已驳回' && row.reviewRejectReason" class="reject-reason">
            驳回原因：{{ row.reviewRejectReason }}
          </div>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="220">
        <template #default="{ row }">
          <el-button
            link
            type="primary"
            :data-testid="`oms-products-row-edit-${row.sku}`"
            @click="openEdit(row)"
            >编辑</el-button
          >
          <el-button
            v-if="!row.retired"
            link
            type="warning"
            :data-testid="`oms-products-row-retire-${row.sku}`"
            @click="toggleRetired(row)"
            >废弃</el-button
          >
          <el-button
            v-else
            link
            type="primary"
            :data-testid="`oms-products-row-restore-${row.sku}`"
            @click="toggleRetired(row)"
            >恢复</el-button
          >
          <el-button
            v-if="row.combo"
            link
            type="primary"
            :data-testid="`oms-products-row-expand-${row.sku}`"
            @click="openExpand(row)"
            >展开</el-button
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
      :before-close="productBeforeClose"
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
        <el-button
          data-testid="oms-products-dialog-cancel"
          @click="requestCloseProduct(() => (dialogVisible = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="oms-products-dialog-confirm"
          :loading="productSaving"
          :disabled="productSaving"
          @click="saveProduct"
          >保存</el-button
        >
      </template>
    </el-dialog>

    <el-dialog
      v-model="comboDialog"
      title="新建组合产品"
      width="560px"
      data-testid="oms-products-combo-dialog"
      :before-close="comboBeforeClose"
      @closed="onComboClosed"
    >
      <el-form label-width="90px">
        <el-form-item label="SKU">
          <el-input v-model="comboForm.sku" data-testid="oms-products-combo-sku-input" />
        </el-form-item>
        <el-form-item label="产品名称">
          <el-input v-model="comboForm.name" data-testid="oms-products-combo-name-input" />
        </el-form-item>
        <el-form-item label="子件">
          <div v-for="(component, idx) in comboForm.components" :key="idx" class="component-row">
            <el-select
              v-model="component.productId"
              placeholder="选择子件产品"
              :data-testid="`oms-products-combo-component-select-${idx}`"
              style="width: 260px"
            >
              <el-option
                v-for="p in products.filter((x) => x.customerCode === customerCode && !x.combo)"
                :key="p.id"
                :label="`${p.sku} ${p.name}`"
                :value="p.id"
              />
            </el-select>
            <el-input-number
              v-model="component.qtyPerCombo"
              :min="1"
              :data-testid="`oms-products-combo-component-qty-${idx}`"
            />
            <el-button
              link
              type="danger"
              :data-testid="`oms-products-combo-component-remove-${idx}`"
              @click="comboForm.components.splice(idx, 1)"
              >删</el-button
            >
          </div>
          <el-button
            link
            type="primary"
            data-testid="oms-products-combo-component-add"
            @click="comboForm.components.push({ productId: '', qtyPerCombo: 1 })"
            >添加子件</el-button
          >
        </el-form-item>
      </el-form>
      <p class="note">
        子件须为同客户普通产品、用量为正；组合本体不产生独立库存行（TC-WP02-005）。
      </p>
      <template #footer>
        <el-button
          data-testid="oms-products-combo-dialog-cancel"
          @click="requestCloseCombo(() => (comboDialog = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="oms-products-combo-dialog-confirm"
          :loading="comboSaving"
          :disabled="comboSaving"
          @click="saveCombo"
          >创建</el-button
        >
      </template>
    </el-dialog>

    <el-dialog
      v-model="expandDialog"
      title="组合展开预览"
      width="480px"
      data-testid="oms-products-expand-dialog"
    >
      <el-form label-width="90px">
        <el-form-item label="展开数量">
          <el-input-number
            v-model="expandQty"
            :min="1"
            data-testid="oms-products-expand-qty-input"
            @change="runExpand"
          />
        </el-form-item>
      </el-form>
      <el-table :data="expandLines" border data-testid="oms-products-expand-table">
        <el-table-column prop="sku" label="子件 SKU" min-width="200" />
        <el-table-column prop="qty" label="所需总量" width="120" />
      </el-table>
      <template #footer>
        <el-button data-testid="oms-products-expand-dialog-close" @click="expandDialog = false"
          >关闭</el-button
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
.reject-reason {
  color: var(--fs-exception);
  font-size: 12px;
  margin-top: 4px;
}
.load-error {
  margin-bottom: 12px;
}
.component-row {
  display: flex;
  gap: 8px;
  align-items: center;
  margin-bottom: 8px;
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
