# 截单与回库上架三表结构与字段口径（WP-06 出库异常落点与截单）

> 对应迁移：`database/migrations/V20261206181505__add_interception_tables.sql`（本仓库第八支迁移）
> 结构来源：fleex-outbound 模块截单实体（Backend 设计说明见 worktree `backend/README-后端进度.md` §12.4），Infra 评审 2026-12-06。
> 口径依据：完整开发规格 §5.3 / §10.1、批次 B 实测与修正口径（截单回库上架坏死、规则波次扫入截单中订单两缺陷的修正落点）。
> 状态：**Infra 已评审、空库验证通过，已落定（2026-12-06，QA 第 12 轮有条件通过、S3 条件补断言后合入 main，总控确认落定）**（同 WP-04 / WP-05 / WP-07 / WP-08 落定前纪律）。

## 全表通用约定

| 项 | 口径 |
|---|---|
| 公共列 | 3 张新表均为实体表，每表含 `id`（bigint identity 主键）、`tenant_id`（bigint，非空）、`created_at` / `updated_at`（timestamptz）、`created_by` / `updated_by`（varchar(64)），来自 BaseEntity；本支无 @ElementCollection 集合表 |
| tenant_id | 全表预留、一期单租户先行；不可改目前由 JPA `updatable=false` 在**应用层**保证，**数据库层无约束兜底**，表述不得升级为「DB 层强制」（与前轮同口径备案） |
| 时间存储 | 一律 UTC 存储、按查看端时区渲染（规格 §2.3）；截单队列 FIFO 排序按 `created_at`（入库时间） |
| 数量 | `qty` 为 integer 件数，已加非负 CHECK（Infra 评审追加，口径同 WP-05 纯件数列） |
| 枚举 | varchar + CHECK 约束落库，取值见各表 |
| 跨表引用 | 一律 id 列、**无数据库外键**（全仓既定约定，引用完整性由应用层维护）。Hibernate DDL 与本迁移的已知差异（FK 不落、Infra 追加的索引、唯一约束与数量 CHECK 为 Hibernate 不生成项）按前轮备案，Flyway 接通做 pg_dump 双向 diff 时按备案对齐 |
| 默认值 | 状态字段的 Java 初始化默认值（`status = REQUESTED` / `COMPLETED`）不落 DB DEFAULT，与 Hibernate DDL 一致，由应用层写入 |
| 索引 | 迁移内含 Infra 评审追加的二级索引 5 个，逐表注明；唯一约束 2 处（两张单据表的 doc_no 租户内唯一，§12.4 建议、Infra 按 WP-05 先例采纳，实体未声明 @UniqueConstraint，属已知差异备案） |

## out_interception_request — 截单单

唯一约束 `uq_out_interception_request_doc_no`（tenant_id + doc_no，租户内唯一，§12.4 建议）。

截单单是截单队列、责任与出清路径的唯一载体：OMS 发起 → 落 WMS 截单处理队列 → WMS 确认（直接取消 / 回库上架）或拒绝（订单继续出库）。任何截单单必须有终态路径（`COMPLETED` / `REJECTED`），不允许出现领星批次 B 的「处理中永久冻结」孤儿状态。

