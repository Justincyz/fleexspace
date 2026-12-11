# 库存六表结构与字段口径（WP-03 库存内核）

> 对应迁移（草案）：`database/migrations/V20261206133618__add_inventory_core_tables.sql`
> 结构来源：fleex-inventory 模块实体（Backend 设计说明见 worktree `backend/README-后端进度.md` §6.2），Infra 评审 2026-12-06。
> 口径依据：完整开发规格 §2.3 / §4.2 / §4.3 / §5.8 / §6.1 / §6.2、复核 F1 / F4。

## 全表通用约定

| 项 | 口径 |
|---|---|
| 公共列 | 每表含 `id`（bigint identity 主键）、`tenant_id`（bigint，非空）、`created_at` / `updated_at`（timestamptz）、`created_by` / `updated_by`（varchar(64)），来自 BaseEntity |
| tenant_id | 全表预留、一期单租户先行（定位裁决）；落库后不可改目前由 JPA `updatable=false` 在**应用层**保证（静默不写），**数据库层无约束兜底**，表述不得升级为「DB 层强制」（QA 第 1 轮 G3 定性备案） |
| 时间存储 | 一律 UTC 存储、按查看端时区渲染（规格 §2.3）；日期类字段（批次、失效日期）为 date，按仓库属地日期解释 |
| 数量 | 一律 integer 件数；本组六表无金额字段 |
| 枚举 | varchar + CHECK 约束落库，取值见各表 |
| 跨表引用 | 一律 id 列、**无数据库外键**（全仓既定约定，引用完整性由应用层维护） |
| 索引 | 迁移内含 Infra 评审追加的二级索引（Hibernate DDL 不生成），逐表注明用途 |

## inv_inventory — 库存账本行

粒度 = 客户 × 仓 × 产品 × 库位 × 批次 × 质量，唯一约束 `uq_inv_inventory_grain`（含 tenant_id）。

| 字段 | 类型 | 口径 |
|---|---|---|
| customer_id / warehouse_id / product_id / location_id | bigint 非空 | 账本粒度维度，引用主数据 id（无外键） |
| batch_no | date 非空 | 批次号 = 上架日期（规格 §6.1），按仓库属地日期 |
| expiry_date | date 可空 | 失效日期，FIFO 第一排序键；为空者排序最后 |
| quality | varchar(16) 非空 | `POSITIVE` 正品 / `DEFECTIVE` 次品；次品独立行记账、不可被出库锁定 |
| qty_total / qty_available / qty_locked | integer 非空 | 恒等式 `qty_total = qty_available + qty_locked`，由 CHECK `ck_inv_inventory_qty` 兜底 |
| qty_in_transit | integer 非空 | 在途量（入库在途等），**不计入恒等式**；注意移库在途不落本字段、只由 inv_transfer_order 承载（见该表） |
| stocktake_id | bigint 可空 | 盘点冻结标记：非空 = 该行正被此盘点单冻结（冻结行不进锁定候选、禁扣减/移库） |

索引：`idx_inv_inventory_fifo`（FIFO 锁定候选：等值维度 + expiry_date、batch_no 排序）、`idx_inv_inventory_location`（按库位盘点范围）、`idx_inv_inventory_stocktake`（按盘点单反查冻结行，部分索引）。

FIFO 锁定排序（规格 §6.2）：失效日期 ASC（空最后）> 批次号 ASC > 可用数量 ASC > 库位名称 ASC，且仅取可用 > 0 的正品未冻结行；其中**可用数量方向规格只给键序未给方向，现按字面升序实现，待总控复核**（Backend 已标注；索引对两方向均可支撑，无结构影响）。

## inv_inventory_transaction — 库存流水

一切库存增减必有流水，锁定/释放同样落流水（领星不记锁定流水为实测缺陷，复刻修正）。

| 字段 | 类型 | 口径 |
|---|---|---|
| inventory_id | bigint 非空 | 所属账本行 id |
| customer_id / warehouse_id / product_id | bigint 非空 | 冗余维度，供三端按客户/仓/产品直查流水（规格 §4.2 复刻要求三端均可查） |
| type | varchar(24) 非空 | 一等流水类型 12 种：`PUTAWAY_IN` 上架入库 / `DEFECTIVE_IN` 次品生成 / `LOCK` 锁定 / `RELEASE` 释放 / `DEDUCT_OUT` 出库扣减 / `TRANSFER_OUT` 移库出 / `TRANSFER_IN` 移库入 / `ADJUST` 调整 / `STOCKTAKE_LOSS` 盘亏 / `STOCKTAKE_GAIN` 盘盈 / `DEFECTIVE_DESTROY` 次品销毁 / `DEFECTIVE_DISPOSE` 次品处置（次品三类与正品同为一等类型，复核 F4） |
| doc_type / doc_no | varchar(32) / varchar(64) | 来源单据类型与单号 |
| delta_total / delta_available / delta_locked | integer 非空 | 本笔三维变动量（可负）；某行 Σdelta_total 必须恒等于账本 qty_total（流水重演对账） |
| before_* / after_* | integer 非空 | 变动前/后三维快照（total/available/locked），保证流水可独立重演账本 |
| operator | varchar(64) | 操作人 |
| remark | varchar(512) | 留痕备注（如异常自动释放的异常原因，F1） |
| occurred_at | timestamptz 非空 | 发生时间，UTC |
| warehouse_local_time | timestamp 可空 | 仓库时区作业时间（WMS 展示口径，规格 §4.2 warehouse_tz_time），无时区本地时间 |

