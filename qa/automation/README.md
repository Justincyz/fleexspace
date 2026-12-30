# automation — QA 自动化测试工程（Playwright + Cucumber）

统一口径（AGENTS.md §5）：QA 自动化用 **Playwright**（API 集成 + 浏览器 E2E + HTML 报告）；
业务场景回归按用户 2026-12-06 定调走 **Cucumber（BDD/Gherkin）**——用例库 182 条本就是
场景式写法，可逐条转 feature。调度分工（GitHub Actions 提交级 CI / Jenkins 夜间全量）
见 `qa/config/Jenkins分工提案.md`（提案，待确认）。

**当前状态（2026-12-08，B8/B9 补转 + WP-03 卷收官补转 + WP-02 卷收官补转 + 008 末腿补转合并）**：套件已全面改走**令牌鉴权**并以
**严格模式（legacy-header-mode=false）为默认运行口径**——Playwright API 套件
21 例 + Cucumber feature 11 份（214 场景），`./run-all.sh` 从零一条命令
严格模式全量绿（`AUTOMATION ALL PASS`）。**QA 第 28 轮（合并树集成验证，2026-12-08）已在合并树
（main 025325d）整轮复跑确认：Playwright 21 例全过、Cucumber 213 场景 / 2321 步全过，
213 累计口径由分支自报转为合并树实测确认；WP-02 收官补转分支上余留的 3 个
dispositionCode 失败（wp03 ×1、wp04 ×2）在合并树上已消除（213/213 全过）。
详见 `qa/reports/开发验证-QA-第28轮-合并树集成验证.md`。****WP-01 卷剩余腿已随 OMS 账号/角色
管理 REST 面补齐包（backend/README §41，契约 OMP v1.0.12 / OMS v1.0.12）
补转 +14 场景**——**WP-01 卷 16 条 = 全转 11（001 OMS 树端点直断 348、
002 员工三维 + OMS 角色/账号双腿、003 ROLE_REQUIRED 原文 + 密码独立、
005、007、008 双路径重置 + 改密规则 + 设备信任直进、009 SSO + /me 装配、
010、012 软删腿、013、015 审计查询端点）+ 部分转 3（004 设置腿已转 REST、
聚合腿未暴露；006 UI 三腿留 B10；011 停用腿已转、接管/改派腿服务层无
实物维持结构性缺口登记）+ 未转 2（014/016 不在本包）**；TC-WP09-008
操作日志腿同步以审计查询端点补转（WP-09 卷 = 全转 12 + 结构转 1 +
部分转 2）；补转场景的子账号/角色全经新 REST 管理面创建，唯一保留
夹具 = 设备信任行（verify 挑战黑盒不可达，代偿如实登记）；逐条勾稽
见 FEATURE-MAP B8/B9 补转落地注记。**WP-03 卷 12 条已收官（011 末腿改走次品弃置单真实 REST 全链销项，处置新面另立 5 场景：处置状态配置面 / 自定义状态计费 / 返修商家 / 弃置两链；wp04 卷 D0010 连带入参适配已随包修正）**；**WP-02 卷 10 条已收官 16 场景**（B9 批次 8 场景 + 主数据 REST 面合入后收官补转 7 场景 + 008 末腿补转 1 场景——**全转 8（001 业务可选双面 + 停用仓四面守卫 WAREHOUSE_DISABLED，B9 观察项销项；002 API Key 查询面 REST 直断，secret 只回长度+掩码；003 改码撞码/删除被引用拦截/废弃；004 审核动作面 + 入库可选面；005 组合建/展开；007★ 入库单号三端同源；008 箱型全动作 + 被引用删除拦截（箱型引用检查 SPI 落地后末腿补转销项）；010 店铺全动作 + 来源平台）+ 口径转化 1（006 导入腿）+ 部分转 1（009 虚拟区删除保护腿卡点：系统无虚拟区对象）**；另 TC-WP01-016 来源平台面腿随本轮补转落地（wp01 卷 15 场景）；逐条勾稽与卡点证据见 FEATURE-MAP WP-02 收官补转注记与 008 末腿补转注记，B9 原始勾稽见 B9 批次落地注记）。**WP-01 卷 16 条已落地 14 场景**
（B8 批次：FEATURE-MAP 规划估数 23 条、用例库实有 16 条，按实有转化
14 场景——**全转 4（005★ 直链服务端拦截、007★ 个人中心本人回显、
010★ 停用拦截+会话失效、013 EUR 原生三腿）+ 部分转 5（001 权限树
OMP/WMS 两树展开钉死 418/509、OMS 树无 REST 面；004★ 范围收窄效果
经 /me 断言、设置腿夹具代偿；006 下单守卫腿、UI 三腿留 B10；012
软删腿无端点；015 审计只读回读）+ 未转 7（002/003/008/009/011/
014/016 均为服务层独有、无 REST 面；016 来源平台面腿已随 WP-02 收官补转落地）**；子账号以 lib/db 的 WP-01
夹具组落库造形（复制管理员哈希+设备信任）、登录与断言全走 REST；
逐条勾稽与缺口登记见 FEATURE-MAP B8 批次落地注记；**其中 001/002/
003/008/009/011/012/015 的未达腿已于 B8/B9 补转销项，见上方状态
行与 FEATURE-MAP 补转注记**）。**WP-09 卷 15 条已落地**
（B7 批次：FEATURE-MAP 规划估数 20 条、用例库实有 15 条，按实有转化
15 场景——**全转 11 + 结构转 1（TC-WP09-001★，90210 金额锚待黄金
批准）+ 部分转 3**（005 日期选择器腿留 B10、007 OCR 腿无 REST 面、
008 操作日志腿无查询端点——**该腿已于 B8/B9 补转以审计查询端点
销项、008 转全转**）；本卷断言核心为收口恒等：试算=实扣=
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
FEATURE-MAP 第 26 轮补转收官注记）。**WP-03 卷 12 条已收官（12/12 全转）**：B4 批次
落地 11 场景（全转 10 + 部分转 1）；第 25 轮补转 TC-WP03-008（库存调整端点
已由 Backend 补齐，backend/README §36）；WP-03 卷收官补转 TC-WP03-011 末腿
——P0007 裁定落地（D0010 动态处置状态集，backend/README §42）新增次品弃置单
生产链后，处置出仓腿改走弃置单真实 REST 全链（申请二次确认 → 审批 → 执行，
DEFECTIVE_DISPOSE 流水回查）正式销项，**全转 12 条 + 部分转 0**；处置新面另立
`wp03-disposition.feature` 5 场景（状态配置面 / 自定义状态处置计费金额命中 /
返修商家 RPR 留痕 / 弃置两链），D0010 连带修正 wp04 的 process-defective
入参（dispositionCode 数据化），逐条勾稽见 FEATURE-MAP WP-03 卷收官补转注记；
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
WITH_E2E=1 ./run-all.sh  # 全量 + 追加浏览器 E2E（qa/e2e B10 页面卷，
                     #   独立栈全量重建约 +7 分 40 秒；默认关，
                     #   第 49 轮接入，夜间回归再考虑默认开）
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
| `e2e/` | 浏览器 E2E（`qa/e2e/` 独立套件：冒烟 3 + B10 G1–G7 转化落地，36 例全绿 skipped 0（第 58 轮三端首页真实数据扩断言；D-53-01/D-53-02 第 54 轮销项）；run-all 默认不含，`WITH_E2E=1` 追加调用（第 49 轮接入，默认关）） |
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
- **黄金数据集钉入卷 24 场景**（`golden-mechanisms.feature`，2026-12-08 新增）：
  机制黄金数据集 v0.1.0（用户 2026-12-08 批准生效）24 条逐条钉入——一条
  用例一个场景、场景名以 GDS-MECH ID 开头；期望金额由
  `step-definitions/golden.steps.ts` 运行时读取
  `database/golden-dataset/mechanisms/*/expected-results.json` 按 ID 比对
  （零硬编码）；钉入面 = 试算行金额（band/zone/bw/form/fuel/sur/fee）、
  入库费用单行（FEE-001）、仓租单逐日总额（RENT-001/002）与两条行为链
  （ZONE-002/BW-002：落异常、无费用单、不锁库存）。FIRST/TAX 为框架卷
  无数字，不在本卷（见 FEATURE-MAP 黄金卷一节）。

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
  数据集文档），不是黄金数据集；机制版黄金数据集已于 **2026-12-08 经用户批准
  生效（APPROVED v0.1.0）**，24 条机制用例已由黄金卷
  `regression/features/golden-mechanisms.feature` 逐条钉入并按 ID 比对
  （§7.2 第 5 条），映射与逐卷状态见 FEATURE-MAP「黄金数据集金额钉入注记」。
- 新增 feature 时同步更新 `regression/FEATURE-MAP.md` 的已落地清单与逐条编号。
- 本工程不取代前后端各自的单元测试（AGENTS.md §5）。
- **预警模块卷（第 30 轮新增，第 31 轮补转）**：`regression/features/warning-module.feature`
  （19 场景，P0009 新模块自建核验卷，用例库无专属 TC，依据见 feature 头；
  第 31 轮补转 O-30-01 待复核超时 / ORDER_EXCEPTION_DROPSHIP /
  O-30-02 中文文案复核三场景，已接源条件行为转化 10/10）。
  本卷依赖 run-all.sh 的 QA_SERVER_ENV 启动环境：调度仅开 warning-scan
  （每 10 秒，超时扫描无手动触发端点）+ webhook 假端点 truststore
  （`webhook-stub-setup.sh` 生成，`lib/webhook-stub.ts` 本地 HTTPS 按
  路径回放 errcode）+ `-Djava.net.preferIPv4Stack=true`（沙箱 Java
  直连必备项）；单独跑本卷（隔离实例）时须同口径自备上述环境，
  细节见 FEATURE-MAP 第 30/31 轮落地注记。
- **费用项计费命中卷（第 32 轮新增）**：`regression/features/feeitem-billing-hit.feature`
  （4 场景，自建核验卷，用例库无专属 TC，依据见 feature 头）：
  费用项经 real 保存面下发条件后，计费引擎在真实单据事实上的
  条件求值（CHANNEL_CODE EQ/NE、ARRIVAL_TYPE × 分档、条件整体
  替换、数值四算子边界）与金额按命中分档计算逐项实证。本卷带
  @r32balance 余额中性化钩子（`lib/db.ts` 第 32 轮夹具组：场景
  Before 快照 / After 还原演示客户 USD 余额，不走充值面、不落
  流水），细节见 FEATURE-MAP 第 32 轮落地注记。
