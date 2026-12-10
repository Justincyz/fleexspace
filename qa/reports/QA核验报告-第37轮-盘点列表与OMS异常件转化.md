# QA 核验报告 · 第 37 轮 — 盘点列表 + OMS 异常件面转化

- **轮次/日期**：第 37 轮，2026-12-09
- **分支**：`qa/round37-stk-omsexc`（自 main `04a7db7` 切出），本地提交、未推 GitHub
- **范围**：盘点单列表端点（backend/README §59，契约 WMS v1.0.19）+ StockView real 列表接线（frontend/README §35）；OMS 异常件只读面（backend/README §60，契约 OMS v1.0.16）+ OMS 异常件只读页（frontend/README §36）的自动化转化与独立核验；依据 = 规格 §10.1 + backend/README §59/§60 + frontend/README §35/§36 + 契约 WMS v1.0.19 / OMS v1.0.16
- **结论**：**零缺陷（S1/S2/S3 均无）**；收尾门 `./run-all.sh` 从零严格模式全绿（见 §2）

## 1. 做了什么

新建自建核验卷两卷：`qa/automation/regression/features/stocktake-list.feature`（5 场景）+ `step-definitions/stocktake-list.steps.ts`；`features/oms-exception-parcels.feature`（3 场景）+ `step-definitions/oms-exception.steps.ts`。`lib/api-client.ts` 新增七方法（`startStocktakeIn` / `listStocktakes` / `listStocktakesRaw` / `moveExceptionParcelToAbnormalZone` / `omsExceptionParcels` / `omsExceptionParcelDetail` / `omsExceptionParcelWrite`）；`support/world.ts` 新增两卷场景状态字段。造数（建品 / 入库上架 / 隔离仓）与登录复用 wp03/d0007 既有 step，不另写一套；异常件登记/处置复用 WMS 既有客户端方法。全程只写 `qa/`，未改 backend/frontend/contracts/database 源码，未动黄金数据集。

场景与核验面：

| 卷 / 场景 | 核验内容 | 结果 |
|---|---|---|
| 盘点 · 列表全量回读 + 筛选 | 场景三单（产品完成 / 产品取消 / 库位完成）窗内全量回读：总数 3、id 降序恰为三单、每行无 lines（单头集）、每行仓库 = 种子仓；status（COMPLETED=2 / CANCELLED=1 / IN_PROGRESS=0）、scopeType（PRODUCT=2 / LOCATION=1）、customerId（客户二 = 0）筛选逐项命中 | 通过 |
| 盘点 · 服务端分页 | size=2：第 0 页 2 条、第 1 页 1 条，两页 total 恒为 3、page/size 回显入参，合集恰为本场景三单（id 降序） | 通过 |
| 盘点 · 创建时间窗边界 | 以本单 createdAt 前后 ±1 小时窄窗（双闭）命中；未来窗（+1h~+2h）与 2020 历史窗总数 0；仅 from / 仅 to 单边窗均命中本单 | 通过 |
| 盘点 · 仓库隔离 | 隔离仓自建 + 仓内盘点保持进行中：种子仓窗内总数 0 且不含隔离单；隔离仓列表总数 1 且唯一单为本单、状态 IN_PROGRESS；取消后隔离仓 CANCELLED 筛选 = 1 | 通过 |
| 盘点 · 空集与守卫 | 客户二在种子仓窗内总数 0（空集形 {items:[],total:0,page,size} 完整）；缺 warehouseId → HTTP 400；不存在仓 → total=0；size=0 与 page=-1 → 400 VALIDATION_FAILED + 服务层原文「分页参数非法」 | 通过 |
| OMS 异常件 · 客户定界列表全形 | 五件造景（客户一待处理破损 / 客户一移异常区少件 / 客户一已恢复关闭 / 客户二破损 / 无主破损）：演示客户列表总数恰 3、id 降序恰为客户一三件；行全形逐字段（source=SITE_PARCEL、docNo 前缀、type/status/queue、仓库、customerId、trackingNo、productId、qty=1、registeredAt、dispositionCode=null）；每行落点 locationId + locationCode 非空，移区件落点 = 系统虚拟库位；status（PENDING=2 / CLOSED=1 / DESTRUCTION_PENDING=0）、type、warehouseId 筛选命中，不存在仓 0；分页 size=2 两页合集恰三件 total 恒 3；未来窗 0、倒置窗 400 VALIDATION_FAILED、size=0 400 VALIDATION_FAILED | 通过 |
| OMS 异常件 · 详情留痕与越权拒绝 | 移区件详情：落点 = 虚拟库位、defectiveLocationCode 非空、actions 恰 [REGISTER, MOVE_TO_ABNORMAL_ZONE]；关闭件详情：CLOSED + EXC_RESTORED + closedAt 非空、末段动作 CONFIRM_DISPOSITION；四路拒绝（客户一读客户二件 / 读无主件 / 客户二读客户一件 / 不存在 id）均 404 NOT_FOUND + 原文「异常件不存在」 | 通过 |
| OMS 异常件 · 只读面 405 | 列表 POST、详情 POST/PUT/DELETE 四路写方法均 HTTP 405（只读面钉，与契约仅 GET 两操作一致） | 通过 |

