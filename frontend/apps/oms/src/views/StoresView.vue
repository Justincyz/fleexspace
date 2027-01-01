<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  createOmsStore,
  createStoreLocal,
  getApiClient,
  isRealApiMode,
  listOmsStores,
  MOCK_SOURCE_PLATFORMS,
  MOCK_STORES,
  STORE_AUTH_STATUS_LABELS,
  STORE_SYNC_STATUS_LABELS,
  storeFromDto,
  updateOmsStore,
  updateStoreLocal,
  type StoreAuthStatus,
  type StoreCreateInput,
  type StoreRecord,
  type StoreSyncStatus,
  type StoreUpdateInput,
  pageErrorText,
  createDirtyTracker,
} from '@fleex/shared'
import { useDirtyDialogClose, useDirtyLeaveGuard, useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRealStoresSeq = useRequestSeq()

/**
 * 店铺管理（主数据簇接线包 2026-12-09，契约 OMS v1.0.13，TC-WP02-010）：
 * 店铺本体归 OMS 客户面（审计主体 OMS_ACCOUNT），挂既有菜单节点「店铺授权」。
 * real 模式接真：列表/建/改走 /api/oms/stores——shopCode 创建后不可改在界面
 * 明示（编辑面代码只读，携带异值后端回 400 IMMUTABLE_FIELD 原文）；凭证只存
 * 保险库引用 credentialRef，回读一律掩码（**** + 末 4 位）+ 在册标记，明文
 * 不出任何回读面。来源（平台/ERP）维度在 OMP 来源平台维护面，OMS 建店时
 * 引用其代码（来源不存在后端回 404 原文）。店铺无删除动作：后端服务层无
 * deleteStore，本页如实不提供删除入口、不臆造。mock 模式本地同源规则保形。
 */
const realMode = isRealApiMode()
const customerCode = computed(() => session.result?.profile.customerCode ?? '')
const account = computed(() => session.result?.profile.account ?? '')
const apiContext = computed(() => sessionContext())

const stores = ref<StoreRecord[]>(realMode ? [] : MOCK_STORES.map((s) => ({ ...s })))
const loadError = ref('')

async function loadRealStores() {
  const isCurrentLoadRealStores = loadRealStoresSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (apiContext.value.customerId === undefined) {
    loadError.value = '会话上下文缺失：会话装配无 customerId（请重新登录），无法加载店铺列表'
    return
  }
  try {
    const dtos = await listOmsStores(getApiClient(), apiContext.value.customerId)
    if (!isCurrentLoadRealStores()) return
    stores.value = dtos.map((dto) => storeFromDto(dto, { customerCode: customerCode.value }))
    loadError.value = ''
  } catch (error) {
    if (!isCurrentLoadRealStores()) return
    loadError.value = `店铺列表加载失败：${errorText(error)}`
  }
}

onMounted(() => {
  if (realMode) void loadRealStores()
})

const mine = computed(() => stores.value.filter((s) => s.customerCode === customerCode.value))

function errorText(error: unknown): string {
  return pageErrorText(error)
}

// --- 新建 ----------------------------------------------------------------------
const createDialog = ref(false)
const createForm = reactive({
  sourceCode: '',
  shopCode: '',
  name: '',
  siteRegion: '',
  connectionId: '',
  credentialRef: '',
  inventorySyncEnabled: false,
})

// 深挖九轮：店铺新建/编辑弹窗脏守卫
const createFormDirtyTracker = createDirtyTracker(createForm)
const isStoreCreateDirty = () => createFormDirtyTracker.isDirty(createForm)
useDirtyLeaveGuard(
  () => createDialog.value && isStoreCreateDirty(),
  'oms-stores-create-dirty-leave-dialog',
)
// 深挖二十四轮：关闭路（X/ESC/遮罩/取消）与离开守卫共用裸判定
const {
  beforeClose: storeCreateBeforeClose,
  saving: storeCreateSaving,
  runSaving: runStoreCreateSaving,
  requestClose: requestCloseStoreCreate,
} = useDirtyDialogClose(isStoreCreateDirty, 'oms-stores-create-dirty-close-dialog')
function openCreate() {
  Object.assign(createForm, {
    sourceCode: '',
    shopCode: '',
    name: '',
    siteRegion: '',
    connectionId: '',
    credentialRef: '',
    inventorySyncEnabled: false,
  })
  createDialog.value = true
  createFormDirtyTracker.markClean(createForm)
}

// 深挖三十一轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function saveCreate() {
  await runStoreCreateSaving(async () => {
    await saveCreateInner()
  })
}
async function saveCreateInner() {
  if (!createForm.sourceCode.trim()) return ElMessage.error('来源代码不能为空')
  if (!createForm.shopCode.trim()) return ElMessage.error('店铺代码不能为空')
  if (!createForm.name.trim()) return ElMessage.error('店铺名称不能为空')
  const input: StoreCreateInput = {
    sourceCode: createForm.sourceCode.trim(),
    shopCode: createForm.shopCode.trim(),
    name: createForm.name.trim(),
    siteRegion: createForm.siteRegion.trim() || null,
    connectionId: createForm.connectionId.trim() || null,
    credentialRef: createForm.credentialRef.trim() || null,
    inventorySyncEnabled: createForm.inventorySyncEnabled,
  }
  if (realMode) {
    if (apiContext.value.customerId === undefined) {
      return ElMessage.error('会话上下文缺失：会话装配无 customerId（请重新登录），无法保存')
    }
    try {
      const dto = await createOmsStore(getApiClient(), account.value, {
        customerId: apiContext.value.customerId,
        sourceCode: input.sourceCode,
        shopCode: input.shopCode,
        name: input.name,
        siteRegion: input.siteRegion ?? undefined,
        connectionId: input.connectionId ?? undefined,
        credentialRef: input.credentialRef ?? undefined,
        inventorySyncEnabled: input.inventorySyncEnabled,
      })
      stores.value.unshift(storeFromDto(dto, { customerCode: customerCode.value }))
      ElMessage.success('店铺已创建')
      createDialog.value = false
    } catch (error) {
      ElMessage.error(errorText(error))
    }
    return
  }
  const result = createStoreLocal(
    MOCK_SOURCE_PLATFORMS,
    customerCode.value,
    input,
    `st-${Date.now()}`,
  )
  if (!result.ok || !result.value) return ElMessage.error(result.message)
  stores.value.push(result.value)
  ElMessage.success('店铺已创建')
  createDialog.value = false
}

