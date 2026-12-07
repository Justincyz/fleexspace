<script setup lang="ts">
import { computed } from 'vue'
import { MOCK_API_CREDENTIALS, maskSecret } from '@fleex/shared'
import { session } from '../session'

const customerCode = computed(() => session.result?.profile.customerCode ?? '')
const credentials = computed(() =>
  MOCK_API_CREDENTIALS.filter((c) => c.customerCode === customerCode.value),
)
</script>

<template>
  <div>
    <h2 class="page-title">API 信息</h2>
    <el-card>
      <template #header>开放接口凭证</template>
      <el-table :data="credentials" border empty-text="暂无凭证" data-testid="oms-api-info-table">
        <el-table-column prop="appKey" label="App Key" min-width="220" />
        <el-table-column label="App Secret" min-width="220">
          <template #default="{ row }">
            <span class="secret">{{ maskSecret(row.appSecret) }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="remark" label="备注" min-width="150" />
        <el-table-column prop="createdAt" label="创建时间" width="170" />
        <el-table-column prop="createdBy" label="创建人" width="130" />
      </el-table>
      <p class="note">
        Secret 永不回显明文（规格
        §4.5）：任何页面只显示掩码；客户密钥只存加密保险库引用，页面层不取明文。 OMS / OMP / WMS
        三套 API 身份互不通用。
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
.note {
  color: #8492a6;
  font-size: 13px;
  margin-top: 10px;
}
</style>
