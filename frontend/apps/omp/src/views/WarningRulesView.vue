<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { confirmBox } from '../confirm'
import {
  createWarningRule,
  createWarningRuleLocal,
  deleteWarningRule,
  deleteWarningRuleLocal,
  formatDateTimeInTimeZone,
  formatWarningConditions,
  getApiClient,
  isRealApiMode,
  listWarningRules,
  MOCK_WARNING_RULES,
  pageEntryVisible,
  MOCK_WARNING_WEBHOOK_TARGET,
  setWarningRuleEnabled,
  setWarningRuleEnabledLocal,
  testPushWarningRule,
  testPushWarningRuleLocal,
  updateWarningRule,
  updateWarningRuleLocal,
  WARNING_CONDITIONS,
  WARNING_CONDITION_GROUPS,
  WARNING_REMIND_TYPE_LABELS,
  type WarningConditionSpecDto,
  type WarningRemindType,
  type WarningRuleViewDto,
  type WarningTestPushResultDto,
  pageErrorText,
} from '@fleex/shared'
import { useDirtyFormDialog, useRequestSeq } from '@fleex/ui-shell'
import { session } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRulesSeq = useRequestSeq()

/**
 * 预警设置（P0009 入规格 §10.3、契约 OMP v1.0.16；前端预警包 2026-12-08）：
 * 规则列表（名称 / 提醒方式 / 条件摘要 / 启用 / 最近推送时间）+ 新建/编辑
 * 弹窗。提醒方式二选（系统提示 / 企业微信群机器人 webhook）；webhook 地址
 * 为密钥规格（D0011）——后端只回掩码 + 长度、明文永不回显，编辑时地址框
 * 留空 = 不改（后端三态语义，界面明示），切回系统提示保存后地址自动清空。
 * 条件全集 24 项按入库 / 出库超时 / 异常三组勾选，阈值型带小时数、事件型
 * 无阈值；校验与后端 WarningRuleService 同源（mock 走本地同源函数、real
 * 走 ApiError 原文），错误一律 `[code] message` 原样呈现、不吞不改写。
 * 测试推送结果原文呈现：成功明示，失败回后端原文（含 errcode/errmsg）。
 * mock 模式页面本地状态自洽（与既有页面同口径，种子见 shared warnings.ts）。
 */
const realMode = isRealApiMode()
const router = useRouter()

/**
 * 预警消息队列入口可见性（页内入口键 omp.system.warning-messages，后端 §58 起
 * 随 /auth/menus 逐键下发、mock 模式本地同语义装配）：队列页不是菜单节点，其
 * 入口显隐以装配判定为准（装配缺条目时回落可见，见 shared pageEntryVisible）。
 */
const warningMessagesVisible = computed(() =>
  pageEntryVisible(session.result?.pageEntries, 'omp.system.warning-messages'),
)

const warehouseTz =
  session.result?.warehouses.find((w) => w.code === session.currentWarehouseCode)?.timeZone || 'UTC'
const fmtTime = (iso: string | null) => (iso ? formatDateTimeInTimeZone(iso, warehouseTz) : '—')

const rules = ref<WarningRuleViewDto[]>(
  realMode
    ? []
    : MOCK_WARNING_RULES.map((r) => ({ ...r, conditions: r.conditions.map((c) => ({ ...c })) })),
)
/** mock 本地保管的明文地址侧表（仅内存、永不呈现；real 模式恒空） */
const mockTargets = new Map<number, string | null>([[2, MOCK_WARNING_WEBHOOK_TARGET]])
let mockNextRuleId = 5
let mockNextMessageId = 9001

const pageError = ref('')
const testResult = ref<{ ok: boolean; text: string } | null>(null)

function errorText(error: unknown): string {
  return pageErrorText(error)
}

