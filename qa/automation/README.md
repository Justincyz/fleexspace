# automation — QA 自动化测试工程（Playwright + Cucumber）

统一口径（AGENTS.md §5）：QA 自动化用 **Playwright**（API 集成 + 浏览器 E2E + HTML 报告）；
业务场景回归按用户 2026-12-06 定调走 **Cucumber（BDD/Gherkin）**——用例库 182 条本就是
场景式写法，可逐条转 feature。调度分工（GitHub Actions 提交级 CI / Jenkins 夜间全量）
见 `qa/config/Jenkins分工提案.md`（提案，待确认）。

**当前状态（2026-12-08，B9 批次 WP-02 卷落地）**：套件已全面改走**令牌鉴权**并以
**严格模式（legacy-header-mode=false）为默认运行口径**——Playwright API 套件
21 例 + Cucumber feature 10 份（186 场景 / 2010 步），`./run-all.sh` 从零一条命令
严格模式全量绿（`AUTOMATION ALL PASS`）。**WP-02 卷 10 条已落地 8 场景**
（B9 批次：FEATURE-MAP 规划估数 11 条、用例库实有 10 条，按实有转化
8 场景——**全转 1（007★ 入库单号三端同源）+ 部分转 6（001 编码唯一/
停用全转、业务下拉腿留 B10，停用仓建单不拦登记观察；002 API Key
产物只读回读代偿 + ceshi 不生成，代码唯一腿已由 TC-WP01-012 覆盖；
003 重复 SKU 拦截，改码/删除/停用无端点；004 审核初始状态两类
客户 + SKU 客户内唯一 D0006，审核动作面无端点；006 尺寸必填逐项
点名，导入腿口径转化；009 区类型/库位映射 + 虚拟库位在册，删除/
业务可选面无端点）+ 未转 3（005 组合 / 008 箱型 / 010 店铺，均
服务层独有、无 REST 面）**；隔离客户管理员设备信任以 lib/db 的
WP-02 夹具补行（登录与断言全走 REST）；逐条勾稽与缺口登记见
FEATURE-MAP B9 批次落地注记）。**WP-01 卷 16 条已落地 14 场景**
（B8 批次：FEATURE-MAP 规划估数 23 条、用例库实有 16 条，按实有转化
14 场景——**全转 4（005★ 直链服务端拦截、007★ 个人中心本人回显、
010★ 停用拦截+会话失效、013 EUR 原生三腿）+ 部分转 5（001 权限树
OMP/WMS 两树展开钉死 418/509、OMS 树无 REST 面；004★ 范围收窄效果
经 /me 断言、设置腿夹具代偿；006 下单守卫腿、UI 三腿留 B10；012
软删腿无端点；015 审计只读回读）+ 未转 7（002/003/008/009/011/
014/016 均为服务层独有、无 REST 面）**；子账号以 lib/db 的 WP-01
夹具组落库造形（复制管理员哈希+设备信任）、登录与断言全走 REST；
逐条勾稽与缺口登记见 FEATURE-MAP B8 批次落地注记）。**WP-09 卷 15 条已落地**
（B7 批次：FEATURE-MAP 规划估数 20 条、用例库实有 15 条，按实有转化
15 场景——**全转 11 + 结构转 1（TC-WP09-001★，90210 金额锚待黄金
批准）+ 部分转 3**（005 日期选择器腿留 B10、007 OCR 腿无 REST 面、
008 操作日志腿无查询端点）；本卷断言核心为收口恒等：试算=实扣=
余额扣减、D0008 行级 4 位舍入三值恒等、账单总额=所含费用单结算
之和、核销状态 OMS/OMP 逐项对账、余额流水逐笔可复算；逐条勾稽与
缺口登记见 FEATURE-MAP B7 批次落地注记）。**WP-08 卷 41 条已收官**
（B6 批次落地 21 场景；第 27 轮在物流费端点补齐包（backend/README §40，
契约 OMP v1.0.11 / OMS v1.0.11）落地后补转 +31 场景——未转 21 条全部
转化、部分转 12 条中 11 条行为/命中腿补齐：**全转 24 + 结构转 16 +
部分转 1（028 分隔符变体为 REST 垫片限制）+ 跨卷结构转 1
（TC-WP07-010）**，逐条勾稽见 FEATURE-MAP 第 27 轮补转收官注记）；
计费金额仍受机制版黄金数据集批准门，只断痕迹构成/落档/行构成与
相对关系。
**WP-07 卷 25 条已收官**（B5 批次
落地 20 场景；第 26 轮在计费侧端点补齐包（backend/README §39）落地后补转
+8 场景——011 装柜腿、018~021 仓租四条、023 设值腿、024、025 全部销项：
全转 14 条 + 结构转 8 条——计费金额待机制版黄金数据集批准、只断行结构/
计费量/落档/痕迹 + 部分转 1 条（013 有凭证腿，缺口②换标作业记录落点待
WP-10 工作站）；010 留 B6 跨卷、012 已由 wp05-012 覆盖结构；逐条勾稽见
FEATURE-MAP 第 26 轮补转收官注记）。**WP-03 卷 12 条已收官**：B4 批次
落地 11 场景（全转 10 + 部分转 1）；第 25 轮补转 TC-WP03-008（库存调整端点
已由 Backend 补齐，backend/README §36）——**全转 11 条 + 部分转 1 条**
（TC-WP03-011 处置出仓腿维持登记：`disposeDefective` 无生产调用方、退件
处置枚举无退回/转售项，REST 不可达，见 FEATURE-MAP 第 25 轮收官注记）；
账本行/流水/盘点行回读已全部切换 REST（库位库存/流水列表/盘点详情端点），
DbTool 在本卷仅余 008 的零量守卫夹具（直落即清，登记见 FEATURE-MAP）。182 条用例尚未全转：WP-06 卷
12 条已全转（TC-WP06-005 于第 20 轮补转，夹具 = 种子客户三；其 (b) 段
运行时授信第 26 轮已由 DbTool 直写切换为授信 REST 端点（计费侧端点补齐
包落地后），DbTool 直写退役，feature 头部注记已同步）；**WP-05 卷 15 条已全转**
（B2 批次先行 11 条 / 13 场景；TC-WP05-002 与 TC-WP05-012/013/014 的
前置缺口——种子仅次品夹具（backend/README §28）、转运单 REST 端点
（§30）——到位后于第 22 轮收官补转 +4 场景）；**WP-04 卷 18 条已全转**
（B3 批次：第 23 轮落地 20 场景、全转 14 条 + 部分转 4 条；第 24 轮
收官补转 002/015/016/017 的缺口腿与 004 终态腿——五处 REST 端点已由
Backend 补齐（backend/README §34），wp04 feature 共 24 场景；同轮
TC-WP04-010 补入 D-23-01 质量↔库区守卫断言与 O-23-01 分质量复核，
两项均经复验销项；明细见 FEATURE-MAP 与 QA 第 24 轮报告）。