断言口径：两卷不使用种子仓存量绝对计数（种子仓在全套运行期持续有他卷单据流动）；以「演示客户 + 场景时间窗 [起点， 当前 +5 分钟]」圈定断言集并以身份集（id 集合与顺序）钉死，隔离仓腿另以自建仓全量断言；OMS 卷造景件以场景时间戳跟踪号前缀与五件登记顺序定位，关闭件的终态在详情断言。

**独立 REST 抽核（任务点名项，套件外单独执行，16/16 全过）**：以一次性脚本直打严格模式服务——盘点面：发起盘点后种子仓列表含本单、列表行无 lines、不存在仓 total=0、客户二筛选不含客户一单、未来窗不含本单 / 当前窗含本单、取消出清 CANCELLED；OMS 面：登记客户一 / 客户二 / 无主三件，演示客户列表含本客户件、不含他客户件与无主件，行落点 locationId=2 / locationCode 非空，他客户与无主件详情均 404 NOT_FOUND「异常件不存在: {id}」原文，本客户详情落点非空 + actions=[REGISTER]，三件抽核后逐件 EXC_RESTORED 出清。另以演示客户令牌带异 account 参数探针回 **403 FORBIDDEN**，实证严格模式下令牌↔账号绑定先行、ACCOUNT_NOT_FOUND 腿黑盒不可达（见 §4 登记）。

**时间窗隔离口径回改（本轮主要回改，QA 侧造数纪律、非产品缺陷）**：场景时间窗起点回拨量三易其稿——① 回拨 60 秒首跑：上一场景尾部单据落入本窗（盘点分页总数 6≠3、OMS 列表总数 6≠3）；② 回拨 1 秒：快速环境下场景间隔仅约 1–2 秒，仍落窗（盘点分页总数 5≠3、隔离场景种子仓总数 1≠0）；③ **不回拨**（同机同时钟、全套串行执行、本场景单据都在起点记录后经建品/入库链数秒才建成、他场景单据都在记录前已落终态）后定点复跑 8/8 全过、收尾门全量复验全绿。定案理由已写入两卷 steps 注释。另：定点迭代期固定 SKU 在同库重跑回 409 DUPLICATE_CODE 属预期（与各卷「同库不可重跑、run-all 从零」既有口径一致），非缺陷。

**基础设施修正（QA 侧一处，非产品）**：`warning.steps.ts` 全局 After 钩子补显式超时 60 秒。其清理经 DbTool 子进程删除波次夹具（JVM 冷启动 + 单文件源码编译，runSql 本身允许 60 秒），钩子停留在 Cucumber 默认 5 秒时高负载下必超时——收尾门首跑实证：webhook 聚合截断场景本体步骤全过、After 钩子 5 秒超时判红。与第 34 轮 @r32balance 钩子超时修正同口径；清理语义与全部断言一字未动，不构成降标。

## 2. 测试数字原文