| 字段 | 类型 | 口径 |
|---|---|---|
| doc_no | varchar(32) 非空 | 截单单号，租户内唯一 |
| outbound_order_id | bigint 非空 | 被截出库单（无外键） |
| customer_id / warehouse_id | bigint 非空 | 发起客户与出库仓（无外键） |
| stage | varchar(16) 非空 | 发起截单时订单所处阶段快照，决定 WMS 处置路径：`PRE_WAVE` 已提交待处理、未入波次（货未动，确认即直接取消）/ `IN_WAVE` 已入波次未拣货完成 / `PICKED` 已拣货待复核 / `PACKED` 已打包待出库（后三者须移出波次并回库上架） |
| status | varchar(16) 非空 | `REQUESTED` 待 WMS 处置 → `COMPLETED` 已确认收口 / `REJECTED` 已拒绝（订单继续出库）/ `CANCELLED` 异常处置释放取消时随订单同事务收口（深挖十六轮 backend/README §142，值域 CHECK 第四十支 V20261223190000 放宽含 CANCELLED，D-112-01） |
| completion_mode | varchar(20) | 完成方式，`COMPLETED` 时必填（应用层确认事务内维护 + 第三十三支 V20261217130000 状态条件 CHECK `ck_out_interception_completed_mode` 落库兜底；`RETURN_TO_STOCK` 时 `return_to_stock_doc_no` 非空白同支 `ck_out_interception_return_doc_no`）：`DIRECT_CANCEL` 直接取消（货未动）/ `RETURN_TO_STOCK` 回库上架（货已动） |
| return_to_stock_doc_no | varchar(32) | 回库上架单号，`RETURN_TO_STOCK` 完成时回填，入口跳转凭据——领星坏死点之一是跳错单号，复刻须精确关联 |
| reason | varchar(512) | 客户发起原因（可空） |
| reject_reason | varchar(512) | WMS 拒绝原因，`REJECTED` 时必填非空白、OMS 可见（第三十三支 `ck_out_interception_rejected_reason` 落库兜底，只对 REJECTED 设必填）；`CANCELLED` 时服务层以本列留痕收口原因，与该约束相容（第四十支复核） |

索引：`idx_out_interception_request_queue`（tenant_id + warehouse_id + status + created_at，WMS 截单处理队列 FIFO 取单）、`idx_out_interception_request_order`（按出库单反查）。

## out_return_to_stock_order — 回库上架单

唯一约束 `uq_out_return_to_stock_order_doc_no`（tenant_id + doc_no，租户内唯一，§12.4 建议）。

截单确认时自动生成，逐行记录货物回到哪个库位（= 原锁定库位），是「货回库位、锁定释放」事务闭环的单据落点。生成即完成（回库动作与锁定释放在同一事务内执行），不存在悬空的中间态。

| 字段 | 类型 | 口径 |
|---|---|---|
| doc_no | varchar(32) 非空 | 回库上架单号，租户内唯一 |
| interception_request_id | bigint 非空 | 来源截单单 id（对账以此 id 关联为准，无外键） |
| interception_doc_no | varchar(32) 非空 | 来源截单单号（冗余留痕，跳转与对账凭据；与 id 关联的双路冗余由应用层同一事务维护，见迁移评审发现 3） |
| outbound_order_id | bigint 非空 | 被截出库单（无外键） |
| warehouse_id | bigint 非空 | 回库仓（无外键） |
| status | varchar(16) 非空 | 单值枚举，仅 `COMPLETED`（生成即完成）。后续若启用中间态须随枚举扩展另行 ALTER 扩 CHECK（见迁移评审发现 2） |

索引：`idx_out_return_to_stock_order_interception`（按截单单取回库单）、`idx_out_return_to_stock_order_order`（按出库单取回库单）。

## out_return_to_stock_line — 回库上架单明细行

逐锁定行记录回库数量与目标库位，明细必须完整——领星「回库上架明细恒空」是批次 B 实锤缺陷，复刻以本表为完整性凭据。

| 字段 | 类型 | 口径 |
|---|---|---|
| return_order_id | bigint 非空 | 所属回库上架单（无外键） |
| product_id | bigint 非空 | 回库产品（无外键） |
| sku | varchar(64) 非空 | 产品 SKU（冗余留痕） |
| qty | integer 非空 | 回库件数，非负 CHECK（Infra 追加） |
| location_id | bigint 非空 | 回库目标库位 = 该行锁定所在的库存库位（无外键） |
| inventory_id | bigint 非空 | 回库的库存账本行（无外键） |

索引：`idx_out_return_to_stock_line_order`（按单取明细行）。
