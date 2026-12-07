<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import {
  MOCK_CARRIERS,
  MOCK_CHANNELS,
  MOCK_FEE_ITEMS,
  MOCK_FREIGHTS,
  MOCK_WAREHOUSE_RECORDS,
  unboundFeeItemsForChannel,
  type LogisticsCarrier,
  type LogisticsChannel,
} from '@fleex/shared'

const props = defineProps<{ tab?: 'carriers' | 'channels' }>()
const activeTab = ref(props.tab ?? 'carriers')

// --- 物流商账号 ---------------------------------------------------------------
const carriers = ref<LogisticsCarrier[]>(MOCK_CARRIERS.map((c) => ({ ...c })))
const carrierDialog = ref(false)
const carrierForm = reactive<LogisticsCarrier>({
  code: '',
  name: '',
  kind: '自定义物流商',
  enabled: true,
})

function openCarrierCreate() {
  Object.assign(carrierForm, { code: '', name: '', kind: '自定义物流商', enabled: true })
  carrierDialog.value = true
}

function saveCarrier() {
  if (!carrierForm.code.trim() || !carrierForm.name.trim()) {
    return ElMessage.error('物流商编码与名称不能为空')
  }
  if (carriers.value.some((c) => c.code === carrierForm.code.trim())) {
    return ElMessage.error('物流商编码已存在')
  }
  carriers.value.push({ ...carrierForm, code: carrierForm.code.trim() })
  carrierDialog.value = false
  ElMessage.success('物流商已创建')
}

// --- 物流渠道（绑仓 + 绑物流费） ------------------------------------------------
const channels = ref<LogisticsChannel[]>(
  MOCK_CHANNELS.map((c) => ({ ...c, warehouseCodes: [...c.warehouseCodes] })),
)
const channelDialog = ref(false)
const editingChannelCode = ref<string | null>(null)
const channelForm = reactive<LogisticsChannel>({
  code: '',
  name: '',
  carrierCode: '',
  kind: '物流商渠道',
  warehouseCodes: [],
  freightId: null,
  enabled: true,
})

const freightName = (id: string | null) =>
  id ? (MOCK_FREIGHTS.find((f) => f.id === id)?.name ?? id) : '—'
const carrierName = (code: string) =>
  code ? (carriers.value.find((c) => c.code === code)?.name ?? code) : '—'

/** 新建渠道时提示未绑定的费用项（规格 §7.2：费用项按渠道绑定计费，未绑不计） */
const unboundHint = computed(() =>
  editingChannelCode.value === null && channelForm.code
    ? unboundFeeItemsForChannel(MOCK_FEE_ITEMS, channelForm.code)
    : [],
)

function openChannelCreate() {
  editingChannelCode.value = null
  Object.assign(channelForm, {
    code: '',
    name: '',
    carrierCode: '',
    kind: '物流商渠道',
    warehouseCodes: [],
    freightId: null,
    enabled: true,
  })
  channelDialog.value = true
}

function openChannelEdit(row: LogisticsChannel) {
  editingChannelCode.value = row.code
  Object.assign(channelForm, { ...row, warehouseCodes: [...row.warehouseCodes] })
  channelDialog.value = true
}

function saveChannel() {
  if (!channelForm.name.trim()) return ElMessage.error('渠道名称不能为空')
  if (!channelForm.warehouseCodes.length) return ElMessage.error('渠道至少绑定一个仓库')
  if (editingChannelCode.value === null) {
    if (!channelForm.code.trim()) return ElMessage.error('渠道编码不能为空')
    channels.value.push({ ...channelForm, warehouseCodes: [...channelForm.warehouseCodes] })
    ElMessage.success('渠道已创建')
  } else {
    const original = channels.value.find((c) => c.code === editingChannelCode.value)
    if (!original) return
    Object.assign(original, { ...channelForm, warehouseCodes: [...channelForm.warehouseCodes] })
    ElMessage.success('渠道已保存')
  }
  channelDialog.value = false
}
</script>

