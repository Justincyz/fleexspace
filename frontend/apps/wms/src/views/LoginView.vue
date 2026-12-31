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

/* WMS 扫码站（设计语言：大输入/大点击目标/结果大字，行高52） */
.station,.scan-row,.gate-form{font-size:15px}
.station .el-input__wrapper,.scan-row .el-input__wrapper,.gate-form .el-input__wrapper{min-height:52px;border-radius:14px!important}
.station .el-input__inner,.scan-row .el-input__inner{font-size:18px;font-weight:600;letter-spacing:.02em}
.station .el-button,.scan-row .el-button,.bottom-bar .el-button{min-height:48px;padding:0 24px;font-size:15px}
.progress{font-size:17px;font-weight:700;color:var(--fs-navy-900);font-variant-numeric:tabular-nums}
.result-panel{background:#e6f4ec;border:1px solid #bfe3cf;color:var(--fs-success);padding:14px 18px;font-weight:600}
.blocker{color:var(--fs-exception);font-weight:700}
.bottom-bar{position:sticky;bottom:0;background:rgb(255 255 255/92%);backdrop-filter:blur(var(--fs-glass-blur));padding:12px 0;z-index:5}
.line-location{font-weight:700;color:var(--fs-navy-900)}

/* 登录页：高级灰底+深蓝标题，卡片圆角与主按钮胶囊（tokens 全局层） */
.login-page{background:linear-gradient(180deg,#dbe7f2,var(--fs-bg))!important;padding:24px;box-sizing:border-box}
.login-card{border-radius:var(--fs-radius-card)!important;max-width:calc(100vw - 48px)}
.login-card .title{color:var(--fs-navy-900);font-weight:800}
.login-card .subtitle{color:var(--fs-text-secondary)}
.login-card .submit{min-height:48px;font-size:15px}
</style>