## 鉴权口径（安全轮）

- 业务请求一律带 `Authorization: Bearer <token>`，不再自报 `X-Tenant-Id`；
  OMS 调用保留 `account` 参数与令牌账号核对（不一致 403 FORBIDDEN）。
- 令牌经三端登录端点签发：OMS `POST /api/oms/auth/login`、员工
  `POST /api/omp|wms/auth/login`（登录仍带 `X-Tenant-Id` 仅作租户定位）；
  员工令牌跨 OMP/WMS 通用。调用层集中在 `lib/auth.ts`，两套件共用。
- OMS 单步 `/login` 已收敛多阶段口径（未信任设备只回
  `stage=VERIFICATION_REQUIRED`、无令牌）：种子为演示账号预置了固定
  deviceId 的设备信任，`loginOms` 带该 deviceId（优先读种子 env 的
  `OMS_DEVICE_ID`，缺失时以常量 `dev-automation-device` 兜底）调
  `/login` 并断言 `stage=SUCCESS` 后取令牌（口径见 backend/README §24）；
  员工登录不带 deviceId，不受影响。
- 凭据：OMS 演示账号密码见 `fixtures/scenarios.ts` 的 `DEMO_CREDENTIALS`
  （出处 `database/seed/dev-demo-dataset.md`，仅本机 dev 演示库）；
  员工账号种子不建，由 `bootstrap-employee.mjs` 自举（见下），凭据经
  `/tmp/fleex-qa-employee.env` 传递（`lib/employee-env.ts`）。
