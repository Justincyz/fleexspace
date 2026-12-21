# 账单收口四表与费用单/异常单扩展结构与字段口径（WP-09 费用单与一单到底端到端收口）

> 对应迁移：`database/migrations/V20261206190036__add_billing_closeout_tables.sql`（本仓库第九支迁移）；账单生成日期列扩展对应 `database/migrations/V20261213210000__add_bill_generate_date.sql`（第二十四支迁移，2026-12-13 Infra 已落定）
> 结构来源：fleex-billing 模块 WP-09 新实体（Bill / BalanceFlow / AsyncTask / RechargeOrder）与 fleex-inbound FeeDocument / FeeDocumentLine、fleex-outbound OutboundException 的实体变更（Backend 设计说明见 worktree `backend/README-后端进度.md` §13.4），Infra 评审 2026-12-06。
> 口径依据：完整开发规格 §5.7 / §7.1 / §7.7 / §9.1、§10.2 #5 与决策 D0007；批次 C / H02 / I / M1 实测口径（费用单生成时点转已出账、调整金额出账时过账、扣负必落异常）。
> 状态：**Infra 已评审、空库验证通过，已落定（2026-12-06，QA 第 13 轮有条件通过、S3 条件补断言后合入 main，总控确认落定）**（同 WP-04 / WP-05 / WP-07 / WP-08 / WP-06 落定前纪律）。

## 全表通用约定

| 项 | 口径 |
|---|---|
| 公共列 | 4 张新表均为实体表，每表含 `id`（bigint identity 主键）、`tenant_id`（bigint，非空）、`created_at` / `updated_at`（timestamptz）、`created_by` / `updated_by`（varchar(64)），来自 BaseEntity；本支无 @ElementCollection 集合表 |
| tenant_id | 全表预留、一期单租户先行；不可改目前由 JPA `updatable=false` 在**应用层**保证，**数据库层无约束兜底**，表述不得升级为「DB 层强制」（与前轮同口径备案） |
| 时间存储 | 一律 UTC 存储、按查看端时区渲染（规格 §2.3）；账单账期 `period_start` / `period_end` 为 date（业务日期，仓库时区口径由单据 business_date 归集） |
| 金额精度 | 账单与充值金额 `numeric(19,4)`（4 位，与费用单同口径）；资金流水 `numeric(19,6)`（6 位，逐笔复算保留更高精度，见 bl_balance_flow 节备案）；费用单 `settlement_amount` 为 `numeric(19,4)` |
| 枚举 | varchar + CHECK 约束落库，取值见各表 |
| 跨表引用 | 一律 id 列、**无数据库外键**（全仓既定约定，引用完整性由应用层维护）。Hibernate DDL 与本迁移的已知差异（FK 不落、Infra 追加的索引与唯一约束为 Hibernate 不生成项）按前轮备案，Flyway 接通做 pg_dump 双向 diff 时按备案对齐 |
| 默认值 | 新表内状态字段的 Java 初始化默认值（`status = UNRECONCILED` / `PENDING`、金额 ZERO）不落 DB DEFAULT，与 Hibernate DDL 一致，由应用层写入；**例外**：存量表 ALTER 加非空列 `adjusted` / `adjustment` 带 DB DEFAULT false 回填存量行（WP-07 先例，与实体 Java 默认 false 同值，迁移评审发现 1） |
| 金额非负 | 本轮定案：金额列一律不加非负 CHECK——流水金额带符号、余额可为负（D0007 落账口径），其余金额列因调整 / 冲回 / 轧差存在带符号路径（迁移评审发现 4） |
| 索引 | 迁移内含二级索引 7 个（逐表注明）；唯一约束 2 处（两张单据表的 doc_no 租户内唯一，§13.4 对 bl_bill 为「建议唯一」、对充值单未提及，Infra 按全仓 doc_no 先例一并采纳，实体未声明 @UniqueConstraint，属已知差异备案） |

## bl_bill — 账单

唯一约束 `uq_bl_bill_doc_no`（tenant_id + doc_no，租户内唯一）。

账单是费用单汇集与对账核销的唯一载体：生成（汇集已计费费用单，费用单同时转已出账）→ 未对账 →（OMP 审核）对账中 →（OMS 确认，不可撤销）已对账 →（OMP 核销）已核销；旁支已废弃（仅未对账 / 对账中可废弃，废弃后费用单回滚为已计费、调整过账等额冲回）。OMS 侧在 OMP 审核前不可见；核销状态与金额随账单本体同步 OMS（规格 §5.7 修正口径，TC-WP09-004 ★）。

