# QA 核验报告 · 第 49 轮：B10 页面卷转化第二批（G3/G4）+ run-all WITH_E2E 接入

- 核验对象：B10 路线图 G3（WMS 入库/库存：TC-WP03-006 目标库位选择器腿 + 异常件队列页全量）/ G4（OMP 计费页：TC-WP09-005 账单生成日期选择器腿 + 费用项 dispositionAction 输入），及 `qa/automation/run-all.sh` 的 `WITH_E2E=1` 接入形态。口径依据 = 用例库 TC-WP03-006 / TC-WP09-005 + 规格 §9.1（日期选择器复刻勿学）+ §10.1 异常必有落点 + D0010 处置计费动作绑定 + `qa/e2e/README.md` 路线图。
- 基线提交：main `51771f1`（merge: QA 第48轮 E2E 冒烟解锁 + B10 G1/G2）；核验分支 `qa/b10-e2e-batch2`（自 main 切出，只写 `qa/`）。D-48-01 fixme 腿本轮未碰（修复包并行中）。
- 结论：**G3/G4 转化落地，新绿 4 例；发现 S2 缺陷 2 项 D-49-01 / D-49-02**（见 §4），断言按正确行为保留、`test.fixme` 隔离待 Frontend 修复/建面；`WITH_E2E=1` 可选段落地（默认关）。E2E 全量 18 例 15 绿 3 fixme。

## 1. 做了什么

1. **G3 转化** `qa/e2e/tests/wms-b10-g3.spec.ts`（4 例）：异常件队列页全量 3 例绿——① 登记入队 → 详情留痕 → 处置出清回读（登记弹窗落点库位选择器只列启用库位、种子 KW01/KW02 在列；详情抽屉单据 + 留痕表回显；确认处置选项由 EXCEPTION_PARCEL 面配置集动态下发四内置态，选 EXC_RESTORED 关闭后未出清队列消失、已出清筛选回读在册）；② 类型筛选互不串扰（DAMAGED 件筛缺货不含、筛破损含）；③ 未选落点库位登记被拦截（校验原文落弹窗错误区、弹窗不关、队列无此件——异常必有落点页面证据）。TC-WP03-006 目标库位选择器腿暴露缺陷 D-49-01，fixme 隔离。
2. **G4 转化** `qa/e2e/tests/omp-b10-g4.spec.ts`（2 例）：费用项 dispositionAction 面 1 例绿（新建费用项默认计费变量下无计费动作标识输入 → 选 DISPOSITION_QTY 条件出现 → 空置保存必填拦截弹窗不关 → 填 `DISPOSED_QTY` 保存真落库、列表行回读名称 + 动作标识 → 再开新建切回件数输入消失）。TC-WP09-005 日期选择器腿暴露缺陷 D-49-02，fixme 隔离。
3. **WITH_E2E 接入** `qa/automation/run-all.sh`：新增可选段——`WITH_E2E=1` 时在 Playwright API + Cucumber 后停 dev 后端（两栈不并行全量），追加调用 `qa/e2e/run-e2e.sh`（独立栈、独立报告），E2E 失败同样使 run-all 非零退出；默认关。评估依据：E2E 从零全栈实测约 7 分 40 秒（后端构建/种子/三端生产构建约 4 分 40 秒 + Playwright 本体 3.0 分钟），显著拉长收尾门，夜间回归（Jenkins 分工提案）再考虑默认开——与 e2e README 原建议形态一致。
4. **文档同步**：`qa/e2e/README.md` 当前状态/路线图 G3·G4 状态/run-all 接入形态更新；FEATURE-MAP B10 行 + 第 49 轮落地注记；`qa/automation/README.md` e2e 行、一条命令运行段与第 49 轮条目。
5. **收尾门**：`qa/e2e/run-e2e.sh` 从零全栈（冒烟 + G1 + G2 + G3 + G4）+ `WITH_E2E=1 qa/automation/run-all.sh` 从零严格模式（Cucumber 336 不回退 + WITH_E2E 互扰验证一条命令实跑）。

## 2. 测试数字原文

- E2E 从零全栈（`cd qa/e2e && ./run-e2e.sh`，专用 PG reset → 后端严格模式探针 401 → 三端构建 → 真浏览器）：`Running 18 tests using 1 worker` → `3 skipped`（D-48-01 / D-49-01 / D-49-02 fixme）/ `15 passed (3.0m)`，尾行 `E2E ALL PASS`，全程 `real 7m40.002s`。构成：冒烟 3 + G1 4 绿 1 fixme + G2 4 + G3 3 绿 1 fixme + G4 1 绿 1 fixme。本批新例首跑即绿（G4 费用项 27.3s、G3 异常件三例 17.3s/13.0s/8.7s）。
- WITH_E2E 收尾门（`WITH_E2E=1 ./run-all.sh` 从零严格模式，无令牌探针 401）：Playwright API `21 passed (11.2s)`；Cucumber 首跑 `336 scenarios (1 failed, 335 passed)` / `3706 steps (1 failed, 3 skipped, 3702 passed)`——唯一失败为 announcements 卷「为客户一新建子账号并登录」步 5000ms 超时（`function timed out, ensure the promise resolves within 5000 milliseconds`），时值并行包同机争抢共享 CPU；E2E 段同命令续跑 `15 passed (1.2m)` / `3 skipped`，尾行 `E2E ALL PASS`，run-all 因 Cucumber 失败正确非零退出（`AUTOMATION FAILED`，exit=1，失败传播验证成立），全程 `real 22m12.180s`。
- Cucumber 复跑收尾门（`./run-all.sh` 从零严格模式，探针 401）：Playwright API `21 passed (6.7s)`；Cucumber `336 scenarios (336 passed)` / `3706 steps (3706 passed)`，尾行 `AUTOMATION ALL PASS`，exit=0，全程 `real 12m45.086s`。与基线同数（本轮未改 Cucumber 场景），零回退；首跑超时判定为环境争抢 flake（同场景复跑绿、断言未改、超时未放宽）。

