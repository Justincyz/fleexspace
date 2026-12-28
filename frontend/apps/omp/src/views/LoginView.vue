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
  realMode ? { username: '', password: '' } : { username: 'admin', password: 'mock1234' },
)
const errorText = ref('')
const sessionInvalidVisible = ref(false)

onMounted(() => {
  sessionInvalidVisible.value = consumeSessionInvalidNotice()
})

const demoAccounts = [
  { username: 'admin', note: '超级管理员（全菜单）' },
  { username: 'omp.ops', note: '运营专员（子集菜单）' },
]

async function onSubmit() {
  loading.value = true
  errorText.value = ''
  try {
    if (realMode) {
      const client = getApiClient()
      const dto = await loginEmployee(client, 'omp', form.username, form.password)
      // 登录成功后以服务端 /auth/me + /auth/menus 双下发装配会话（身份/清单用 /me、
      // 菜单树与入口键用 /menus，后端 §22.1/§58）；装配任一回读失败不留半截会话、
      // 不回落本地菜单：清令牌并按错误明示。
      try {
        const me = await getEmployeeMe(client, 'omp')
        const menus = await getEmployeeMenus(client, 'omp')
        saveSession(buildLoginResultFromEmployeeMe(me, menus, dto.token))
      } catch (assemblyError) {
        clearAuthToken()
        throw assemblyError
      }
      ElMessage.success(`欢迎，${dto.account}`)
    } else {
      const result = await mockLogin('omp', form.username, form.password)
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
      <p class="subtitle">OMP 管理后台 · {{ realMode ? '真实服务' : '第 0 波（Mock 接口层）' }}</p>
      <el-alert
        v-if="sessionInvalidVisible"
        class="notice"
        type="warning"
        :closable="false"
        data-testid="omp-login-session-invalid"
        title="会话已失效，请重新登录"
      />
      <el-form label-position="top" @submit.prevent="onSubmit">
        <el-form-item label="账号">
          <el-input
            v-model="form.username"
            autocomplete="username"
            data-testid="omp-login-username-input"
          />
        </el-form-item>
        <el-form-item label="密码">
          <el-input
            v-model="form.password"
            data-testid="omp-login-password-input"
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
          data-testid="omp-login-error"
          :title="errorText"
        />
        <el-button
          type="primary"
          :loading="loading"
          class="submit"
          data-testid="omp-login-submit"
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
            :data-testid="`omp-login-demo-${item.username}`"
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
  background: var(--fs-bg);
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
  color: var(--fs-text-secondary);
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
  color: var(--fs-text-secondary);
}
.demo p {
  margin: 4px 0;
}

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