- **OMS 入库 real 全链卷（第 34 轮新增）**：`regression/features/oms-inbound-real.feature`
  （4 场景，自建核验卷，用例库无专属 TC，依据见 feature 头）：
  契约 OMS v1.0.14 三端点（客户维度列表 / 行级详情 / 差异客户
  确认）的全链逐节点回读、列表筛选服务端行为、越权 404 面与
  重复确认 409 原文逐项实证。本轮另含一项基础设施修正：
  `feeitem-hit.steps.ts` 的 @r32balance 前后钩子补显式 30 秒超时
  （DbTool 子进程 JVM 冷启动口径，与 warning 卷既有惯例对齐，
  断言与语义未动），细节见 FEATURE-MAP 第 34 轮落地注记。
- **异常件处置数据驱动卷（第 35 轮新增）**：`regression/features/exception-disposition.feature`
  （5 场景，自建核验卷，用例库无专属 TC，依据见 feature 头）：
  异常件面（EXCEPTION_PARCEL）内置四态绑定与等价落点、零计费
  反向钉、自定义状态计费端到端（EXCEPTION_PARCEL 来源费用单）、
  守卫面双向交叉拒绝、队列 wire dispositionCode 对齐逐项实证。
  造数纪律注记：转次品等入账类落点绑场景新建产品，不得作用于
  种子产品（首跑污染 TC-WP05-001 种子可用量断言后回改，细节
  见 FEATURE-MAP 第 35 轮落地注记）。
  现行基线（第 35 轮共享坐标从零严格模式实测）：Playwright
  **21 passed** + Cucumber **270 场景 / 2939 步**，
  `AUTOMATION ALL PASS`。
- **盘点列表 + OMS 异常件只读面双卷（第 37 轮新增）**：
  `regression/features/stocktake-list.feature`（5 场景）与
  `regression/features/oms-exception-parcels.feature`（3 场景），
  均为自建核验卷（用例库无专属 TC，依据见各 feature 头）：
  盘点列表单头集/筛选/服务端分页/创建时间窗双闭/跨仓隔离/
  分页守卫原文；OMS 异常件客户定界/行全形/落点非空/筛选
  分页/详情留痕/四路 404/只读面 405。隔离口径注记：两卷以
  「场景时间窗起点不回拨 + 客户」圈定断言集（回拨 60 秒与
  1 秒均曾使上一场景尾部单据落窗，第 37 轮三易其稿定案，
  理由写入 steps 注释）；OMS 卷 After 钩子以 EXC_RESTORED
  关闭本场景待处理件、盘点卷 After 钩子取消未终态单，防跨
  场景污染。同轮基础设施修正：`warning.steps.ts` 全局
  After 钩子补显式超时 60 秒（DbTool 冷启动清理，默认 5 秒
  高负载必超时；与第 34 轮钩子超时口径一致，断言未动）。
  现行基线（第 37 轮从零严格模式实测）：Playwright
  **21 passed** + Cucumber **278 场景 / 3018 步**，
  `AUTOMATION ALL PASS`。
- **汇率腿 + 报表 F4 双卷（第 38 轮新增）**：
  `regression/features/exchange-rates.feature`（4 场景，
  TC-WP01-014 汇率腿；品牌腿随 D0011 关闭、公告腿随 P0010
  待批，均维持登记不转）与 `regression/features/report-f4.feature`
  （4 场景，TC-WP10-005 ★）：汇率维护回读/keyword 搜索/
  upsert 原地更新/操作日志双留痕/校验原文/删除审计；报表
  次品分行/合计逐列复算勾稽/期末与 stockOf 勾稽/双端同
  口径/库龄分段与批次勾稽/负值 anomaly 照实呈现/窗口
  守卫/OMS 定界。负值腿脏账经 DbTool 无源出库夹具造景
  （lib/db.insertOrphanTxFixture，feature 头登记、After
  钩子按 doc_no 清理）。独立 REST 抽核 21/21。
  现行基线（第 38 轮从零严格模式实测）：Playwright
  **21 passed** + Cucumber **286 场景 / 3098 步**，
  `AUTOMATION ALL PASS`。
- **换标链 + OMS 处置读面双卷（第 40 轮新增）**：
  `regression/features/relabel-work.feature`（6 场景，
  TC-WP07-013：作业全链/建单守卫四腿/上架挡板/OMS 只读面/
  计费金额腿/0 件核销）与
  `regression/features/oms-disposition-states.feature`
  （3 场景，OMS 处置状态配置只读面：第 37 轮起挂账，本轮
  转化）：同源一致/六字段最小披露/scope 筛选/停用不断链/
  只读 405·404/无令牌 401。`lib/api-client.ts` 新增换标
  九方法与 OMS 处置读面三方法。余额中性化夹具登记：换标卷
  带 @r40balance 的三景 Before 快照 / After 逐分还原演示
  客户 USD 余额（与第 32 轮 @r32balance 同口径，lib/db
  余额夹具），首跑未挂夹具时下游 TC-WP07-023 余额预警
  穿越触发被本卷充值净变动抬高基线挤失（1 红），挂夹具后
  复跑全绿——跨卷干扰处置详见第 40 轮报告。独立 REST
  抽核 27/27；迁移 17 落定复核：flyway success 17 /
  public BASE TABLE 108（107 实体表 + 历史表）。
  现行基线（第 40 轮从零严格模式实测）：Playwright
  **21 passed** + Cucumber **295 场景 / 3194 步**，
  `AUTOMATION ALL PASS`。
- **公告模块全链卷（第 41 轮新增）**：
  `regression/features/announcements.feature`（5 场景，
  TC-WP01-014 公告腿，P0010 定案 / 规格 §10.4 / D0012）：
  状态机全腿原文（草稿编辑/发布落时刻/已发布编辑 409/废弃
  终态双拦/草稿直废/DELETE 405 无删除面/废弃后 OMP 可回
  读）/校验与附件规格四拦原文/OMP 列表筛选（状态+关键字/
  倒序/倒置窗 400）/受众定界（ALL 全见/SPECIFIC 目标外不
  可见/草稿与废弃不可见/子账号同见/OMS 恰六字段最小披
  露）/弹窗确认（待确认集进出/按账号互不代偿/幂等毫秒级/
  不可见 ack 404/错配 403/无令牌 401）。`lib/api-client.ts`
  新增公告十一方法。子账号经 REST 管理面新建、设备信任以
  DbTool 夹具补行（feature 头登记、After 钩子删行）；公告
  无删除路径，After 钩子把本场景公告一律废弃至终态。未知
  账号 ACCOUNT_NOT_FOUND 严格模式黑盒不可达（令牌↔账号
  绑定先行 403），由后端单测覆盖、feature 头登记（同第
  37 轮先例）。同轮合并树基线复核：菜单三方同步（前端
  mock / menu-catalog.tsv / 后端基线夹具）静态逐项一致 +
  运行时抽核 announcements 节点 locked=false、锁定集恰
  {serial-numbers, branding}；迁移 18 落定复核（flyway
  success 18 / public 110 = 实体 109 + 历史表 1）；后端
  569 / 前端 920 / testid 1204 / 契约 OMP v1.0.22·141 /
  OMS v1.0.22·85 / WMS v1.0.20·103 实测回读一致。过程注
  记：首跑 1 红为本卷子账号角色名同轮冲突（QA 侧夹具缺
  陷），改逐次唯一后复跑全绿，详见第 41 轮报告。
  现行基线（第 41 轮从零严格模式实测）：Playwright
  **21 passed** + Cucumber **300 场景 / 3271 步**，
  `AUTOMATION ALL PASS`。
- **费用项五标量 + 合格箱数实扣链卷（第 42 轮新增）**：
  `regression/features/feeitem-scalars.feature`（4 场景，
  前端 §46 编辑面补齐包的转化候选，用例库无专属 TC）：
  五标量 REST 往返等价（创建响应/回读五值保真、PUT 改值、
  四可空清空回 null、freeQty 省略与显式 null 均回 0）/
  试算四判别（扣 freeQty 量、minCharge 下限、maxCharge
  封顶、全额减免不出线）/ dimDivisor 两判别（自定义 6000
  落一档 vs 缺省 5000 落二档）/ ELIGIBLE_BOX_QTY 实扣链
  （无上限保存 400 原文拦截；三箱入库上架：1.125kg 箱
  kgToLb = 2.4802 lb 恰等于上限计入、0.5kg 箱计入、2kg
  箱不计，费用单金额 6.0000、计费量 2）——§46 登记的
  boxWeightLimitLb 金额消费未走通项至此销项。事实口径
  登记：逐箱重量由 BillingFactsFactory 按产品单重 × 箱内
  件数推导换算，系统无逐箱称重录入面，本卷按真实收货链
  造景、未以夹具写箱重（feature 头登记）；余额中性化复
  用 @r32balance 钩子。本轮零缺陷、首跑收尾门全绿。
  现行基线（第 42 轮从零严格模式实测）：Playwright
  **21 passed** + Cucumber **304 场景 / 3321 步**，
  `AUTOMATION ALL PASS`。
- **WMS 仓库隔离 + 转运建单门矩阵卷（第 43 轮新增）**：
  `regression/features/warehouse-isolation.feature`（7 场景，
  近三包 backend §68 / frontend §47/§48/§49 登记的转化候选，
  用例库无专属 TC）：两场景自建隔离仓（甲/乙）六面两仓互斥
  ——换标队列（恰 1 条 + 页签随仓）/入库列表/出库处理队列
  （各恰 1 条）+ 库存汇总两仓独立勾稽（6/4/2）/异常件队列
  （统一队列 QueueItem 以 sourceId+跟踪号钉）/转运台账；
  跨仓详情读 NOT_FOUND 守卫两面（入库/转运，他仓维度 404
  原文、本仓对照成功）；转运建单门授权矩阵黑盒可达集（管
  理员直通 + 子账号祖先 OMS-3/子孙 OMS-3.1.5/菜单码直命中
  三形态门开、无关 OMS-2.4 门关且装配集恰为首页与库存子
  树）；§47 反钉分歧态黑盒不可达登记（feature 头）、子账号
  设备信任 DbTool 夹具登记（同第 41 轮）。`lib/api-client.ts`
  新增仓库隔离面五方法。同轮合并树基线复核：后端 570 例
  全绿（28/58/49/121/314）、前端 938 例全过（498/191/122/
  127）、testid 1209（§13 登记口径）、契约 OMP v1.0.22·141 /
  OMS v1.0.22·85 / WMS v1.0.20·103（YAML 解析实测）、迁移
  18 支 / public 110 表（DbTool 实查 flyway success=18）。
  本轮零缺陷；过程注记 2 项均为 QA 侧夹具问题（仓编码同轮
  重名 409、异常件队列行形认知修正），详见第 43 轮报告。
  现行基线（第 43 轮从零严格模式实测）：Playwright
  **21 passed** + Cucumber **311 场景 / 3362 步**，
  `AUTOMATION ALL PASS`。
