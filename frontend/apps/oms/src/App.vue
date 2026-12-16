<script setup lang="ts">
import { elementPlusLocale } from '@fleex/ui-shell'
</script>

<template>
  <el-config-provider :locale="elementPlusLocale">
    <router-view />
  </el-config-provider>
</template>
