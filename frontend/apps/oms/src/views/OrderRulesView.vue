<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  applyDueOmsPlatformOrderRules,
  batchDeleteOmsPlatformOrderRules,
  batchDeleteOrderRulesLocal,
  batchStatusOmsPlatformOrderRules,
  batchStatusOrderRulesLocal,
  createOmsPlatformOrderRule,
  createOrderRuleLocal,
  deleteOmsPlatformOrderRule,
  deleteOrderRuleLocal,
  emptyRuleConditions,
  getApiClient,
  isRealApiMode,
  linesToList,
  listOmsPlatformOrderRules,
  listOrderRulesLocal,
  listToLines,
  platformOrderRuleFromDto,
  reorderOmsPlatformOrderRules,
  reorderOrderRulesLocal,
  ruleConditionSummary,
  RULE_APPLY_SCOPE_LABELS,
  RULE_LABEL_TYPE_LABELS,
  updateOmsPlatformOrderRule,
  updateOrderRuleLocal,
  validateOrderRuleInput,
  type OrderRule,
  type OrderRuleInput,
  type PlatformOrderRulePayload,
  type RuleApplyScope,
  type RuleConditions,
  type RuleLabelType,
  createDirtyTracker,
  pageErrorText,
} from '@fleex/shared'
import { useDirtyDialogClose, useDirtyLeaveGuard, useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
import { confirmBox } from '../confirm'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadSeq = useRequestSeq()

/**
 * 平台订单规则真页（backend §116，契约 OMS v1.0.34，TC-WP10-012）：
 * OMS 两占位节点（/platform/rules、/system/order-rules）落同一真页。
 * 规则属客户级配置（OMP 不代配）；列表序即优先级、首命中即止；
 * 条件组全集（空=不限）+ 动作三件套（发货仓库/物流渠道三类面单/
 * 自动审核）+ 延时 0–24h。CRUD/重排（上移下移）/批量启停删除/
 * 延时到期应用；mock 本地引擎同语义。
 */
const realMode = isRealApiMode()
const account = computed(() => session.result?.profile.account ?? '')
const apiContext = computed(() => sessionContext())
/**
 * 客户上下文（深挖二十八轮）：删硬编码回落——real 上下文缺失即禁用
 * 全部动作并明示（loadError），不以演示客户 id 冒充真实归属发请求；
 * mock 会话装配自带 customerId，本地引擎同键。
 */
const customerId = computed(() => apiContext.value.customerId)
const contextMissing = computed(() => customerId.value === undefined)
function requireCustomerId(): number | null {
  if (customerId.value !== undefined) return customerId.value
  loadError.value = '会话上下文缺失：会话装配无 customerId（请重新登录），无法操作订单规则'
  return null
}
const warehouses = computed(() => session.result?.warehouses ?? [])

const rules = ref<OrderRule[]>([])
const loadError = ref('')
const selected = ref<OrderRule[]>([])

function errorText(error: unknown): string {
  return pageErrorText(error)
}

async function load() {
  const isCurrentLoad = loadSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (realMode) {
    if (apiContext.value.customerId === undefined) {
      loadError.value = '会话上下文缺失：会话装配无 customerId（请重新登录），无法加载订单规则'
      return
    }
    try {
      const dtos = await listOmsPlatformOrderRules(
        getApiClient(),
        account.value,
        apiContext.value.customerId,
      )
      rules.value = dtos.map(platformOrderRuleFromDto)
      loadError.value = ''
    } catch (error) {
      if (!isCurrentLoad()) return
      loadError.value = `订单规则加载失败：${errorText(error)}`
    }
    return
  }
  if (!isCurrentLoad()) return
  const cid = requireCustomerId()
  rules.value = cid === null ? [] : listOrderRulesLocal(cid)
}

onMounted(() => void load())

function warehouseName(id: number): string {
  const w = warehouses.value.find((x) => x.id === id)
  return w ? `${w.code} ${w.name}` : `#${id}`
}

function onSelection(rows: OrderRule[]) {
  selected.value = rows
}

async function refreshFrom(dtos: Parameters<typeof platformOrderRuleFromDto>[0][]) {
  rules.value = dtos.map(platformOrderRuleFromDto)
}

// --- 重排 ----------------------------------------------------------------------
async function move(index: number, delta: number) {
  const cid = requireCustomerId()
  if (cid === null) return
  const next = [...rules.value]
  const target = index + delta
  if (target < 0 || target >= next.length) return
  ;[next[index], next[target]] = [next[target], next[index]]
  const ids = next.map((r) => r.id)
  try {
    if (realMode) {
      await refreshFrom(
        await reorderOmsPlatformOrderRules(getApiClient(), account.value, {
          customerId: cid,
          ruleIds: ids,
        }),
      )
    } else {
      rules.value = reorderOrderRulesLocal(cid, ids)
    }
  } catch (error) {
    ElMessage.error(errorText(error))
  }
}

// --- 批量启停/删除 + 到期应用 ----------------------------------------------------
async function batchStatus(enabled: boolean) {
  const cid = requireCustomerId()
  if (cid === null) return
  const ids = selected.value.map((r) => r.id)
  if (!ids.length) return
  try {
    if (realMode) {
      await refreshFrom(
        await batchStatusOmsPlatformOrderRules(getApiClient(), account.value, {
          customerId: cid,
          ruleIds: ids,
          enabled,
        }),
      )
    } else {
      rules.value = batchStatusOrderRulesLocal(cid, ids, enabled)
    }
    ElMessage.success(enabled ? '已批量启用' : '已批量禁用')
  } catch (error) {
    ElMessage.error(errorText(error))
  }
}

async function batchDelete() {
  const cid = requireCustomerId()
  if (cid === null) return
  const ids = selected.value.map((r) => r.id)
  if (!ids.length) return
  try {
    await confirmBox(`确认删除选中的 ${ids.length} 条规则？`, '删除规则', {
      testId: 'oms-order-rules-batch-delete-confirm-box',
      type: 'warning',
    })
  } catch {
    return
  }
  try {
    if (realMode) {
      await batchDeleteOmsPlatformOrderRules(getApiClient(), account.value, {
        customerId: cid,
        ruleIds: ids,
      })
      await load()
    } else {
      batchDeleteOrderRulesLocal(cid, ids)
      rules.value = listOrderRulesLocal(cid)
    }
    selected.value = []
    ElMessage.success('规则已删除')
  } catch (error) {
    ElMessage.error(errorText(error))
  }
}

async function applyDue() {
  const cid = requireCustomerId()
  if (cid === null) return
  try {
    if (realMode) {
      const r = await applyDueOmsPlatformOrderRules(getApiClient(), account.value, cid)
      ElMessage.success(
        `到期应用完成：应用 ${r.applied} 单，自动审核尝试 ${r.autoAuditAttempted} 单，跳过 ${r.skipped} 单`,
      )
    } else {
      ElMessage.success(
        '到期应用完成：应用 0 单，自动审核尝试 0 单，跳过 0 单（mock 无待应用池单）',
      )
    }
  } catch (error) {
    ElMessage.error(errorText(error))
  }
}

async function removeRow(row: OrderRule) {
  const cid = requireCustomerId()
  if (cid === null) return
  try {
    await confirmBox(`确认删除规则「${row.name}」？`, '删除规则', {
      testId: 'oms-order-rules-delete-confirm-box',
      type: 'warning',
    })
  } catch {
    return
  }
  try {
    if (realMode) {
      await deleteOmsPlatformOrderRule(getApiClient(), account.value, cid, row.id)
      await load()
    } else {
      deleteOrderRuleLocal(cid, row.id)
      rules.value = listOrderRulesLocal(cid)
    }
    ElMessage.success('规则已删除')
  } catch (error) {
    ElMessage.error(errorText(error))
  }
}

// --- 新建/编辑 ------------------------------------------------------------------
const dialog = ref(false)
const editingId = ref<number | null>(null)
const dialogError = ref('')

const LIST_FIELDS: Array<{ key: keyof RuleConditions; label: string; hint: string }> = [
  { key: 'platformCodes', label: '订单平台', hint: '每行一个平台代码，如 SHOPIFY' },
  { key: 'siteCodes', label: '订单站点', hint: '每行一个站点代码' },
  { key: 'storeCodes', label: '订单店铺', hint: '每行一个店铺代码' },
  { key: 'recipientCountries', label: '收货国家', hint: '每行一个国家代码，如 US' },
  { key: 'recipientStates', label: '省州（开头匹配）', hint: '每行一条，≤200 行' },
  { key: 'recipientCities', label: '城市（开头匹配）', hint: '每行一条，≤200 行' },
  { key: 'recipientZips', label: '邮编（开头匹配）', hint: '每行一条，≤2000 行' },
  { key: 'skus', label: '订单产品 SKU', hint: '每行一个 SKU，任一命中' },
  { key: 'trackingNoPrefixes', label: '跟踪号开头', hint: '每行一条，≤100 行' },
  { key: 'trackingNoContains', label: '跟踪号包含', hint: '每行一条，≤100 行' },
  { key: 'orderTags', label: '订单标签', hint: '每行一个标签，任一命中' },
  { key: 'platformCarrierCodes', label: '平台承运商', hint: '每行一个承运商代码' },
  { key: 'tiktokWarehouseCodes', label: 'TikTok 仓库代码', hint: '每行一条，≤200 行' },
  { key: 'temuWarehouseNames', label: 'Temu 仓库名称', hint: '每行一条，≤200 行' },
  { key: 'sheinWarehouseNames', label: 'Shein 仓库名称', hint: '每行一条，≤200 行' },
]

const form = reactive({
  name: '',
  enabled: true,
  delayHours: 0,
  applyScope: 'CONDITIONS' as RuleApplyScope,
  warehouseId: undefined as number | undefined,
  channelCode: '',
  labelType: 'WAREHOUSE_LABEL' as RuleLabelType,
  autoAudit: false,
  weightGtKg: undefined as number | undefined,
  weightLtKg: undefined as number | undefined,
  lists: Object.fromEntries(LIST_FIELDS.map((f) => [f.key, ''])) as Record<string, string>,
})

const dirtyTracker = createDirtyTracker(form)
const isRuleDialogDirty = () => dirtyTracker.isDirty(form)
useDirtyLeaveGuard(() => dialog.value && isRuleDialogDirty(), 'oms-order-rules-dirty-leave-dialog')
// 深挖二十四轮：关闭路（X/ESC/遮罩/取消）与离开守卫共用裸判定
const {
  beforeClose: ruleBeforeClose,
  saving: ruleSaving,
  runSaving: runRuleSaving,
  requestClose: requestCloseRule,
} = useDirtyDialogClose(isRuleDialogDirty, 'oms-order-rules-dirty-close-dialog')

function openCreate() {
  if (requireCustomerId() === null) return
  editingId.value = null
  dialogError.value = ''
  Object.assign(form, {
    name: '',
    enabled: true,
    delayHours: 0,
    applyScope: 'CONDITIONS',
    warehouseId: warehouses.value[0]?.id,
    channelCode: '',
    labelType: 'WAREHOUSE_LABEL',
    autoAudit: false,
    weightGtKg: undefined,
    weightLtKg: undefined,
    lists: Object.fromEntries(LIST_FIELDS.map((f) => [f.key, ''])),
  })
  dialog.value = true
  dirtyTracker.markClean(form)
}

function openEdit(row: OrderRule) {
  if (requireCustomerId() === null) return
  editingId.value = row.id
  dialogError.value = ''
  Object.assign(form, {
    name: row.name,
    enabled: row.enabled,
    delayHours: row.delayHours,
    applyScope: row.applyScope,
    warehouseId: row.warehouseId,
    channelCode: row.channelCode,
    labelType: row.labelType,
    autoAudit: row.autoAudit,
    weightGtKg: row.conditions.weightGtKg ?? undefined,
    weightLtKg: row.conditions.weightLtKg ?? undefined,
    lists: Object.fromEntries(
      LIST_FIELDS.map((f) => [f.key, listToLines(row.conditions[f.key] as string[])]),
    ),
  })
  dialog.value = true
  dirtyTracker.markClean(form)
}

function buildInput(): OrderRuleInput {
  const conditions = emptyRuleConditions()
  for (const f of LIST_FIELDS) {
    ;(conditions[f.key] as string[]) = linesToList(form.lists[f.key] ?? '')
  }
  conditions.weightGtKg = form.weightGtKg ?? null
  conditions.weightLtKg = form.weightLtKg ?? null
  return {
    name: form.name.trim(),
    enabled: form.enabled,
    delayHours: form.delayHours,
    applyScope: form.applyScope,
    conditions,
    warehouseId: form.warehouseId ?? 0,
    channelCode: form.channelCode.trim(),
    labelType: form.labelType,
    autoAudit: form.autoAudit,
  }
}

// 深挖三十一轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function save() {
  await runRuleSaving(async () => {
    await saveInner()
  })
}
async function saveInner() {
  const cid = requireCustomerId()
  if (cid === null) {
    dialogError.value = loadError.value
    return
  }
  const input = buildInput()
  const error = validateOrderRuleInput(input)
  if (error) {
    dialogError.value = error
    return
  }
  dialogError.value = ''
  try {
    if (realMode) {
      const payload: PlatformOrderRulePayload = {
        customerId: cid,
        name: input.name,
        enabled: input.enabled,
        delayHours: input.delayHours,
        applyScope: input.applyScope,
        conditions: input.conditions,
        deliveryMode: 'DROP_SHIPPING',
        warehouseId: input.warehouseId,
        channelCode: input.channelCode,
        labelType: input.labelType,
        autoAudit: input.autoAudit,
      }
      if (editingId.value === null) {
        await createOmsPlatformOrderRule(getApiClient(), account.value, payload)
      } else {
        await updateOmsPlatformOrderRule(getApiClient(), account.value, editingId.value, payload)
      }
      await load()
    } else if (editingId.value === null) {
      createOrderRuleLocal(cid, input)
      rules.value = listOrderRulesLocal(cid)
    } else {
      updateOrderRuleLocal(cid, editingId.value, input)
      rules.value = listOrderRulesLocal(cid)
    }
    ElMessage.success(editingId.value === null ? '规则已创建' : '规则已保存')
    dialog.value = false
  } catch (err) {
    dialogError.value = errorText(err)
  }
}
</script>