- **OMS 出库多行建单卷（第 44 轮新增）**：
  `regression/features/outbound-multiline.feature`（6 场景，
  OMS 出库多行建单包 backend §69 / frontend §50 的 QA 转化，
  用例库无专属 TC，底本 = 本包后端 8 例 + 前端 2 例 + 真后端
  抽查 15 项）：多行全链（2 行建单 → 按行锁定量勾稽 → 波次/
  拣货/按行复核 → 出库完成按行扣减 → 费用单恰 1 张、操作费
  行 qty=5 金额 5.0000、总额 = Σ行金额）；重复行拦截（400
  原文 + OMS 订单数不变整单不落 + 库存零变动）；行数上限
  （101 行请求层 BV 先行拦截原文、恰 100 行真实建品可建）；
  截断聚合同品两行直造单两腿（明细按产品一笔 20/15 → 确认
  后逐行分配 [10, 5]；20/10 → 分配 0 整单
  INSUFFICIENT_STOCK、零锁定不落单），DbTool 直插夹具登记
  于 feature 头（不冒充 REST 覆盖），`lib/db.ts` 新增
  `insertDirectOutboundOrderFixture`、`lib/api-client.ts`
  新增 `omsOutboundList`。同轮合并树基线复核：后端 578 例
  全绿（28/58/53/122/317）、前端 940 例全过（498/191/124/
  127）、testid 1212（frontend §13 登记口径；任务基线 1209
  为多行包落地前口径、§50 记本包净 +3，非缺陷）、契约 OMP
  v1.0.22·141 / OMS v1.0.23·85 / WMS v1.0.20·103（YAML 解
  析实测）、迁移 18 支。本轮零缺陷、本卷首跑全绿，详见第
  44 轮报告。现行基线（第 44 轮从零严格模式实测）：
  Playwright **21 passed** + Cucumber **317 场景 / 3414
  步**，`AUTOMATION ALL PASS`。
- **完整性兜底卷（第 45 轮新增）**：
  `regression/features/integrity-guards.feature`（7 场景，
  第十九支迁移 6 约束 + 服务层配合 backend §70 的 QA 转化，
  用例库无专属 TC）：方案编码查重三腿（同租户同码 409
  DUPLICATE_CODE 原文 + 恰 1 份 / 异租户同码可建 DbTool 夹具
  腿 / 已废弃编码仍占用）；仓租档请求内重复 400 原文 + 对照
  组 [1, 46] 回读两档；省州请求内重复 400 原文 + 对照组
  [CA, NY] 回读恰 2 行；盘点负数实盘 400「缺合法实盘数」+
  仍 IN_PROGRESS → 取消 CANCELLED；全量替换二次写探针
  R45-07（仓租表同形态再保存应成功）。翻译层六路黑盒不可达
  登记于 feature 头（并发残窗、§70 单测 9 例覆盖）。`lib/db.ts`
  新增异租户方案夹具组。**本轮发现 S2 缺陷 D-45-01**：第十九
  支唯一约束与「先删后插」全量替换写法的 JPA 冲刷顺序不兼
  容，段表覆盖导入（TC-WP08-009/010）与仓租表二次保存
  （R45-07）被误拦 400，待 Backend 修复（删除后 flush 或批
  量删除），修复后三场景自动转绿。同轮合并树基线复核：后端
  591 例全绿（28/58/53/126/326）、前端 940 例全过（498/191/
  124/127）、testid 1212（§13 登记口径）、契约 OMP
  v1.0.22·141 / OMS v1.0.23·85 / WMS v1.0.20·103（YAML 解
  析实测）、迁移 19 支 / public 110 表（DbTool 实查 flyway
  success=19、6 约束齐备）。过程注记 2 项均为 QA 侧问题
  （步状态缓存误读、并行负载步超时），详见第 45 轮报告。
  现行基线（第 45 轮从零严格模式实测）：Playwright
  **21 passed** + Cucumber **324 场景 / 3465 步（321 过、
  3 败全归因 D-45-01）**，`AUTOMATION FAILED`（缺陷修复后
  应转 ALL PASS）。
- **D-45-01 销项复核（第 46 轮）**：修复合入后收尾门
  `./run-all.sh` 从零严格模式全套绿——Playwright
  **21 passed** + Cucumber **324 场景 / 3465 步全过**，
  `AUTOMATION ALL PASS`；第 45 轮三条失败场景
  TC-WP08-009 / TC-WP08-010 / R45-07 断言未改自动转绿
  （Cucumber JSON 逐场景回读 19 / 17 / 12 步全 passed），
  **D-45-01（S2）销项**。同族补面独立抽核脚本
  `d45-01-family-spotcheck.mjs`（严格模式服务 + 种子/员工
  自举后运行）：模板同步同分区参数拷贝（已有 Z1 参数
  3/2.5/8 → 模板改参 4/3/9 → 同步后恰一行新值）与省州
  费率二次保存 REST 形态（无既有附加费 ID 入参、恒新建；
  同名同省州二次 POST 成功、两条独立附加费各 2 行；
  同一实体内省州行替换 REST 不可达、由后端服务级回归
  覆盖）共 **24 assertions 全过**。同轮合并树基线复核：
  后端 595 例全绿（28/58/53/126/330）、前端 940 例全过
  （498/191/124/127）、testid 1212（§13 登记口径）、契约
  OMP v1.0.22·141 / OMS v1.0.23·85 / WMS v1.0.20·103
  （YAML 解析实测）、迁移 19 支 / public 110 表（DbTool
  实查 flyway success=19）。本轮零缺陷，详见第 46 轮报告。
  现行基线（第 46 轮从零严格模式实测）：Playwright
  **21 passed** + Cucumber **324 场景 / 3465 步**，
  `AUTOMATION ALL PASS`。
- **P0011 全链核验 + TC-WP01-011 转换（第 47 轮）**：新增
  `p0011-responsibility.feature` 12 场景（转交链/唯一可见三维/
  目标可达/绑定权限/上级校验/紧急停用真空待办/状态端点不绕
  拦截），TC-WP01-011 接管落点腿收口转全转，WP-01 卷 16 条 =
  全转 12 + 部分转 2（004/006）+ 014 收官 + 未转 1（016）。
  `clearedInterceptions` 恒空判定口径正确、字段冗余（S3 登记）。
  bootstrap qaauto 权限改一级节点代码（OMP-1/2/3/4、WMS-1/3/2；
  传名无代码权限，首轮 13 败全归因于此）。后端 609 / 前端 980
  复跑全绿，零 S1/S2 缺陷，详见第 47 轮报告。
  现行基线（第 47 轮从零严格模式实测）：Playwright
  **21 passed** + Cucumber **336 场景 / 3706 步**，
  `AUTOMATION ALL PASS`。
- **E2E 冒烟解锁 + B10 第一批 G1/G2（第 48 轮）**：Playwright
  Chromium 经批准下载后 qa/e2e 首跑打通（套件口径修正三处：
  testid 落原生 input、hash 路由判据、资产页流水表结构，
  断言未放宽）；G1 TC-WP01-006 菜单/卡片腿 + 正对照 +
  子账号管理面绿，直链腿发现 **D-48-01（S2）** fixme 隔离
  待 Frontend 修复（006 维持部分转）；G2 WMS 处置簇 4 例绿。
  E2E 从零全栈 `11 passed / 1 skipped`，`E2E ALL PASS`；
  详见第 48 轮报告。
- **B10 第二批 G3/G4 + WITH_E2E 接入（第 49 轮）**：G3 异常件
  队列页全量 3 例绿，TC-WP03-006 选择器腿发现 **D-49-01（S2）**
  移库页缺失 fixme 隔离；G4 费用项 dispositionAction 面 1 例绿，
  TC-WP09-005 日期选择器腿发现 **D-49-02（S2）** 账单页
  mock-only fixme 隔离。`WITH_E2E=1` 可选段落地（默认关）。
  E2E 从零全栈 `15 passed / 3 skipped`，`E2E ALL PASS`；
  详见第 49 轮报告。
- **D-48-01 销项 + B10 第三批 G5 起（第 50 轮）**：G1 直链腿
  去 fixme 真浏览器复跑绿，TC-WP01-006 转全转（WP-01 卷 =
  全转 13 + 部分转 1（004）+ 014 收官 + 未转 1（016））；
  G5 TC-WP07-023 首页预警腿发现 **D-50-01（S2）** 首页仪表盘
  演示数据、REST 阈值不触发红标/弹窗，fixme 隔离；G6
  TC-WP02-001 三处业务下拉 3 例绿；G7 第一批 TC-WP10-017
  深链 2 例 + TC-WP10-003 页签计数 1 例绿。E2E 现行 25 例
  22 绿 3 fixme（D-49-01/D-49-02/D-50-01）；收尾门数字
  见第 50 轮报告。
- **三缺陷销项 + D0003 转换 + G7 第二批（第 51 轮）**：
  D-49-01/D-49-02/D-50-01 三例去 fixme 原断言真浏览器复跑
  全绿销项，E2E **26 passed / skipped 0**（首跑 G1 菜单腿
  2 例被首页余额预警模态弹窗拦截，G1 局部确认弹窗后转绿，
  断言未放宽）；新增 `generic-fee-record.feature` 7 场景
  （D0003 记账不扣款/出账过账/废弃回滚/作废终态/权限三档
  门/汇集守卫/混合汇集）；G7 TC-WP10-002 页面腿转化绿，
  其余条目可行性登记见第 51 轮报告。现行基线（第 51 轮
  从零严格模式实测）：Playwright **21 passed** + Cucumber
  **343 场景 / 3826 步**，`AUTOMATION ALL PASS`。
- **登记小项清扫与剩余用例转化（第 52 轮）**：新增
  `round52-sweep.feature` 4 场景——TC-WP01-004 聚合腿补转
  （/report/stock 收窄归零、客户级口径不变）与 TC-WP01-016
  收口（统一维度同码跨类型 409 订正口径 + ext_attrs +
  保险库引用双面不回显），WP-01 卷部分转/未转清零；
  TC-WP10-001 日期腿与 TC-WP10-018 对齐腿转化绿，WP-10
  余项逐条登记维持。登记清扫逐项复核见第 52 轮报告。
  现行基线（第 52 轮从零严格模式实测）：Playwright
  **21 passed** + Cucumber **347 场景 / 3843 步**，
  `AUTOMATION ALL PASS`。
