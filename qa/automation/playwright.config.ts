import { defineConfig } from '@playwright/test';

/**
 * Playwright API 回归套件配置（AGENTS.md §5：QA 自动化统一用 Playwright）。
 * 本套件只用 request 上下文打真后端 REST，不需要浏览器内核
 * （npx playwright install 可跳过；e2e/ 浏览器套件落地时再装）。
 *
 * 前置：dev 后端 + 演示种子已启动（scripts/dev-up.sh --seed），
 * 或用 qa/automation/run-all.sh 一条命令全量跑（含前后置）。
 */
export default defineConfig({
  testDir: './api',
  timeout: 30_000,
  expect: { timeout: 10_000 },
  fullyParallel: false,
  workers: 1,
  forbidOnly: !!process.env.CI,
  retries: 0,
  reporter: [
    ['list'],
    ['html', { outputFolder: 'playwright-report', open: 'never' }],
    ['json', { outputFile: 'test-results/api-results.json' }],
  ],
  use: {
    baseURL: process.env.FLEEX_API_BASE ?? 'http://localhost:8080',
  },
});
