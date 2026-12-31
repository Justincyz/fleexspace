<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  ApiError,
  buildLoginResultFromOmsMe,
  changeOmsPassword,
  clearAuthToken,
  consumeSessionInvalidNotice,
  getApiClient,
  getAuthToken,
  getDeviceId,
  getOmsMe,
  getOmsMenus,
  isRealApiMode,
  loginOmsAccount,
  mockLogin,
  verifyOmsLogin,
  type OmsStageDto,
} from '@fleex/shared'
import { saveSession } from '../session'

const router = useRouter()
const loading = ref(false)
// real 模式必须先经后端登录签发令牌（安全轮严格口径）；mock 模式沿演示账号直入口径
const realMode = isRealApiMode()
const form = reactive(
  realMode ? { username: '', password: '' } : { username: 'musetest', password: 'mock1234' },
)
const errorText = ref('')
const sessionInvalidVisible = ref(false)

onMounted(() => {
  sessionInvalidVisible.value = consumeSessionInvalidNotice()
})

const demoAccounts = [
  { username: 'musetest', note: '客户管理员（全菜单、两仓）' },
  { username: 'musetestsub01', note: '子账号（子集菜单、仅自营仓）' },
  { username: 'disabled01', note: '已停用客户（登录被拒）' },
]

function showError(error: unknown) {
  // 失败明示后端错误码 + 文案原文（AUTH_FAILED / ACCOUNT_DISABLED /
  // ACCOUNT_PENDING_ACTIVATION / PASSWORD_POLICY_VIOLATION / VERIFICATION_FAILED 等）
  errorText.value =
    error instanceof ApiError
      ? `${error.message}（${error.code}）`
      : error instanceof Error
        ? error.message
        : '登录失败'
  ElMessage.error(errorText.value)
}

// ---------------------------------------------------------------------------
// real 模式多阶段登录（后端 §22.2/§23：/login 已收敛为 StageView 同形）
// stage 分流：SUCCESS 带令牌 → /me 装配进首页；MUST_CHANGE_PASSWORD → 改密阶段；
// VERIFICATION_REQUIRED → 验证阶段。阶段间不落令牌（API 层仅在 SUCCESS 落存储），
// challengeId / 掩码目标只在组件状态内持有、不落存储。
// ---------------------------------------------------------------------------

type LoginStage = 'credentials' | 'change-password' | 'verify'
const stage = ref<LoginStage>('credentials')
const changeForm = reactive({ newPassword: '' })
const verifyForm = reactive({ code: '' })
const challenge = ref<{ id: number; channel: string; targetMasked: string } | null>(null)

async function dispatchStage(view: OmsStageDto) {
  errorText.value = ''
  if (view.stage === 'SUCCESS') {
    await finishRealLogin(view.account)
  } else if (view.stage === 'MUST_CHANGE_PASSWORD') {
    stage.value = 'change-password'
  } else {
    challenge.value = {
      id: view.challengeId ?? 0,
      channel: view.channel ?? '',
      targetMasked: view.targetMasked ?? '',
    }
    verifyForm.code = ''
    stage.value = 'verify'
  }
}

async function finishRealLogin(account: string) {
  // SUCCESS 已由 API 层落令牌；以服务端 /auth/me + /auth/menus 双下发装配会话
  // （客户/角色权限/仓库范围用 /me、菜单树与入口键用 /menus）。装配任一回读失败
  // 不留半截会话、不回落本地菜单：清令牌、回凭据阶段并明示错误。
  try {
    const client = getApiClient()
    const me = await getOmsMe(client)
    const menus = await getOmsMenus(client)
    const token = getAuthToken()?.token ?? ''
    saveSession(buildLoginResultFromOmsMe(me, menus, token))
  } catch (error) {
    clearAuthToken()
    stage.value = 'credentials'
    throw error
  }
  ElMessage.success(`欢迎，${account}`)
  await router.push('/home')
}

async function onSubmit() {
  if (loading.value) return // 深挖二十八轮：loading 重入拦截，连点/连发不重复请求
  loading.value = true
  errorText.value = ''
  try {
    if (realMode) {
      const view = await loginOmsAccount(
        getApiClient(),
        form.username,
        form.password,
        getDeviceId(),
      )
      await dispatchStage(view)
    } else {
      const result = await mockLogin('oms', form.username, form.password)
      saveSession(result)
      ElMessage.success(`欢迎，${result.profile.displayName}`)
      await router.push('/home')
    }
  } catch (error) {
    showError(error)
  } finally {
    loading.value = false
  }
}

async function onChangePasswordSubmit() {
  if (loading.value) return // 深挖二十八轮：loading 重入拦截，连点/连发不重复请求
  loading.value = true
  errorText.value = ''
  try {
    // 改密凭账号 + 旧密码完成（旧密码即凭据阶段刚输入的密码，只在组件状态内持有）；
    // 弱密 PASSWORD_POLICY_VIOLATION 等错误原文呈现、留在改密阶段。
    const view = await changeOmsPassword(getApiClient(), {
      account: form.username,
      oldPassword: form.password,
      newPassword: changeForm.newPassword,
      deviceId: getDeviceId(),
    })
    await dispatchStage(view)
  } catch (error) {
    showError(error)
  } finally {
    loading.value = false
  }
}