- **TC-WP10-004/006/007 首页卡页面腿（第 53 轮）**：三端
  新增 `*-b10-g7-home-cards.spec.ts` 共 6 例（4 绿 + 2 fixme）——
  OMS 首页三卡/库存公式/资产逐币种/口径注、real 可用 SKU
  行缺席不冒充、出库选品只列正品可用 SKU，OMP 四卡与 WMS
  队列/进度卡范围明确且无 OMS 同名库存指标。发现
  **D-53-01（S2）** 审核通过入库预报不计入 OMS 首页在途、
  **D-53-02（S2）** real WMS 首页当前仓库卡因空时区整卡
  消失，两例按正确行为保留并 fixme。004/006/007 均部分转，
  剩余缺口逐项登记见第 53 轮报告。E2E 现行 32 例
  30 passed / 2 skipped；收尾门从零严格模式实测
  Playwright API **21 passed (6.8s)** + Cucumber
  **347 scenarios (347 passed) / 3843 steps (3843 passed)**，
  `AUTOMATION ALL PASS`，零回退。
- **D-53-01/D-53-02 销项复核（第 54 轮）**：两缺陷修复
  全链合入后去 fixme 原断言真浏览器复跑全绿——TC-WP10-007
  在途增量腿、TC-WP10-004/006/007 WMS 当前仓库卡腿；
  E2E **32 passed / skipped 0**（首跑在途例暴露同 hash
  goto 不重挂载的套件口径，按 G5 先例 reload 后断言，
  断言值不变）。004/006/007 仍部分转，余项登记见第 53
  轮报告。收尾门从零严格模式实测 Playwright API
  **21 passed (6.2s)** + Cucumber
  **347 scenarios (347 passed) / 3843 steps (3843 passed)**，
  `AUTOMATION ALL PASS`，零回退。
- **公告附件全链核验与转化（第 55 轮）**：announcements 卷
  附件元数据腿随 D0014 双写退役改写；新卷
  announcement-attachments 5 场景（全链/安全腿/数量移除/
  存量 LEGACY/权限门）；E2E 公告附件页面腿 2 例。收尾门
  Playwright API **21 passed** + Cucumber
  **352 scenarios (352 passed) / 3897 steps (3897 passed)**
  + E2E **34 passed / skipped 0**，零回退；首跑超时与
  弹窗 overlay 污染链定性见第 55 轮报告。
- **外部对接一期全链核验与转化（第 56 轮）**：新卷
  integration-phase1 6 场景（连接开通凭证一次呈现/双键幂等/
  身份键去重/直通/未知 SKU 挂起/拒绝三态/降级死信重放/
  凭证生命周期/配对中心，回调替身签名复算）；E2E 对接管理
  四页签页面腿 2 例。迁移 23 双标记列打破 outbound-multiline
  DbTool 夹具已按回填口径适配。收尾门 Playwright API
  **21 passed** + Cucumber
  **358 scenarios (358 passed) / 3996 steps (3996 passed)**
  + E2E **36 passed / skipped 0**，零回退；首跑失败定性见
  第 56 轮报告。
- **登记小项转化（第 57 轮）**：p0011 卷 clearedInterceptions
  恒空断言随契约 OMP v1.0.29 字段移除改字段不存在；wp09 卷
  新增 R57-01 账单生成日期腿（未来日拒绝/过去日与今日落库
  双读面回读/省略默认当日）。收尾门 Playwright API
  **21 passed** + Cucumber
  **359 scenarios (359 passed) / 4018 steps (4018 passed)**
  + E2E **36 passed / skipped 0**，零回退；首跑步超时定性
  见第 57 轮报告。
- **三端首页真实数据核验（第 58 轮）**：新卷 home-summary
  1 场景（隔离客户产品审核 + 入库上架链驱动 OMS
  approvedProductCount、OMP 全租户四卡/两值、WMS 五队列/
  两值相对基线增量）；E2E 三端 home-cards 页面腿扩数值断言
  （OMS 可用 SKU 缺席转数值、OMP 全租户标注+四卡+两值口径名、
  WMS 五队列+两值+建设进度卡退役）。TC-WP10-004/007 转全转、
  006 部分转（C 类 #6–#8 待拍板）。收尾门 Playwright API
  **21 passed** + Cucumber
  **360 scenarios (360 passed) / 4033 steps (4033 passed)**
  + E2E **36 passed / skipped 0**，零回退；首跑 OMP 卡片文本
  解析口径定性见第 58 轮报告。
- **首页区间单量/费用卡核验（第 59 轮）**：新卷 home-range
  1 场景（隔离客户今日入出库单 + 通用费用逐币种/过去区间/
  出账切换相对基线增量，三端范围与 400 三腿）；E2E 三端
  home-cards 扩区间卡腿（默认近 7 日/自定义/口径切换/重置
  + OMP 错误区注入）。TC-WP10-006 剩余腿转全转，#8 人效
  按 D0016 本期不做。收尾门 Playwright API **21 passed** +
  Cucumber **361 scenarios (361 passed) / 4045 steps
  (4045 passed)** + E2E **36 passed / skipped 0**，零回退；
  首跑口径名/造景收窄与 /tmp 满盘定性见第 59 轮报告。
- **对接执行层补齐核验（第 60 轮）**：新卷 integration-exec
  4 场景（A1 突发打满 600 桶 429/隔离/未鉴权不耗配额；
  A3 费用未计费拉取为空、出库计费后双通道同读模型、重复
  冲刷不重复入队；A2 入库预报全链与退件/挂起拒绝、回传
  五事件、双筛选双落点）；E2E omp-integration 增预报池
  页签例。盘点 A1/A2/A3 QA 接续销项。收尾门 Playwright
  API **21 passed** + Cucumber
  **365 scenarios (365 passed) / 4117 steps (4117 passed)**
  + E2E **37 passed / skipped 0**，零回退；首跑套件口径
  两处定性见第 60 轮报告。
- **A7/A8 + A11/A12 核验（第 61 轮）**：新卷 backlog-a7a12
  4 场景（绑定清单分页形状/筛选/非法 400；候选夹具 205 名
  全量不截断/status·keyword 收窄/无 passwordHash；试算
  五标量判别 + 逐箱合格箱 OMP/OMS 同值/省略空集/负值
  双端 400；门槛单位判别操作构成 94.5）；E2E 增试算页
  逐箱例。盘点 A7/A8/A11/A12 QA 接续销项。收尾门
  Playwright API **21 passed** + Cucumber
  **369 scenarios (369 passed) / 4164 steps (4164 passed)**
  + E2E **38 passed / skipped 0**，零回退；首跑套件口径
  两处定性见第 61 轮报告。
- **A5 + A14–A21 核验（第 62 轮）**：新卷 backlog-a5a21
  2 场景（跨仓库位四入口拦截与本仓虚拟不误伤；箱/退货
  读面同源、角色候选 id+name、OMS 通用费用明细定界
  隐藏）；E2E 增 omp/oms-backlog-a14a21 6 例（确认框
  testid/缩短确认/分区行增删/详情异常表/箱退货页/
  新建当场选/通用费用明细页）。盘点 A5/A14/A15/A17/
  A18/A19/A20/A21 QA 接续销项。收尾门 Playwright API
  **21 passed** + Cucumber
  **371 scenarios (371 passed) / 4170 steps (4170 passed)**
  + E2E **44 passed / skipped 0**，零回退；首跑套件口径
  两处定性见第 62 轮报告。
- **B1/B3/B4/B5 + A16 核验（第 63 轮）**：新卷
  round63-b1b5 5 场景（ClamAV PASSED/QUARANTINED/
  fail-closed、看板目录三端/勾选保存归属隔离/取值
  公式逐值）；两栈后端强制 clamav provider（跑全量前
  确认本机 clamd 运行），旧附件卷 NOT_SCANNED 断言
  改 PASSED；E2E 增三端 round63-b1b5 7 例（锁藏/
  单位标注/看板勾选/xlsx 两式原子失败）。D0017
  B1/B3/B4/B5 + 盘点 A16 QA 接续销项。收尾门
  Playwright API **21 passed** + Cucumber
  **376 scenarios (376 passed) / 4180 steps (4180 passed)**
  + E2E **51 passed / skipped 0**，零回退；首跑套件
  口径定性见第 63 轮报告。
- **平台层骨架核验（第 64 轮）**：新卷 round64-platform
  4 场景 + D-64-01 缺陷隔离腿 1（登记授权状态机/未配置
  凭证明示 400、webhook 验签进池幂等/硬排除/卸载解绑、
  映射维护与同步设置守卫、手动三触发 FAILED/SKIPPED 与
  同步记录六计数）；两栈只注入测试用 Shopify webhook
  secret、应用凭证未配置；E2E 增 omp-platform 2 例
  （七平台选项/未配置明示/设置钳制/映射/记录/解绑）。
  D0017 B2 QA 接续销项；缺陷 D-64-01（坏签名异常登记
  被事务回滚）@d64-01 隔离待 Backend 修复。收尾门
  Playwright API **21 passed** + Cucumber
  **380 scenarios (380 passed) / 4188 steps (4188 passed)**
  + E2E 平台两例绿，零回退；数字原文与定性见第 64 轮报告。
- **D-64-01 转绿 + A24–A30 残腿转化（第 65 轮）**：
  R64-05 去 @d64-01 隔离（backend §94 修复验收）；新卷
  wp10-round65-residual 3 场景（A24 费用单号 TR 流水
  相邻/唯一/审计面、A27 通用费用核销全链双端同步、
  A28 白名单九类文件头逐个 PASSED 与伪装拒绝）；E2E
  增 wms-round65-residual 2 例（A26 停用库位排除、
  A29 首页错误区与切仓重拉）。A25/A27 租户隔离/A28
  中间态/A30 残余黑盒不可达登记。收尾门 Playwright
  API **21 passed** + Cucumber
  **384 scenarios (384 passed) / 4229 steps
  (4229 passed)** + E2E **55 passed / skipped 0**，
  零产品缺陷；首跑套件口径定性见第 65 轮报告。
- **Shopify custom token + 多仓选仓核验（第 66 轮）**：
  新卷 wp10-round66-routing-token 4 场景（token 拒绝
  两态/异常落点、选仓配置与 zone 守卫、zone 比较与
  留痕锁定、异常落点与非美国跳过）；E2E 增
  omp-round66-routing-token 2 例（物流优选面、token
  弹窗坏录）。custom token 成功路需真实客户 token
  黑盒不可达登记。收尾门 Playwright API **21 passed**
  + Cucumber **388 scenarios (388 passed) / 4237
  steps (4237 passed)** + E2E **57 passed / skipped
  0**，零产品缺陷；首跑套件口径定性见第 66 轮报告。
