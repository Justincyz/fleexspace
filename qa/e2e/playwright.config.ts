import { defineConfig, devices } from '@playwright/test';

/**
 * 浏览器 E2E 套件配置（B10 页面/UI 卷前置基建，2026-12-08）。
 *
 * 与 qa/automation 的 API/Cucumber 套件完全独立：本套件驱动真实浏览器
 * （Chromium）走三端前端页面，定位一律 data-testid（frontend/README §13，
 * 现行 1275 处），禁止文案/样式定位。
 *
 * 前置：三端静态站 + E2E 专用后端已启动（qa/e2e/run-e2e.sh 一条命令全量，
 * 含前后置；或 SKIP_STACK=1 打已在跑的 E2E 栈）。
 *
 * 端口（与 dev 8080 / API 套件严格口径栈错峰，见 README 资源隔离口径）：
 *   后端 18082、PG 15461（库 fleex_e2e）、OMP 站 5183、OMS 站 5184、WMS 站 5185。
 * 浏览器内核：FLEEX_E2E_CHROMIUM 显式指定时用之，否则用 Playwright
 * 自带 Chromium（run-e2e.sh 首次自动下载）。本机 /opt/meta-chromium 的
 * 定制构建要求其自身域策略、不能被通用启动参数驱动，不可作 E2E 内核。
 */
const chromiumExecutable = process.env.FLEEX_E2E_CHROMIUM || undefined;

export default defineConfig({
  testDir: './tests',
  timeout: 60_000,
  expect: { timeout: 15_000 },
  fullyParallel: false,
  workers: 1,
  forbidOnly: !!process.env.CI,
  retries: 0,
  reporter: [
    ['list'],
    ['html', { outputFolder: 'playwright-report', open: 'never' }],
    ['json', { outputFile: 'test-results/e2e-results.json' }],
  ],
  use: {
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
    launchOptions: chromiumExecutable ? { executablePath: chromiumExecutable } : {},
  },
  projects: [
    {
      name: 'omp',
      testMatch: /omp.*\.spec\.ts/,
      use: { ...devices['Desktop Chrome'], baseURL: process.env.E2E_OMP_BASE ?? 'http://localhost:5183' },
    },
    {
      name: 'oms',
      testMatch: /oms.*\.spec\.ts/,
      use: { ...devices['Desktop Chrome'], baseURL: process.env.E2E_OMS_BASE ?? 'http://localhost:5184' },
    },
    {
      name: 'wms',
      testMatch: /wms.*\.spec\.ts/,
      use: { ...devices['Desktop Chrome'], baseURL: process.env.E2E_WMS_BASE ?? 'http://localhost:5185' },
    },
  ],
});