- **严格模式是默认口径**：`run-all.sh` 全量模式在自举后以
  `FLEEX_SECURITY_LEGACY_HEADER_MODE=false` 重启后端，并以「无令牌请求回
  401」探针把关，未生效直接失败退出。`legacy-header-mode` 开关只作排障
  注记：dev profile 默认开它是为了人工联调过渡，自动化不得依赖开态跑绿；
  `api/auth.spec.ts` 的前两例就是严格口径守卫（开态下必红）。

## 一条命令运行

```bash
cd qa/automation
npm install          # 首次
./run-all.sh         # 全量：重置 dev 库 → 起后端+种子（legacy 开态）
                     #   → 自举员工 → 严格模式重启 + 401 探针
                     #   → API 套件 → Cucumber → 停服务
```

- 全量模式复用仓库 `scripts/dev-db.sh` / `scripts/dev-up.sh`（不改它们），
  后端在 :8080 以 dev+devseed profile 启动，种子坐标读 `/tmp/fleex-dev-seed.env`。
- 已有服务在跑时：`SKIP_SERVER=1 ./run-all.sh`（地址可用 `FLEEX_API_BASE` 覆盖）。
  注意目标服务须已按严格模式启动且员工已自举，否则鉴权用例会红；
  对 legacy 开态的服务手动自举：`npm run bootstrap:employee`。
- 分开跑：`npm run test:api`（Playwright）、`npm run test:bdd`（Cucumber）——
  两者都要求后端（严格模式）+ 种子 + 员工凭据文件已就绪。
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
| `api/` | Playwright API 集成测试：用 request 上下文打真后端 REST，蓝本 = QA 第 18 轮联合实跑场景 + 安全轮/行级轮复核场景 |
| `lib/` | **共享调用层**：`api-client.ts`（fetch 封装 + 令牌口径造单辅助）、`auth.ts`（三端登录/登出 + 令牌缓存）、`seed-env.ts`（种子坐标加载）、`employee-env.ts`（自举员工凭据加载）。Playwright 套件与 Cucumber step 共用，禁止两边各写一套口径 |
| `bootstrap-employee.mjs` | 员工账号自举：legacy 开态下经 OMP 建角色/员工 + 两端登录验证，凭据写入 `/tmp/fleex-qa-employee.env`（幂等，已存在则只验登录） |
| `regression/features/` | Gherkin feature（中文，`# language: zh-CN`）+ `support/`（World）+ `step-definitions/` |
| `regression/FEATURE-MAP.md` | 用例库 182 条 → feature 文件的映射规划与已落地清单 |
| `regression/ts-bootstrap.cjs` | ts-node 进程级注册引导（见「选型」） |
| `fixtures/` | 本工程测试数据与场景坐标（`scenarios.ts`：D0007 演示坐标 + 演示凭据口径，出处 = `database/seed/dev-demo-dataset.md`；与 `database/fixtures/` 隔离） |
| `e2e/` | 浏览器 E2E（尚未落地：需 `npx playwright install` 浏览器内核，随 WP10 页面类用例批次 B10 接入） |
| `playwright.config.ts` / `cucumber.mjs` | 两套运行器配置（报告口径在此） |