- **七平台适配器核验（第 67 轮）**：新卷
  wp10-round67-platform-adapters 4 场景（六平台登记
  口径/未配置明示拒绝、custom token 支持矩阵、信封
  webhook 坏签名逐平台落点、未授权手动触发守卫；
  Shopify 已于第 64/66 轮核验）；R64-01 未实现腿
  改取 unknown_platform。真实联通成功路待各平台
  凭证交付登记。收尾门 Playwright API **21 passed**
  + Cucumber **392 scenarios (392 passed) / 4245
  steps (4245 passed)** + E2E **57 passed / skipped
  0**，零产品缺陷；首跑套件造景定性见第 67 轮报告。
- **自动发货确认 + A27/A30 核验（第 68 轮）**：新卷
  wp10-round68-autoconfirm 4 场景（平台单自动确认
  触发/防重复两场景缺陷 D-68-01 隔离——真栈触发
  失败、兜底异常登记被非空约束吞、消息/异常双
  缺失，断言保持正确行为；ERP 单不重复
  ORDER_SHIPPED 照发；A27 通用费用租户隔离黑盒）。
  A30 三页以 E2E 真栈既有覆盖映射销项。收尾门
  Playwright API **21 passed** + Cucumber **394
  scenarios passed / 2 隔离（@d68-01）**；E2E 57
  全绿首跑/二跑实证，终跑 OMS 公告附件偶发红
  （已登记同型）。缺陷与首跑定性见第 68 轮报告。
- **D-68-01 去隔离转绿（第 69 轮）**：R68-01/02 转绿
  （触发/重试队列/异常落点/防重复黑盒实证）；补 R69-01
  到期重试腿实证新缺陷 D-69-01（手动 dispatch 不冲刷
  到期 PLATFORM_SHIPMENT_CONFIRM、仅调度冲刷主开关
  默认 OFF），@d69-01 隔离断言不放宽。收尾门 API
  **21 passed** + Cucumber **396 passed / 1 隔离** +
  E2E **57 passed**。见第 69 轮报告。