async function loadRules() {
  const isCurrentLoadRules = loadRulesSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (!realMode) return
  try {
    rules.value = await listWarningRules(getApiClient())
    if (!isCurrentLoadRules()) return
  } catch (error) {
    if (!isCurrentLoadRules()) return
    pageError.value = errorText(error)
  }
}

onMounted(loadRules)

// ---------------------------------------------------------------------------
// 新建 / 编辑弹窗
// ---------------------------------------------------------------------------

const dialogVisible = ref(false)
const dialogError = ref('')
const editingId = ref<number | null>(null)
const editingRow = ref<WarningRuleViewDto | null>(null)

const form = reactive<{
  name: string
  remindType: WarningRemindType
  targetInput: string
  conditions: Record<string, { checked: boolean; hours: number | null }>
}>({
  name: '',
  remindType: 'SYSTEM_NOTICE',
  targetInput: '',
  conditions: {},
})

function resetConditions(prefill: WarningConditionSpecDto[] = []) {
  const byCode = new Map(prefill.map((c) => [c.code, c.thresholdHours] as const))
  form.conditions = Object.fromEntries(
    WARNING_CONDITIONS.map((meta) => [
      meta.code,
      {
        checked: byCode.has(meta.code),
        hours: byCode.get(meta.code) ?? null,
      },
    ]),
  )
}
resetConditions()
// 深挖二十六轮：预警规则弹窗脏守卫（排除 visible/error；saving 时不关）
const {
  markClean: markRuleClean,
  onClosed: onRuleClosed,
  beforeClose: ruleBeforeClose,
  saving: ruleSaving,
  runSaving: runRuleSaving,
  requestClose: requestCloseRule,
} = useDirtyFormDialog(
  () =>
    dialogVisible.value
      ? {
          name: form.name,
          remindType: form.remindType,
          targetInput: form.targetInput,
          conditions: Object.fromEntries(
            Object.entries(form.conditions).map(([code, c]) => [code, { ...c }]),
          ),
        }
      : null,
  {
    leave: 'omp-warning-rules-dirty-leave-dialog',
    close: 'omp-warning-rules-dirty-close-dialog',
  },
  { busy: () => saving.value },
)

function openCreate() {
  editingId.value = null
  editingRow.value = null
  form.name = ''
  form.remindType = 'SYSTEM_NOTICE'
  form.targetInput = ''
  dialogError.value = ''
  resetConditions()
  dialogVisible.value = true
  markRuleClean()
}

function openEdit(row: WarningRuleViewDto) {
  editingId.value = row.id
  editingRow.value = row
  form.name = row.name
  form.remindType = row.remindType
  // 地址明文后端永不回显：输入框恒空，留空提交 = 不改（后端三态语义）
  form.targetInput = ''
  dialogError.value = ''
  resetConditions(row.conditions)
  dialogVisible.value = true
  markRuleClean()
}

function buildConditions(): WarningConditionSpecDto[] {
  return WARNING_CONDITIONS.filter((meta) => form.conditions[meta.code]?.checked).map((meta) => ({
    code: meta.code,
    thresholdHours: meta.thresholdRequired ? (form.conditions[meta.code]?.hours ?? null) : null,
  }))
}

