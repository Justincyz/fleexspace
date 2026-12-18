<script setup lang="ts">
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { confirmBox } from '../confirm'
import {
  formatMoney,
  MOCK_FREIGHT_TEMPLATES,
  MOCK_FUEL_RULES,
  MOCK_SURCHARGES,
  MOCK_ZONE_SCHEMES,
  parseBandImport,
  parseBandXlsx,
  readAnnouncementAttachmentFileBytes,
  parseZoneListImport,
  validateZoneScheme,
  zoneRowMatchType,
  type BillingWeightParams,
  type FreightTemplate,
  type FuelRule,
  type SurchargeDef,
  type ZoneMatchType,
  type ZoneRow,
  type ZoneScheme,
} from '@fleex/shared'
import BillingWeightPipelineForm from '../components/BillingWeightPipelineForm.vue'
import { useMenuGate } from '../menu-gate'

/** 高危按钮门扩围（B16④）：分区行删除无分区规则节点不呈现 */
const canHighRisk = useMenuGate('omp.freight-setup.zones')

const props = defineProps<{ tab?: 'fuel' | 'zones' | 'surcharges' | 'templates' }>()
const activeTab = ref(props.tab ?? 'fuel')

// --- 燃油规则 -----------------------------------------------------------------
const fuelRules = ref<FuelRule[]>(
  MOCK_FUEL_RULES.map((r) => ({ ...r, segments: r.segments.map((s) => ({ ...s })) })),
)

const fuelSegmentsText = (rule: FuelRule) =>
  rule.segments.map((s) => `${s.from} ~ ${s.to}：${s.rate}%`).join('；')

// --- 分区方案（行编辑器：三方式 区间/前缀/清单，规格 §7.4 P0005） -------------------
const schemes = ref<ZoneScheme[]>(
  MOCK_ZONE_SCHEMES.map((s) => ({
    ...s,
    rows: s.rows.map((r) => ({ ...r, listValues: r.listValues ? [...r.listValues] : undefined })),
  })),
)
const selectedSchemeId = ref(schemes.value[0]?.id ?? '')
const selectedScheme = computed(() => schemes.value.find((s) => s.id === selectedSchemeId.value))
const schemeWarnings = computed(() =>
  selectedScheme.value ? validateZoneScheme(selectedScheme.value) : [],
)
const rowMatchType = (row: ZoneRow) => zoneRowMatchType(row)

function setRowMatchType(row: ZoneRow, kind: ZoneMatchType) {
  row.matchType = kind
  if (kind === '清单' && !row.listValues) row.listValues = []
}

// --- 分区行增删（盘点 A17，销 §14.4「分区行编辑器未做增删行」登记） -------------
// 新行默认区间方式、邮编段为空（无范围行，validateZoneScheme 保存报警口径不变）；
// 分区/国家与匹配值同为行内可编辑，新行靠行内输入补齐。删行即时生效于编辑态
// （方案保存口径不变），删至零行允许——空方案由校验面报警、不在此硬拦。
function addZoneRow() {
  selectedScheme.value?.rows.push({
    zone: '',
    country: '',
    zipFrom: null,
    zipTo: null,
    matchType: '区间',
  })
}

function removeZoneRow(index: number) {
  selectedScheme.value?.rows.splice(index, 1)
}

// --- 清单批量导入（整体替换该行清单，其余行不动） --------------------------------
const listDialog = ref(false)
const listText = ref('')
const listTarget = ref<ZoneRow | null>(null)

function openListImport(row: ZoneRow) {
  listTarget.value = row
  listText.value = (row.listValues ?? []).join('\n')
  listDialog.value = true
}

function applyListImport() {
  if (!listTarget.value) return
  // 整体替换：导入内容即该行的完整清单（逗号/分号/换行分隔，去重）
  listTarget.value.listValues = parseZoneListImport(listText.value)
  listDialog.value = false
  ElMessage.success(`清单已整体替换为 ${listTarget.value.listValues.length} 个邮编`)
}

// --- 附加费规则 ---------------------------------------------------------------
const surcharges = ref<SurchargeDef[]>(
  MOCK_SURCHARGES.map((s) => ({ ...s, dateWindows: s.dateWindows.map((w) => ({ ...w })) })),
)
const windowText = (s: SurchargeDef) =>
  s.dateWindows.length ? s.dateWindows.map((w) => `${w.from} ~ ${w.to}`).join('；') : '长期生效'

