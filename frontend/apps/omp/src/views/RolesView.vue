<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import type { ElTree } from 'element-plus'
import { confirmBox } from '../confirm'
import { useDirtyLeaveGuard, useRequestSeq } from '@fleex/ui-shell'
import {
  collectMenuCodes,
  createDirtyTracker,
  createOmpRole,
  getApiClient,
  getOmpRole,
  updateOmpRole,
  isRealApiMode,
  listOmpRoles,
  MOCK_PLATFORM_ROLES,
  OMP_PERMISSION_TREE,
  pageErrorText,
  WMS_PERMISSION_TREE,
  type PlatformRole,
} from '@fleex/shared'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRealRolesSeq = useRequestSeq()
const loadRealDetailSeq = useRequestSeq()

/**
 * 契约缺口三面前端接线（backend §135）：real 角色列表走 GET /roles，
 * 选中回读 GET /roles/{id} 权限集落勾选树，保存走 POST /roles/{id}
 * 全量替换；新建走 POST /roles（权限集随建下发）。mock 本地同语义。
 */
const realMode = isRealApiMode()
const roles = ref<PlatformRole[]>(
  realMode
    ? []
    : MOCK_PLATFORM_ROLES.map((r) => ({
        ...r,
        ompPermissions: [...r.ompPermissions],
        wmsPermissions: [...r.wmsPermissions],
      })),
)
const loadError = ref('')
const newRoleName = ref('')
/** 深挖二十八轮：已成功回读权限集的角色 id 集——未回读/回读失败保存禁用，防空集全量替换清空权限 */
const detailLoadedIds = ref<Set<string>>(new Set())
const detailLoading = ref(false)
const detailFailed = ref(false)
const treeRenderKey = ref(0)
const selectedDetailLoaded = computed(
  () => !realMode || (selectedId.value !== '' && detailLoadedIds.value.has(selectedId.value)),
)

async function loadRealRoles() {
  const isCurrentLoadRealRoles = loadRealRolesSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  try {
    const dtos = await listOmpRoles(getApiClient())
    if (!isCurrentLoadRealRoles()) return
    detailLoadedIds.value = new Set()
    roles.value = dtos.map((d) => ({
      id: String(d.id),
      name: d.name,
      ompPermissions: [],
      wmsPermissions: [],
    }))
    if (!roles.value.some((r) => r.id === selectedId.value)) {
      selectedId.value = roles.value[0]?.id ?? ''
    }
    loadError.value = ''
    await loadRealDetail()
    if (!isCurrentLoadRealRoles()) return
  } catch (error) {
    if (!isCurrentLoadRealRoles()) return
    loadError.value = `角色列表加载失败：${pageErrorText(error)}`
  }
}

onMounted(() => {
  if (realMode) void loadRealRoles()
})

async function createRole() {
  const name = newRoleName.value.trim()
  if (!name) return ElMessage.error('请输入角色名称')
  try {
    await createOmpRole(getApiClient(), {
      name,
      ompPermissions: [...ompChecked.value],
      wmsPermissions: [...wmsChecked.value],
    })
    newRoleName.value = ''
    ElMessage.success(`角色「${name}」已新建（权限集随建下发）`)
    await loadRealRoles()
  } catch (error) {
    ElMessage.error(pageErrorText(error))
  }
}
const selectedId = ref(roles.value[0]?.id ?? '')
const selected = computed(() => roles.value.find((r) => r.id === selectedId.value))

const ompTreeRef = ref<InstanceType<typeof ElTree> | null>(null)
const wmsTreeRef = ref<InstanceType<typeof ElTree> | null>(null)
const ompChecked = ref<string[]>([])
const wmsChecked = ref<string[]>([])

/** '*' 表示全树授予；落到树勾选时展开为全部节点码 */
function expandGrants(grants: string[], tree: typeof OMP_PERMISSION_TREE): string[] {
  if (grants.includes('*')) return collectMenuCodes(tree)
  const codes = collectMenuCodes(tree)
  const codeSet = new Set(codes)
  // 服务端权限码可能带端前缀/后缀与树 code 不完全一致：先精确匹配，
  // 再按分隔符后缀匹配到树节点，避免计数有、勾选全空。
  return grants.map((g) => {
    const grant = String(g).trim()
    if (codeSet.has(grant)) return grant
    const tail = grant.split(/[:/._-]/).filter(Boolean).pop() ?? grant
    return codes.find((c) => c === tail || c.endsWith(`:${tail}`) || c.endsWith(`/${tail}`) || grant.endsWith(c)) ?? grant
  })
}