## 覆盖（本轮）

- **API 套件 21 例**：健康检查；OMP 客户列表/详情、服务端分页（total 同口径、非法参数
  400 明示）、预警列表 + handle 回显；OMS 建单→提交成功、**D0007 两错误码**
  （400 + 错误码 + 金额明示）、出库列表账号隔离、account 与令牌不一致 403；
  WMS 入库列表、出库处理队列与已出库列表分工。
- **安全轮严格模式复验 6 例**（`api/auth.spec.ts`）：仅租户头/无头/伪造令牌 →
  401 SESSION_INVALID；登出后旧令牌失效；OMS 令牌打 OMP 端点 403；
  员工令牌跨 OMP/WMS 通用且 WMS 端可签发。
- **行级详情复核 3 例**（`api/details.spec.ts`）：WMS 入库详情回行（预报量与种子
  实物一致）、OMS 出库详情回行 + 跨客户 403、WMS 出库详情回行——第 19 轮行级
  联合复核并入本轮在此验真服务口径（前端接线侧由其单测覆盖）。
- **Cucumber 3 feature / 33 场景**：`d0007-submit-gate.feature` —— D0007 提交门
  （对应 TC-WP06-003 / TC-WP06-004），已随共享调用层改走令牌口径，与 API 套件双轨；
  `wp06-abnormal-intercept.feature`（B1 批次，13 场景）—— WP-06 异常落点与截单：
  未分区/超段落异常不锁库存（001/002）、改址重提（001）、截单三阶段闭环与
  回库上架回原库位（006/007）、硬排除四路（008）、取消矩阵（009）、停用
  在途标记续作业（010）、异常跨停用周期出清（011）、超段取消回基线（012）、
  无报价方案客户门槛（005，第 20 轮补转 2 场景）；库存/费用断言一律相对场景基线；
  `wp05-outbound-chain.feature`（B2 批次 13 场景 + 第 22 轮收官补转 4 场景，
  共 17 场景）—— WP-05 一件代发出库全链：截断确认协议（001）、仅次品
  不可选品（002，第 22 轮补转）、不足量规则波次真实原因（003）、规则波次
  同 SKU 合并与手动波次（004）、波次异常三段处置（005）、复核双路径同
  口径（006）、★未复核硬拦截（007）、复核双通道首次扫码（008）、称重
  口径（009）、拆包与 OMS 包裹维度（010）、改渠道面单必填（011）、转运
  计费留痕基数（012，第 22 轮补转，只断结构与基数）、★转运未收齐守卫
  （013，第 22 轮补转）、转运部分转运（014，第 22 轮补转）、服务商退件
  无人工入口（015）；计费金额不断言（黄金数据集未批准，只断费用单生成、
  计费重与留痕基数）。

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
- **严格模式启动方式**：环境变量 `FLEEX_SECURITY_LEGACY_HEADER_MODE=false`
  透传 `scripts/dev-up.sh`——Spring 属性优先级中 OS 环境变量高于
  application-dev.yml 的 profile 配置（实测：重启后无令牌请求由 200 变 401、
  启动日志无 legacy 开态警告）。不改仓库 scripts/，不复制启动逻辑。

## 约定

- 预期金额一律读黄金数据集，禁止在测试代码里硬编码（AGENTS.md §7.2 第 3 条）。
  本轮 D0007 场景用的是**联调演示数据**坐标（`fixtures/scenarios.ts`，出处为种子
  数据集文档），不是黄金数据集；机制版黄金数据集经批准后，计费类 feature 按
  FEATURE-MAP 的 B5~B7 批次接入并逐条比对（§7.2 第 5 条）。
- 新增 feature 时同步更新 `regression/FEATURE-MAP.md` 的已落地清单与逐条编号。
- 本工程不取代前后端各自的单元测试（AGENTS.md §5）。
