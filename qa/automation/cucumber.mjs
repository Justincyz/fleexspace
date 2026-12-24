/**
 * Cucumber 配置（@cucumber/cucumber，配置即默认 profile）。
 * 选型说明见 README「选型」节：cucumber-js + ts-node 直跑 TS step 定义，
 * step 定义复用 lib/api-client.ts 的共享调用层，与 Playwright API 套件同口径。
 * 路径均相对 qa/automation（运行 cwd）。
 */
export default {
  paths: ['regression/features/**/*.feature'],
  // D-64-01 已修复（backend §94 raiseIndependent 独立事务），
  // 第 65 轮去 @d64-01 隔离转绿。
  // D-68-01 已修复（backend §106），第 69 轮去 @d68-01 隔离转绿。
  // D-69-01 已修复（backend §107），第 70 轮去 @d69-01 隔离转绿。
  // D-71-01 已修复（backend §109），第 72 轮去 @d71-01 隔离转绿。
  // D-84-01 已修复（backend §119 三仓储 JPQL 补 ESCAPE），
  // 第 85 轮去 @d84-01 隔离转绿。
  // D-99-01 已修复（backend §132 行锁查询刷新托管实例），
  // 第 100 轮去 @d99-01 隔离转绿。
  // D-112-01 已修复（Infra 第四十支迁移放宽截单状态 check
  // 约束），第 113 轮去 @d112-01 隔离转绿。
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