const saving = ref(false)
// 深挖三十二轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function saveRule(...args: Parameters<typeof saveRuleInner>) {
  await runRuleSaving(async () => {
    await saveRuleInner(...args)
  })
}
async function saveRuleInner() {
  if (saving.value) return
  saving.value = true
  dialogError.value = ''
  const conditions = buildConditions()
  const isEdit = editingId.value != null
  // remindTarget 三态：系统提示渠道不下发地址；编辑且地址框留空 → 省略（不改）
  const omitTarget =
    form.remindType === 'SYSTEM_NOTICE' || (isEdit && form.targetInput.trim() === '')
  const payload = {
    name: form.name,
    remindType: form.remindType,
    ...(omitTarget ? {} : { remindTarget: form.targetInput }),
    conditions,
  }
  try {
    if (realMode) {
      const client = getApiClient()
      if (isEdit) {
        await updateWarningRule(client, editingId.value as number, payload)
      } else {
        await createWarningRule(client, payload)
      }
      await loadRules()
      ElMessage.success(isEdit ? '预警规则已保存' : '预警规则已新建')
    } else {
      const nowIso = new Date().toISOString()
      if (isEdit) {
        const id = editingId.value as number
        const result = updateWarningRuleLocal(
          rules.value,
          id,
          payload,
          mockTargets.get(id) ?? null,
          {
            nowIso,
          },
        )
        if (!result.ok || !result.value) {
          dialogError.value = `${pageErrorText(result)}`
          return
        }
        rules.value = rules.value.map((r) => (r.id === id ? result.value!.rule : r))
        mockTargets.set(id, result.value.targetPlain)
        ElMessage.success(result.message)
      } else {
        const result = createWarningRuleLocal(rules.value, payload, {
          nextId: mockNextRuleId,
          nowIso,
        })
        if (!result.ok || !result.value) {
          dialogError.value = `${pageErrorText(result)}`
          return
        }
        mockNextRuleId += 1
        rules.value = [...rules.value, result.value.rule]
        mockTargets.set(result.value.rule.id, result.value.targetPlain)
        ElMessage.success(result.message)
      }
    }
    markRuleClean()
    dialogVisible.value = false
  } catch (error) {
    dialogError.value = errorText(error)
  } finally {
    saving.value = false
  }
}

// ---------------------------------------------------------------------------
// 启停 / 删除 / 测试推送
// ---------------------------------------------------------------------------

async function toggleEnabled(row: WarningRuleViewDto, value: boolean | string | number) {
  const enabled = value === true
  pageError.value = ''
  try {
    if (realMode) {
      const updated = await setWarningRuleEnabled(getApiClient(), row.id, enabled)
      rules.value = rules.value.map((r) => (r.id === row.id ? updated : r))
    } else {
      const result = setWarningRuleEnabledLocal(rules.value, row.id, enabled, {
        nowIso: new Date().toISOString(),
      })
      if (!result.ok || !result.value) {
        pageError.value = `${pageErrorText(result)}`
        return
      }
      rules.value = rules.value.map((r) => (r.id === row.id ? result.value! : r))
    }
  } catch (error) {
    pageError.value = errorText(error)
  }
}

async function removeRule(row: WarningRuleViewDto) {
  try {
    await confirmBox(
      `删除预警规则「${row.name}」？已产生的预警消息为历史记录保留，不随删除。`,
      '删除预警规则',
      { testId: 'omp-warning-rules-delete-dialog', type: 'warning' },
    )
  } catch {
    return
  }
  pageError.value = ''
  try {
    if (realMode) {
      await deleteWarningRule(getApiClient(), row.id)
      await loadRules()
    } else {
      const result = deleteWarningRuleLocal(rules.value, row.id)
      if (!result.ok) {
        pageError.value = `${pageErrorText(result)}`
        return
      }
      rules.value = rules.value.filter((r) => r.id !== row.id)
      mockTargets.delete(row.id)
    }
    ElMessage.success('预警规则已删除')
  } catch (error) {
    pageError.value = errorText(error)
  }
}

async function runTestPush(row: WarningRuleViewDto) {
  testResult.value = null
  try {
    let outcome: WarningTestPushResultDto
    if (realMode) {
      outcome = await testPushWarningRule(getApiClient(), row.id)
    } else {
      const result = testPushWarningRuleLocal(row, mockTargets.get(row.id) ?? null, {
        nextMessageId: mockNextMessageId,
        nowIso: new Date().toISOString(),
      })
      if (!result.ok || !result.value) {
        testResult.value = { ok: false, text: `${pageErrorText(result)}` }
        return
      }
      mockNextMessageId += 1
      outcome = result.value.outcome
    }
    // 结果原文呈现：成功明示（含系统提示渠道的入队消息号）；失败回后端原文
    const suffix =
      outcome.errcode != null
        ? `（errcode=${outcome.errcode}）`
        : outcome.warningMessageId != null
          ? `（消息 #${outcome.warningMessageId}）`
          : ''
    testResult.value = {
      ok: outcome.success,
      text: `规则「${row.name}」测试推送：${outcome.message}${suffix}`,
    }
  } catch (error) {
    testResult.value = { ok: false, text: `规则「${row.name}」测试推送：${errorText(error)}` }
  }
}

