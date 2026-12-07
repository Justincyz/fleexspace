import vue from '@vitejs/plugin-vue'
import { defineConfig } from 'vitest/config'

export default defineConfig({
  plugins: [vue()],
  test: {
    environment: 'jsdom',
    setupFiles: ['./src/__tests__/setup.ts'],
    include: ['src/__tests__/**/*.test.ts'],
    // QA 第 17 轮 S3-2：重挂载组件测试在整树并发高负载下偶发默认 5000ms 超时假红，
    // 放宽至 15000ms（仅超时上限，不改任何断言）。
    testTimeout: 15000,
  },
})
