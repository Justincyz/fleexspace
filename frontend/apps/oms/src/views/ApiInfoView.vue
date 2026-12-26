<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import {
  apiKeyFromDto,
  apiKeyViewsLocal,
  getApiClient,
  isRealApiMode,
  listOmsApiKeys,
  type ApiKeyViewRecord,
  pageErrorText,
} from '@fleex/shared'
import { useRequestSeq } from '@fleex/ui-shell'
import { session, sessionContext } from '../session'
// 深挖三十一轮：列表/详情请求序号（useRequestSeq，后发使先发失效）
const loadRealApiKeysSeq = useRequestSeq()

/**
 * API 信息（主数据簇接线包 2026-12-09，契约 OMS v1.0.13，TC-WP02-002）：
 * real 模式接真 GET /api/oms/api-keys——appKey 为公开标识全文回读；appSecret
 * 只回长度（appSecretLength）+ 固定掩码（appSecretMasked），原文永不出服务端，
 * 本页不构造、不缓存任何明文密钥呈现路径。mock 模式由种子派生同形视图
 * （长度 + 固定掩码，原文只在种子内、永不进视图记录）。
 */
const realMode = isRealApiMode()
const customerCode = computed(() => session.result?.profile.customerCode ?? '')
const apiContext = computed(() => sessionContext())

const credentials = ref<ApiKeyViewRecord[]>(realMode ? [] : apiKeyViewsLocal(customerCode.value))
const loadError = ref('')

async function loadRealApiKeys() {
  const isCurrentLoadRealApiKeys = loadRealApiKeysSeq.begin() // 深挖三十一轮序号：后发使先发失效，迟到响应不回写
  if (apiContext.value.customerId === undefined) {
    loadError.value = '会话上下文缺失：会话装配无 customerId（请重新登录），无法加载 API 信息'
    return
  }
  try {
    const dtos = await listOmsApiKeys(getApiClient(), apiContext.value.customerId)
    if (!isCurrentLoadRealApiKeys()) return
    credentials.value = dtos.map((dto) => apiKeyFromDto(dto, { customerCode: customerCode.value }))
    loadError.value = ''
  } catch (error) {
    if (!isCurrentLoadRealApiKeys()) return
    const text = pageErrorText(error)
    loadError.value = `API 信息加载失败：${text}`
  }
}

onMounted(() => {
  if (realMode) void loadRealApiKeys()
})
</script>

<template>
  <div>
    <h2 class="page-title">API 信息</h2>
    <el-card>
      <template #header>开放接口凭证</template>
      <el-alert
        v-if="loadError"
        type="error"
        :closable="false"
        :title="loadError"
        data-testid="oms-api-info-load-error"
        class="load-error"
      />
      <el-table :data="credentials" border empty-text="暂无凭证" data-testid="oms-api-info-table">
        <el-table-column prop="appKey" label="App Key" min-width="220" />
        <el-table-column label="App Secret" min-width="220">
          <template #default="{ row }">
            <span class="secret">{{ row.appSecretMasked }}</span>
            <span class="secret-length">（长度 {{ row.appSecretLength }}）</span>
          </template>
        </el-table-column>
        <el-table-column prop="remark" label="备注" min-width="150" />
        <el-table-column prop="createdAt" label="创建时间" width="170" />
        <el-table-column prop="createdBy" label="创建人" width="130" />
      </el-table>
      <p class="note">
        Secret 永不回显明文（规格
        §4.5）：服务端只回长度与固定掩码，任何页面只显示掩码；客户密钥只存加密保险库引用，页面层不取明文。
        OMS / OMP / WMS 三套 API 身份互不通用。
      </p>
    </el-card>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.secret {
  font-family: monospace;
}
.secret-length {
  color: #8492a6;
  margin-left: 6px;
}
.load-error {
  margin-bottom: 12px;
}
.note {
  color: #8492a6;
  font-size: 13px;
  margin-top: 10px;
}
</style>
