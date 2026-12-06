<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  formatMoney,
  MOCK_FREIGHT_TEMPLATES,
  MOCK_FUEL_RULES,
  MOCK_SURCHARGES,
  MOCK_ZONE_SCHEMES,
  parseBandImport,
  validateZoneScheme,
  type FreightTemplate,
  type FuelRule,
  type SurchargeDef,
  type ZoneScheme,
} from '@fleex/shared'

const props = defineProps<{ tab?: 'fuel' | 'zones' | 'surcharges' | 'templates' }>()
const activeTab = ref(props.tab ?? 'fuel')

// --- 燃油规则 -----------------------------------------------------------------
const fuelRules = ref<FuelRule[]>(
  MOCK_FUEL_RULES.map((r) => ({ ...r, segments: r.segments.map((s) => ({ ...s })) })),
)

const fuelSegmentsText = (rule: FuelRule) =>
  rule.segments.map((s) => `${s.from} ~ ${s.to}：${s.rate}%`).join('；')

// --- 分区方案 -----------------------------------------------------------------
const schemes = ref<ZoneScheme[]>(
  MOCK_ZONE_SCHEMES.map((s) => ({ ...s, rows: s.rows.map((r) => ({ ...r })) })),
)
const selectedSchemeId = ref(schemes.value[0]?.id ?? '')
const selectedScheme = computed(() => schemes.value.find((s) => s.id === selectedSchemeId.value))
const schemeWarnings = computed(() =>
  selectedScheme.value ? validateZoneScheme(selectedScheme.value) : [],
)

// --- 附加费规则 ---------------------------------------------------------------
const surcharges = ref<SurchargeDef[]>(
  MOCK_SURCHARGES.map((s) => ({ ...s, dateWindows: s.dateWindows.map((w) => ({ ...w })) })),
)
const windowText = (s: SurchargeDef) =>
  s.dateWindows.length ? s.dateWindows.map((w) => `${w.from} ~ ${w.to}`).join('；') : '长期生效'

// --- 运费模板（xlsx 导入式，无手工加行） ------------------------------------------
const templates = ref<FreightTemplate[]>(
  MOCK_FREIGHT_TEMPLATES.map((t) => ({ ...t, bands: t.bands.map((b) => ({ ...b })) })),
)
const selectedTemplateId = ref(templates.value[0]?.id ?? '')
const selectedTemplate = computed(() =>
  templates.value.find((t) => t.id === selectedTemplateId.value),
)
const importDialog = ref(false)
const importText = ref('')
const importErrors = ref<{ row: number; message: string }[]>([])

function openImport() {
  importText.value = ''
  importErrors.value = []
  importDialog.value = true
}

async function runImport() {
  const template = selectedTemplate.value
  if (!template) return
  const { rows, errors } = parseBandImport(importText.value)
  importErrors.value = errors
  if (errors.length) {
    // 整文件原子导入：一行不合规全文件失败、一条不落（规格 §7.4）
    ElMessage.error(`导入失败：${errors.length} 处错误，段表未变更`)
    return
  }
  try {
    await ElMessageBox.confirm(
      `将以导入的 ${rows.length} 行段表覆盖模板「${template.name}」现有段表，继续？`,
      '覆盖导入确认',
      { type: 'warning' },
    )
  } catch {
    return // 取消：不覆盖段表、不关弹窗（confirm 取消路 reject 须吞掉，模式同 PricingView）
  }
  template.bands = rows
  template.updatedAt = new Date().toISOString().slice(0, 10)
  importDialog.value = false
  ElMessage.success(`已导入 ${rows.length} 行段表`)
}
</script>

