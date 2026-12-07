import vue from '@vitejs/plugin-vue'
import { defineConfig } from 'vitest/config'

export default defineConfig({
  plugins: [vue()],
  test: {
    environment: 'jsdom',
    setupFiles: ['./src/__tests__/setup.ts'],
    include: ['src/__tests__/**/*.test.ts'],
    // 与 OMP 统一（QA 第 17 轮 S3-2）：组件重挂载测试超时上限放宽至 15000ms。
    testTimeout: 15000,
  },
})
