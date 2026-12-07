import { defineConfig } from 'vitest/config'

export default defineConfig({
  test: {
    environment: 'node',
    include: ['src/__tests__/**/*.test.ts'],
    // 与三端统一（QA 第 17 轮 S3-2）：超时上限放宽至 15000ms。
    testTimeout: 15000,
  },
})