<template>
  <div>
    <h2 class="page-title">运费设置</h2>
    <el-tabs v-model="activeTab">
      <el-tab-pane label="燃油规则" name="fuel">
        <el-table :data="fuelRules" border>
          <el-table-column prop="name" label="规则名称" min-width="220" />
          <el-table-column prop="source" label="费率来源" width="110" />
          <el-table-column prop="base" label="燃油基数" width="140" />
          <el-table-column label="费率段" min-width="260">
            <template #default="{ row }">{{ fuelSegmentsText(row) }}</template>
          </el-table-column>
          <el-table-column label="折扣系数" width="100">
            <template #default="{ row }">{{ row.discount ?? '—' }}</template>
          </el-table-column>
        </el-table>
        <p class="note">
          外挂费率：实际费率 = 费率表当期值 × 折扣系数；费率表只追加新周期、不改历史行（规格
          §7.5）。
        </p>
      </el-tab-pane>

      <el-tab-pane label="分区规则" name="zones">
        <div class="toolbar">
          <span class="muted">分区方案</span>
          <el-select v-model="selectedSchemeId" class="scheme-select">
            <el-option v-for="s in schemes" :key="s.id" :label="s.name" :value="s.id" />
          </el-select>
        </div>
        <el-alert
          v-for="(w, i) in schemeWarnings"
          :key="i"
          type="warning"
          :closable="false"
          :title="w"
          class="warn"
        />
        <el-table v-if="selectedScheme" :data="selectedScheme.rows" border>
          <el-table-column prop="zone" label="分区" width="90" />
          <el-table-column prop="country" label="国家" width="90" />
          <el-table-column label="邮编段" min-width="220">
            <template #default="{ row }">
              <span v-if="row.zipFrom === null">无邮编范围（兜底行）</span>
              <span v-else>{{ row.zipFrom }} ~ {{ row.zipTo }}</span>
            </template>
          </el-table-column>
        </el-table>
        <p class="note">
          匹配按最具体优先：有邮编段的行先于无范围兜底行；哨兵段 00000-00000 永不命中（规格 §7.4）。
        </p>
      </el-tab-pane>

      <el-tab-pane label="附加费规则" name="surcharges">
        <el-table :data="surcharges" border>
          <el-table-column prop="name" label="附加费名称" min-width="200" />
          <el-table-column prop="category" label="类目" width="80" />
          <el-table-column prop="calcType" label="计算方式" width="110" />
          <el-table-column label="金额/比例" width="120">
            <template #default="{ row }">
              <span v-if="row.calcType === '固定金额'">{{ formatMoney(row.amount ?? 0) }}</span>
              <span v-else-if="row.percent !== undefined">{{ row.percent }}%</span>
              <span v-else>—</span>
            </template>
          </el-table-column>
          <el-table-column label="生效日期窗" min-width="200">
            <template #default="{ row }">{{ windowText(row) }}</template>
          </el-table-column>
          <el-table-column label="互斥组" width="130">
            <template #default="{ row }">
              {{ row.mutexGroup ? `${row.mutexGroup}（${row.mutexMode ?? '取大'}）` : '—' }}
            </template>
          </el-table-column>
        </el-table>
        <p class="note">
          日期窗按仓库时区以出库完成日判定；互斥组同票只收一项（取大/优先级），被裁项在费用单
          calc_trace 留痕；税费按附加费类目处理、不单设税费层（规格 §7.5）。
        </p>
      </el-tab-pane>

      <el-tab-pane label="物流费模板" name="templates">
        <div class="toolbar">
          <span class="muted">运费模板</span>
          <el-select v-model="selectedTemplateId" class="scheme-select">
            <el-option v-for="t in templates" :key="t.id" :label="t.name" :value="t.id" />
          </el-select>
          <el-button type="primary" @click="openImport">导入段表</el-button>
        </div>
        <el-table v-if="selectedTemplate" :data="selectedTemplate.bands" border>
          <el-table-column prop="zone" label="分区" width="90" />
          <el-table-column label="结束重量" width="130">
            <template #default="{ row }">
              {{ row.endWeight }} {{ selectedTemplate?.unit }}
            </template>
          </el-table-column>
          <el-table-column label="价格" width="130">
            <template #default="{ row }">{{ formatMoney(row.price) }}</template>
          </el-table-column>
        </el-table>
        <p class="note">
          模板为导入式（xlsx），无手工加行；结束重量最多 3 位小数，整文件原子导入。
          模板变更不传播到已建物流费（快照关系），物流费侧有未同步提示与一键同步（规格 §7.4）。
        </p>
      </el-tab-pane>
    </el-tabs>

    <el-dialog v-model="importDialog" title="导入段表（覆盖导入）" width="620px">
      <p class="muted">
        每行三列：分区,结束重量,价格（正式环境为 xlsx 文件导入，此处粘贴等价文本）。
      </p>
      <el-input
        v-model="importText"
        type="textarea"
        :rows="10"
        placeholder="Z2,0.5,4.1745&#10;Z2,1,5.9455"
      />
      <el-alert
        v-for="(e, i) in importErrors"
        :key="i"
        type="error"
        :closable="false"
        :title="`第 ${e.row} 行：${e.message}`"
        class="warn"
      />
      <template #footer>
        <el-button @click="importDialog = false">取消</el-button>
        <el-button type="primary" @click="runImport">校验并导入</el-button>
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
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}
.scheme-select {
  width: 300px;
}
.note {
  color: #8492a6;
  font-size: 13px;
  margin-top: 10px;
}
.muted {
  color: #8492a6;
  font-size: 13px;
}
.warn {
  margin-bottom: 8px;
}
</style>
