# QA 核验报告 · 第 34 轮 — OMS 入库 real 全链转化

- **轮次/日期**：第 34 轮，2026-12-09
- **分支**：`qa/round34-oms-inbound`（自 main `164d205` 切出），本地提交、未推 GitHub
- **范围**：契约 OMS v1.0.14 三端点（客户维度列表 / 行级详情 / 差异客户确认）的自动化转化与独立核验；依据 = 契约 OMS v1.0.14 + backend/README §55 + frontend/README §30
- **结论**：**零缺陷（S1/S2/S3 均无）**；收尾门 `./run-all.sh` 从零严格模式全绿（见 §3）

## 1. 做了什么

新建自建核验卷 `qa/automation/regression/features/oms-inbound-real.feature`（4 场景）+ `step-definitions/oms-inbound.steps.ts`，`lib/api-client.ts` 新增三端点共享方法（`omsInboundList` / `omsInboundDetail` / `omsConfirmDiscrepancy`），`support/world.ts` 新增本卷场景状态字段。造链动作（建单/提交/OMP 审核/WMS 收货/上架/状态同源断言）复用 WP-04 卷既有 step 原文，不另写一套。全程只写 `qa/`，未改 backend/frontend/contracts 源码，未动黄金数据集。

四场景与核验面：

| 场景 | 核验内容 | 结果 |
|---|---|---|
| OMS 入库全链逐节点回读 | 建单→提交→审核→少收收货（预报 10 实收 7）→ OMS 详情回读（状态 RECEIVED、行三量 10/7/0、差异 SHORTAGE 差 3 / PENDING_CONFIRM）→ 客户确认（回执 CONFIRMED、详情跟随）→ 上架完成 → OMS 详情 COMPLETED（10/7/7）+ OMS 状态端点与 WMS 同源 | 通过 |
| OMS 入库列表筛选与服务端分页 | 关键字（跟踪号前缀/单号/小写不敏感）总数、状态筛选（PENDING_REVIEW / DRAFT 各命中 1 且单据对应）、仓库筛选（种子仓 2 / 不存在仓 0）、创建时间窗（当前窗 2 / 历史窗 0）、服务端分页（size=1 两页各 1 条、单据不同、合集恰为双单、total=2） | 通过 |
| OMS 入库客户范围隔离与越权拒绝 | 他客户（devcust2）列表以本单关键字查询总数 0；自报 `customerId=演示客户ID` 仍 0（服务端忽略自报参数）；他客户查详情 404 `NOT_FOUND`「入库单不存在」；他客户确认本单差异 404 `NOT_FOUND`「差异记录不存在」；本客户查不存在单据详情 404 | 通过 |
| 差异重复确认 409 原文 | 首确认 200 CONFIRMED → 再次确认 409 `ILLEGAL_STATE_TRANSITION` + 文案「差异记录已处理，不可重复确认」 | 通过 |

断言口径：列表断言以场景专属关键字隔离后取服务端 `total` 与命中项，不依赖种子存量单据绝对计数；行三量以本场景单据实数断言；金额不涉及（本卷无计费面）。

**基础设施修正（本轮唯一非新增改动）**：`feeitem-hit.steps.ts` 的 `@r32balance` Before/After 钩子补显式 `timeout: 30_000`。两钩子经 DbTool 子进程（JVM 冷启动 + 单文件源码编译）访问数据库，`runSql` 本身允许 60 秒；钩子停留在 Cucumber 默认 5 秒时，本轮前两次 run-all 收尾门均红于 Before 钩子同一位置（R32-01 场景本体未跑）。与 `warning.steps.ts` 对 DbTool 类 step 给 30~60 秒显式超时的既有惯例对齐；快照/还原语义与全部断言一字未动。修正后定点复跑 `@r32balance` 卷：`4 scenarios (4 passed)` / `93 steps (93 passed)`。

## 2. 测试数字原文

- 类型检查：`npx tsc --noEmit` 无错误；Cucumber dry-run：`265 scenarios` / `2885 steps`，无未定义步、无重复步。
- 定点复跑（钩子修正验证）：`4 scenarios (4 passed)` / `93 steps (93 passed)`。
- **收尾门（最终跑，2026-12-09）**：`./run-all.sh` 从零、严格模式（探针 401 通过）——Playwright `21 passed (27.0s)`；Cucumber `265 scenarios (265 passed)` / `2885 steps (2885 passed)`；**`AUTOMATION ALL PASS`**（exit=0）。基线（第 32 轮）261 场景 / 2845 步 → 265 / 2885，只增不减（+4 场景 / +40 步，与本卷勾稽一致）；Playwright 21 不减。
- 本卷 4 场景在收尾门之前的两轮全量跑中亦全部通过（逐场景回读 cucumber.json 确认）。

## 3. 覆盖

- 任务点名四面全覆盖：全链逐节点 OMS 回读（含行三量跟随）、列表筛选五维服务端行为（状态/仓库/关键字/时间窗/分页）、越权面（列表不可见 / 自报参数无效 / 详情与确认 404）、重复确认 409 原文。
- 对应关系：本卷为后端 §55 接续登记的转化候选，用例库无专属 TC 编号；依据逐项登记于 feature 文件头（契约 OMS v1.0.14 + backend/README §55 + frontend/README §30）。

## 4. 未做与阻塞

- **缺陷：零（S1/S2/S3 均无）**，无阻塞。
- 环境事件（如实登记，非缺陷）：
  - 本轮运行环境一度重启（/tmp 清空）；重启后冷启动下 run-all 两度止于员工自举——DevSeedRunner 装载完成（02:15:19 写种子坐标文件）晚于 dev-up 健康检查通过点，bootstrap 读不到 `/tmp/fleex-dev-seed.env`。竞态位于既有脚本层（run-all/dev-up 时序），预热后恢复；建议总控酌定是否给 dev-up 增加「等待种子坐标文件落盘」或给 run-all 自举步加等待重试（属 scripts/ 范围，本轮未动）。
  - 收尾门前三跑各有一例 5 秒 step 超时、随机落于不同卷（d0007 建单步、预警聚合等待步、TC-WP01-004 会话装配读取步、@r32balance 钩子），与并行包构建（vite build / surefire）的机器负载峰值同期；其中钩子一项已按既有惯例做基础设施修正（见 §1），其余定性环境抖动，最终收尾门全绿。
- 本卷未覆盖：OMS 入库列表的 `size` 越界 400、`createdFrom > createdTo` 400、账号不存在 404 三腿已由后端 `OmsInboundFacesTest` 单测钉住（backend/README §55），本轮未重复转场景；如需 REST 层全覆盖可下轮补转。

## 5. 需要谁接什么

- **总控**：集成 `qa/round34-oms-inbound` 分支。第 30–34 轮以来 OMS 入库面（后端三端点 + 前端 real 升级 + 本轮转化）至此闭环，无遗留欠项。
- **Backend/Infra（建议项，非阻塞）**：run-all 自举竞态（种子坐标文件落盘晚于健康检查）如需根治，在 scripts/dev-up.sh 或 run-all.sh 侧加等待；本轮仅登记，未动 scripts/。
- 其余：无（收尾门后后端服务已由 run-all 停净，隔离造数全走真实业务链、无种子数据污染）。