// --- 编辑 ----------------------------------------------------------------------
const editDialog = ref(false)
const editingId = ref<string | null>(null)
const editForm = reactive({
  shopCode: '',
  name: '',
  siteRegion: '',
  authStatus: 'UNAUTHORIZED' as StoreAuthStatus,
  syncStatus: 'ENABLED' as StoreSyncStatus,
  credentialRef: '',
  credentialRefMasked: null as string | null,
  credentialRefPresent: false,
})

const editDirtyTracker = createDirtyTracker(editForm)
const isStoreEditDirty = () => editDirtyTracker.isDirty(editForm)
useDirtyLeaveGuard(
  () => editDialog.value && isStoreEditDirty(),
  'oms-stores-edit-dirty-leave-dialog',
)
// 深挖二十四轮：关闭路（X/ESC/遮罩/取消）与离开守卫共用裸判定
const {
  beforeClose: storeEditBeforeClose,
  saving: storeEditSaving,
  runSaving: runStoreEditSaving,
  requestClose: requestCloseStoreEdit,
} = useDirtyDialogClose(isStoreEditDirty, 'oms-stores-edit-dirty-close-dialog')

function openEdit(row: StoreRecord) {
  editingId.value = row.id
  Object.assign(editForm, {
    shopCode: row.shopCode,
    name: row.name,
    siteRegion: row.siteRegion ?? '',
    authStatus: row.authStatus,
    syncStatus: row.syncStatus,
    credentialRef: '',
    credentialRefMasked: row.credentialRefMasked,
    credentialRefPresent: row.credentialRefPresent,
  })
  editDialog.value = true
  editDirtyTracker.markClean(editForm)
}

