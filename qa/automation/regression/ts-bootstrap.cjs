/**
 * ts-node 注册引导（Cucumber requireModule 首项加载）。
 * 背景：ts-node 10.x 的 './transpile-only' 子路径未在其 package exports
 * 中声明，Node ≥ 20 的严格解析下经 ESM 配置加载会报
 * ERR_PACKAGE_PATH_NOT_EXPORTED；改走主入口 register() 编程式注册，
 * 编译口径（CommonJS + transpile-only）在此一处写死，与 tsconfig 对齐。
 */
require('ts-node').register({
  transpileOnly: true,
  compilerOptions: {
    module: 'commonjs',
    moduleResolution: 'node',
    target: 'ES2022',
    esModuleInterop: true,
  },
});