// --- 附加费携带最低计费重编辑（规格 §7.4 P0005：仅命中且互斥胜出时在管线②生效） ---
const surchargeDialog = ref(false)
const surchargeTarget = ref<SurchargeDef | null>(null)
const surchargeMinWeight = ref<number | undefined>(undefined)

function openSurchargeEdit(row: SurchargeDef) {
  surchargeTarget.value = row
  surchargeMinWeight.value = row.minBillingWeight ?? undefined
  surchargeDialog.value = true
}

function saveSurchargeMinWeight() {
  if (!surchargeTarget.value) return
  surchargeTarget.value.minBillingWeight = surchargeMinWeight.value ?? null
  surchargeDialog.value = false
  ElMessage.success('附加费携带最低计费重已保存')
}

// --- 运费模板（xlsx 导入式，无手工加行） ------------------------------------------
const templates = ref<FreightTemplate[]>(
  MOCK_FREIGHT_TEMPLATES.map((t) => ({ ...t, bands: t.bands.map((b) => ({ ...b })) })),
)
const selectedTemplateId = ref(templates.value[0]?.id ?? '')
const selectedTemplate = computed(() =>
  templates.value.find((t) => t.id === selectedTemplateId.value),
)

/** 模板计费重管线参数（与物流费同名六参数，快照同步时携带到物流费，P5-12） */
const templatePipeline = computed<BillingWeightParams>(() => selectedTemplate.value ?? {})
function applyTemplatePipeline(value: BillingWeightParams) {
  if (selectedTemplate.value) Object.assign(selectedTemplate.value, value)
}
const importDialog = ref(false)
const importText = ref('')
const importFile = ref<File | null>(null)
const importErrors = ref<{ row: number; message: string }[]>([])

function openImport() {
  importText.value = ''
  importFile.value = null
  importErrors.value = []
  importDialog.value = true
}

function onImportFileChange(event: Event) {
  const input = event.target as HTMLInputElement
  importFile.value = input.files?.[0] ?? null
  importErrors.value = []
}