| 字段 | 类型 | 口径 |
|---|---|---|
| doc_no | varchar(32) 非空 | 账单号，租户内唯一 |
| customer_id | bigint 非空 | 汇集客户（无外键） |
| warehouse_id | bigint | 汇集单据同仓时落痕；跨仓汇集为空（汇集维度 = 客户 + 币种） |
| currency | varchar(8) 非空 | 汇集币种，自由币种代码、无 CHECK（与既有 currency 列口径一致） |
| period_start / period_end | date 非空 | 账期 = 汇集费用单业务日期 min ~ max（跨列 period_start ≤ period_end 由应用层维护，迁移评审发现 5） |
| generate_date | date | 账单生成日期（规格 §9.1，契约 OMP v1.0.29，第二十四支迁移已落定）：运营选定、允许选今日、未来日服务层拒绝（DB 无未来日 CHECK），请求省略 = 服务端当日；存量行回填 `cast(created_at as date)`（复验库 TimeZone=Etc/UTC）；列可空、无 DB DEFAULT，为存量兼容且与 `Bill.generateDate` 对齐，新生成恒落值 |
| total_amount | numeric(19,4) 非空 | 账单总额（汇集费用单结算金额合计） |
| status | varchar(16) 非空 | `UNRECONCILED` 未对账 / `RECONCILING` 对账中 / `RECONCILED` 已对账 / `WRITTEN_OFF` 已核销 / `DISCARDED` 已废弃 |
| written_off_amount | numeric(19,4) 非空 | 累计已核销金额（支持部分核销）；核销进度（NONE / PARTIAL / FULL）由实体按与 total_amount 比较派生，不落列（written_off_amount ≤ total_amount 由应用层维护，迁移评审发现 5） |

索引：`idx_bl_bill_customer_status`（tenant_id + customer_id + status，OMP 管理与 OMS 可见列表同源）。

## bl_balance_flow — 客户资金流水

客户余额变动的唯一落账记录（BalanceLedgerService 为唯一过账入口）：同步更新余额 + 逐笔流水（带变动后余额，余额链可逐笔复算，TC-WP09-013）+ 触发余额预警评估。OMS 资金流水与 OMP 逐项一致靠两端同读本表，无第二口径。

| 字段 | 类型 | 口径 |
|---|---|---|
| customer_id | bigint 非空 | 客户（无外键） |
| currency | varchar(8) 非空 | 流水币种（余额按客户 × 币种维护） |
| type | varchar(24) 非空 | `FEE_CHARGE` 费用单计费过账（已计费时点，金额 = −结算金额）/ `ADJUSTMENT_CHARGE` 手动调整金额出账时合并过账 / `ADJUSTMENT_REVERSAL` 账单废弃冲回（与调整过账等额反向）/ `RECALC_DELTA` 重新计费差额轧差（可正可负）/ `RECHARGE_CREDIT` 充值审核通过入账 |
| amount | numeric(19,6) 非空 | 带符号变动额（扣费为负、入账为正），**不加非负 CHECK** |
| balance_after | numeric(19,6) 非空 | 变动后余额（可为负——D0007 / 批次 H02 场景余额可扣至负数，负余额另落异常单 + 预警，流水如实记负值） |
| ref_type | varchar(24) | 来源类型：`FEE_DOCUMENT` / `BILL` / `RECHARGE_ORDER` |
| ref_id | bigint | 来源单据 id（无外键） |
| ref_doc_no | varchar(32) | 来源单据号（过账幂等在应用层按费用单号保证；同一来源可有多笔合法流水——如调整过账与冲回——DB 不落唯一约束） |
| note | varchar(512) | 流水说明（如 OMS 显示「费用补收」类文案的落痕） |

索引：`idx_bl_balance_flow_chain`（tenant_id + customer_id + currency + id，流水链序，id 序即落账序）、`idx_bl_balance_flow_ref`（tenant_id + type + ref_doc_no，过账幂等查询与来源反查）。

> 精度备案：本表 amount / balance_after 按实体为 6 位小数，与费用单金额 4 位口径不同（迁移评审发现 3）——流水逐笔复算保留更高精度，按实体转写；后续若计费引擎引入未舍入行金额（TC-WP09-012 补丁项），流水精度即为承接口径。

## bl_async_task — 任务中心任务