// 深挖三十一轮：保存 busy opt-in（防重入+保存中关窗守卫+按钮 loading）
async function saveEdit() {
  await runStoreEditSaving(async () => {
    await saveEditInner()
  })
}
async function saveEditInner() {
  if (editingId.value === null) return
  if (!editForm.name.trim()) return ElMessage.error('店铺名称不能为空')
  const patch: StoreUpdateInput = {
    shopCode: editForm.shopCode,
    name: editForm.name.trim(),
    siteRegion: editForm.siteRegion.trim() || null,
    authStatus: editForm.authStatus,
    syncStatus: editForm.syncStatus,
    credentialRef: editForm.credentialRef.trim() || null,
  }
  if (realMode) {
    if (apiContext.value.customerId === undefined) {
      return ElMessage.error('会话上下文缺失：会话装配无 customerId（请重新登录），无法保存')
    }
    try {
      const dto = await updateOmsStore(
        getApiClient(),
        Number(editingId.value),
        apiContext.value.customerId,
        account.value,
        {
          shopCode: patch.shopCode,
          name: patch.name,
          siteRegion: patch.siteRegion ?? undefined,
          authStatus: patch.authStatus,
          syncStatus: patch.syncStatus,
          credentialRef: patch.credentialRef ?? undefined,
        },
      )
      const idx = stores.value.findIndex((s) => s.id === editingId.value)
      if (idx >= 0) stores.value[idx] = storeFromDto(dto, { customerCode: customerCode.value })
      ElMessage.success('店铺已保存')
      editDialog.value = false
    } catch (error) {
      ElMessage.error(errorText(error))
    }
    return
  }
  const result = updateStoreLocal(stores.value, editingId.value, customerCode.value, patch)
  if (!result.ok || !result.value) return ElMessage.error(result.message)
  const idx = stores.value.findIndex((s) => s.id === editingId.value)
  if (idx >= 0) stores.value[idx] = result.value
  ElMessage.success('店铺已保存')
  editDialog.value = false
}
</script>