function targetCellText(row: WarningRuleViewDto): string {
  if (row.remindType === 'SYSTEM_NOTICE') return '系统内提示'
  return row.remindTargetPresent
    ? `${row.remindTargetMasked}（长度 ${row.remindTargetLength}）`
    : '未设置'
}
</script>

<template>
  <section class="warning-rules">
    <header class="page-head">
      <div>
        <h2>预警设置</h2>
        <p class="hint">
          预警规则与推送渠道（规格
          §10.3）：规则命中后按提醒方式落系统提示队列或推送企业微信群机器人；webhook
          地址为密钥，保存后仅以掩码回显。
        </p>
      </div>
      <div class="head-actions">
        <el-button
          v-if="warningMessagesVisible"
          data-testid="omp-warning-rules-queue-link"
          @click="router.push('/system/warning-messages')"
        >
          预警消息队列
        </el-button>
        <el-button type="primary" data-testid="omp-warning-rules-create" @click="openCreate">
          新建规则
        </el-button>
      </div>
    </header>

    <el-alert
      v-if="pageError"
      :title="pageError"
      type="error"
      show-icon
      data-testid="omp-warning-rules-error"
    />
    <el-alert
      v-if="testResult"
      :title="testResult.text"
      :type="testResult.ok ? 'success' : 'error'"
      show-icon
      data-testid="omp-warning-rules-test-result"
    />

    <el-table :data="rules" border data-testid="omp-warning-rules-table" empty-text="暂无符合条件的数据">
      <el-table-column prop="name" label="规则名称" min-width="160" / empty-text="暂无符合条件的数据">
      <el-table-column label="提醒方式" width="190" empty-text="暂无符合条件的数据">
        <template #default="{ row }">{{
          WARNING_REMIND_TYPE_LABELS[row.remindType as WarningRemindType]
        }}</template>
      </el-table-column>
      <el-table-column label="推送对象" min-width="170" empty-text="暂无符合条件的数据">
        <template #default="{ row }">{{ targetCellText(row) }}</template>
      </el-table-column>
      <el-table-column label="条件摘要" min-width="260" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          <span class="conditions-summary">{{ formatWarningConditions(row.conditions) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="启用" width="90" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          <el-switch
            :model-value="row.enabled"
            :data-testid="`omp-warning-rules-row-enabled-${row.id}`"
            @change="(value: boolean | string | number) => toggleEnabled(row, value)"
          />
        </template>
      </el-table-column>
      <el-table-column label="最近推送时间" width="180" empty-text="暂无符合条件的数据">
        <template #default="{ row }">{{ fmtTime(row.lastPushAt) }}</template>
      </el-table-column>
      <el-table-column label="操作" width="230" fixed="right" empty-text="暂无符合条件的数据">
        <template #default="{ row }">
          <el-button
            size="small"
            :data-testid="`omp-warning-rules-row-edit-${row.id}`"
            @click="openEdit(row)"
          >
            编辑
          </el-button>
          <el-button
            size="small"
            :data-testid="`omp-warning-rules-row-test-${row.id}`"
            @click="runTestPush(row)"
          >
            测试推送
          </el-button>
          <el-button
            size="small"
            type="danger"
            plain
            :data-testid="`omp-warning-rules-row-delete-${row.id}`"
            @click="removeRule(row)"
          >
            删除
          </el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog
      v-model="dialogVisible"
      :title="editingId == null ? '新建预警规则' : '编辑预警规则'"
      width="720px"
      data-testid="omp-warning-rules-dialog"
      :before-close="ruleBeforeClose"
      @closed="onRuleClosed"
    >
      <el-alert
        v-if="dialogError"
        :title="dialogError"
        type="error"
        show-icon
        data-testid="omp-warning-rules-dialog-error"
      />
      <el-form label-width="110px">
        <el-form-item label="规则名称" required>
          <el-input
            v-model="form.name"
            placeholder="如：出库超时群推送"
            data-testid="omp-warning-rules-name-input"
          />
        </el-form-item>
        <el-form-item label="提醒方式" required>
          <el-radio-group v-model="form.remindType" data-testid="omp-warning-rules-remind-type">
            <el-radio value="SYSTEM_NOTICE">系统提示</el-radio>
            <el-radio value="WECOM_WEBHOOK">外部群聊推送（企业微信）</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="form.remindType === 'WECOM_WEBHOOK'" label="webhook 地址">
          <el-input
            v-model="form.targetInput"
            placeholder="https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=…"
            data-testid="omp-warning-rules-target-input"
          />
          <p v-if="editingRow" class="field-note" data-testid="omp-warning-rules-target-state">
            当前状态：{{
              editingRow.remindTargetPresent
                ? `已设置 ${editingRow.remindTargetMasked}（长度 ${editingRow.remindTargetLength}），明文不回显`
                : '未设置'
            }}；地址框留空 =
            不修改现有地址，填入新地址即换新；如需清空地址，将提醒方式改回「系统提示」保存（地址随之自动清空）。
          </p>
          <p v-else class="field-note">
            企业微信群机器人 webhook 地址（https
            开头）；地址即凭证，保存后仅以掩码回显、明文不再显示。
          </p>
        </el-form-item>
        <el-form-item label="推送条件" required>
          <div class="condition-groups">
            <div v-for="group in WARNING_CONDITION_GROUPS" :key="group.key" class="condition-group">
              <h4>{{ group.title }}</h4>
              <div
                v-for="meta in WARNING_CONDITIONS.filter((c) => c.group === group.key)"
                :key="meta.code"
                class="condition-row"
              >
                <el-checkbox
                  v-model="form.conditions[meta.code]!.checked"
                  :data-testid="`omp-warning-rules-cond-${meta.code}`"
                >
                  {{ meta.label }}
                </el-checkbox>
                <span v-if="meta.thresholdRequired" class="hours">
                  超过
                  <el-input-number
                    v-model="form.conditions[meta.code]!.hours"
                    :min="0"
                    :step="1"
                    size="small"
                    controls-position="right"
                    :data-testid="`omp-warning-rules-cond-hours-${meta.code}`"
                  />
                  小时
                </span>
              </div>
            </div>
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="omp-warning-rules-dialog-cancel"
          @click="requestCloseRule(() => (dialogVisible = false))"
        >
          取消
        </el-button>
        <el-button
          type="primary"
          :loading="saving || ruleSaving"
          :disabled="saving || ruleSaving"
          data-testid="omp-warning-rules-dialog-confirm"
          @click="saveRule"
        >
          保存
        </el-button>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.warning-rules {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.page-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 16px;
}
.page-head h2 {
  margin: 0 0 4px;
}
.hint {
  margin: 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
}
.head-actions {
  display: flex;
  gap: 8px;
  flex-shrink: 0;
}
.conditions-summary {
  display: inline-block;
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  vertical-align: bottom;
}
.field-note {
  margin: 6px 0 0;
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.5;
}
.condition-groups {
  display: flex;
  flex-direction: column;
  gap: 8px;
  width: 100%;
}
.condition-group h4 {
  margin: 4px 0 6px;
  font-size: 13px;
}
.condition-row {
  display: flex;
  align-items: center;
  gap: 12px;
  min-height: 30px;
}
.hours {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--el-text-color-regular);
  font-size: 13px;
}

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
