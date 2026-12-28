<script setup lang="ts">
import { computed } from 'vue'
import { useRoute } from 'vue-router'
import { isHiddenMenuPath } from '@fleex/shared'

const route = useRoute()
// D0017 B1 锁藏菜单直达路由：明示未开放，不落占位页口径
const notOpen = computed(() => isHiddenMenuPath(route.path))
</script>

<template>
  <div>
    <h2 class="page-title">{{ notOpen ? '功能未开放' : '功能建设中' }}</h2>
    <el-card>
      <el-empty :description="notOpen ? '功能未开放' : '功能建设中'" />
      <p v-if="notOpen" data-testid="omp-placeholder-not-open">
        该功能尚未开放（菜单已锁藏，权限节点保留）；待真实需求与字段级证据就绪后再建页。
      </p>
      <p v-else>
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
  color: var(--fs-text-secondary);
  font-size: 13px;
}

/* OMP 全页面收敛（2026-12-28）：页标题/次级文字/工具栏统一 tokens，只改样式 */
.page-title { color: var(--fs-navy-900); font-weight: 800; letter-spacing: .01em; }
.section-title { color: var(--fs-navy-900); font-weight: 700; }
.note, .hint, .muted, .form-note, .field-note { color: var(--fs-text-secondary); }
.toolbar { row-gap: 8px; }
.stat-card { border-radius: var(--fs-radius-card); }
.load-error, .dialog-error { border-radius: var(--fs-radius-panel); }
</style>