<template>
  <div>
    <h2 class="page-title">物流管理</h2>
    <el-tabs v-model="activeTab" data-testid="omp-logistics-tabs">
      <el-tab-pane label="物流商账号" name="carriers" data-testid="omp-logistics-tab-carriers">
        <div class="toolbar">
          <el-button
            type="primary"
            data-testid="omp-logistics-carrier-create"
            @click="openCarrierCreate"
            >新建物流商</el-button
          >
        </div>
        <el-table :data="carriers" border data-testid="omp-logistics-carriers-table">
          <el-table-column prop="code" label="物流商编码" width="140" />
          <el-table-column prop="name" label="物流商名称" min-width="200" />
          <el-table-column prop="kind" label="类型" width="130" />
          <el-table-column label="启用" width="80">
            <template #default="{ row }">
              <el-switch
                v-model="row.enabled"
                :data-testid="`omp-logistics-carrier-row-enabled-${row.code}`"
              />
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>

      <el-tab-pane label="物流渠道列表" name="channels" data-testid="omp-logistics-tab-channels">
        <div class="toolbar">
          <el-button
            type="primary"
            data-testid="omp-logistics-channel-create"
            @click="openChannelCreate"
            >新建渠道</el-button
          >
        </div>
        <el-table :data="channels" border data-testid="omp-logistics-channels-table">
          <el-table-column prop="name" label="渠道名称" min-width="220" />
          <el-table-column label="物流商" min-width="150">
            <template #default="{ row }">{{ carrierName(row.carrierCode) }}</template>
          </el-table-column>
          <el-table-column prop="kind" label="类型" width="120" />
          <el-table-column label="绑定仓库" min-width="150">
            <template #default="{ row }">{{ row.warehouseCodes.join('、') || '—' }}</template>
          </el-table-column>
          <el-table-column label="绑定物流费" min-width="200">
            <template #default="{ row }">{{ freightName(row.freightId) }}</template>
          </el-table-column>
          <el-table-column label="启用" width="80">
            <template #default="{ row }">
              <el-switch
                v-model="row.enabled"
                :data-testid="`omp-logistics-channel-row-enabled-${row.code}`"
              />
            </template>
          </el-table-column>
          <el-table-column label="操作" width="90">
            <template #default="{ row }">
              <el-button
                link
                type="primary"
                :data-testid="`omp-logistics-channel-row-edit-${row.code}`"
                @click="openChannelEdit(row)"
                >编辑</el-button
              >
            </template>
          </el-table-column>
        </el-table>
        <p class="note">
          渠道计价走其绑定的物流费；费用项按适用渠道绑定计费，未绑渠道的订单不计该项费用（规格
          §7.2）。
        </p>
      </el-tab-pane>
    </el-tabs>

    <el-dialog
      v-model="carrierDialog"
      title="新建物流商"
      width="460px"
      data-testid="omp-logistics-carrier-dialog"
    >
      <el-form :model="carrierForm" label-width="90px">
        <el-form-item label="编码">
          <el-input v-model="carrierForm.code" data-testid="omp-logistics-carrier-code-input" />
        </el-form-item>
        <el-form-item label="名称">
          <el-input v-model="carrierForm.name" data-testid="omp-logistics-carrier-name-input" />
        </el-form-item>
        <el-form-item label="类型">
          <el-select v-model="carrierForm.kind" data-testid="omp-logistics-carrier-kind-select">
            <el-option label="自定义物流商" value="自定义物流商" />
            <el-option label="系统物流商" value="系统物流商" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button data-testid="omp-logistics-carrier-dialog-cancel" @click="carrierDialog = false"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="omp-logistics-carrier-dialog-confirm"
          @click="saveCarrier"
          >保存</el-button
        >
      </template>
    </el-dialog>

    <el-dialog
      v-model="channelDialog"
      data-testid="omp-logistics-channel-dialog"
      :title="editingChannelCode === null ? '新建渠道' : '编辑渠道'"
      width="560px"
    >
      <el-form :model="channelForm" label-width="90px">
        <el-form-item label="渠道编码">
          <el-input
            v-model="channelForm.code"
            :disabled="editingChannelCode !== null"
            data-testid="omp-logistics-channel-code-input"
          />
        </el-form-item>
        <el-form-item label="渠道名称">
          <el-input v-model="channelForm.name" data-testid="omp-logistics-channel-name-input" />
        </el-form-item>
        <el-form-item label="物流商">
          <el-select
            v-model="channelForm.carrierCode"
            clearable
            data-testid="omp-logistics-channel-carrier-select"
          >
            <el-option v-for="c in carriers" :key="c.code" :label="c.name" :value="c.code" />
          </el-select>
        </el-form-item>
        <el-form-item label="绑定仓库">
          <el-select
            v-model="channelForm.warehouseCodes"
            multiple
            data-testid="omp-logistics-channel-warehouses-select"
          >
            <el-option
              v-for="w in MOCK_WAREHOUSE_RECORDS"
              :key="w.code"
              :label="`${w.name}（${w.code}）`"
              :value="w.code"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="绑定物流费">
          <el-select
            v-model="channelForm.freightId"
            clearable
            data-testid="omp-logistics-channel-freight-select"
          >
            <el-option v-for="f in MOCK_FREIGHTS" :key="f.id" :label="f.name" :value="f.id" />
          </el-select>
        </el-form-item>
      </el-form>
      <el-alert
        v-if="unboundHint.length"
        type="warning"
        :closable="false"
        :title="`以下费用项尚未绑定到新渠道，走该渠道的订单将不计这些费用：${unboundHint.map((i) => i.name).join('、')}`"
      />
      <template #footer>
        <el-button data-testid="omp-logistics-channel-dialog-cancel" @click="channelDialog = false"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="omp-logistics-channel-dialog-confirm"
          @click="saveChannel"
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
  margin-bottom: 12px;
}
.note {
  color: #8492a6;
  font-size: 13px;
  margin-top: 10px;
}
</style>
