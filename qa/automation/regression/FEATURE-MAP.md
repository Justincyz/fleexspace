# 用例库 → Gherkin feature 映射规划（FEATURE-MAP）

> 基准：QA《领星证据全量测试用例库》169 例 + 机制用例 13 例（TC-WP08-029~041）= **182 条**
> （存「开发文档」目录）。本表是**规划映射**，不是完成清单：只有标注「已落地」的
> feature 真实存在且可跑；其余为后续批次的转化顺序，禁止把规划当覆盖上报
> （AGENTS.md §1.4 覆盖口径）。

## 转化原则

1. 一份 feature 对应一个工作包主题域（与用例库分卷一致），文件放 `regression/features/`，命名 `wp<NN>-<主题>.feature`。
2. 每条场景在 feature 头部或场景注释里标注对应用例编号（TC-WPxx-NNN），逐条可追溯。
3. step 定义按域拆分（`step-definitions/wp<NN>-*.steps.ts`），HTTP 调用只走 `lib/api-client.ts` 共享层；造数口径优先复用演示种子与各域服务夹具，不在 step 里拼裸 SQL。
4. 优先级：★重点 corner case（38 例）先行；计费类场景的预期金额一律读黄金数据集（机制版黄金数据集批准后接入，AGENTS.md §7.2 第 3 条——批准前计费 feature 只写结构、不钉预期值）。

## 已落地

| feature 文件 | 对应用例 | 状态 |
|---|---|---|
| `features/d0007-submit-gate.feature` | TC-WP06-003（可下单校验）、TC-WP06-004（限制下单金额） | ✅ 已落地并实跑通过（2026-12-07，3 场景）；蓝本 = QA 第 18 轮真服务实跑口径 |

另：Playwright API 套件（`api/`）已覆盖第 18 轮联合实跑场景（健康/OMP 客户+分页/预警 handle/OMS 提交门/WMS 列表分工），其中 D0007 三场景与上表 feature 同口径双轨。

## 待转化规划（按建议批次顺序）

| 批次 | feature 文件（规划名） | 用例范围 | 条数 | 前置条件 |
|---|---|---|---|---|
| B1 | `wp06-abnormal-intercept.feature` | TC-WP06 其余（异常落点/截单/分区校验） | 24 | WMS 截单队列场景造数夹具 |
| B2 | `wp05-outbound-chain.feature` | TC-WP05（一件代发出库全链） | 19 | 波次/拣货/复核/称重全链 API 驱动口径 |
| B3 | `wp04-inbound-chain.feature` | TC-WP04（入库→上架/认领/退货） | 26 | 入库收货造数夹具 |
| B4 | `wp03-inventory.feature` | TC-WP03（库存内核/FIFO 锁定） | 15 | — |
| B5 | `wp07-billing-base.feature` | TC-WP07（报价方案/操作费/授信） | 41 | 机制版黄金数据集批准后钉金额预期 |
| B6 | `wp08-freight-engine.feature` | TC-WP08（物流费引擎，含机制 029~041） | 59* | 同 B5；*含跨卷引用，逐条去重后以用例库为准 |
| B7 | `wp09-billing-closeout.feature` | TC-WP09（费用单/账单/核销） | 20 | 同 B5 |
| B8 | `wp01-platform.feature` | TC-WP01（租户/账号/权限） | 23 | 多账号夹具 |
| B9 | `wp02-masterdata.feature` | TC-WP02（主数据） | 11 | — |
| B10 | `wp10-pages.feature`（或转 e2e/） | TC-WP10（三端页面集，多为 UI 口径） | 26 | 浏览器 E2E 套件先行（playwright install 浏览器内核） |

合计与用例库 182 条的勾稽：各卷条数含跨卷引用条目（如 WP08 的 59 含被引条目），
逐条唯一计数以用例库原文为准；每批落地时在本表补「已落地」行并给出逐条编号清单。
