# automation — QA 自动化测试工程（Playwright + Cucumber）

统一口径（AGENTS.md §5）：QA 自动化用 **Playwright**（API 集成 + 浏览器 E2E + HTML 报告）；
业务场景回归按用户 2026-12-06 定调走 **Cucumber（BDD/Gherkin）**——用例库 182 条本就是
场景式写法，可逐条转 feature。调度分工（GitHub Actions 提交级 CI / Jenkins 夜间全量）
见 `qa/config/Jenkins分工提案.md`（提案，待确认）。

**当前状态（2026-12-07，自动化奠基包）**：工程已建成并从零实跑通过——
Playwright API 套件 12 例 + Cucumber feature 1 份（3 场景 / 13 步），一条命令全量绿
（`AUTOMATION ALL PASS`）。182 条用例尚未全转，规划见 `regression/FEATURE-MAP.md`。

## 一条命令运行

```bash
cd qa/automation
npm install          # 首次
./run-all.sh         # 全量：重置 dev 库 → 起后端+种子 → API 套件 → Cucumber → 停服务
```

- 全量模式复用仓库 `scripts/dev-db.sh` / `scripts/dev-up.sh`（不改它们），
  后端在 :8080 以 dev+devseed profile 启动，种子坐标读 `/tmp/fleex-dev-seed.env`。
- 已有服务在跑时：`SKIP_SERVER=1 ./run-all.sh`（地址可用 `FLEEX_API_BASE` 覆盖）。
- 分开跑：`npm run test:api`（Playwright）、`npm run test:bdd`（Cucumber）——
  两者都要求后端+种子已启动。
- 前置：Node ≥ 20；全量模式另需 JDK 21 / Maven（与 `scripts/dev-up.sh` 同要求）。

## 报告

| 报告 | 位置 |
|---|---|
| Playwright HTML | `playwright-report/index.html`（JSON 机读：`test-results/api-results.json`） |
| Cucumber HTML / JSON | `regression/reports/cucumber.html` / `cucumber.json` |

报告与 `node_modules/` 均在 .gitignore 内，不入库。

## 目录结构

| 路径 | 用途 |
|---|---|
| `api/` | Playwright API 集成测试：用 request 上下文打真后端 REST，蓝本 = QA 第 18 轮联合实跑场景 |
| `lib/` | **共享调用层**：`api-client.ts`（fetch 封装 + 造单辅助）、`seed-env.ts`（种子坐标加载）。Playwright 套件与 Cucumber step 共用，禁止两边各写一套口径 |
| `regression/features/` | Gherkin feature（中文，`# language: zh-CN`）+ `support/`（World）+ `step-definitions/` |
| `regression/FEATURE-MAP.md` | 用例库 182 条 → feature 文件的映射规划与已落地清单 |
| `regression/ts-bootstrap.cjs` | ts-node 进程级注册引导（见「选型」） |
| `fixtures/` | 本工程测试数据与场景坐标（`scenarios.ts`：D0007 演示坐标，出处 = `database/seed/dev-demo-dataset.md`；与 `database/fixtures/` 隔离） |
| `e2e/` | 浏览器 E2E（尚未落地：需 `npx playwright install` 浏览器内核，随 WP10 页面类用例批次 B10 接入） |
| `playwright.config.ts` / `cucumber.mjs` | 两套运行器配置（报告口径在此） |

## 覆盖（本轮）

- **API 套件 12 例**：健康检查；OMP 客户列表/详情、服务端分页（total 同口径、非法参数
  400 明示）、预警列表 + handle 回显；OMS 建单→提交成功、**D0007 两错误码**
  （400 + 错误码 + 金额明示）、出库列表账号隔离/未知账号 404；WMS 入库列表、
  出库处理队列与已出库列表分工。
- **Cucumber 1 feature / 3 场景**：`d0007-submit-gate.feature` —— D0007 提交门
  （对应 TC-WP06-003 / TC-WP06-004），与 API 套件同口径双轨。

## 选型

- **Cucumber 结合方式**：`@cucumber/cucumber`（cucumber-js）+ ts-node 直跑 TS step 定义，
  step 只调 `lib/` 的 fetch 客户端，不引 playwright-bdd。理由：本工程的回归主体是
  REST 场景而非浏览器交互，playwright-bdd 的生成层只增加间接性；Playwright 本体
  保留给 `api/`（request 上下文）与后续 `e2e/`（浏览器），三者职责不重叠。
- **ts-node 注册**：ts-node 10.x 的 `./transpile-only` 子路径未在其 package exports
  声明，Node ≥ 20 严格解析下经 cucumber 的 requireModule 加载会报
  `ERR_PACKAGE_PATH_NOT_EXPORTED`；改由 `NODE_OPTIONS=--require ./regression/ts-bootstrap.cjs`
  在进程启动时以主入口 `register()` 注册（编译口径在该文件一处写死）。见
  `package.json` 的 `test:bdd` 与 `regression/ts-bootstrap.cjs` 注释。

## 约定

- 预期金额一律读黄金数据集，禁止在测试代码里硬编码（AGENTS.md §7.2 第 3 条）。
  本轮 D0007 场景用的是**联调演示数据**坐标（`fixtures/scenarios.ts`，出处为种子
  数据集文档），不是黄金数据集；机制版黄金数据集经批准后，计费类 feature 按
  FEATURE-MAP 的 B5~B7 批次接入并逐条比对（§7.2 第 5 条）。
- 新增 feature 时同步更新 `regression/FEATURE-MAP.md` 的已落地清单与逐条编号。
- 本工程不取代前后端各自的单元测试（AGENTS.md §5）。