索引：`idx_inv_transaction_inventory`（单行流水按 id 序重演）、`idx_inv_transaction_doc`（按单据号对照）、`idx_inv_transaction_scope_time`（客户/仓/产品 + 时间范围查询）。

## inv_inventory_lock — 锁定明细

一笔出库单在每个被锁账本行上留一条；账本 `qty_locked` 恒等于该行 `ACTIVE` 明细之和（应用层单点维护）。

| 字段 | 类型 | 口径 |
|---|---|---|
| inventory_id / customer_id / warehouse_id / product_id | bigint 非空 | 被锁账本行与冗余维度 |
| doc_type / doc_no | varchar(32) / varchar(64) 非空（doc_no） | 锁定来源单据（出库单）；按单释放/扣减以 doc_no 定位 |
| qty | integer 非空 | 本明细锁定件数；非负 CHECK `ck_inv_lock_qty_nonneg`（追加迁移 V20261206150953 补入） |
| status | varchar(16) 非空 | `ACTIVE` 生效中 / `RELEASED` 已释放 / `DEDUCTED` 已扣减 |
| release_reason | varchar(512) | 异常自动释放时记录异常原因（F1 留痕）；普通释放为空 |

索引：`idx_inv_lock_doc`（按单 + 状态）、`idx_inv_lock_inventory`（按账本行核对 ACTIVE 合计）。

## inv_transfer_order — 移库单（两段式）

复刻修正口径：领星「创建即执行、无在途状态」为实测缺陷（规格 §5.8 / TC-WP03-007），复刻为两段式——创建即 `IN_TRANSIT`，完成时才落目标库位行。在途量只由本单承载，不进任何账本行的可用量，不得被锁定、不得双算。

| 字段 | 类型 | 口径 |
|---|---|---|
| from_inventory_id | bigint 非空 | 源账本行 id |
| to_location_id | bigint 非空 | 目标库位 id |
| customer_id / warehouse_id / product_id | bigint 非空 | 冗余维度 |
| batch_no / expiry_date | date 非空 / 可空 | 源行批次与失效日期快照，随货走、移库不改变 |
| from_quality / to_quality | varchar(16) 非空 | 源/目标质量；目标质量由目标库区类型在创建时定死（正品区↔次品区移库即属性转换，TC-WP03-006） |
| qty | integer 非空 | 移库件数；非负 CHECK `ck_inv_transfer_qty_nonneg`（追加迁移 V20261206150953 补入） |
| status | varchar(16) 非空 | `IN_TRANSIT` 在途 / `COMPLETED` 已完成 |
| doc_no | varchar(64) | 移库单号（可空） |

索引：`idx_inv_transfer_wh_status`（按仓在途列表）。

## inv_stocktake_order — 盘点单

复刻正置口径（规格 §5.8）：有锁定库存也允许开始盘点；进行中范围内账本行被冻结（`inv_inventory.stocktake_id` 指向本单）。

| 字段 | 类型 | 口径 |
|---|---|---|
| scope_type | varchar(16) 非空 | `PRODUCT` 按产品 / `LOCATION` 按库位 |
| customer_id / warehouse_id | bigint 非空 | 盘点范围维度 |
| product_id / location_id | bigint 可空 | 按 scope_type 二选一填 |
| status | varchar(16) 非空 | `IN_PROGRESS` 进行中 / `COMPLETED` 已完成 / `CANCELLED` 已取消 |

注：本表无单据号字段，与规格 §4.3（StocktakeOrder 仅列 scope/status）一致；如后续页面需要人读盘点单号，再走新迁移追加（Infra 已在评审结论中提示总控）。
索引：`idx_inv_stocktake_wh_status`（按仓盘点列表）。

## inv_stocktake_line — 盘点行

唯一约束 `uq_inv_stocktake_line`（tenant_id + stocktake_id + inventory_id）：一行账本在一个盘点单内只出现一次。

| 字段 | 类型 | 口径 |
|---|---|---|
| stocktake_id / inventory_id | bigint 非空 | 所属盘点单与被盘账本行 id |
| book_qty | integer 非空 | 账面数：盘点开始时点的 qty_total 快照；非负 CHECK `ck_inv_stocktake_line_book_qty_nonneg`（追加迁移 V20261206150953 补入） |
| counted_qty | integer 可空 | 实盘数，提交时填。服务层口径已定（InventoryService 提交时拦 counted < 0）；非负 CHECK `ck_inv_stocktake_line_counted_qty_nonneg`（counted_qty >= 0，NULL 未盘照旧通过）已由第十九支迁移 `V20261210170000` 落入（2026-12-10 已落定） |
| diff_qty | integer 可空 | 差异 = 实盘 − 账面，提交时落；差异即时落账（盘亏/盘盈流水）并解冻；**可为负（盘亏），不得加非负约束** |

索引：`idx_inv_stocktake_line_inv`（按账本行反查盘点历史）。