async function syncChecked() {
  if (!selected.value) return
  ompChecked.value = expandGrants(selected.value.ompPermissions, OMP_PERMISSION_TREE)
  wmsChecked.value = expandGrants(selected.value.wmsPermissions, WMS_PERMISSION_TREE)
  treeRenderKey.value += 1
  await nextTick()
  ompTreeRef.value?.setCheckedKeys(ompChecked.value, false)
  wmsTreeRef.value?.setCheckedKeys(wmsChecked.value, false)
  // 树在隐藏/刚重挂时 setCheckedKeys 可能未落 store：校验后延迟重落一次
  if (ompChecked.value.length && !(ompTreeRef.value?.getCheckedKeys().length)) {
    setTimeout(() => ompTreeRef.value?.setCheckedKeys(ompChecked.value, false), 120)
  }
  if (wmsChecked.value.length && !(wmsTreeRef.value?.getCheckedKeys().length)) {
    setTimeout(() => wmsTreeRef.value?.setCheckedKeys(wmsChecked.value, false), 120)
  }
  rolesDirtyTracker.markClean(rolesSnapshot())
}
void syncChecked()

// 深挖十九轮：权限勾选脏守卫——路由离开确认 + 切换角色确认
// （此前切换直接覆盖未保存勾选）；快照排序防勾选顺序假脏，含新建名
const rolesDirtyTracker = createDirtyTracker<unknown>(null)
function rolesSnapshot() {
  return {
    id: selectedId.value,
    omp: [...ompChecked.value].sort(),
    wms: [...wmsChecked.value].sort(),
    newRoleName: newRoleName.value,
  }
}
useDirtyLeaveGuard(() => rolesDirtyTracker.isDirty(rolesSnapshot()), 'omp-roles-dirty-leave-dialog')
async function selectRole(id: string) {
  if (id === selectedId.value) return
  // 当前角色未回读成功时勾选不可保存，切换不弹脏确认（竞态下可切回）
  if (selectedDetailLoaded.value && rolesDirtyTracker.isDirty(rolesSnapshot())) {
    try {
      await confirmBox('当前角色权限勾选未保存，切换角色将丢弃，继续？', '未保存修改', {
        testId: 'omp-roles-switch-dirty-dialog',
        type: 'warning',
      })
    } catch {
      return
    }
  }
  selectedId.value = id
  if (realMode) void loadRealDetail()
  else void syncChecked()
}

/** real 选中角色回读权限集（GET /roles/{id}）落勾选树与计数 */
async function loadRealDetail() {
  const isCurrentLoadRealDetail = loadRealDetailSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  const role = selected.value
  if (!role) return
  // 深挖二十八轮竞态：捕获 roleId，响应到达时已切走则丢弃，不覆盖当前选中
  const roleId = role.id
  detailLoading.value = true; detailFailed.value = false
  try {
    const detail = await getOmpRole(getApiClient(), Number(roleId))
    if (!isCurrentLoadRealDetail()) return
    if (selectedId.value !== roleId) return
    role.name = detail.name ?? role.name
    role.ompPermissions = [...(detail.ompPermissions ?? [])]
    role.wmsPermissions = [...(detail.wmsPermissions ?? [])]
    detailLoadedIds.value = new Set(detailLoadedIds.value).add(roleId)
    loadError.value = ''
  } catch (error) {
    if (!isCurrentLoadRealDetail()) return
    if (selectedId.value !== roleId) return
    detailFailed.value = true
    const next = new Set(detailLoadedIds.value)
    next.delete(roleId)
    detailLoadedIds.value = next
    loadError.value = `角色权限回读失败：${pageErrorText(error)}`
    detailLoading.value = false
    // 回读失败不 syncChecked 空集：勾选树保留原样且保存禁用（见 selectedDetailLoaded）
    return
  }
  detailLoading.value = false
  if (selectedId.value !== roleId) return
  await syncChecked()
  if (!isCurrentLoadRealDetail()) return
}

interface TreeCheckState {
  checkedKeys: (string | number)[]
}
function onOmpCheck(_node: unknown, data: TreeCheckState) {
  ompChecked.value = data.checkedKeys.map(String)
}
function onWmsCheck(_node: unknown, data: TreeCheckState) {
  wmsChecked.value = data.checkedKeys.map(String)
}

function permissionCount(role: PlatformRole): string {
  // 未回读角色权限集未知，显 — 不显 0（0 会被误读为无权限）
  if (realMode && !detailLoadedIds.value.has(role.id)) return '—'
  const omp = role.ompPermissions.includes('*') ? '全部' : String(role.ompPermissions.length)
  const wms = role.wmsPermissions.includes('*') ? '全部' : String(role.wmsPermissions.length)
  return `OMP ${omp} · WMS ${wms}`
}