async function runImport() {
  const template = selectedTemplate.value
  if (!template) return
  // 正式 xlsx 文件解析（盘点 A16）：选了文件走文件解析（矩阵式/长表式，
  // 原子校验口径不变）；未选文件回落粘贴等价文本备选路。
  const { rows, errors } = importFile.value
    ? await parseBandXlsx(
        await readAnnouncementAttachmentFileBytes(importFile.value),
        template.unit,
      )
    : parseBandImport(importText.value)
  importErrors.value = errors
  if (errors.length) {
    // 整文件原子导入：一行不合规全文件失败、一条不落（规格 §7.4）
    ElMessage.error(`导入失败：${errors.length} 处错误，段表未变更`)
    return
  }
  try {
    await confirmBox(
      `将以导入的 ${rows.length} 行段表覆盖模板「${template.name}」现有段表，继续？`,
      '覆盖导入确认',
      { testId: 'omp-freight-setup-import-overwrite-dialog', type: 'warning' },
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
    <el-tabs v-model="activeTab" data-testid="omp-freight-setup-tabs">
      <el-tab-pane label="燃油规则" name="fuel" data-testid="omp-freight-setup-tab-fuel">
        <el-table :data="fuelRules" border data-testid="omp-freight-setup-fuel-table">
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

      <el-tab-pane label="分区规则" name="zones" data-testid="omp-freight-setup-tab-zones">
        <div class="toolbar">
          <span class="muted">分区方案</span>
          <el-select
            v-model="selectedSchemeId"
            class="scheme-select"
            data-testid="omp-freight-setup-zone-scheme-select"
          >
            <el-option v-for="s in schemes" :key="s.id" :label="s.name" :value="s.id" />
          </el-select>
          <el-button type="primary" data-testid="omp-freight-setup-zone-row-add" @click="addZoneRow"
            >添加分区行</el-button
          >
        </div>
        <el-alert
          v-for="(w, i) in schemeWarnings"
          :key="i"
          type="warning"
          :closable="false"
          :title="w"
          class="warn"
        />
        <el-table
          v-if="selectedScheme"
          :data="selectedScheme.rows"
          border
          data-testid="omp-freight-setup-zones-table"
        >
          <el-table-column label="分区" width="110">
            <template #default="{ row, $index }">
              <el-input
                v-model="row.zone"
                placeholder="如 Z2"
                :data-testid="`omp-freight-setup-zone-row-zone-${$index}`"
              />
            </template>
          </el-table-column>
          <el-table-column label="国家" width="110">
            <template #default="{ row, $index }">
              <el-input
                v-model="row.country"
                placeholder="如 US"
                :data-testid="`omp-freight-setup-zone-row-country-${$index}`"
              />
            </template>
          </el-table-column>
          <el-table-column label="匹配方式" width="120">
            <template #default="{ row, $index }">
              <el-select
                :model-value="rowMatchType(row)"
                :data-testid="`omp-freight-setup-zone-row-match-type-${$index}`"
                @update:model-value="(v: ZoneMatchType) => setRowMatchType(row, v)"
              >
                <el-option label="区间" value="区间" />
                <el-option label="前缀" value="前缀" />
                <el-option label="清单" value="清单" />
              </el-select>
            </template>
          </el-table-column>
          <el-table-column label="匹配值" min-width="340">
            <template #default="{ row, $index }">
              <template v-if="rowMatchType(row) === '区间'">
                <el-input
                  v-model="row.zipFrom"
                  placeholder="段起（空 = 无范围行）"
                  style="width: 150px"
                  :data-testid="`omp-freight-setup-zone-row-from-${$index}`"
                />
                <span class="sep">~</span>
                <el-input
                  v-model="row.zipTo"
                  placeholder="段止"
                  style="width: 120px"
                  :data-testid="`omp-freight-setup-zone-row-to-${$index}`"
                />
              </template>
              <template v-else-if="rowMatchType(row) === '前缀'">
                <el-input
                  v-model="row.zipFrom"
                  placeholder="邮编前缀（如 902 / IV）"
                  style="width: 190px"
                  :data-testid="`omp-freight-setup-zone-row-prefix-${$index}`"
                />
                <span class="muted">前缀长者优先；字母前缀不区分大小写</span>
              </template>
              <template v-else>
                <span class="muted">
                  已录 {{ (row.listValues ?? []).length }} 个邮编{{
                    (row.listValues ?? []).length
                      ? `：${(row.listValues ?? []).slice(0, 4).join('、')}${(row.listValues ?? []).length > 4 ? '…' : ''}`
                      : ''
                  }}
                </span>
                <el-button
                  link
                  type="primary"
                  :data-testid="`omp-freight-setup-zone-row-list-edit-${$index}`"
                  @click="openListImport(row)"
                  >编辑清单</el-button
                >
              </template>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="80">
            <template #default="{ $index }">
              <el-button
                v-if="canHighRisk"
                link
                type="danger"
                :data-testid="`omp-freight-setup-zone-row-delete-${$index}`"
                @click="removeZoneRow($index)"
                >删除</el-button
              >
            </template>
          </el-table-column>
        </el-table>
        <p class="note">
          命中优先级：清单精确 &gt; 前缀（长者优先）&gt; 区间（窄者优先）&gt; 无邮编范围行；
          无范围行只作最后兜底、保存时报警；哨兵段 00000-00000 只命中字面邮编 00000（规格 §7.4）。
        </p>
      </el-tab-pane>

      <el-tab-pane
        label="附加费规则"
        name="surcharges"
        data-testid="omp-freight-setup-tab-surcharges"
      >
        <el-table :data="surcharges" border data-testid="omp-freight-setup-surcharges-table">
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
          <el-table-column label="携带最低计费重（随渠道单位）" width="140">
            <template #default="{ row }">
              {{ row.minBillingWeight != null ? row.minBillingWeight : '—' }}
            </template>
          </el-table-column>
          <el-table-column label="操作" width="80">
            <template #default="{ row }">
              <el-button
                link
                type="primary"
                :data-testid="`omp-freight-setup-surcharge-row-edit-${row.id}`"
                @click="openSurchargeEdit(row)"
                >编辑</el-button
              >
            </template>
          </el-table-column>
        </el-table>
        <p class="note">
          日期窗按仓库时区以出库完成日判定；互斥组同票只收一项（取大/优先级），被裁项在费用单
          calc_trace 留痕；税费按附加费类目处理、不单设税费层（规格 §7.5）。 附加费携带的最低计费重
          仅在本项命中且互斥胜出时生效（管线②，被裁项携带的不生效，规格 §7.4）。
        </p>
      </el-tab-pane>

      <el-tab-pane
        label="物流费模板"
        name="templates"
        data-testid="omp-freight-setup-tab-templates"
      >
        <div class="toolbar">
          <span class="muted">运费模板</span>
          <el-select
            v-model="selectedTemplateId"
            class="scheme-select"
            data-testid="omp-freight-setup-template-select"
          >
            <el-option v-for="t in templates" :key="t.id" :label="t.name" :value="t.id" />
          </el-select>
          <el-button type="primary" data-testid="omp-freight-setup-import" @click="openImport"
            >导入段表</el-button
          >
        </div>
        <el-table
          v-if="selectedTemplate"
          :data="selectedTemplate.bands"
          border
          data-testid="omp-freight-setup-template-table"
        >
          <el-table-column prop="zone" label="分区" width="90" />
          <el-table-column label="结束重量（随模板单位）" width="130">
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
        <h3 class="section-title">计费重管线参数（模板级，随快照同步携带到物流费）</h3>
        <el-form v-if="selectedTemplate" label-width="100px" class="pipeline-form">
          <BillingWeightPipelineForm
            :model-value="templatePipeline"
            :unit="selectedTemplate.unit"
            testid-prefix="omp-freight-setup-template-pipeline"
            @update:model-value="applyTemplatePipeline"
          />
        </el-form>
      </el-tab-pane>
    </el-tabs>

    <el-dialog
      v-model="listDialog"
      title="编辑邮编清单（批量导入 · 整体替换）"
      width="560px"
      data-testid="omp-freight-setup-zone-list-dialog"
    >
      <p class="muted">
        一行一个邮编，也可用逗号/分号分隔；确认后整体替换该分区行的清单（其余行不动），重复值自动去重。
      </p>
      <el-input
        v-model="listText"
        data-testid="omp-freight-setup-zone-list-input"
        type="textarea"
        :rows="8"
        placeholder="60601&#10;60602"
      />
      <template #footer>
        <el-button
          data-testid="omp-freight-setup-zone-list-dialog-cancel"
          @click="listDialog = false"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="omp-freight-setup-zone-list-dialog-confirm"
          @click="applyListImport"
          >整体替换</el-button
        >
      </template>
    </el-dialog>

    <el-dialog
      v-model="surchargeDialog"
      title="编辑附加费 · 携带最低计费重"
      width="520px"
      data-testid="omp-freight-setup-surcharge-dialog"
    >
      <el-form label-width="110px">
        <el-form-item label="附加费">
          <span>{{ surchargeTarget?.name }}</span>
        </el-form-item>
        <el-form-item label="最低计费重（随渠道单位）">
          <el-input-number
            v-model="surchargeMinWeight"
            :min="0"
            :step="0.1"
            placeholder="不携带"
            data-testid="omp-freight-setup-surcharge-min-weight-input"
          />
        </el-form-item>
      </el-form>
      <el-alert
        type="info"
        :closable="false"
        title="承载口径：该最低计费重仅在本附加费命中、且在互斥裁决中胜出时，才在计费重管线②生效；被裁项携带的最低计费重不生效（规格 §7.4）。"
      />
      <template #footer>
        <el-button
          data-testid="omp-freight-setup-surcharge-dialog-cancel"
          @click="surchargeDialog = false"
          >取消</el-button
        >
        <el-button
          type="primary"
          data-testid="omp-freight-setup-surcharge-dialog-confirm"
          @click="saveSurchargeMinWeight"
          >保存</el-button
        >
      </template>
    </el-dialog>

    <el-dialog
      v-model="importDialog"
      title="导入段表（覆盖导入）"
      width="620px"
      data-testid="omp-freight-setup-dialog"
    >
      <p class="muted">
        选择 xlsx
        文件导入：矩阵式（首行表头，首列结束重量、其余列分区代码）或长表式（分区/结束重量/价格）；
        结束重量可带 oz/lb/g/kg 后缀。整文件原子校验，任一行不合规全文件失败。
      </p>
      <div class="toolbar">
        <!-- eslint-disable-next-line vue/html-self-closing -- 原生 file input 供 QA setInputFiles，Prettier 规范为自闭合 -->
        <input
          type="file"
          accept=".xlsx"
          data-testid="omp-freight-setup-import-file"
          @change="onImportFileChange"
        />
        <span v-if="importFile" class="muted" data-testid="omp-freight-setup-import-file-name">
          已选：{{ importFile.name }}
        </span>
      </div>
      <p class="muted">未选文件时可粘贴等价文本（每行三列：分区,结束重量,价格）。</p>
      <el-input
        v-model="importText"
        data-testid="omp-freight-setup-import-input"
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
        <el-button data-testid="omp-freight-setup-dialog-cancel" @click="importDialog = false"
          >取消</el-button
        >
        <el-button type="primary" data-testid="omp-freight-setup-dialog-confirm" @click="runImport"
          >校验并导入</el-button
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
.sep {
  margin: 0 4px;
}
.section-title {
  font-size: 15px;
  margin: 18px 0 10px;
}
.pipeline-form {
  max-width: 640px;
}
</style>