- 第 70 轮（2026-12-16）：D-69-01 去 @d69-01 隔离转绿（backend §107），Cucumber 397 全绿零隔离，E2E 56/57（OMS 公告附件偶发同型）。
- 第 72 轮（2026-12-16）：D-71-01 去隔离转绿，Cucumber 401 全绿零隔离（含 dedup 腿，造景补应收）；E2E 56/57（OMS 公告附件弹窗已登记同型偶发）。见第 72 轮报告。
- 第 73 轮（2026-12-16）：弹窗串行闸（frontend §79）E2E 复跑，Cucumber 401 / E2E 57 全绿零隔离，OMS 公告附件例首跑即绿，偶发消除。见第 73 轮报告。
- 第 71 轮（2026-12-16）：预报费用回调 + 库存自动回写新卷 wp10-round71-forecast-fee 4 场景；缺陷 D-71-01（无应收行费用单对外空明细）R71-01 隔离，Cucumber 400 passed / 1 隔离，E2E 57 全绿。见第 71 轮报告。
- 第 75 轮（2026-12-16）：018 页面腿 + A28 中间态 E2E 转化（oms/omp-round75 两 spec，E2E 57→59），Cucumber 401 / E2E 59 全绿；首跑 clamd 扫描偶发 fail-closed 5 红，重启 clamd 整轮重跑转绿。见第 75 轮报告。
- 第 76 轮（2026-12-16）：平台连接健康巡检新卷 wp10-round76-platform-health 4 场景（健康派生/巡检落点去重/custom 不误报/待授权不误报）+ E2E omp-round76 健康呈现与手动巡检 1 例，Cucumber 405 / E2E 60 全绿零缺陷零隔离。见第 76 轮报告。
- 第 77 轮（2026-12-17）：批量操作新卷 wp10-round77-batch-ops 3 场景（批量放行/出清重放部分失败去重、整批校验上限）+ E2E omp-round77 勾选逐单呈现 1 例，Cucumber 408 / E2E 61 全绿零缺陷零隔离。见第 77 轮报告。
- 第 78 轮（2026-12-17）：审计日志新卷 wp10-round78-audit-log 4 场景（三类覆盖分类筛选/存量脱敏/筛选校验/OPERATION 分页）+ E2E omp-round78 三筛选分类呈现 1 例，Cucumber 412 / E2E 62 全绿零缺陷零隔离。见第 78 轮报告。
- 第 79 轮（2026-12-17）：B13–B17 核验新卷 wp10-round79-b13-b17 4 场景（/me 币种三端同源/首页权限门/OMS 整页门装配与接口拦截/B17 Jenkins 配置面）+ E2E round79 4 例（B13 消毒渲染三处注入不执行/B14 仓租费锁藏/B16③ 三页整页门），Cucumber 416 / E2E 66 全绿零缺陷零隔离；首跑既有首页腿被 B16② 门拦截系套件口径，自举角色补 OMP-15/WMS-13。见第 79 轮报告。
- 第 80 轮（2026-12-18）：附件容量核验新卷 wp10-round80-attachment-capacity 3 场景（水位 WARN/巡检去重/超限拒收/水位面形状，QA 栈阈值注入 4MiB）+ E2E round80 1 例（水位面板+手动巡检），Cucumber 419 / E2E 67 全绿零缺陷零隔离；高负载时序抖动与重启中断登记见第 80 轮报告。
- 第 81 轮（2026-12-18）：清扫腿核验新卷 wp10-round81-sweep 3 场景（入库试算只计入库费/池单履约引用呈现/存量能力声明刷新）+ E2E round81 5 例（入库试算面、OMP/WMS 首页无权限呈现、按钮门扩围），Cucumber 422 / E2E 72 全绿零缺陷零隔离；自举角色补 OMP-8（§87 按钮门后 A17 腿所需）。
- 第 82 轮（2026-12-19）：WP10 深转化新卷 wp10-round82-deep-conversion 4 场景（TC-WP10-011 七平台登记默认+ext_attrs 承载 / 013 库存公式边界判别 / 014 首次水位授权−5 天与失败不推进 / 016 打印模板节点保留）+ E2E round82 2 例（016 锁藏页面腿、013/014 状态水位与同步设置字段面），Cucumber 426 / E2E 74 全绿零缺陷零隔离；182 条 ID 提及 182/182，TC-WP10-012 规则引擎无实现面登记未实现缺口（唯一未转化）。见第 82 轮报告。
- 第 83 轮（2026-12-19）：TC-WP10-012 规则引擎转化新卷 wp10-round83-rules 4 场景（CRUD/校验/重排/批量、首命中分仓分物流+兜底+池单留痕、延时到期 apply-due、无规则无仓拦截）+ E2E oms-round83 1 例（真页新建/上移/批量禁用删除/到期应用入口），Cucumber 430 / E2E 75 全绿零缺陷零隔离；182 条全部转化收官。见第 83 轮报告。
- 第 84 轮（2026-12-19）：深挖腿核验新卷 wp10-round84-deep 3 场景（R84-01 二十笔充值并发审核入账余额/流水链完整；R84-02/03 keyword %/_ 四面字面匹配），Cucumber 431 通过 + 2 隔离（D-84-01：入库/认领/退件三面 JPQL LIKE 无 ESCAPE、含 %/_ 字面搜索返回空，员工面正常，断言不放宽）/ E2E 75；模拟器全链独立复跑 PlatformSimulationTest 8 例全绿（REST 不可达不冒充黑盒）。见第 84 轮报告。
- 第 85 轮（2026-12-19）：D-84-01 去隔离（backend §119 三仓储 JPQL 补 ESCAPE），R84-02/03 keyword %/_ 四面字面匹配转绿、断言未放宽，Cucumber 433 / E2E 75 全绿零缺陷零隔离。见第 85 轮报告。
- 第 86 轮（2026-12-19）：流水分页新卷 wp10-round86-fund-pagination 3 场景（默认值与 size/page 钳制、切片拼接等于全量+币种筛选、OMS/OMP 双端逐页一致；既有卷全量流水读法 api-client 逐页拉齐适配）+ E2E oms-round86 1 例（分页控件/total/真实夹具流水回显；冒烟资产页锚由旧 mock 演示链改真实流水，套件口径修正断言未放宽），Cucumber 436 / E2E 76 全绿零缺陷零隔离。见第 86 轮报告。
- 第 88 轮（2026-12-19）：深挖二轮前端 E2E oms-round88 2 例（双击建单只落一单、403 无权限明示+错误码原文；frontend §92），Cucumber 439 / E2E 78 全绿零缺陷零隔离。见第 88 轮报告。
- 第 87 轮（2026-12-19）：跨客户守卫新卷 wp10-round87-scope 3 场景（query 双向他客户 403/本客户正常、body 数值型他客户建单 403 不落单/本客户建单正常、数字串 403 与浮点变形不得绕过；既有 oms-inbound-real/round83 自报口径同步改守卫先行 403），Cucumber 439 / E2E 76 全绿零缺陷零隔离。见第 87 轮报告。
- 第 90 轮（2026-12-20）：D-89-01 去隔离——omp-round89 上传并发去重去 fixme 原断言（POST 恰 1 次、恰一行附件）真浏览器复跑绿销项（frontend §94），Cucumber 442 / E2E 80 passed、零隔离。见第 90 轮报告。
- 第 91 轮（2026-12-20）：深挖四轮新卷 wp10-round91-deep4 2 场景（账单四动作审计留痕+跨客户确认 404、凭证引用回读+幂等指纹）+ E2E round91 2 例（OMP 流水页、凭证回显+脏离开），Cucumber 444 / E2E 82 全绿零缺陷零隔离。见第 91 轮报告。
- 第 92 轮（2026-12-21）：凭证黑盒新卷 wp10-round92-voucher 3 场景（上传/清单/下载双面一致+storage_key 不回前端、他客户 404/仅待审 409/上限 5 份、EICAR 隔离清单明示双面下载 404）+ E2E oms-round92 1 例（待审充值弹窗上传凭证回显可下载），Cucumber 447 / E2E 83 全绿零缺陷零隔离。见第 92 轮报告。
- 第 93 轮（2026-12-21）：PDA 黑盒新卷 wp10-round93-pda 3 场景（签发→注册→心跳/令牌一次性/列表不回哈希、无错凭证与绑仓不一致 403/动作幂等/离线补传同序、停用 403 启用恢复）+ E2E omp-round93 1 例（设备页签发弹窗二维码明文），Cucumber 450 / E2E 84 全绿零缺陷零隔离。见第 93 轮报告。
- 第 94 轮（2026-12-21）：深挖六轮黑盒新卷 wp10-round94-deep6 3 场景（并发双审核充值恰入账一次、并发双废弃账单恰冲回一次、接口异常同因去重/异因独立/出清后再落），Cucumber 453 / E2E 84 全绿零缺陷零隔离。见第 94 轮报告。
- 第 95 轮（2026-12-21）：脏守卫黑盒 E2E oms/omp-round95 3 例（订单规则/产品/计价方案三编辑弹窗脏离开确认/取消留页/确认放行/未改不提示，frontend §99），Cucumber 维持 453 / E2E 87 全绿零缺陷零隔离。见第 95 轮报告。
- 第 96 轮（2026-12-21）：深挖八轮黑盒新卷 wp10-round96-deep8 4 场景（充值审核审计不落流水号、方案创建/废弃审计、预警规则创建/删除审计归 CONFIGURATION 不落 webhook 原文、框架三错误 404/405/415 统一信封），Cucumber 457 / E2E 87 全绿零缺陷零隔离。见第 96 轮报告。
- 第 97 轮（2026-12-21）：深挖九轮黑盒 E2E omp/oms-round97 3 例（客户/仓库/店铺新建编辑四面脏离开、仓库 real 新建/启停失败回滚，frontend §100），**D-97-01** 员工/子账号 real 弹窗守卫缺失 2 例隔离，Cucumber 维持 457 / E2E 90 passed + 2 隔离。见第 97 轮报告。
- 第 98 轮（2026-12-21）：D-97-01 去隔离复跑（Frontend §101 修复员工/子账号 real 新建弹窗脏守卫），Cucumber 457 / E2E **92 passed 零隔离**。见第 98 轮报告。
- 第 99 轮（2026-12-21）：深挖十轮黑盒新卷 wp10-round99-deep10 4 场景（并发双上架完成恰入账一次、已发货单 BALANCE_NEGATIVE 处置只关异常不复活、异常重复确认拒绝且 removeAbnormal 不绕过），**D-99-01** OMS REST 并发双提交双双 SUBMITTED 且库存双锁 1 场景隔离，Cucumber 460 passed + 1 隔离 / E2E 92。见第 99 轮报告。
- 第 100 轮（2026-12-21）：D-99-01 去隔离复跑（Backend §132 行锁查询刷新托管实例修复并发双提交双锁），Cucumber **461 passed 零隔离** / E2E 92。见第 100 轮报告。
- 第 101 轮（2026-12-22）：池放行并发黑盒新卷 wp10-round101-pooltx 5 场景（订单池并发双放行双回同一出库单恰锁一次、预报池入库/退件并发双放行双回同一核心单、两池放行 vs 拒绝并发恰一方推进另一 4xx 终态一致；backend §133），Cucumber **466** / E2E 92 全绿零缺陷零隔离。见第 101 轮报告。
- 第 104 轮（2026-12-22）：mock-only 页黑盒 E2E omp/oms-round104 2 例（六页 real 回读/处置，frontend §103）+ 旧腿 §103 口径适配，Cucumber 466 / E2E **98 passed 零隔离**。见第 104 轮报告。
- 第 105 轮（2026-12-22）：契约缺口黑盒新卷 wp10-round105-gaps 3 场景（角色改权回读/全量替换/重名 409/审计不落原文、运费三列表 id 升序字段对位、逐产品行 total 恒等/在途 +7/仓收窄回空；backend §135）+ E2E omp/oms-round105 2 例 + round63 旧腿 §104 口径适配，Cucumber **469** / E2E **100 passed 零隔离**。见第 105 轮报告。
- 第 106 轮（2026-12-22）：剩余契约面黑盒新卷 wp10-round106-gaps2 3 场景（模板段表/燃油段乱序回读升序对位、附加费按 id 读/原地编辑子行全量替换/迁移与 calcFuel 拒；backend §136）+ E2E omp-round106 1 例 + round63/backlog A17 旧腿 §105 口径适配，Cucumber **472** / E2E **101 passed 零隔离**。见第 106 轮报告。
- 第 107 轮（2026-12-22）：深挖十二轮黑盒新卷 wp10-round107-deep12 4 场景（仓租三类分账各收自身 0.0100、最小体积当日合计抬升 0.1000、仓租表/费用项各六类边界 400 不落库、平台拉单整轮失败绑异常队列同因去重；backend §137），Cucumber **476** / E2E 101 全绿零缺陷零隔离。见第 107 轮报告。
- 测试环境直接测试（2026-12-22，非回归轮）：本机测试环境 prod 态 REST 直测——三端登录/入库上架 COMPLETED/出库全链（波次→拣货→复核→打包→完成）/费用单 6.5 与 D0007 坐标对位余额 100→93.5/公告本体全绿；**D-TE-01** 公告附件上传恒 fail-closed（应用→clamd INSTREAM 连接重置 4/4，clamd 直连 clean/EICAR 均正常），待 Backend/Infra 定位。见 `qa/reports/QA核验报告-测试环境直接测试-20261222.md`。
- 第 108 轮（2026-12-22）：深挖十三轮黑盒 E2E 新腿 3 例（附加费全字段编辑/空名拦截/任务中心+WMS 十一页 real 明示；frontend §106）+ round106 保存文案口径适配，Cucumber **476** / E2E **104 passed 零隔离**。见第 108 轮报告。
- 第 109 轮（2026-12-22）：WMS 工作站页接线黑盒新卷 wp10-round109-wms 4 场景（波次真列表含空波次 orderCount=0、认领本仓定界关键字、按仓上架回填、目录尺寸重量回读与无尺寸 400 拦截；backend §139/frontend §107-§109）+ E2E wms-round109 3 例 + round108 旧腿接线口径适配，Cucumber **480** / E2E **107 passed 零隔离**。见第 109 轮报告。
- 第 110 轮（2026-12-23）：深挖十四轮黑盒新卷 wp10-round110-deep14 3 场景（浮点 customerId 精确 403 不落单/本客户放行、互斥组异模式 400 不落库、认领 12 单分页无重叠；backend §140）+ E2E wms/omp-round110 2 例（认领分页 UI 翻页换行、产品审核尺寸列 30×20×10/1.5/1.20；frontend §110），Cucumber **483** / E2E **109 passed 零隔离**。见第 110 轮报告。
- 第 111 轮（2026-12-23）：深挖十五轮黑盒新卷 wp10-round111-deep15 6 场景（收货重复行累计超收/空收货、散件分箱混收上架计划恰 10、销毁互斥 409、截断确认后可用再降重确认、OMS 库存/库龄分析子账号仓库收窄、看板无币种未计费不崩+OMS 未审核账单不入未核销；backend §141）+ wp03 盘点冻结腿 §141 口径适配，Cucumber **489** / E2E **109 passed 零隔离**。见第 111 轮报告。
- 第 112 轮（2026-12-23）：深挖十六轮黑盒新卷 wp10-round112-deep16 8 场景（补收不双收合计 2.5、箱唛幂等、认领失效窗+查重、换标累计、截单收口、移库列表定界、盘点范围冻结、币种归一+看板参数+已结算含调整；backend §142）+ 旧腿 §142 口径适配 4 处，**D-112-01** 截单 CANCELLED 无迁移放宽检查约束致 dispose 400，R112-05 `@d112-01` 隔离（cucumber.mjs tags 排除），Cucumber **496 passed + 1 隔离** / E2E **109 passed**。见第 112 轮报告。
- 第 117 轮（2026-12-24）：深挖十九/二十轮+客户编辑/OMS截单黑盒新卷 wp10-round117-deep19-20 4 场景（客户编辑 null/空串/空白400/悬空仓400/未知404+审计只落字段名、OMS截单重复409他客户404、keyword detail子串零命中动作名命中、PDA注册审计不落凭证；frontend §114/§115、backend §145）+ E2E omp/oms/wms-round117 3 例（客户编辑保存回填、OMS截单恰一次POST、收货禁用明示）+ 套件适配（第78/96轮审计腿 keyword 收窄改 action/target 查询、第89轮充值清表单重填），Cucumber **508 passed 零隔离** / E2E **115 passed**。见第 117 轮报告。
- 第 118 轮（2026-12-24）：深挖二十一轮黑盒新卷 wp10-round118-deep21 5 场景（方案并发重叠恰一成 PLAN_OVERLAP+幽灵客户404+有效期倒置400、仓租毒丸隔离正常户出单0.01+RENT_DAILY_FAILED预警去重、凭证双并发封顶5、平台取消传播CANCELLED+无存量EXCLUDED、REJECTED补配对同docNo重评+运营拒绝不复活；backend §146），Cucumber **513 passed 零隔离** / E2E **115 passed**。见第 118 轮报告。
- 第 120 轮（2026-12-25）：深挖二十三/二十四轮黑盒新卷 wp10-round120-deep23-24 4 场景（公告附件双并发封顶10+发布后追加/移除拒绝、计费校验矩阵保存拦截+合法0放行、保险基数启用拒停用放行+燃油/方案负值、建角色/员工审计 actor=创建者；backend §147）+ E2E omp/oms/wms-round120 4 例（脏弹窗关闭路、仓租归属硬拦截、转运切仓取消回滚/确认清产品、盘点实盘脏切换/取消确认；frontend §117）+ TC-WP08-040 保险基数停用保存适配，Cucumber **517 passed 零隔离** / E2E **126 passed**。见第 120 轮报告。
- 第 121 轮（2026-12-25）：深挖二十五/二十六轮黑盒新卷 wp10-round121-deep25-26 3 场景（operator 带令牌落痕 qaauto+旧两处 omp-operator 断言同步、容量共池凭证计入水位+公告超限拒收中性文案、并发 dispatch 自动确认恰尝试一次 DbTool 到期夹具；backend §148）+ E2E omp/oms-round121 3 例（汇率脏弹窗关闭路、公告页容量共池呈现、凭证拒收原文+出清提示；frontend §118）+ 第 102/66 轮旧腿 §118 脏关闭适配，Cucumber **520 passed 零隔离** / E2E **129 passed**。见第 121 轮报告。
- 第 122 轮（2026-12-25）：深挖二十七轮后端黑盒新卷 wp10-round122-deep27 5 场景（shop 全局唯一跨客户 409+软删客户登录 ACCOUNT_DISABLED/旧令牌失效、claim 同跟踪号五路并发恰一活跃单、zip>1024 条目拒收+FUEL/TAX 死配置/段表空导入幽灵 owner/费用项坏条件保存拒绝、pool 运营拒绝后外部 cancel CANCEL_REJECTED 终态不逆转+ORDER_REJECTED 重推去重、100 字符费用项名费用行截断 64 落单；backend §149），Cucumber **525 passed 零隔离** / E2E **129 passed**。见第 122 轮报告。
- 第 124 轮（2026-12-25）：深挖三十/三十一轮黑盒新卷 wp10-round124-deep30-31 4 场景（outbox/库存并发冲刷认领恰一次、订单/预报双通道 DUPLICATE 非 500 池单恰一+冲突落点、规则条件漂移到期跳过清痕落点、跨客户同店 409 DUPLICATE_CODE+并发抢登恰一成；backend §151/迁移 43/44）全绿，Cucumber 532/534（2 红既有 webhook 等待 flake）；E2E omp/oms-round124 4 例（定价锁藏/停用预览脏关闭/切客户不出错账/凭证不串单；frontend §121）因 **D-124-01** WMS StockView 模板分号被 prettier 删除致生产构建红未执行，待 Frontend 修复后复跑整轮。见第 124 轮报告。
- 第 124 轮复跑（2026-12-25/26，分支 qa/round124-rerun）：D-124-01 修复合入后整轮单跑 WITH_E2E=1 最终 **EXIT=0**（API 21 / Cucumber **534/534** / E2E **136/136**），webhook 聚合/间隔两场景绿销项，基线确认 534/136。复跑中定性并适配：frontend §121 real 锁藏致 6 例旧 E2E 断言旧口径（定价 create/edit/discard 禁用、运费 note 文案；omp-backlog-a14a21/omp-round63/omp-round95/omp-round106 按新口径改断言明示+禁用+回读，不降强度）、oms-round124 新 spec 未重填金额（表单成功后清空）补填；Cucumber 5s 步超时 flake（DbTool JVM/多 REST 步）按第 37 轮口径补 step timeout（wp04 认领回拨/wp01 会话装配/p0011 收窄 WMS 维，断言不变）。见第 124 轮报告复跑节。
- 第 125 轮（2026-12-26）：深挖三十二/三十三轮黑盒新卷 wp10-round125-deep32-33 4 场景（四路并发同推入队幂等池单/消息各恰一+并发放行同单、规则动作漂移按摄入快照、SENDING 认领三字段下发+租约过期接管恰一次+未过期不接管、凭证保留期手动清理 dry-run 默认/非法 400/真清 REMOVED/租户隔离待审不清；backend §152/§153）+ E2E omp-round125 3 例（认领列真呈现含租约过期明示、清理面预览门控真清确认、费用单 real 四面；frontend §124/§125），整轮单跑 WITH_E2E=1 **EXIT=0**（API 21 / Cucumber **538/538** / E2E **139/139**），基线更新 538/139。首跑并行 Jenkins 补跑重置共享 dev 库致 Cucumber 364 红+运行时重启杀进程，复跑销项。见第 125 轮报告。
- 第 126 轮（2026-12-26）：深挖三十四轮黑盒新卷 wp10-round126-deep34 6 场景（物流商/渠道建改启停绑仓三校验+OMS 目录收回+clearFreight、方案挂载差量/更新 clearFuelPct/审核保持/废弃拒绝、管线更新阈值 clearThresholds/模板变更 OUT_OF_SYNC 一键同步、分区保存替换行集/段表导入负价拒绝/燃油追加重叠拒绝、OMS 改渠道他客户 404/本客户回读、WMS 退件登记清点上架 COUNTED 回读；backend §154/迁移 48）+ E2E omp/oms/wms-round126 4 例+三处旧锁藏腿适配 §126 接通口径（frontend §126），整轮单跑 WITH_E2E=1 **EXIT=0**（API 21 / Cucumber **544/544** / E2E **143/143**），基线更新 544/143。过程含 QA 卷三修、webhook 聚合 flake 一次、运行时重启两次，复跑销项。见第 126 轮报告。
- 第 127 轮（2026-12-27）：深挖三十五/三十六轮黑盒新卷 wp10-round127-deep35-36 6 场景（全局订单四类跨租户、工单筛选/三端状态机/取消终态、退件正次品批量原子；backend §155/§156/迁移 49）+ 夜间 #18 三例归因修复（RENT-002 日期依赖、WP04 文案过期、R125-03 竞态，均非产品缺陷）+ E2E omp/oms/wms-round127 6 例含 UI 换肤冒烟（frontend §127/§128），API 21 / Cucumber **550/550 零隔离** / E2E **148 passed + 1 skipped**（D-127-01 WMS 次品批量结果面板不可见隔离），基线更新 550/148+1隔离。见第 127 轮报告。
- 第 128 轮（2026-12-27）：深挖三十七轮黑盒新卷 wp10-round128-deep37 5 场景（三端工单附件隔离/终态禁传/越界 404、满意度一次定版、SLA 建规则扫描去重与阈值校验；backend §157/迁移 50）+ E2E omp/oms/wms-round128 4 例 + D-127-01 去隔离复跑通过（frontend §129/§130），API 21 / Cucumber **555/555 零隔离** / E2E **153 passed 零隔离**，基线更新 555/153。分段跑：run1 E2E 全绿、Cucumber 旧 webhook 负载超时 1 红，run3 复跑 Cucumber 555/555。见第 128 轮报告。
- 第 129 轮（2026-12-27）：深挖三十八/三十九轮黑盒新卷 wp10-round129-deep38-39 5 场景（bind-token 四状态回查/撤销即失效幂等/已消费已过期拒绝/他租户 404、OMP-7.12 菜单授权可见性、工单/公告附件 summary 定界与剩余递减；backend §158/§159/迁移 51）+ TC-WP01-001 权限计数同步 418→425 + E2E omp/oms-round129 4 例（frontend §131/§132），API 21 / Cucumber **560/560 零隔离** / E2E **157 passed 零隔离**，基线更新 560/157。run1 三红归因（旧计数断言、撤销时刻精度比对、公告列表回执形状）修正后 run2 被运行时重启杀进程无结果，run3 全量 EXIT=0。见第 129 轮报告。
- 第 130 轮（2026-12-27）：深挖四十轮黑盒新卷 wp10-round130-deep40 2 场景（充值凭证 summary 双端定界与剩余递减、容量 breakdownBytes 三分项和=usedBytes；backend §160）+ E2E omp/oms-round130 2 例（OMS 凭证 summary 呈现递减、OMP 容量三分项呈现；frontend §133）+ omp-round121 标题断言同步三类共池，API 21 / Cucumber **562/562 零隔离** / E2E **159 分段全绿零隔离**，基线更新 562/159。run1 两红归因（容量面令牌权限、旧腿标题口径）修正后 run2 Cucumber 全绿，E2E wms-round127 负载超时分段复跑绿。见第 130 轮报告。
- 第 131 轮（2026-12-27）：深挖四十一轮黑盒新卷 wp10-round131-deep41 3 场景（预报池摄入 REJECTED 配对修复重推原地重评同 docNo+异常出清+审计、运营拒绝 DUPLICATE 不复活、bind-token 清理 dry-run 默认/活跃不删/天数边界；backend §161）+ E2E omp-round131 1 例（清理卡预览门控/天数改动禁用/确认真清；frontend §134），单跑 WITH_E2E=1 **EXIT=0**，API 21 / Cucumber **565/565 零隔离** / E2E **160/160 零隔离**，基线更新 565/160。见第 131 轮报告。
- 第 135 轮（2026-12-28）：深挖四十五轮黑盒新卷 wp10-round135-deep45 2 场景（8 并发公告确认幂等只落一条+popup 出清、幽灵/跨租户 roleId 建员工 404 不落库本租户放行；backend §165），分段组合 API 21 / Cucumber **576/576 零隔离** / E2E **160/160 零隔离**，基线更新 576/160。run1 QA 断言精度过严+E2E 时序抖动、run2 R63 clamd 端口竞态、run3 运行时重启杀进程，run4 复跑 Cucumber 全绿。见第 135 轮报告。
- 第 136 轮（2026-12-28）：深挖四十六轮黑盒新卷 wp10-round136-deep46 2 场景（退件/异常件他客户产品 400 不落库、幽灵 404、无客户现场件放行、空行/零清点退件直达 PROCESSED 生成费用单；backend §166）+ oms-exception 旧卷夹具适配新归属口径，分段组合 API 21 / Cucumber **578/578 零隔离** / E2E **160/160 零隔离**，基线更新 578/160。run1 运行时重启杀进程、run2 旧夹具失效+R136 夹具 409+E2E 时序抖动、run3 Cucumber 全绿 E2E wms-round127 超时单 spec 复跑 2/2 绿。见第 136 轮报告。
- 第 137 轮（2026-12-28）：深挖四十七轮黑盒新卷 wp10-round137-deep47 2 场景（8 并发次品弃置申请回同一单待审批恰一、预警聚合溢出留 PENDING 不假 SENT 且冲刷后全量真实送达；backend §167）+ warning-module 旧截断场景适配新溢出口径，分段组合 API 21 / Cucumber **580/580 零隔离** / E2E **160/160 零隔离**，基线更新 580/160。run1 warning webhook 两时序抖动+E2E wms-round127 超时、run2 Cucumber 全绿 E2E 段运行时重启杀进程后单独复跑全卷 160 绿。见第 137 轮报告。
- 第 138 轮（2026-12-29）：深挖四十八轮黑盒新卷 wp10-round138-deep48 2 场景（超长单号/地址推单与超长跟踪号预报 REJECTED 点名不 500 不毒单、计价四处整表替换审计落点齐全不落价格原文；backend §168），分段组合 API 21 / Cucumber **582/582 零隔离** / E2E **160/160 零隔离**，基线更新 582/160。run1 Cucumber 全绿 E2E wms-round127 已知时序抖动 159/160，该 spec 单跑 2/2 绿。见第 138 轮报告。
- 第 139 轮（2026-12-29）：深挖四十九轮黑盒新卷 wp10-round139-deep49 2 场景（快照清空 8 并发首访处置状态只种子一份、子账号并发停用+重置密码不丢更新；backend §169），分段组合 API 21 / Cucumber **584/584 零隔离** / E2E **160/160 零隔离**，基线更新 584/160。run1 E2E 全绿 Cucumber 583/584（QA 造景语法错），run2 运行时重启杀进程，run3/run4 造景与断言精度修正，run5 EXIT=0 全绿。见第 139 轮报告。
- 第 140 轮（2026-12-29）：深挖五十轮黑盒新卷 wp10-round140-deep50 2 场景（8 并发确认同一出库单异常只落一条预警消息、阈值拉满 8 并发充值审核只落一条未处理余额预警；backend §170），分段组合 API 21 / Cucumber **586/586 零隔离** / E2E **160/160 零隔离**，基线更新 586/160。run1 运行时重启杀进程，run2 Cucumber 585/586（QA 断言字段名错）+ E2E 159/160（wms-round127 时序抖动），run3 EXIT=0 全绿，E2E 单跑该 spec 2 passed。见第 140 轮报告。
- 第 141 轮（2026-12-29）：深挖五十一轮黑盒新卷 wp10-round141-deep51 2 场景（无映射库存回写 SKIPPED 明示不刷同步时间、Walmart 写面 error 信封失败落异常队列；backend §171；R64-04 同口径更新），分段组合 API 21 / Cucumber **588/588 零隔离** / E2E **160/160 零隔离**，基线更新 588/160。run1 Cucumber 582/588（clamd 中途被杀 5 例 + R141-02 录入路撞存量缺陷 D-141-01 backing shape 约束、造景改 DbTool 夹具）+ E2E 159/160（wms-round127 时序抖动），run2 EXIT=0 全绿，E2E 单跑该 spec 复跑 2 passed。见第 141 轮报告。
- 第 142 轮（2026-12-29）：深挖五十二轮黑盒新卷 wp10-round142-deep52 2 场景（custom token 真实录入成功 backing ACTIVE 形状补齐/重录不轮换/解绑 DISABLED、backing 经 ERP 面 approve/rotate/suspend/disable 409 守卫拒绝；backend §172；R141-02 造景改回真实录入路），分段组合 API 21 / Cucumber **590/590 零隔离** / E2E **160/160 零隔离**，基线更新 590/160，D-141-01 黑盒复验关闭。run1 QA 端口变量误传、run2 运行时重启杀进程，run3 Cucumber 全绿 + E2E 159/160（wms-round127 时序抖动），该 spec 单跑 2 passed。见第 142 轮报告。
- 第 143 轮（2026-12-29）：深挖五十三轮黑盒新卷 wp10-round143-deep53 2 场景（推单后停用仓放行建单受阻 RELEASE_HELD+RELEASE_BLOCKED 异常队列、PDA 8 并发同 clientActionId 只执行一次 duplicate 回执；backend §173），分段组合 API 21 / Cucumber **592/592 零隔离** / E2E **160/160 零隔离**，基线更新 592/160。run1 两条新场景 QA 断言口径修正、E2E 160 全绿，run2 运行时重启杀进程，run3 API+Cucumber EXIT=0。见第 143 轮报告。
- 第 144 轮（2026-12-29）：深挖五十四轮黑盒新卷 wp10-round144-deep54 2 场景（24 并发充值 RC、24 并发通用费用 GF+账单 BL 单号恒异+6 位序列格式；backend §174），分段组合 API 21 / Cucumber **594/594 零隔离** / E2E **160/160 零隔离**，基线更新 594/160。run1 E2E 156/160、run2 重启杀进程、run3 E2E 158/160，余两例 UI 文案/poll 口径适配后单跑 7/7 绿。见第 144 轮报告。
- 第 145 轮（2026-12-29）：深挖五十五轮黑盒新卷 wp10-round145-deep55 2 场景（计费设置快照清空 8 并发首存、授信/看板全新键 8 并发首存不 500 恰一行；backend §175），分段组合 API 21 / Cucumber **596/596 零隔离** / E2E **160/160 零隔离**，基线更新 596/160。run1 Cucumber 全绿、E2E PG 端口被并行栈占用；E2E 换端口后重启杀进程/后端中途死亡/健康超时数跑，最终 159/160（omp-round127 时序抖动），该 spec 单跑 3 passed。见第 145 轮报告。
- 第 146 轮（2026-12-29）：深挖五十六轮黑盒新卷 wp10-round146-deep56 2 场景（慢 webhook 发送窗口内已处理/规则改名停用不被陈旧回写覆盖、PDA 老拣货波次最老优先不饿死；backend §176），分段组合 API 21 / Cucumber **598/598 零隔离** / E2E **175/175 零隔离**，基线更新 598/175。run1 E2E 173/175（omp-round124 超时、wms-round127 时序抖动），两 spec 单跑复绿。见第 146 轮报告。
- 第 147 轮（2026-12-29）：深挖五十七轮黑盒新卷 wp10-round147-deep57 2 场景（8 并发同编码建仓、8 并发同 SKU 建品+同账号建员工，恰一成功其余 409 DUPLICATE_CODE 明示不泄露约束名/SQL；backend §177），分段组合 API 21 / Cucumber **600/600 零隔离** / E2E **175/175 零隔离**，基线更新 600/175。run1 重启杀进程无结果；run2 E2E 174/175（omp-round124 下拉未展开），QA 加展开重试后该 spec 单跑 3 passed。见第 147 轮报告。
- 第 148 轮（2026-12-29）：深挖五十八轮黑盒新卷 wp10-round148-deep58 3 场景（预警 SENDING 认领只发一次、陈旧认领回收/新鲜不抢、PDA 积压最老优先；backend §178+迁移 52）+ E2E omp-round148 发送中标签/筛选 1 例 + R146 SENDING 适配 + 下拉 force 点击 harness 兜底，分段组合 API 21 / Cucumber **603/603 零隔离** / E2E **176/176 零隔离**，基线更新 603/176。run1 E2E 173/176 三例时序抖动，单跑复绿。见第 148 轮报告。
- 第 133 轮（2026-12-28）：深挖四十三轮黑盒新卷 wp10-round133-deep43 4 场景（callbackUrl/webhook 私网保存拒绝九样本+公网放行、发送期 rebinding 拒绝、重算意外异常 FAILED 落任务中心；backend §163）+ D-133-01 守卫运营者白名单默认空/QA 栈注入 stub 主机 + 夜间 #19 归因（Cucumber mass fetch failed=被测栈被杀环境死亡、E2E 两例时序抖动），复跑 WITH_E2E=1 **EXIT=0**，API 21 / Cucumber **571/571 零隔离** / E2E **160/160 零隔离**，基线更新 571/160。见第 133 轮报告。
- 第 132 轮（2026-12-28）：深挖四十二轮黑盒新卷 wp10-round132-deep42 2 场景（账单导出通用费用明细含冲减负行明细和=总额/docCount 含通用费用行、bind-token 清理调度 dry-run 默认只报不删；backend §162），单跑 WITH_E2E=1 **EXIT=0**，API 21 / Cucumber **567/567 零隔离** / E2E **160/160 零隔离**，基线更新 567/160。见第 132 轮报告。
- 第 123 轮（2026-12-25）：深挖二十八/二十九轮黑盒新卷 wp10-round123-deep28-29 5 场景（计费并发整表替换终态非并集+燃油重叠恰一成、延时规则禁用清痕异常落点+并发 apply-due 只应用一次、重置密码旧令牌 401、错码 5 次锁定 attempt_count=5、PDA 绑定令牌并发恰一+扫码 REJECTED 回执；backend §150/迁移 42）+ E2E omp-round123 3 例（令牌分端键、角色回读失败禁用保存、请求超时明示；frontend §119）与 harness 同步（登录分端键、公告发布二次确认），Cucumber **530 passed 零隔离** / E2E **132 passed**。见第 123 轮报告。
- 第 119 轮（2026-12-25）：深挖二十二轮前端黑盒 E2E omp/oms/wms-round119 7 例（收货累计实收两次提交只落增量+完成收货两击、处置状态集/员工候选目录失败落独立错误区、脏守卫新五组之四：定价费用项/集成登记/新建出库/角色弹窗；frontend §116）+ 第 117 轮收货腿口径适配（禁用明示条退役），Cucumber **513 passed 零隔离** / E2E **122 passed**。见第 119 轮报告。
- 第 116 轮（2026-12-24）：深挖十八轮黑盒新卷 wp10-round116-deep18 4 场景（账单重复 id 400 不双过账+BILL_GENERATED 审计、核销微额拒绝/9.99999 舍入全额/零额账单确认关闭、webhook 非授权 IGNORED_UNAUTHORIZED+异常落点解绑放行、RECHARGE_SUBMITTED 审计不落流水号；backend §144）+ 套件口径适配（第 64/68 轮 webhook 授权夹具含假令牌、仓租批次回拨 40 天与未来日改过去/当日、负载步 timeout），Cucumber **504 passed 零隔离** / E2E **112 passed**。见第 116 轮报告。
- 第 115 轮（2026-12-24）：移库取消接线黑盒 E2E wms-round115 2 例（滞留筛选含/不含、页面取消+已取消呈现终态无动作；frontend §113），Cucumber **500 passed 零隔离** / E2E **112 passed**。见第 115 轮报告。
- 第 114 轮（2026-12-24）：深挖十七轮黑盒新卷 wp10-round114-deep17 3 场景（移库取消全量退回/终态 409、olderThanHours 滞留筛选、盘点冻结期取消与箱上架拒绝解冻后完成；backend §143）+ E2E omp-round114 1 例（对接页单面失败其余面呈现；frontend §112），Cucumber **500 passed 零隔离** / E2E **110 passed**。见第 114 轮报告。
- 第 113 轮（2026-12-23）：D-112-01 去隔离——Infra 第四十支迁移放宽截单 CANCELLED check 约束后，R112-05 摘 `@d112-01`、cucumber.mjs 移除 tags 排除，原断言复跑销项，Cucumber **497 passed 零隔离** / E2E **109 passed**。见第 113 轮报告。
- 第 103 轮（2026-12-22）：D-102-01 去隔离复跑（Backend 删库区前校验下有库位拦截），Cucumber 466 / E2E **96 passed 零隔离**。见第 103 轮报告。
- 第 102 轮（2026-12-22）：深挖十一轮黑盒 E2E omp/oms-round102 3 例（库区/库位新建删除/重码拦截、系统虚拟库位页面禁用+REST 直删 400 SYSTEM_OBJECT_PROTECTED、OMS 认领 real 回读/页面认领落服务端、店铺 UI 建店填值保留落表，frontend §102），**D-102-01** 删下有库位库区 HTTP 200 孤儿化库位 1 例隔离，Cucumber 维持 466 / E2E 95 passed + 1 隔离。见第 102 轮报告。
- 第 89 轮（2026-12-20）：跨客户 id 与幂等新卷 wp10-round89-deep3 3 场景（他客户 id 六动作面 404、充值同键重试回原单/异载荷 409/未带键各落一单、并发同键只落一单；api-client 状态面补 account）+ E2E round89 2 例（充值双击只落一单成功后再充第二单绿；上传并发去重 D-89-01 fixme 隔离——POST 恰 1 次但同 id 附件行重复呈现），Cucumber 442 / E2E 79 passed + 1 隔离。见第 89 轮报告。