<template>
  <div>
    <h2 class="page-title">平台订单规则</h2>
    <div class="toolbar">
      <el-button
        type="primary"
        data-testid="oms-order-rules-create"
        :disabled="contextMissing"
        @click="openCreate"
        >新建规则</el-button
      >
      <el-button
        data-testid="oms-order-rules-batch-enable"
        :disabled="contextMissing || !selected.length"
        @click="batchStatus(true)"
        >批量启用</el-button
      >
      <el-button
        data-testid="oms-order-rules-batch-disable"
        :disabled="contextMissing || !selected.length"
        @click="batchStatus(false)"
        >批量禁用</el-button
      >
      <el-button
        type="danger"
        data-testid="oms-order-rules-batch-delete"
        :disabled="contextMissing || !selected.length"
        @click="batchDelete"
        >删除规则</el-button
      >
      <el-button
        data-testid="oms-order-rules-apply-due"
        :disabled="contextMissing"
        @click="applyDue"
        >延时到期应用</el-button
      >
      <span class="selected-count" data-testid="oms-order-rules-selected-count"
        >已勾选 {{ selected.length }} 条</span
      >
    </div>

    <el-alert
      v-if="loadError"
      type="error"
      :closable="false"
      :title="loadError"
      data-testid="oms-order-rules-load-error"
      class="load-error"
    />

    <el-table
      :data="rules"
      border
      data-testid="oms-order-rules-table"
      @selection-change="onSelection"
    >
      <el-table-column type="selection" width="48" />
      <el-table-column label="优先级" width="110">
        <template #default="{ row, $index }">
          <span>{{ row.priority }}</span>
          <el-button
            link
            type="primary"
            :disabled="contextMissing || $index === 0"
            :data-testid="`oms-order-rules-row-up-${row.id}`"
            @click="move($index, -1)"
            >上移</el-button
          >
          <el-button
            link
            type="primary"
            :disabled="contextMissing || $index === rules.length - 1"
            :data-testid="`oms-order-rules-row-down-${row.id}`"
            @click="move($index, 1)"
            >下移</el-button
          >
        </template>
      </el-table-column>
      <el-table-column prop="name" label="规则名称" min-width="150" />
      <el-table-column label="状态" width="90">
        <template #default="{ row }">
          <el-tag :type="row.enabled ? 'success' : 'info'">{{
            row.enabled ? '启用' : '禁用'
          }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="适用范围" width="110">
        <template #default="{ row }">{{
          RULE_APPLY_SCOPE_LABELS[row.applyScope as RuleApplyScope]
        }}</template>
      </el-table-column>
      <el-table-column label="条件摘要" min-width="220">
        <template #default="{ row }">{{ ruleConditionSummary(row) }}</template>
      </el-table-column>
      <el-table-column label="发货仓库" min-width="150">
        <template #default="{ row }">{{ warehouseName(row.warehouseId) }}</template>
      </el-table-column>
      <el-table-column prop="channelCode" label="物流渠道" min-width="120" />
      <el-table-column label="面单" width="110">
        <template #default="{ row }">{{
          RULE_LABEL_TYPE_LABELS[row.labelType as RuleLabelType]
        }}</template>
      </el-table-column>
      <el-table-column label="延时" width="80">
        <template #default="{ row }">{{
          row.delayHours ? `${row.delayHours} 小时` : '即时'
        }}</template>
      </el-table-column>
      <el-table-column label="自动审核" width="90">
        <template #default="{ row }">{{ row.autoAudit ? '是' : '否' }}</template>
      </el-table-column>
      <el-table-column label="操作" width="120">
        <template #default="{ row }">
          <el-button
            link
            type="primary"
            :disabled="contextMissing"
            :data-testid="`oms-order-rules-row-edit-${row.id}`"
            @click="openEdit(row)"
            >编辑</el-button
          >
          <el-button
            link
            type="danger"
            :disabled="contextMissing"
            :data-testid="`oms-order-rules-row-delete-${row.id}`"
            @click="removeRow(row)"
            >删除</el-button
          >
        </template>
      </el-table-column>
    </el-table>
    <p class="note">
      列表序即优先级、首命中即止；未命中停待处理等人工。规则变更只影响新摄入订单；延时规则到期后由「延时到期应用」或调度运行动作，自动审核校验不绕过（规格
      §11.1.5）。
    </p>

    <el-dialog
      v-model="dialog"
      :title="editingId === null ? '新建规则' : '编辑规则'"
      width="720px"
      data-testid="oms-order-rules-dialog"
      :before-close="ruleBeforeClose"
    >
      <el-alert
        v-if="dialogError"
        type="error"
        :closable="false"
        :title="dialogError"
        data-testid="oms-order-rules-dialog-error"
        class="load-error"
      />
      <el-form label-width="140px">
        <el-form-item label="规则名称">
          <el-input v-model="form.name" data-testid="oms-order-rules-name-input" />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="form.enabled" data-testid="oms-order-rules-enabled-switch" />
        </el-form-item>
        <el-form-item label="适用范围">
          <el-select v-model="form.applyScope" data-testid="oms-order-rules-scope-select">
            <el-option label="按条件命中" value="CONDITIONS" />
            <el-option label="全部订单" value="ALL" />
          </el-select>
        </el-form-item>
        <el-form-item label="延时生效（小时）">
          <el-input-number
            v-model="form.delayHours"
            :min="0"
            :max="24"
            data-testid="oms-order-rules-delay-input"
          />
          <span class="field-note">0 = 摄入即运行，最大 24 小时</span>
        </el-form-item>
        <template v-if="form.applyScope === 'CONDITIONS'">
          <el-form-item v-for="f in LIST_FIELDS" :key="f.key" :label="f.label">
            <el-input
              v-model="form.lists[f.key]"
              type="textarea"
              :rows="2"
              :placeholder="`${f.hint}；留空 = 不限`"
              :data-testid="`oms-order-rules-cond-${f.key}`"
            />
          </el-form-item>
          <el-form-item label="估算重量大于（kg）">
            <el-input-number
              v-model="form.weightGtKg"
              :min="0"
              data-testid="oms-order-rules-weight-gt-input"
            />
          </el-form-item>
          <el-form-item label="估算重量小于（kg）">
            <el-input-number
              v-model="form.weightLtKg"
              :min="0"
              data-testid="oms-order-rules-weight-lt-input"
            />
          </el-form-item>
        </template>
        <el-form-item label="发货方式">
          <span>一件代发</span>
        </el-form-item>
        <el-form-item label="发货仓库">
          <el-select
            v-model="form.warehouseId"
            placeholder="选择发货仓库"
            data-testid="oms-order-rules-warehouse-select"
            style="width: 100%"
          >
            <el-option
              v-for="w in warehouses"
              :key="w.id"
              :label="`${w.code} ${w.name}`"
              :value="w.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="物流渠道">
          <el-input
            v-model="form.channelCode"
            placeholder="物流渠道编码"
            data-testid="oms-order-rules-channel-input"
          />
        </el-form-item>
        <el-form-item label="面单类型">
          <el-select v-model="form.labelType" data-testid="oms-order-rules-label-select">
            <el-option label="平台面单" value="PLATFORM_LABEL" />
            <el-option label="仓库面单" value="WAREHOUSE_LABEL" />
            <el-option label="自上传面单" value="UPLOADED_LABEL" />
          </el-select>
        </el-form-item>
        <el-form-item label="自动审核">
          <el-switch v-model="form.autoAudit" data-testid="oms-order-rules-auto-audit-switch" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="oms-order-rules-dialog-cancel"
          @click="requestCloseRule(() => (dialog = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="oms-order-rules-dialog-confirm"
          :disabled="contextMissing || ruleSaving"
          :loading="ruleSaving"
          @click="save"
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
  align-items: center;
  margin-bottom: 12px;
}
.selected-count {
  color: var(--fs-text-secondary);
  font-size: 13px;
}
.load-error {
  margin-bottom: 12px;
}
.field-note {
  color: var(--fs-text-secondary);
  font-size: 12px;
  margin-left: 8px;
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