- 类型检查：`npx tsc --noEmit -p tsconfig.json` 无错误；Cucumber dry-run：`278 scenarios` / `3018 steps`，无未定义步、无重复步（基线 270 / 2939 → +8 场景 / +79 步 = 两卷场景步数含背景步勾稽一致）。
- 定点复跑（最终口径，从零库 + 严格模式，按卷 tag 过滤）：两卷 `8 scenarios (8 passed)` / `79 steps (79 passed)`。
- 独立 REST 抽核：`SPOTCHECK ALL PASS: 16/16`（明细见 §1）。
- **收尾门（最终跑，2026-12-09）**：`./run-all.sh` 从零、严格模式（探针 401 通过）——Playwright `21 passed (13.1s)`；Cucumber `278 scenarios (278 passed)` / `3018 steps (3018 passed)`；**`AUTOMATION ALL PASS`**。基线（第 35 轮）270 场景 / 2939 步 → 278 / 3018，只增不减；Playwright 21 不减。
- 过程注记（如实登记）：收尾门前两跑均因 VM 重启被中断于 BDD 中途（第一跑约 1600 步处、第二跑 88/278 场景处），中断前已完成部分含 Playwright 21 全过与本轮两卷多场景全过、且第二跑唯一红点即上文 After 钩子超时（已修）；结论以第三跑完整收尾门为准，不以中断的部分跑充数。

## 3. 覆盖

- 任务点名面全覆盖：盘点列表——筛选（status/scopeType/customerId 逐项）/ 分页（服务端真分页、total 恒等）/ 仓库隔离（隔离仓双向）/ 时间窗边界（双闭窄窗、未来窗、历史窗、单边窗）；OMS 异常件——客户定界（列表与详情双面、含无主件不可见）/ 筛选分页 / 落点非空（列表行与详情双面、移区件落点 = 系统虚拟库位）/ 只读面 405。
- 对应关系：两卷为后端 §59/§60 与前端 §35/§36 接续登记的转化候选，用例库无专属 TC 编号；依据逐项登记于各 feature 文件头（规格 §10.1 + 契约版本 + backend/frontend README 节号）。盘点单本体链（发起/提交差异入账/取消）已由 wp03 卷覆盖，本卷只钉列表只读面；异常件处置链已由第 35 轮 exception-disposition 卷覆盖，本卷只钉 OMS 客户侧只读面。
- 前端两面（frontend §35 StockView real 列表 / §36 OMS 异常件只读页）的浏览器侧行为不在本轮 REST 转化范围（B10 待浏览器内核），其 mock/real 数据形状与本卷所钉契约 wire 同源。

## 4. 未做与阻塞

- **缺陷：零（S1/S2/S3 均无）**，无阻塞。
- 登记项（非缺陷）：OMS 列表/详情的 ACCOUNT_NOT_FOUND（未知 account）腿在严格模式黑盒不可达——令牌↔账号绑定校验先行回 403（独立抽核探针实证 403 FORBIDDEN）；该腿由后端单测 `OmsExceptionParcelFacesTest` 覆盖，本卷 feature 头已登记不转原因。OMS 异常件列表的 `source ∈ {SITE_PARCEL}` 定界（认领单/收货差异行不入 OMS 面）以造景五件均为现场件 + 列表 docNo 前缀与 source 逐行断言间接钉死；如需以另两类来源行做反向钉，需 WMS 侧造出客户名下认领/差异队列行后补一腿，可下轮补转。
- 环境注记：本轮执行期 VM 三度重启、并行后端全量 surefire 两度与收尾门抢占 CPU（负载峰值 5.7），已按错峰纪律处置（首跑中止、待负载回落再跑）；最终收尾门在完整跑中一次全绿。

## 5. 需要谁接什么

- **总控**：集成 `qa/round37-stk-omsexc` 分支。盘点列表面（后端 §59 + 前端 §35）与 OMS 异常件只读面（后端 §60 + 前端 §36）至此均完成自动化转化闭环；同轮带入一处 QA 基础设施修正（warning 卷 After 钩子超时口径），请集成时知悉。
- **Backend**：无待接项（两面行为与契约、后端样板逐项一致）。ACCOUNT_NOT_FOUND 黑盒不可达为严格模式设计结果、非缺陷，登记备查即可。
- 其余：无（收尾门后后端服务已由 run-all 停净；两卷造数全走真实业务链，场景件/单均在场景内落终态或由 After 钩子兜底出清，无种子数据污染）。
