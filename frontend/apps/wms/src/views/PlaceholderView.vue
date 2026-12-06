<script setup lang="ts">
import { useRoute } from 'vue-router'

const route = useRoute()
</script>

<template>
  <div>
    <h2 class="page-title">功能建设中</h2>
    <el-card>
      <p>
        页面 <code>{{ route.path }}</code> 已在菜单与权限树中就位，将在后续波次按规格实现。
      </p>
      <p class="muted">第 0 波范围：登录、应用壳、Mock 接口层。</p>
    </el-card>
  </div>
</template>

<style scoped>
.page-title {
  margin: 0 0 16px;
  font-size: 20px;
}
.muted {
  color: #8492a6;
  font-size: 13px;
}
</style>