<template>
  <div>
    <h2 class="page-title">店铺授权</h2>
    <div class="toolbar">
      <el-button type="primary" data-testid="oms-stores-create" @click="openCreate"
        >新建店铺</el-button
      >
    </div>

    <el-alert
      v-if="loadError"
      type="error"
      :closable="false"
      :title="loadError"
      data-testid="oms-stores-load-error"
      class="load-error"
    />

    <el-table :data="mine" border data-testid="oms-stores-table">
      <el-table-column prop="shopCode" label="店铺代码" min-width="170" />
      <el-table-column prop="name" label="店铺名称" min-width="170" />
      <el-table-column prop="sourceCode" label="来源" width="120" />
      <el-table-column prop="siteRegion" label="站点" width="90">
        <template #default="{ row }">{{ row.siteRegion ?? '-' }}</template>
      </el-table-column>
      <el-table-column label="授权状态" width="110">
        <template #default="{ row }">
          <el-tag :type="row.authStatus === 'AUTHORIZED' ? 'success' : 'info'">
            {{ STORE_AUTH_STATUS_LABELS[row.authStatus as StoreAuthStatus] }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="同步状态" width="110">
        <template #default="{ row }">{{
          STORE_SYNC_STATUS_LABELS[row.syncStatus as StoreSyncStatus]
        }}</template>
      </el-table-column>
      <el-table-column label="凭证引用" min-width="140">
        <template #default="{ row }">
          <span v-if="row.credentialRefPresent" class="secret">{{ row.credentialRefMasked }}</span>
          <span v-else>-</span>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="90">
        <template #default="{ row }">
          <el-button
            link
            type="primary"
            :data-testid="`oms-stores-row-edit-${row.shopCode}`"
            @click="openEdit(row)"
            >编辑</el-button
          >
        </template>
      </el-table-column>
    </el-table>
    <p class="note">
      店铺代码创建后不可修改；凭证只存保险库引用、回读只显掩码（规格
      §4.5）。店铺无删除动作（后端服务层未提供删除口径，本页不提供删除入口）。
    </p>

    <el-dialog
      v-model="createDialog"
      title="新建店铺"
      width="540px"
      data-testid="oms-stores-create-dialog"
      :before-close="storeCreateBeforeClose"
    >
      <el-form label-width="100px">
        <el-form-item label="来源代码">
          <el-select
            v-if="!realMode"
            v-model="createForm.sourceCode"
            placeholder="选择来源平台/ERP"
            data-testid="oms-stores-source-select"
            style="width: 100%"
          >
            <el-option
              v-for="s in MOCK_SOURCE_PLATFORMS"
              :key="s.code"
              :label="`${s.code} ${s.name}（${s.sourceType === 'PLATFORM' ? '平台' : 'ERP'}）`"
              :value="s.code"
            />
          </el-select>
          <el-input
            v-else
            v-model="createForm.sourceCode"
            placeholder="来源代码（由运营在 OMP 来源平台维护面建好）"
            data-testid="oms-stores-source-input"
          />
        </el-form-item>
        <el-form-item label="店铺代码">
          <el-input
            v-model="createForm.shopCode"
            placeholder="创建后不可修改"
            data-testid="oms-stores-shop-code-input"
          />
        </el-form-item>
        <el-form-item label="店铺名称">
          <el-input v-model="createForm.name" data-testid="oms-stores-name-input" />
        </el-form-item>
        <el-form-item label="站点">
          <el-input
            v-model="createForm.siteRegion"
            placeholder="如 US / DE（可空）"
            data-testid="oms-stores-site-input"
          />
        </el-form-item>
        <el-form-item label="连接标识">
          <el-input v-model="createForm.connectionId" data-testid="oms-stores-connection-input" />
        </el-form-item>
        <el-form-item label="凭证引用">
          <el-input
            v-model="createForm.credentialRef"
            placeholder="保险库引用（只提交不回显，可空）"
            data-testid="oms-stores-credential-input"
          />
        </el-form-item>
        <el-form-item label="库存同步">
          <el-switch
            v-model="createForm.inventorySyncEnabled"
            data-testid="oms-stores-inventory-sync-switch"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="oms-stores-create-dialog-cancel"
          @click="requestCloseStoreCreate(() => (createDialog = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="oms-stores-create-dialog-confirm"
          :loading="storeCreateSaving"
          :disabled="storeCreateSaving"
          @click="saveCreate"
          >创建</el-button
        >
      </template>
    </el-dialog>

    <el-dialog
      v-model="editDialog"
      title="编辑店铺"
      width="540px"
      data-testid="oms-stores-edit-dialog"
      :before-close="storeEditBeforeClose"
    >
      <el-form label-width="100px">
        <el-form-item label="店铺代码">
          <el-input
            v-model="editForm.shopCode"
            disabled
            data-testid="oms-stores-edit-shop-code-input"
          />
          <div class="field-note">店铺代码创建后不可修改（携带异值保存后端回 400 原文拦截）</div>
        </el-form-item>
        <el-form-item label="店铺名称">
          <el-input v-model="editForm.name" data-testid="oms-stores-edit-name-input" />
        </el-form-item>
        <el-form-item label="站点">
          <el-input v-model="editForm.siteRegion" data-testid="oms-stores-edit-site-input" />
        </el-form-item>
        <el-form-item label="授权状态">
          <el-select v-model="editForm.authStatus" data-testid="oms-stores-edit-auth-status-select">
            <el-option label="未授权" value="UNAUTHORIZED" />
            <el-option label="已授权" value="AUTHORIZED" />
            <el-option label="授权过期" value="EXPIRED" />
          </el-select>
        </el-form-item>
        <el-form-item label="同步状态">
          <el-select v-model="editForm.syncStatus" data-testid="oms-stores-edit-sync-status-select">
            <el-option label="同步开启" value="ENABLED" />
            <el-option label="同步暂停" value="PAUSED" />
          </el-select>
        </el-form-item>
        <el-form-item label="凭证引用">
          <el-input
            v-model="editForm.credentialRef"
            :placeholder="
              editForm.credentialRefPresent
                ? `当前 ${editForm.credentialRefMasked}，留空 = 不换引用`
                : '未配置，填写保险库引用'
            "
            data-testid="oms-stores-edit-credential-input"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button
          data-testid="oms-stores-edit-dialog-cancel"
          @click="requestCloseStoreEdit(() => (editDialog = false))"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="oms-stores-edit-dialog-confirm"
          :loading="storeEditSaving"
          :disabled="storeEditSaving"
          @click="saveEdit"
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
.secret {
  font-family: monospace;
}
.field-note {
  color: var(--fs-text-secondary);
  font-size: 12px;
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
