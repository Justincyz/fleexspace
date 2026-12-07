/**
 * Cucumber 配置（@cucumber/cucumber，配置即默认 profile）。
 * 选型说明见 README「选型」节：cucumber-js + ts-node 直跑 TS step 定义，
 * step 定义复用 lib/api-client.ts 的共享调用层，与 Playwright API 套件同口径。
 * 路径均相对 qa/automation（运行 cwd）。
 */
export default {
  paths: ['regression/features/**/*.feature'],
  // ts-node 注册走 npm script 的 NODE_OPTIONS=--require ./regression/ts-bootstrap.cjs
  // （requireModule 按模块名解析、不吃相对路径；进程级钩子先于 step 文件加载）
  require: [
    'regression/features/support/**/*.ts',
    'regression/features/step-definitions/**/*.ts',
  ],
  format: [
    'progress',
    'html:regression/reports/cucumber.html',
    'json:regression/reports/cucumber.json',
  ],
  formatOptions: { snippetInterface: 'async-await' },
};
