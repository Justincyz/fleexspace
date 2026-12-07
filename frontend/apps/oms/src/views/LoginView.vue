<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { mockLogin } from '@fleex/shared'
import { saveSession } from '../session'

const router = useRouter()
const loading = ref(false)
const form = reactive({ username: 'musetest', password: 'mock1234' })

const demoAccounts = [
  { username: 'musetest', note: '客户管理员（全菜单、两仓）' },
  { username: 'musetestsub01', note: '子账号（子集菜单、仅自营仓）' },
  { username: 'disabled01', note: '已停用客户（登录被拒）' },
]

async function onSubmit() {
  loading.value = true
  try {
    const result = await mockLogin('oms', form.username, form.password)
    saveSession(result)
    ElMessage.success(`欢迎，${result.profile.displayName}`)
    await router.push('/home')
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '登录失败')
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="login-page">
    <el-card class="login-card">
      <h1 class="title">飞思博物流管理体系</h1>
      <p class="subtitle">OMS 客户端 · 第 0 波（Mock 接口层）</p>
      <el-form label-position="top" @submit.prevent="onSubmit">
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
      <div class="demo">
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