导出与重新计费一律走任务记录：两页签（任务列表 / 重新计费任务）同源本表按 type 区分。字段对齐实测列：任务 ID（id）/ 数据来源 / 状态 / 单据数 / 成功数 / 失败数 / 失败原因 / 时间（created_at）/ 创建人（created_by）。本轮执行为同步落记录（任务在调用内完成并定格状态）；异步执行器接入属 WP-10 装配事项，任务字段口径不变。

| 字段 | 类型 | 口径 |
|---|---|---|
| type | varchar(16) 非空 | `BILL_EXPORT` 账单导出 / `RECALCULATION` 费用单重新计费 |
| status | varchar(12) 非空 | `SUCCESS` / `FAILED`（无中间态——同步落记录口径；WP-10 接异步执行器时若需 PENDING / RUNNING 须随枚举扩展另行 ALTER 扩 CHECK） |
| data_source | varchar(128) | 数据来源（如「账单导出」「费用单重新计费」+ 关联单号） |
| doc_count / success_count / failure_count | integer 非空 | 单据数 / 成功数 / 失败数（success + failure ≤ doc_count 由应用层维护，迁移评审发现 5） |
| failure_reason | varchar(512) | 失败原因，失败任务必须可查（如方案缺失原文「未找到对应的方案」，TC-WP09-006 / 015） |
| file_name | varchar(128) | 导出文件名（账单导出：`Bill_<客户代码>_<账期起~止>_<yyyyMMddHHmmss>.xlsx`） |
| file_content | bytea | 导出文件字节（账单导出 xlsx）；@Lob byte[] 转写（迁移评审发现 6） |

索引：`idx_bl_async_task_type_id`（tenant_id + type + id，页签列表按类型倒序取新）。

## bl_recharge_order — 充值单

充值全链的单据载体：OMS 提交（线下登记，凭证附件 + OCR 回填字段）→ OMP 审核 → 通过入账（落 bl_balance_flow 的 RECHARGE_CREDIT）/ 驳回不入账（驳回即终态、无回滚动作，待客户重提）。

唯一约束 `uq_bl_recharge_order_doc_no`（tenant_id + doc_no，租户内唯一，Infra 按全仓 doc_no 先例采纳）。

| 字段 | 类型 | 口径 |
|---|---|---|
| doc_no | varchar(32) 非空 | 充值单号，租户内唯一 |
| customer_id | bigint 非空 | 客户（无外键） |
| currency | varchar(8) 非空 | 币种必选（未选在应用层拦截） |
| amount | numeric(19,4) 非空 | 充值金额（须为正，应用层拦截） |
| serial_no | varchar(64) | 银行流水号（OCR 回填或人工录入，审核前可修正——实测 OCR 误读须可改） |
| voucher_ref | varchar(128) | 凭证附件引用（上传凭证文件标识） |
| status | varchar(12) 非空 | `PENDING` 待审核 / `APPROVED` 已通过（已入账）/ `REJECTED` 已驳回（不入账） |
| audited_by | varchar(64) | 审核人 |
| audit_note | varchar(255) | 审核备注 |
| idempotency_key | varchar(128) | 客户端幂等键（第三十六支迁移，2026-12-20 Infra 已落定；OMS Idempotency-Key 头，未携带为空；同键同载荷回原单、同键异载荷 409，backend/README §122） |

索引：`idx_bl_recharge_order_customer`（tenant_id + customer_id）、`idx_bl_recharge_order_status`（tenant_id + status，OMP 审核队列）；部分唯一索引 `uq_bl_recharge_order_idempotency_key`（tenant_id + customer_id + idempotency_key，WHERE idempotency_key IS NOT NULL，第三十六支落定）。

## bl_recharge_voucher_attachment — 充值凭证附件（第三十八支，已落定 2026-12-20）

充值单凭证文件体子资源（深挖五轮，backend/README §125）：文件体落公告附件同一存储抽象（本地持久卷首发），本表存元数据/状态/校验和/不透明 storage_key（唯一、永不回前端）。状态两值 READY（可下载）/ QUARANTINED（扫描命中隔离不可下载），扫描三值 PASSED/INFECTED/NOT_SCANNED；状态形状 CHECK 与服务层写入形态对应。上传仅待审充值单、单单最多 5 份、单文件 ≤10MB + 文件头校验 + ClamAV fail-closed。索引 `idx_bl_recharge_voucher_order`（tenant_id + recharge_order_id）。存量 voucher_ref 字符串维持原口径不迁移。

## 存量表扩展（ALTER，非新表）