async function onVerifySubmit() {
  if (loading.value) return // 深挖二十八轮：loading 重入拦截
  if (!challenge.value) return
  loading.value = true
  errorText.value = ''
  try {
    const view = await verifyOmsLogin(getApiClient(), challenge.value.id, verifyForm.code)
    await dispatchStage(view)
  } catch (error) {
    // 错码 VERIFICATION_FAILED：原文呈现、留在验证阶段清空重输，不落令牌
    verifyForm.code = ''
    showError(error)
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="login-page">
    <el-card class="login-card">
      <h1 class="title">飞思博物流管理体系</h1>
      <p class="subtitle">OMS 客户端 · {{ realMode ? '真实服务' : '第 0 波（Mock 接口层）' }}</p>
      <el-alert
        v-if="sessionInvalidVisible"
        class="notice"
        type="warning"
        :closable="false"
        data-testid="oms-login-session-invalid"
        title="会话已失效，请重新登录"
      />
      <el-form v-if="stage === 'credentials'" label-position="top" @submit.prevent="onSubmit">
        <el-form-item label="账号">
          <el-input
            v-model="form.username"
            autocomplete="username"
            data-testid="oms-login-username-input"
          />
        </el-form-item>
        <el-form-item label="密码">
          <el-input
            v-model="form.password"
            data-testid="oms-login-password-input"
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
          data-testid="oms-login-error"
          :title="errorText"
        />
        <el-button
          type="primary"
          :loading="loading"
          class="submit"
          data-testid="oms-login-submit"
          @click="onSubmit"
        >
          登录
        </el-button>
      </el-form>
      <el-form
        v-else-if="stage === 'change-password'"
        label-position="top"
        @submit.prevent="onChangePasswordSubmit"
      >
        <el-alert
          class="notice"
          type="warning"
          :closable="false"
          title="密码已重置，请先设置新密码"
        />
        <el-form-item label="账号">
          <el-input v-model="form.username" disabled />
        </el-form-item>
        <el-form-item label="新密码">
          <el-input
            v-model="changeForm.newPassword"
            data-testid="oms-login-new-password-input"
            type="password"
            show-password
            autocomplete="new-password"
            @keyup.enter="onChangePasswordSubmit"
          />
        </el-form-item>
        <el-alert
          v-if="errorText"
          class="notice"
          type="error"
          :closable="false"
          data-testid="oms-login-error"
          :title="errorText"
        />
        <el-button
          type="primary"
          :loading="loading"
          class="submit"
          data-testid="oms-login-change-password-submit"
          @click="onChangePasswordSubmit"
        >
          设置新密码
        </el-button>
      </el-form>
      <el-form v-else label-position="top" @submit.prevent="onVerifySubmit">
        <el-alert
          v-if="challenge"
          class="notice"
          type="info"
          :closable="false"
          data-testid="oms-login-verify-target"
          :title="`验证码已发送至 ${challenge.targetMasked}（${challenge.channel === 'EMAIL' ? '邮箱' : '短信'}）`"
        />
        <el-form-item label="验证码">
          <el-input
            v-model="verifyForm.code"
            data-testid="oms-login-verify-code-input"
            autocomplete="one-time-code"
            @keyup.enter="onVerifySubmit"
          />
        </el-form-item>
        <el-alert
          v-if="errorText"
          class="notice"
          type="error"
          :closable="false"
          data-testid="oms-login-error"
          :title="errorText"
        />
        <el-button
          type="primary"
          :loading="loading"
          class="submit"
          data-testid="oms-login-verify-submit"
          @click="onVerifySubmit"
        >
          验证并登录
        </el-button>
      </el-form>
      <div v-if="!realMode" class="demo">
        <p>演示账号（密码统一 mock1234）：</p>
        <p v-for="item in demoAccounts" :key="item.username">
          <el-link
            type="primary"
            :data-testid="`oms-login-demo-account-${item.username}`"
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

/* OMS 客户自助：费用/余额数字等宽、时间线与状态呈现 */
.tl-step{font-weight:600;color:var(--fs-navy-900)}
.tl-arrow{color:var(--fs-navy-300)}
.anomaly-text{color:var(--fs-exception);font-weight:700}
.secret{font-variant-numeric:tabular-nums;word-break:break-all}
.codes{font-variant-numeric:tabular-nums}
.full-width{width:100%}

/* 登录页：高级灰底+深蓝标题，卡片圆角与主按钮胶囊（tokens 全局层） */
.login-page{background:linear-gradient(180deg,#dbe7f2,var(--fs-bg))!important;padding:24px;box-sizing:border-box}
.login-card{border-radius:var(--fs-radius-card)!important;max-width:calc(100vw - 48px)}
.login-card .title{color:var(--fs-navy-900);font-weight:800}
.login-card .subtitle{color:var(--fs-text-secondary)}
.login-card .submit{min-height:48px;font-size:15px}
</style>
