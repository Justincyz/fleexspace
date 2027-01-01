<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { confirmBox } from '../confirm'
import {
  boxTypeFromDto,
  createBoxTypeLocal,
  createOmsBoxType,
  deleteBoxTypeLocal,
  deleteOmsBoxType,
  getApiClient,
  isRealApiMode,
  listOmsBoxTypes,
  MOCK_BOX_TYPES,
  updateBoxTypeLocal,
  updateOmsBoxType,
  type BoxTypeInput,
  type BoxTypeRecord,
  pageErrorText,
} from '@fleex/shared'
import { useDirtyFormDialog, useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRealBoxTypesSeq = useRequestSeq()

/**
 * 箱型管理（主数据簇接线包 2026-12-09，契约 OMS v1.0.13，TC-WP02-008）：
 * 箱型是客户自有主数据（服务层审计主体 OMS_ACCOUNT），归 OMS 客户面全动作。
 * real 模式接真：列表/建/改/删走 /api/oms/box-types——条码客户内唯一（撞码
 * 409 原文）、被入库单引用删除回 400 拦截原文（引用按箱条码字符串判定，
 * backend §46）、不属本客户回 404。mock 模式以本地同源规则保形（原文逐字
 * 一致）。本页无独立菜单节点（菜单为规格口径，不新增），经产品管理页入口进入。
 */
const realMode = isRealApiMode()
const customerCode = computed(() => session.result?.profile.customerCode ?? '')
const account = computed(() => session.result?.profile.account ?? '')
const apiContext = computed(() => sessionContext())

const boxTypes = ref<BoxTypeRecord[]>(realMode ? [] : MOCK_BOX_TYPES.map((b) => ({ ...b })))
const loadError = ref('')

async function loadRealBoxTypes() {
  const isCurrentLoadRealBoxTypes = loadRealBoxTypesSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (apiContext.value.customerId === undefined) {
    loadError.value = '会话上下文缺失：会话装配无 customerId（请重新登录），无法加载箱型列表'
    return
  }
  try {
    const dtos = await listOmsBoxTypes(getApiClient(), apiContext.value.customerId)
    if (!isCurrentLoadRealBoxTypes()) return
    boxTypes.value = dtos.map((dto) => boxTypeFromDto(dto, { customerCode: customerCode.value }))
    loadError.value = ''
  } catch (error) {
    if (!isCurrentLoadRealBoxTypes()) return
    const text = pageErrorText(error)
    loadError.value = `箱型列表加载失败：${text}`
  }
}

onMounted(() => {
  if (realMode) void loadRealBoxTypes()
})

const mine = computed(() => boxTypes.value.filter((b) => b.customerCode === customerCode.value))

function errorText(error: unknown): string {
  return pageErrorText(error)
}

// --- 新建 / 编辑 ---------------------------------------------------------------
const dialogVisible = ref(false)
const editingId = ref<string | null>(null)
const form = reactive<BoxTypeInput>({
  barcode: '',
  name: '',
  lengthCm: 0,
  widthCm: 0,
  heightCm: 0,
  weightKg: 0,
})

// 深挖二十六轮：新建/编辑箱型弹窗脏守卫（snapshot 排除 visible/editingId）
const {
  markClean: markBoxTypeClean,
  onClosed: onBoxTypeClosed,
  beforeClose: boxTypeBeforeClose,
  saving: boxTypeSaving,
  runSaving: runBoxTypeSaving,
  requestClose: requestCloseBoxType,
} = useDirtyFormDialog(() => (dialogVisible.value ? { ...form } : null), {
  leave: 'oms-box-types-dirty-leave-dialog',
  close: 'oms-box-types-dirty-close-dialog',
})

function openCreate() {
  editingId.value = null
  Object.assign(form, { barcode: '', name: '', lengthCm: 0, widthCm: 0, heightCm: 0, weightKg: 0 })
  dialogVisible.value = true
  markBoxTypeClean()
}

function openEdit(row: BoxTypeRecord) {
  editingId.value = row.id
  Object.assign(form, {
    barcode: row.barcode,
    name: row.name,
    lengthCm: row.lengthCm,
    widthCm: row.widthCm,
    heightCm: row.heightCm,
    weightKg: row.weightKg,
  })
  dialogVisible.value = true
  markBoxTypeClean()
}

// 深挖三十一轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function saveBoxType() {
  await runBoxTypeSaving(async () => {
    await saveBoxTypeInner()
  })
}
async function saveBoxTypeInner() {
  if (!form.barcode.trim()) return ElMessage.error('箱条码不能为空')
  if (!form.name.trim()) return ElMessage.error('箱型名称不能为空')
  const payload: BoxTypeInput = { ...form, barcode: form.barcode.trim(), name: form.name.trim() }
  if (realMode) {
    if (apiContext.value.customerId === undefined) {
      return ElMessage.error('会话上下文缺失：会话装配无 customerId（请重新登录），无法保存')
    }
    try {
      if (editingId.value === null) {
        const dto = await createOmsBoxType(
          getApiClient(),
          apiContext.value.customerId,
          account.value,
          payload,
        )
        boxTypes.value.unshift(boxTypeFromDto(dto, { customerCode: customerCode.value }))
        ElMessage.success('箱型已创建')
      } else {
        const dto = await updateOmsBoxType(
          getApiClient(),
          Number(editingId.value),
          apiContext.value.customerId,
          account.value,
          payload,
        )
        const idx = boxTypes.value.findIndex((b) => b.id === editingId.value)
        if (idx >= 0)
          boxTypes.value[idx] = boxTypeFromDto(dto, { customerCode: customerCode.value })
        ElMessage.success('箱型已保存')
      }
      markBoxTypeClean()
      dialogVisible.value = false
    } catch (error) {
      ElMessage.error(errorText(error))
    }
    return
  }
  if (editingId.value === null) {
    const result = createBoxTypeLocal(
      boxTypes.value,
      customerCode.value,
      payload,
      `bt-${Date.now()}`,
    )
    if (!result.ok || !result.value) return ElMessage.error(result.message)
    boxTypes.value.push(result.value)
    ElMessage.success('箱型已创建')
  } else {
    const result = updateBoxTypeLocal(boxTypes.value, editingId.value, customerCode.value, payload)
    if (!result.ok || !result.value) return ElMessage.error(result.message)
    const idx = boxTypes.value.findIndex((b) => b.id === editingId.value)
    if (idx >= 0) boxTypes.value[idx] = result.value
    ElMessage.success('箱型已保存')
  }
  markBoxTypeClean()
  dialogVisible.value = false
}