| 表 | 变更 | 口径 |
|---|---|---|
| in_fee_document | 增 `currency` varchar(8) | 计费币种，由定价方案币种落痕；无方案未计费时为空 |
| in_fee_document | 增 `bill_id` bigint + 索引 `idx_in_fee_document_bill`（tenant_id + bill_id） | 所属账单，生成汇集时回填、账单废弃时清空（无外键，归属一致性由应用层维护，迁移评审发现 5） |
| in_fee_document | 增 `settlement_amount` numeric(19,4) | 实际过账客户余额的金额；行级 4 位舍入口径下与显示合计（total_amount）恒等——领星「未舍入入账差 0.0002」在本引擎以行级舍入后入账从结构上消除（TC-WP09-012 口径，实体字段注释同文） |
| in_fee_document | 增 `adjusted` boolean 非空 default false | 手动调整落痕标记，落痕后本单不可重新计费（批次 C 口径）；DB DEFAULT 仅为存量行回填（评审发现 1） |
| in_fee_document | status CHECK 扩值 | `UNBILLED` 未计费 → `BILLED` 已计费 → `POSTED` 已出账（账单生成时点转入，批次 C / M1 口径；账单废弃回滚为 BILLED）；原 CHECK 仅单值 UNBILLED，以 ALTER 换约束 |
| in_fee_document_line | 增 `adjustment` boolean 非空 default false | 手动调整行标记（增值服务勾选计费 / 人工增减行）；调整行金额在费用单出账时才合并过账（批次 I 口径，TC-WP09-008）；DB DEFAULT 仅为存量行回填（评审发现 1） |
| out_exception | type CHECK 扩值 | 增 `BALANCE_NEGATIVE`（实扣后余额为负，D0007 / 规格 §10.2 #5 落点）/ `ORDER_LIMIT_EXCEEDED`（实扣超限制下单金额，扣费环节二次复核落点）；type 列 varchar(28) 长度足够（新值最长 20），无结构变更 |

## bl_generic_fee_record — 通用费用记录（第二十一支迁移，2026-12-12 Infra 已落定）

决策 D0003 / P0012 项三 c / 规格 §7.8：头程等未结构化费用的独立记账载体，不经报价方案计价。状态 `UNBILLED` 未出账（创建只记账不扣款）→ `BILLED` 已出账（账单汇集时点转入并过账 `GENERIC_FEE_CHARGE`，账单废弃回滚 `UNBILLED` 并冲回 `GENERIC_FEE_REVERSAL`）；`UNBILLED` → `VOIDED` 已作废终态（不物理删除，已出账须先废弃账单回滚）。唯一约束 `uq_bl_generic_fee_record_doc_no`（tenant_id + doc_no）；CHECK：金额非零、状态三值、关联单据类型五值与类型/单号同有同无、状态与 bill_id/作废字段一致性（未出账/已出账须 voided_by/voided_at/void_reason 均空——void_reason 一致性为 Infra 落定修正补齐；已作废须 voided_by 非空白 + voided_at 非空，作废原因服务层可空不强制）。`bl_balance_flow.type` CHECK 同支扩 `GENERIC_FEE_CHARGE` / `GENERIC_FEE_REVERSAL` 两值（与 `BalanceFlow.Type` 七值逐字相符）。索引：`idx_bl_generic_fee_record_customer`（tenant_id + customer_id + status，列表与汇集候选）、`idx_bl_generic_fee_record_bill`（tenant_id + bill_id，账单内回查与废弃回滚）。

## bl_dashboard_config — 看板勾选配置（第二十六支迁移，2026-12-15 Backend 提出，Infra 已评审落定）

决策 D0017 B5 / 补丁 P0017 / 规格 §9.2：客户在 UI 自定义勾选的看板字段/顺序/显隐/参数，按（端 × 配置归属）保存——`end_code` 三值 OMP/OMS/WMS，`owner_key` OMS=客户账号、OMP=TENANT、WMS=仓库 id 字符串；`items_json` 为勾选项数组 JSON 文本 `[{key,visible,sortOrder,params}]`，字段 key 须在后端字段目录内且适用于本端（服务层校验，DB 不兜底目录成员）。唯一约束 `uq_bl_dashboard_config_owner`（tenant_id + end_code + owner_key）；CHECK：end_code 三值、owner_key 非空白。索引 `idx_bl_dashboard_config_owner`（tenant_id + end_code + owner_key，配置读面）。存量口径：新表空起步、无回填；无保存记录时服务层回目录默认勾选（customized=false），不落空行。实现见 backend/README §91。
