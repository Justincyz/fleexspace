<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  ApiError,
  buildLoginResultFromEmployeeMe,
  clearAuthToken,
  consumeSessionInvalidNotice,
  getApiClient,
  getEmployeeMe,
  getEmployeeMenus,
  isRealApiMode,
  loginEmployee,
  mockLogin,
} from '@fleex/shared'
import { saveSession } from '../session'

const router = useRouter()
const loading = ref(false)
// real 模式必须先经后端登录签发令牌（安全轮严格口径）；mock 模式沿演示账号直入口径
const realMode = isRealApiMode()
const form = reactive(
  realMode ? { username: '', password: '' } : { username: 'musetestwms', password: 'mock1234' },
)
const errorText = ref('')
const sessionInvalidVisible = ref(false)

onMounted(() => {
  sessionInvalidVisible.value = consumeSessionInvalidNotice()
})

const demoAccounts = [
  { username: 'musetestwms', note: '仓库员工（全菜单）' },
  { username: 'wms.picker', note: '拣货员（子集菜单）' },
]

async function onSubmit() {
  // 深挖二十八轮：loading 期间重入拦截（按钮双击/回车+表单提交双触发只发一次）
  if (loading.value) return
  loading.value = true
  errorText.value = ''
  try {
    if (realMode) {
      const client = getApiClient()
      const dto = await loginEmployee(client, 'wms', form.username, form.password)
      // 登录成功后以服务端 /auth/me + /auth/menus 双下发装配会话（WMS 端权限集与
      // 可见仓按 WMS 维下发，与 OMP 维不串）；装配任一回读失败清令牌、不留半截
      // 会话、不回落本地菜单。
      try {
        const me = await getEmployeeMe(client, 'wms')
        const menus = await getEmployeeMenus(client, 'wms')
        saveSession(buildLoginResultFromEmployeeMe(me, menus, dto.token))
      } catch (assemblyError) {
        clearAuthToken()
        throw assemblyError
      }
      ElMessage.success(`欢迎，${dto.account}`)
    } else {
      const result = await mockLogin('wms', form.username, form.password)
      saveSession(result)
      ElMessage.success(`欢迎，${result.profile.displayName}`)
    }
    await router.push('/home')
  } catch (error) {
    // 登录失败明示后端错误码 + 文案原文（AUTH_FAILED / ACCOUNT_DISABLED / FORBIDDEN 等）
    errorText.value =
      error instanceof ApiError
        ? `${error.message}（${error.code}）`
        : error instanceof Error
          ? error.message
          : '登录失败'
    ElMessage.error(errorText.value)
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="login-page">
    <el-card class="login-card">
      <h1 class="title">飞思博物流管理体系</h1>
      <p class="subtitle">
        WMS 仓库作业端 · {{ realMode ? '真实服务' : '第 0 波（Mock 接口层）' }}
      </p>
      <el-alert
        v-if="sessionInvalidVisible"
        class="notice"
        type="warning"
        :closable="false"
        data-testid="wms-login-session-invalid"
        title="会话已失效，请重新登录"
      />
      <el-form label-position="top" @submit.prevent="onSubmit">
        <el-form-item label="账号">
          <el-input
            v-model="form.username"
            autocomplete="username"
            data-testid="wms-login-username-input"
          />
        </el-form-item>
        <el-form-item label="密码">
          <el-input
            v-model="form.password"
            data-testid="wms-login-password-input"
            type="password"
            show-password
            autocomplete="current-password"
            @keyup.enter="onSubmit"
          />
        </el-form-item>
        <el-alert
          v-if="errorText"
          class="notice"
          type="error"
          :closable="false"
          data-testid="wms-login-error"
          :title="errorText"
        />
        <el-button
          type="primary"
          :loading="loading"
          :disabled="loading"
          class="submit"
          data-testid="wms-login-submit"
          @click="onSubmit"
        >
          登录
        </el-button>
      </el-form>
      <div v-if="!realMode" class="demo">
        <p>演示账号（密码统一 mock1234）：</p>
        <p v-for="item in demoAccounts" :key="item.username">
          <el-link
            type="primary"
            :data-testid="`wms-login-demo-account-${item.username}`"
            @click="form.username = item.username"
          >
            {{ item.username }}
          </el-link>
          —— {{ item.note }}
        </p>
      </div>
    </el-card>
  </div>
</template>

<style scoped>
.login-page {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  background: #f2f4f7;
}
.login-card {
  width: 400px;
}
.title {
  margin: 0 0 4px;
  font-size: 22px;
}
.subtitle {
  margin: 0 0 16px;
  color: #8492a6;
  font-size: 13px;
}
.notice {
  margin-bottom: 16px;
}
.submit {
  width: 100%;
}
.demo {
  margin-top: 16px;
  font-size: 13px;
  color: #606266;
}
.demo p {
  margin: 4px 0;
}
</style>