async function removeBoxType(row: BoxTypeRecord) {
  if (!realMode) {
    const probe = deleteBoxTypeLocal(boxTypes.value, row.id, customerCode.value)
    if (!probe.ok) return ElMessage.error(probe.message)
  }
  try {
    await confirmBox(`确认删除箱型 ${row.barcode}？`, '删除箱型', {
      testId: 'oms-box-types-delete-dialog',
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
      await deleteOmsBoxType(
        getApiClient(),
        Number(row.id),
        apiContext.value.customerId,
        account.value,
      )
    } catch (error) {
      return ElMessage.error(errorText(error))
    }
  }
  boxTypes.value = boxTypes.value.filter((b) => b.id !== row.id)
  ElMessage.success('箱型已删除')
}
</script>

<template>
  <div>
    <h2 class="page-title">箱型管理</h2>
    <div class="toolbar">
      <el-button type="primary" data-testid="oms-box-types-create" @click="openCreate"
        >新建箱型</el-button
      >
    </div>

    <el-alert
      v-if="loadError"
      type="error"
      :closable="false"
      :title="loadError"
      data-testid="oms-box-types-load-error"
      class="load-error"
    />

    <el-table :data="mine" border data-testid="oms-box-types-table">
      <el-table-column prop="barcode" label="箱条码" min-width="180" />
      <el-table-column prop="name" label="箱型名称" min-width="160" />
      <el-table-column label="尺寸（cm）" width="150">
        <template #default="{ row }"
          >{{ row.lengthCm }}×{{ row.widthCm }}×{{ row.heightCm }}</template
        >
      </el-table-column>
      <el-table-column label="重量（kg）" width="100">
        <template #default="{ row }">{{ row.weightKg }}</template>
      </el-table-column>
      <el-table-column label="引用状态" width="120">
        <template #default="{ row }">
          <el-tag v-if="row.referenced" type="warning">已被入库单引用</el-tag>
          <span v-else>-</span>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="140">
        <template #default="{ row }">
          <el-button
            link
            type="primary"
            :data-testid="`oms-box-types-row-edit-${row.barcode}`"
            @click="openEdit(row)"
            >编辑</el-button
          >
          <el-button
            link
            type="danger"
            :data-testid="`oms-box-types-row-delete-${row.barcode}`"
            @click="removeBoxType(row)"
            >删除</el-button
          >
        </template>
      </el-table-column>
    </el-table>
    <p class="note">
      箱条码在客户内唯一；箱型被入库单引用（按条码留痕）后不可删除，删除时后端原文拦截（TC-WP02-008）。
    </p>

    <el-dialog
      v-model="dialogVisible"
      :title="editingId === null ? '新建箱型' : '编辑箱型'"
      width="520px"
      data-testid="oms-box-types-dialog"
      :before-close="boxTypeBeforeClose"
      @closed="onBoxTypeClosed"
    >
      <el-form :model="form" label-width="90px">
        <el-form-item label="箱条码">
          <el-input v-model="form.barcode" data-testid="oms-box-types-barcode-input" />
        </el-form-item>
        <el-form-item label="箱型名称">
          <el-input v-model="form.name" data-testid="oms-box-types-name-input" />
        </el-form-item>
        <el-form-item label="长（cm）">
          <el-input-number
            v-model="form.lengthCm"
            :min="0"
            :precision="2"
            data-testid="oms-box-types-length-input"
          />
        </el-form-item>
        <el-form-item label="宽（cm）">
          <el-input-number
            v-model="form.widthCm"
            :min="0"
            :precision="2"
            data-testid="oms-box-types-width-input"
          />
        </el-form-item>
        <el-form-item label="高（cm）">
          <el-input-number
            v-model="form.heightCm"
            :min="0"
            :precision="2"
            data-testid="oms-box-types-height-input"
          />
        </el-form-item>
        <el-form-item label="重量（kg）">
          <el-input-number
            v-model="form.weightKg"
            :min="0"
            :precision="3"
            data-testid="oms-box-types-weight-input"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="oms-box-types-dialog-cancel"
          @click="requestCloseBoxType(() => (dialogVisible = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="oms-box-types-dialog-confirm"
          :loading="boxTypeSaving"
          :disabled="boxTypeSaving"
          @click="saveBoxType"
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