## 3. 覆盖

- **TC-WP03-006**：内核事实（跨区转质量 / TRANSFER_OUT+IN 两条流水 / 不收费）既有 Cucumber wp03 卷全转；本轮选择器腿转化但暴露缺陷 D-49-01（fixme 隔离）——006 维持内核全转 + 选择器腿待 Frontend 建页，WP-03 卷口径不变。
- **异常件队列页**：登记落点必填与启用库位选择、入队/详情留痕/类型与状态筛选/配置集处置出清——REST 腿既有 exception-disposition 卷覆盖，本轮补页面级全链证据（规格 §10.1）。
- **费用项 dispositionAction**：D0010 绑定面的条件呈现/必填拦截/保存回读页面证据；金额腿既有 Cucumber wp08/wp09 覆盖。
- **TC-WP09-005**：按勾选生成 REST 面既有全转；日期选择器腿转化但暴露缺陷 D-49-02（fixme 隔离）——005 维持部分转，WP-09 卷口径不变。
- **登记（非缺陷）**：异常件登记选择器「停用库位排除」夹具腿未造——受 FEATURE-MAP 既有纪律「不在种子仓新建库区/库位」约束（种子目录解析漂移教训），本轮只断启用库位在列；停用排除的服务端/目录口径由 locations/business 端点与前端 enabled 过滤代码在册，待隔离仓夹具批次补腿。

## 4. 缺陷

### D-49-01（S2）：TC-WP03-006 选择器腿——移库菜单在、页面不存在

证据：菜单目录 `wms.internal.transfer`（移库，`/internal/transfer`，menu-catalog.tsv 与前端 mock 菜单均在册），WMS 路由表无此路径、落 PlaceholderView 占位页；StockView 六 tab（产品/箱/库位/流水/调整/盘点）无移库面，全仓前端无目标库位选择器。REST 面 `POST /api/wms/inventory/transfers` 存在且内核已转化。故为**页面面缺失**：仓库操作员在 WMS 无移库入口（跨正品/次品区转质量的页面路径不存在），路线图「主体就绪」登记与实现现状不符，本轮更正。

处置：QA 不改实现；转化用例断言按正确行为保留并 fixme 隔离，Frontend 建 `/internal/transfer` 页（目标库位选择器预期 testid `wms-transfer-target-location-select`、只列启用库位且排除系统虚拟位）后验收 = 去 fixme 转绿。不得改断言迁就现状。

### D-49-02（S2）：TC-WP09-005 日期腿——应收账单页 mock-only、无生成日期选择器

证据：`BillsView.vue` 无 real 模式分支（不读 `isRealApiMode`），生成/审核/核销/废弃/导出全走 shared 本地 mock 规则与 `MOCK_BILLS`/`MOCK_FEE_DOCUMENTS` 演示数据——real 栈下页面呈现演示账单（如 `BL#26112500`）冒充真实数据；且生成区只有客户选择 + 账单号输入，无账单生成日期选择器，规格 §9.1「账单生成的日期选择只允许选过去日期（实测 UI 怪癖，复刻勿学）」的复刻口径（允许选当日、文本填入真实更新内部值）无页面面可断。账单生成 REST 面存在且 Cucumber 已转化。故为**页面未接 real + 日期面缺失**，演示数据冒充真实数据一并计入本缺陷。

处置：QA 不改实现；转化用例断言按正确行为保留并 fixme 隔离，Frontend 接 real（账单列表/生成走契约端点）+ 补生成日期面（预期 testid `omp-bill-generate-date-picker`、允许选今日、文本填入更新内部值）后验收 = 去 fixme 转绿。不得改断言迁就现状。

## 5. 未做与阻塞

- 无阻塞。S2 缺陷 2 项（D-49-01 / D-49-02，fixme 隔离，套件整体绿）；D-48-01 本轮未碰（修复包并行中）。
- B10 G5–G7 未转化（G5 OMS 预警呈现、G6 主数据下拉、G7 TC-WP10 页面集其余），路线图见 `qa/e2e/README.md`。
- `WITH_E2E` 默认开未做（评估结论：默认关、夜间回归再议，见 §1.3）。

## 6. 需要谁接什么

- **总控**：集成 `qa/b10-e2e-batch2` 入 main；D-49-01/D-49-02 修复排期（Frontend 建移库页、账单页接 real + 日期面）；B10 G5 起后续批次排期。
- **Frontend**：修复 D-49-01 / D-49-02，验收 = 去 fixme 后对应两例转绿。
- **Backend / Infra**：无动作（两缺陷 REST 面均已存在）。

## 落档证据

本轮定案/发现同步落档：本报告（`qa/reports/`）+ FEATURE-MAP 第 49 轮落地注记与 B10 行 + `qa/e2e/README.md` 路线图 G3/G4 状态与 WITH_E2E 接入形态 + `qa/automation/README.md` 第 49 轮条目；缺陷 D-49-01/D-49-02 在转化用例注释、e2e README 路线图与本报告 §4 三处互引。
