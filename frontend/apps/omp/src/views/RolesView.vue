<script setup lang="ts">
import { computed, nextTick, ref } from 'vue'
import { ElMessage } from 'element-plus'
import type { ElTree } from 'element-plus'
import {
  collectMenuCodes,
  MOCK_PLATFORM_ROLES,
  OMP_PERMISSION_TREE,
  WMS_PERMISSION_TREE,
  type PlatformRole,
} from '@fleex/shared'

const roles = ref<PlatformRole[]>(
  MOCK_PLATFORM_ROLES.map((r) => ({
    ...r,
    ompPermissions: [...r.ompPermissions],
    wmsPermissions: [...r.wmsPermissions],
  })),
)
const selectedId = ref(roles.value[0]?.id ?? '')
const selected = computed(() => roles.value.find((r) => r.id === selectedId.value))

const ompTreeRef = ref<InstanceType<typeof ElTree> | null>(null)
const wmsTreeRef = ref<InstanceType<typeof ElTree> | null>(null)
const ompChecked = ref<string[]>([])
const wmsChecked = ref<string[]>([])

/** '*' 表示全树授予；落到树勾选时展开为全部节点码 */
function expandGrants(grants: string[], tree: typeof OMP_PERMISSION_TREE): string[] {
  return grants.includes('*') ? collectMenuCodes(tree) : [...grants]
}

async function syncChecked() {
  if (!selected.value) return
  ompChecked.value = expandGrants(selected.value.ompPermissions, OMP_PERMISSION_TREE)
  wmsChecked.value = expandGrants(selected.value.wmsPermissions, WMS_PERMISSION_TREE)
  await nextTick()
  ompTreeRef.value?.setCheckedKeys(ompChecked.value)
  wmsTreeRef.value?.setCheckedKeys(wmsChecked.value)
}
void syncChecked()

function selectRole(id: string) {
  selectedId.value = id
  void syncChecked()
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
  const omp = role.ompPermissions.includes('*') ? '全部' : String(role.ompPermissions.length)
  const wms = role.wmsPermissions.includes('*') ? '全部' : String(role.wmsPermissions.length)
  return `OMP ${omp} · WMS ${wms}`
}

function saveRole() {
  if (!selected.value) return
  selected.value.ompPermissions = [...ompChecked.value]
  selected.value.wmsPermissions = [...wmsChecked.value]
  ElMessage.success(`角色「${selected.value.name}」权限已保存（Mock）`)
}
</script>

<template>
  <div>
    <h2 class="page-title">角色管理</h2>
    <el-row :gutter="16">
      <el-col :span="7">
        <el-card>
          <template #header>平台角色</template>
          <el-table
            data-testid="omp-roles-table"
            :data="roles"
            border
            highlight-current-row
            @row-click="(r: PlatformRole) => selectRole(r.id)"
          >
            <el-table-column prop="name" label="角色名称" min-width="110" />
            <el-table-column label="权限节点" min-width="130">
              <template #default="{ row }">{{ permissionCount(row) }}</template>
            </el-table-column>
          </el-table>
          <p class="note">一角色可同时含 OMP 与 WMS 两端权限（规格 §4.1）。</p>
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
            <el-button type="primary" data-testid="omp-roles-save" @click="saveRole"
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
.tree-title {
  font-size: 14px;
  margin: 0 0 8px;
}
.actions {
  margin-top: 14px;
}
.note {
  color: #8492a6;
  font-size: 13px;
  margin-top: 10px;
}
</style>