async function saveRole() {
  if (!selected.value) return
  if (!selectedDetailLoaded.value) {
    return ElMessage.error('当前角色权限未回读成功，保存已禁用（防空集全量替换清空权限）')
  }
  if (realMode) {
    try {
      const detail = await updateOmpRole(getApiClient(), Number(selected.value.id), {
        ompPermissions: [...ompChecked.value],
        wmsPermissions: [...wmsChecked.value],
      })
      selected.value.ompPermissions = [...(detail.ompPermissions ?? [])]
      selected.value.wmsPermissions = [...(detail.wmsPermissions ?? [])]
      await syncChecked()
      ElMessage.success(`角色「${selected.value.name}」权限已保存`)
    } catch (error) {
      ElMessage.error(pageErrorText(error))
    }
    return
  }
  selected.value.ompPermissions = [...ompChecked.value]
  selected.value.wmsPermissions = [...wmsChecked.value]
  rolesDirtyTracker.markClean(rolesSnapshot())
  ElMessage.success(`角色「${selected.value.name}」权限已保存（Mock）`)
}
</script>

<template>
  <div>
    <h2 class="page-title">角色管理</h2>
    <el-alert
      v-if="realMode"
      type="info"
      :closable="false"
      style="margin-bottom: 12px"
      data-testid="omp-roles-real-note"
      title="真实数据：角色列表与选中角色权限集来自服务端，保存全量替换权限集；新建权限随建下发。"
    />
    <el-alert
      v-if="realMode && selected && !selectedDetailLoaded && detailFailed && !detailLoading"
      type="warning"
      :closable="false"
      style="margin-bottom: 12px"
      title="当前角色权限未回读成功，保存已禁用（防空集全量替换清空权限），请重新选择或刷新后重试。"
      data-testid="omp-roles-detail-unloaded"
    />
    <el-alert
      v-if="loadError"
      type="error"
      :closable="false"
      style="margin-bottom: 12px"
      :title="loadError"
      data-testid="omp-roles-error"
    />
    <div v-if="realMode" class="create-bar">
      <el-input
        v-model="newRoleName"
        placeholder="新角色名称（权限按右侧勾选随建下发）"
        style="width: 320px"
        data-testid="omp-roles-create-name"
      />
      <el-button type="primary" data-testid="omp-roles-create" @click="createRole">
        新建角色
      </el-button>
    </div>
    <el-row :gutter="16">
      <el-col :span="7">
        <el-card>
          <template #header>平台角色</template>
          <el-table
            data-testid="omp-roles-table"
            :data="roles"
            border
            highlight-current-row
            @row-click="(r: PlatformRole) => selectRole(r.id)" empty-text="暂无符合条件的数据">
            <el-table-column prop="name" label="角色名称" min-width="110" />
            <el-table-column label="权限节点" min-width="130">
              <template #default="{ row }">{{ permissionCount(row) }}</template>
            </el-table-column>
          </el-table>
          <p class="note">一角色可同时含 OMP 与 WMS 两端权限。</p>
        </el-card>
      </el-col>
      <el-col :span="17">
        <el-card v-if="selected">
          <template #header>{{ selected.name }} · 权限勾选</template>
          <el-row :gutter="16">
            <el-col :span="12">
              <h3 class="tree-title">OMP 权限树</h3>
              <el-tree
                ref="ompTreeRef"
                :key="`omp-${selectedId}-${treeRenderKey}`"
                :default-checked-keys="ompChecked"
                data-testid="omp-roles-omp-tree"
                :data="OMP_PERMISSION_TREE"
                node-key="code"
                show-checkbox
                default-expand-all
                :props="{ label: 'title', children: 'children' }"
                @check="onOmpCheck"
              />
            </el-col>
            <el-col :span="12">
              <h3 class="tree-title">WMS 权限树</h3>
              <el-tree
                ref="wmsTreeRef"
                :key="`wms-${selectedId}-${treeRenderKey}`"
                :default-checked-keys="wmsChecked"
                data-testid="omp-roles-wms-tree"
                :data="WMS_PERMISSION_TREE"
                node-key="code"
                show-checkbox
                default-expand-all
                :props="{ label: 'title', children: 'children' }"
                @check="onWmsCheck"
              />
            </el-col>
          </el-row>
          <div class="actions">
            <el-button
              type="primary"
              :disabled="!selectedDetailLoaded"
              data-testid="omp-roles-save"
              @click="saveRole"
              >保存权限</el-button
            >
          </div>
          <p class="note">
            全量节点（OMP 418 / WMS 509，权限树口径）由后端按《权限树完整清单》建模；本页为菜单级 +
            代表性按钮节点的勾选骨架。已勾选：OMP {{ ompChecked.length }} 项 · WMS
            {{ wmsChecked.length }} 项。
          </p>
        </el-card>
      </el-col>
    </el-row>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.create-bar {
  display: flex;
  gap: 8px;
  margin-bottom: 12px;
}
.tree-title {
  font-size: 14px;
  margin: 0 0 8px;
}
.actions {
  margin-top: 14px;
}
.note {
  color: var(--fs-text-secondary);
  font-size: 13px;
  margin-top: 10px;
}

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
