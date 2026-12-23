# QA 核验报告 · 第 109 轮 · WMS 工作站页接线黑盒

- 日期：2026-12-22
- 分支：`qa/round109-wms`（自 main `dd00583` 切出）
- 核验对象：frontend §107/§108 十二页 real 接线 + §109 四页真列表，backend §139 四面真列表（契约 WMS v1.0.28）
- 基线：Cucumber 476 / E2E 104

## 1. 做了什么

- **Cucumber 新卷** `wp10-round109-wms.feature` 4 场景（476→480），造景全走 REST 隔离仓：
  - R109-01 波次真列表：备货建单入波 OPEN 行 orderCount=1；标记异常摘走唯一订单波次消散成空波次，真列表仍可见、orderCount 如实 0、状态 DISSOLVED（派生口径下不可见，§139 核心）；他仓列表不含本仓波次。
  - R109-02 认领真列表：双仓各一单，本仓列表只含本仓、关键字大小写不敏感恰命中一单、EXPIRED 状态筛选回 0。
  - R109-03 按仓上架真列表：本仓上架单全数入列，行回填 inboundOrderId/inboundDocNo/customerId；他仓不入列。
  - R109-04 产品目录：已维护产品长宽高重量逐值回读；无尺寸建产品保存期 400 明示拦截且不落目录（尺寸重量为必填主数据，目录 null 行仅存量/自动建档可达，backend 单测已钉 null 回读，本轮登记不冒充黑盒造景）。
- **E2E 新腿** `wms-round109-wms.spec.ts` 3 例（104→107）：到仓扫描既有认领台账真列表回读（REST 预置、刷新保持，非本次会话创建）；基础数据产品页签目录呈现 DEV-SKU-001 且无「目录未返回」；波次/上架真列表台账呈现无错误区。
- **旧腿接线后口径适配**（非降标准）：`wms-round108-deep13.spec.ts` 十一页由 real 明示断言改明示条退役 + 台账/工作站锚点呈现 + 无错误区；`omp-round108-deep13.spec.ts` 任务中心改真列表呈现 + 明示条退役 + 无错误区。
- helper：automation api-client 新增四真列表面；e2e lib 新增 `createClaimFixture()`。

## 2. 测试数字

终跑 `WITH_E2E=1 ./run-all.sh`（E2E 栈端口经环境覆盖 18092/15471/5193-5195 避 testenv 占用；clamd 跑前拉起确认运行）**EXIT=0**：API `21 passed (7.5s)` + Cucumber `480 scenarios (480 passed)` / `4421 steps (4421 passed)` + E2E `107 passed (10.0m)`、`E2E ALL PASS`、`AUTOMATION ALL PASS`。**零产品缺陷、零隔离**，断言未放宽。

过程登记：首跑 R109-04 造景口径两处修正（无尺寸建产品实为 400 必填拦截、目录按仓可见客户定界隔离仓回空列属正确口径），E2E 基础数据产品表在页签内须先点页签、复核/称重表选单后才呈现改工作站选择器锚点；中途运行时重启杀全量与 clamd，重拉 clamd 后整轮重跑；运行副产物 frontend/package-lock.json 改动已回退、不入提交。均为套件/环境面，非产品缺陷。

## 3. 覆盖用例

无新增 TC-WP 编号（182 条已收官）；承接 frontend §107/§108/§109 QA 接力腿与 backend §139 四面，互引 frontend §106 明示登记销项。

## 4. 未做与阻塞

无阻塞。登记维持：目录未维护 null 黑盒造景不可达（必填拦截，backend 单测已钉）；认领台账翻页 UI 未建（frontend §109 登记）；OMP 产品审核页尺寸重量列未消费目录新字段（同登记）。

## 5. 需要谁接什么

**总控**集成 `qa/round109-wms`，计数 Cucumber **480** / E2E **107 passed 零隔离**。

**落档证据**：本报告 + `qa/automation/regression/FEATURE-MAP.md` 第 109 轮行 + `qa/automation/README.md`、`qa/e2e/README.md` 第 109 轮条目 + feature/spec 头注，互引 frontend/README §107/§108/§109、backend/README §139。
