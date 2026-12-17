# 入库链十五表结构与字段口径（WP-04 入库→上架链）

> 对应迁移：`database/migrations/V20261206142422__add_inbound_tables.sql`（本仓库第二支迁移）
> 结构来源：fleex-inbound 模块实体（Backend 设计说明见 worktree `backend/README-后端进度.md` §7.4），Infra 评审 2026-12-06。
> 口径依据：完整开发规格 §5.2 / §5.4 / §5.6 / §6.1、批次 A / D / J / T 实测与修正口径、复核 F3。
> 设计称「14 表组」：入库/收货/上架/认领/退件等 14 个业务对象，其中认领单图片以集合表 in_claim_order_images 落表，物理表共 15 张。

## 全表通用约定

| 项 | 口径 |
|---|---|
| 公共列 | 实体表每表含 `id`（bigint identity 主键）、`tenant_id`（bigint，非空）、`created_at` / `updated_at`（timestamptz）、`created_by` / `updated_by`（varchar(64)），来自 BaseEntity。**例外**：in_claim_order_images 为 @ElementCollection 集合表，无公共列、无 tenant_id，租户范围经父表限定 |
| tenant_id | 全表预留、一期单租户先行；落库后不可改目前由 JPA `updatable=false` 在**应用层**保证（静默不写），**数据库层无约束兜底**，表述不得升级为「DB 层强制」（QA 第 1 轮 G3 定性备案，与 WP-03 六表同口径） |
| 时间存储 | 一律 UTC 存储、按查看端时区渲染（规格 §2.3）；日期类字段（认领失效日期、箱库存批次）为 date，按仓库属地日期解释 |
| 数量 | 一律 integer 件数；纯件数列已加非负 CHECK（Infra 评审追加，见各表）。费用两表金额 numeric(19,4)（存 4 位小数，与领星费用单展示口径一致；注意与全仓「金额存 6 位」旧表述的差异——本组表按实体 precision=19/scale=4 落库） |
| 枚举 | varchar + CHECK 约束落库，取值见各表 |
| 跨表引用 | 一律 id 列、**无数据库外键**（全仓既定约定，引用完整性由应用层维护）。注：Hibernate DDL 会为 FeeDocument 的 @OneToMany JoinColumn 与 ClaimOrder 集合表生成 FK 约束，本迁移按约定不落——Flyway 接通时 pg_dump 双向 diff 的已知差异项 |
| 默认值 | 状态字段的 Java 初始化默认值（如 DRAFT、PENDING）不落 DB DEFAULT，与 Hibernate DDL 一致，由应用层写入 |
| 索引 | 迁移内含 Infra 评审追加的二级索引 29 个（Hibernate DDL 不生成），逐表注明用途 |

## in_inbound_order — 入库单

唯一约束 `uq_in_inbound_order_doc_no`（tenant_id + doc_no，租户内唯一，§7.4 指定）。

| 字段 | 类型 | 口径 |
|---|---|---|
| doc_no | varchar(32) 非空 | 入库单号，租户内唯一 |
| customer_id / warehouse_id | bigint 非空 | 客户与目标仓（无外键） |
| arrival_type | varchar(24) 非空 | 到仓方式：`EXPRESS_PARCEL` 快递包裹 / `FCL_20GP` / `FCL_40HQ` / `FCL_45HQ`（45GP 不存在，批次 I 口径） |
| tracking_no | varchar(64) | 跟踪号，到仓扫描命中键之一 |
| expected_arrival_date | date | 入库预计到达日期（第二十八支已落定，盘点 A25/B11）：OMS 建单入参 / ERP 入库预报放行同源落库，三端读面同源；可空、无 DB DEFAULT，省略 = 未申报 null 不伪造 |
| staging_location_id | bigint | 收货暂存库位（已收货未上架的物理落点） |
| status | varchar(24) 非空 | 状态机（规格 §5.2）：`DRAFT` → `PENDING_REVIEW` → `SUBMITTED` → `RECEIVING` → `RECEIVED` → `PUTAWAY_IN_PROGRESS` → `COMPLETED`；驳回 `REJECTED` 可改后重提；取消 `CANCELLING` → `CANCELLED` 两段式 |
| has_abnormal | boolean 非空 | 是否存在差异/异常（少收、超收等） |
| blocked_reason | varchar(255) | 阻塞原因留痕（如新品未维护），页面与队列共用 |

索引：`idx_in_inbound_order_wh_status`（WMS 按仓列表）、`idx_in_inbound_order_customer_status`（OMS 按客户列表）、`idx_in_inbound_order_tracking`（到仓扫描按跟踪号命中）。

## in_inbound_line — 入库单行

| 字段 | 类型 | 口径 |
|---|---|---|
| inbound_order_id / product_id | bigint 非空 | 所属入库单与产品 |
| forecast_qty / received_qty / putaway_qty | integer 非空 | 预报 / 实收 / 已上架三数量分开记；在途口径（规格 §6.1）= Σ(预报−实收) + Σ(实收−已上架)。三列非负 CHECK `ck_in_inbound_line_qty` |

索引：`idx_in_inbound_line_order`（按单取行）、`idx_in_inbound_line_product`（按产品聚合）。

## in_inbound_box — 入库箱

| 字段 | 类型 | 口径 |
|---|---|---|
| inbound_order_id / product_id | bigint 非空 | 所属入库单与箱内产品 |
| box_mark_no | varchar(64) 非空 | 箱唛，到仓扫描命中键之一 |
| box_barcode | varchar(64) | 客户箱条码（箱库存识别码；散件收货时与箱唛同值） |
| qty | integer 非空 | 箱内件数，非负 CHECK |
| as_box | boolean 非空 | true = 整箱以箱库存形态上架 |
| putaway_order_id | bigint | 本箱对应的独立上架单（分箱收货每箱一张） |

索引：`idx_in_inbound_box_order`、`idx_in_inbound_box_mark`（按箱唛扫描）、`idx_in_inbound_box_barcode`。

## in_inbound_discrepancy — 收货差异记录

批次 A 修正口径：领星少收无差异记录/无补收队列为实测缺陷，复刻强制落记录。

| 字段 | 类型 | 口径 |
|---|---|---|
| inbound_order_id / inbound_line_id | bigint 非空 | 所属入库单与行 |
| customer_id / warehouse_id | bigint 非空 | 冗余维度，供仓库待办与 OMS 客户侧同源查队列 |
| type | varchar(16) 非空 | `SHORTAGE` 少收 / `OVERAGE` 超收 |
| forecast_qty / received_qty / diff_qty | integer 非空 | 预报 / 实收 / 差异件数（少收、超收均为正数）；三列非负 CHECK |
| status | varchar(20) 非空 | `PENDING_CONFIRM` 待客户确认（即补收队列在队状态）/ `CONFIRMED` 已确认 / `TOPUP_RECEIVED` 补收已到并上架、差异闭环 |

索引：`idx_in_discrepancy_order`、`idx_in_discrepancy_wh_queue`（仓库补收待办）、`idx_in_discrepancy_customer_queue`（OMS 客户可见）。

## in_putaway_order — 上架单

唯一约束 `uq_in_putaway_order_doc_no`（tenant_id + doc_no）。

| 字段 | 类型 | 口径 |
|---|---|---|
| doc_no | varchar(32) 非空 | 上架单号，租户内唯一 |
| inbound_order_id | bigint 非空 | 所属入库单 |
| inbound_box_id | bigint | 分箱上架时对应的入库箱；整单上架为空 |
| topup | boolean 非空 | true = 补收上架单，其完成生成补充费用单、不与主单合并 |
| status | varchar(16) 非空 | `PENDING` / `IN_PROGRESS` / `COMPLETED` |

索引：`idx_in_putaway_order_inbound`（按入库单查全部上架单）。

## in_putaway_line — 上架单行

| 字段 | 类型 | 口径 |
|---|---|---|
| putaway_order_id / product_id | bigint 非空 | 所属上架单与产品 |
| planned_qty / done_qty | integer 非空 | 计划（= 实收）/ 已完成；非负 CHECK。部分上架按行推进，只入已上架部分 |
| location_id | bigint | 最近一次上架落点库位 |
| as_box | boolean 非空 | true = 完成落箱库存而非产品库存 |
| qty_per_box | integer | 每箱件数（as_box 时），完成量按整箱推进 |
| box_barcode | varchar(64) | 箱条码（as_box 时） |

索引：`idx_in_putaway_line_order`。

## in_warehouse_settings — 仓库级入库设置

唯一约束 `uq_in_warehouse_settings_wh`（tenant_id + warehouse_id，租户内唯一，按 §7.4 设计落库）。

| 字段 | 类型 | 口径 |
|---|---|---|
| warehouse_id | bigint 非空 | 仓库 id，一租户一仓一行 |
| allow_over_receipt | boolean 非空 | 超收开关（实测只存在于 WMS 设置）：关 = 超收校验失败；开 = 仍须收货员二次确认 |

注：实体标注为 `@Column(unique=true)`（warehouse_id 全局唯一），与 §7.4 设计的租户内唯一口径不一致。迁移按设计落 (tenant_id, warehouse_id)——仓库主数据本身带 tenant_id，同一 warehouse_id 不可能跨租户复用，两口径实际等价；差异已在 Infra 评审结论中记录，建议 Backend 后续把实体改对齐为 @Table 组合唯一（见 README-Infra进度.md 本轮条目）。

## in_fee_document — 费用单

唯一约束 `uq_in_fee_document_doc_no`（tenant_id + doc_no）。WP-04 只落生成时点与单据结构，金额计算引擎属 WP-07；WP-07/WP-09 可能扩列（calc_trace 等），届时另行追加迁移。

| 字段 | 类型 | 口径 |
|---|---|---|
| doc_no | varchar(32) 非空 | 费用单号（TR# 前缀），租户内唯一 |
| source_type | varchar(32) 非空 | `INBOUND` 入库 / `RETURN` 退件 / `OUTBOUND` 出库（第五支扩）/ `RENT` 仓租（第七支扩）/ `DEFECTIVE_DISPOSAL` 次品弃置（第十四支 V20261208101500 扩，列宽 16 → 32）/ `EXCEPTION_PARCEL` 异常件处置（第十六支 V20261209090000 扩） |
| source_id / source_doc_no | bigint 非空 / varchar(32) | 来源单据 id 与单号 |
| source_ref | varchar(32) | 同源多单区分（如补收上架单号） |
| customer_id / warehouse_id | bigint 非空 | 计费客户与仓 |
| total_amount | numeric(19,4) 非空 | 单据总额，4 位小数 |
| status | varchar(16) 非空 | `UNBILLED` 未出账（本包仅此一态，后续账单状态机属 WP-09） |
| supplementary | boolean 非空 | true = 补收等补充单，与主单分开 |

索引：`idx_in_fee_document_customer_status`、`idx_in_fee_document_source`（按来源反查，生成幂等核对）。

## in_fee_document_line — 费用单行

| 字段 | 类型 | 口径 |
|---|---|---|
| fee_document_id | bigint 可空 | 所属费用单 id，由 FeeDocument 的 @OneToMany @JoinColumn 落列（可空与 Hibernate DDL 一致）；无数据库外键 |
| fee_item_name | varchar(64) | 费用项名称（WP-04 为名称快照；费用项主数据引用属 WP-07） |
| qty | integer 非空 | 计费数量 |
| unit_price / amount | numeric(19,4) 非空 | 单价 / 行金额（= 数量 × 单价，4 位小数） |

注（2026-12-14 对齐，盘点 A10）：费用两表未加数量/金额非负 CHECK，且为定案口径、不再待追加——WP-07/WP-09 已落地，调整行负数语义已定：费用单人工调整行金额可负（`FeeDocumentAdjustmentService.addAdjustment` 增减额可负、仅拒零额），冲销/调整以负行表达，故非负 CHECK 与业务语义相悖、明确不加（原「待口径定后另行追加」备案至此销项）。
索引：`idx_in_fee_document_line_doc`（按费用单取行）。

## in_claim_order — 入库认领单

唯一约束 `uq_in_claim_order_doc_no`（tenant_id + doc_no）。

| 字段 | 类型 | 口径 |
|---|---|---|
| doc_no | varchar(32) 非空 | 认领单号，租户内唯一 |
| warehouse_id | bigint 非空 | 到仓仓库 |
| tracking_no | varchar(64) 非空 | 包裹跟踪号，到仓扫描命中键之一 |
| operation_type | varchar(16) 非空 | `DIRECT_CREATE` 直接建单 / `UNPACK_COUNT` 拆包清点（批次 T 实测两类） |
| customer_id | bigint | 指定/认领客户；建单时可为空（待认领），认领时写入 |
| staging_location_id | bigint | 暂存库位（包裹物理落点） |
| remark | varchar(255) | 备注 |
| expiry_date | date 非空 | 失效日期 = 建单日（仓库时区日历日）+30 天，系统固定无配置入口（批次 J 定论）；单字段存储、三端同源，消除 ±1 天漂移 |
| status | varchar(16) 非空 | `PENDING_CLAIM` 待认领 / `CLAIMED` 已认领 / `CONVERTED` 已转单 / `EXPIRED` 已到期（仅 PENDING_CLAIM 会到期） |
| abnormal_location_id | bigint | 到期后的异常区落点（系统虚拟库位），落点永不为空（异常必有落点） |
| expired_at | timestamptz | 到期处理时间 |
| converted_doc_no | varchar(32) | 转单后的目标单号（转退件单/FBA 入库草稿） |

索引：`idx_in_claim_order_wh_status`、`idx_in_claim_order_tracking`、`idx_in_claim_order_expiry`（到期任务按状态+失效日期扫描）。

## in_claim_order_images — 认领单图片（集合表）

| 字段 | 类型 | 口径 |
|---|---|---|
| claim_order_id | bigint 非空 | 所属认领单 id（@ElementCollection 落列）；无数据库外键 |
| image_url | varchar(255) | 图片地址；每单 ≤10 张由应用层校验 |

本表无 BaseEntity 公共列、无主键（与 Hibernate 集合表 DDL 一致），租户范围经父表 in_claim_order 限定。索引：`idx_in_claim_order_images_claim`。

## in_return_order — 退件单

唯一约束 `uq_in_return_order_doc_no`（tenant_id + doc_no）。

| 字段 | 类型 | 口径 |
|---|---|---|
| doc_no | varchar(32) 非空 | 退件单号，租户内唯一 |
| type | varchar(16) 非空 | `BUYER` 买家退件 / `PLATFORM` 平台退件 / `PROVIDER` 服务商退件（无人工建单入口，只能系统自动归类产生，批次 L3） |
| customer_id / warehouse_id | bigint 非空 | 客户与仓 |
| tracking_no | varchar(64) | 退件跟踪号，到仓扫描命中键之一 |
| removal_order_no | varchar(64) | 平台退件移除单号（非必填） |
| fba | boolean 非空 | 是否 FBA 退件 |
| status | varchar(16) 非空 | `FORECAST` 已预报 / `RECEIVED` 已收货 / `COUNTING` 清点中 / `COUNTED` 已清点 / `PROCESSED` 已处理 |
| arrival_status | varchar(16) 非空 | 到仓状态（F3 口径）：`NOT_ARRIVED` / `ARRIVED`——由收货登记事件驱动翻转，后续环节不回退 |
| return_outbound_requested | boolean 非空 | 退货出库申请标记（仅 FBA 退件适用，WP-05 出库链衔接） |

索引：`idx_in_return_order_wh_status`、`idx_in_return_order_customer_status`、`idx_in_return_order_tracking`。

## in_return_line — 退件行

| 字段 | 类型 | 口径 |
|---|---|---|
| return_order_id / product_id | bigint 非空 | 所属退件单与产品 |
| forecast_qty | integer 非空 | 预报件数；非负 CHECK |
| counted_good_qty / counted_defective_qty | integer 非空 | 清点正品数 / 次品数（覆盖式可改，全单清点达预报后锁定）；非负 CHECK |
| good_processed / defective_processed | boolean 非空 | 正品 / 次品处置是否已推进 |
| defective_disposition_code | varchar(32) | 次品处置状态代码（D0010 数据化，第十四支 V20261208101500）：存 `in_disposition_state.code`（如 `DISPOSE` / `REPAIR_RETURN` 或运营自定义态），未处置为 null、无 CHECK（取值由处置状态配置集治理）。原枚举列 `defective_disposition`（varchar(20) 非空 + CHECK）存量映射：`NONE` → null、`DESTROY` → `DISPOSE`、`PUTAWAY_DEFECTIVE` 保留原值（历史留痕） |
| disposition_doc_no | varchar(32) | 出仓类处置的执行单据号（返修 = RPR 单号等；留痕回查） |
| disposition_destination | varchar(128) | 出仓类处置的去向（返修商家地址 / 弃置去向；落点留痕） |

索引：`idx_in_return_line_order`。

## in_destruction_audit — 销毁审批留痕

批次 D 修正口径：领星销毁一键无确认、无审批、无留痕为实测缺陷，复刻强制审批 + 留痕。

| 字段 | 类型 | 口径 |
|---|---|---|
| return_order_id / return_line_id | bigint 非空 | 所属退件单与行 |
| location_id | bigint 非空 | 销毁落点库位（异常/销毁区） |
| qty | integer 非空 | 销毁件数；非负 CHECK |
| operator | varchar(64) 非空 | 申请人 |
| approver | varchar(64) | 审批人（审批后写入） |
| status | varchar(20) 非空 | `PENDING_APPROVAL` 待审批 / `EXECUTED` 已执行 / `REJECTED` 已驳回 |
| requested_at / executed_at | timestamptz 非空 / 可空 | 申请时间 / 执行时间（UTC） |

索引：`idx_in_destruction_audit_return`、`idx_in_destruction_audit_status`（审批队列）。

## in_disposition_state — 核查处置状态配置集（第十四支 V20261208101500，D0010；第十六支 V20261209090000 扩 scope 适用面）

处置为**动态可扩展的状态集**：状态行是租户级配置数据（可增改停用，不写死枚举），写死的只有落点动作类型与适用部分。唯一约束 `uq_in_disposition_state_code`（tenant_id + code，两面共用、代码同租户内全局唯一）。内置态由应用层懒种子（租户首访生成，迁移不预置数据）：退货面三态 `BRAND_NEW` 全新入库 / `REPAIR_RETURN` 返修商家 / `DISPOSE` 弃置；异常件面四态 `EXC_TO_DEFECTIVE` 转次品 / `EXC_RETURNED` 退回 / `EXC_DISPOSE` 销毁 / `EXC_RESTORED` 移除异常恢复（第十六支起，承接原异常件写死枚举）。

| 字段 | 类型 | 口径 |
|---|---|---|
| code | varchar(32) 非空 | 状态代码，租户内唯一；建后不可变 |
| name | varchar(64) 非空 | 状态名称 |
| action_type | varchar(24) 非空 | 落点动作（CHECK）：`PUTAWAY_POSITIVE` 入正品区 / `PUTAWAY_DEFECTIVE` 入次品区 / `RETURN_TO_MERCHANT` 返修出仓 / `DISPOSE` 弃置出仓 / `RESTORE` 移除异常恢复（异常件面专属，第十六支扩）；建后不可变 |
| target_part | varchar(16) 非空 | 适用部分（CHECK）：`GOOD` 正品部分 / `DEFECTIVE` 次品部分（异常件面固定 DEFECTIVE） |
| scope | varchar(16) 非空 | 适用面（CHECK，第十六支新增）：`RETURN_LINE` 退货行/次品核查面 / `EXCEPTION_PARCEL` 仓库现场异常件面；存量行回填 `RETURN_LINE`，两面子集互不串扰 |
| billing_action | varchar(32) | 计费动作标识（费用项 `DISPOSITION_QTY` / `DISPOSED_QTY` 按此命中）；空 = 该状态不单独发出计费事实 |
| destination_required | boolean 非空 | 是否须留去向（返修/弃置为 true，异常必有落点） |
| built_in | boolean 非空 | 是否内置态（内置态不可删除，停用走 enabled） |
| enabled | boolean 非空 | 启用标记 |
| sort_order | integer 非空 | 展示顺序 |

## in_defective_disposal — 次品弃置单（第十四支 V20261208101500，D0010）

已入次品区库存的弃置承接单：申请（二次确认）→ 审批 → 执行（库存层 disposeDefective 出仓，落 DEFECTIVE_DISPOSE 流水，流水单据号 = 本单号）。唯一约束 `uq_in_defective_disposal_doc_no`（tenant_id + doc_no）。

| 字段 | 类型 | 口径 |
|---|---|---|
| doc_no | varchar(32) 非空 | 弃置单号，租户内唯一 |
| inventory_id | bigint 非空 | 被弃置的次品库存行（申请时校验质量为 DEFECTIVE） |
| customer_id / warehouse_id / product_id / location_id | bigint 非空 | 申请时快照（客户/仓/产品/弃置前库位） |
| qty | integer 非空 | 弃置件数；非负 CHECK（服务层另校验 > 0） |
| destination | varchar(128) 非空 | 弃置去向（必填，弃置必有落点） |
| remark | varchar(255) | 备注 |
| operator / approver | varchar(64) 非空 / 可空 | 申请人 / 审批人 |
| status | varchar(20) 非空 | `PENDING_APPROVAL` 待审批 / `EXECUTED` 已执行 / `REJECTED` 已驳回 |
| requested_at / executed_at | timestamptz 非空 / 可空 | 申请时间 / 执行时间（UTC） |
| fee_doc_no | varchar(32) | 执行时生成的弃置费用单号（来源类型 `DEFECTIVE_DISPOSAL`，执行后回填） |

索引：`idx_in_defective_disposal_queue`（tenant_id, warehouse_id, status, created_at；弃置队列）、`idx_in_defective_disposal_inventory`（tenant_id, inventory_id；按库存行反查处置史）。

## in_box_inventory — 箱库存

批次 J8 修正口径：领星标准流程不可达，复刻做成可达路径。以箱记账（箱数 × 每箱件数），与产品库存账本（inv_inventory）分开；拆箱转产品时按整箱件数入产品库存。

| 字段 | 类型 | 口径 |
|---|---|---|
| customer_id / warehouse_id / product_id / location_id | bigint 非空 | 箱库存粒度维度 |
| batch_no | date 非空 | 批次号 = 上架日期（与产品库存同口径） |
| box_barcode | varchar(64) 非空 | 箱条码 |
| qty_boxes / qty_per_box | integer 非空 | 在库箱数 / 每箱件数；非负 CHECK |
| status | varchar(16) 非空 | `IN_STOCK` 在库 / `DEPLETED` 已清空 |

注：建表时（V20261206142422）实体与 §7.4 设计均未声明粒度唯一约束，未擅自追加（Infra 评审异议②）。Backend 随后确认粒度语义（同粒度至多一行）并在应用层实现同粒度并入，QA 第 7 轮销项；DB 层兜底已由追加迁移 `V20261206150951__add_box_inventory_grain_unique.sql` 落唯一约束 `uq_in_box_inventory_grain`（tenant_id, customer_id, warehouse_id, product_id, location_id, batch_no, box_barcode），异议② 全闭环。
索引：`idx_in_box_inventory_scope`（粒度维度查询）、`idx_in_box_inventory_barcode`（按箱条码定位）、`idx_in_box_inventory_wh_status`；唯一约束 `uq_in_box_inventory_grain` 自带背书索引。

## in_exception_parcel — 现场异常件登记（第十三支 V20261207223000；处置列第十六支 V20261209090000 数据化）

规格 §10.1：仓库现场发现的包裹级异常件（破损/缺货），落点 = 异常区库位、队列 = WMS 异常件队列 + OMS 可见、出清路径 = 确认异常处置 / 转认领 / 移除异常恢复。唯一约束 `uq_in_exception_parcel_doc_no`（tenant_id + doc_no）。关闭去向二选一：`disposition_code`（确认处置关闭）与 `converted_claim_doc_no`（转认领关闭）必居其一——应用层关闭事务内维护，第三十三支 V20261217130000 状态条件 CHECK `ck_in_exception_parcel_closed_destination` 落库兜底（D0019 B16⑧）。

| 字段 | 类型 | 口径 |
|---|---|---|
| doc_no | varchar(32) 非空 | 异常件单号，租户内唯一 |
| warehouse_id | bigint 非空 | 登记仓库 |
| customer_id | bigint | 归属客户（现场件未定客户时可空，认领/确认处置时回填） |
| tracking_no | varchar(64) | 包裹跟踪号（反查命中键） |
| product_id | bigint | 关联产品（可识别时） |
| qty | integer 非空 | 异常件数；非负 CHECK（服务层另校验 > 0） |
| type | varchar(16) 非空 | 异常类型（CHECK）：`DAMAGED` 破损 / `SHORTAGE` 缺货（少件） |
| source_doc_no | varchar(32) | 来源单据号（如收货差异行所属入库单） |
| location_id | bigint 非空 | 当前物理落点（登记必填，异常必有落点） |
| status | varchar(20) 非空 | 状态（CHECK）：`PENDING` 待处理 / `DESTRUCTION_PENDING` 销毁审批中 / `CLOSED` 已关闭 |
| disposition_code | varchar(32) | 处置状态代码（第十六支 V20261209090000 数据化）：存 `in_disposition_state.code` 的**异常件面**（scope = `EXCEPTION_PARCEL`）状态（如 `EXC_TO_DEFECTIVE` / `EXC_RETURNED` / `EXC_DISPOSE` / `EXC_RESTORED` 或运营自定义态），未关闭为 null、无 CHECK（取值由处置状态配置集治理）。第十三支原枚举列 `disposition`（varchar(16) + CHECK）存量映射：`TO_DEFECTIVE` → `EXC_TO_DEFECTIVE`、`DESTRUCTION` → `EXC_DISPOSE`、`RETURNED` → `EXC_RETURNED`、`RESTORED` → `EXC_RESTORED`，null 保持 |
| disposition_destination | varchar(128) | 处置去向留痕（第十六支新增；状态 `destination_required` 时应用层强制必填） |
| defective_location_id | bigint | 转次品处置的入账库位（落点动作 `PUTAWAY_DEFECTIVE` 时写入） |
| converted_claim_doc_no | varchar(32) | 转认领关闭时的认领单号 |
| remark | varchar(255) | 备注 |
| closed_at | timestamptz | 关闭时间（UTC） |

索引：`idx_in_exception_parcel_queue`（tenant_id, warehouse_id, status, created_at；按仓队列与登记时间倒序）、`idx_in_exception_parcel_tracking`（tenant_id, tracking_no；按跟踪号反查）。

## in_exception_parcel_action — 异常件处理留痕（第十三支 V20261207223000）

异常件的每一次动作一行（登记 / 移入异常区 / 转认领 / 确认处置 / 销毁申请·审批·驳回），谁/何时由 BaseEntity 公共列承载。关闭后只读，无删除入口（应用层口径）；销毁走二次确认 + 审批（规格 §10.2 #10），其申请与审批动作在本表留痕。

| 字段 | 类型 | 口径 |
|---|---|---|
| parcel_id | bigint 非空 | 所属异常件（`in_exception_parcel.id`，无外键） |
| action | varchar(24) 非空 | 动作（CHECK）：`REGISTER` 登记 / `MOVE_TO_ABNORMAL_ZONE` 移入异常区 / `CONVERT_TO_CLAIM` 转认领 / `CONFIRM_DISPOSITION` 确认处置 / `REQUEST_DESTRUCTION` 申请销毁 / `APPROVE_DESTRUCTION` 审批通过 / `REJECT_DESTRUCTION` 审批驳回 |
| from_status / to_status | varchar(20) | 本次动作前 / 后状态（取值同 `in_exception_parcel.status`） |
| detail | varchar(512) | 动作细节留痕（如确认处置的 `dispositionCode=…; destination=…`） |
| remark | varchar(255) | 备注 |

索引：`idx_in_exception_parcel_action_parcel`（tenant_id, parcel_id, id；按件取动作流水，id 升序即时间序）。

## in_relabel_work_record — 换标作业记录（第十七支 V20261210120000，2026-12-10 Infra 审核落定）

退件换标作业的单据本体（TC-WP07-013 触发凭证落点）：WMS 换标服务队列（待处理/待拣货/处理中/已处理页签）即本表的状态视图；退件二次换标费等条件费用以已完成记录的实际换标件数合计为触发事实（无记录/0 件核销完成 → 不计费，规格 §10.2 #9）。迁移由 Backend 提出、Infra 落定（落定修正两项：doc_no 租户内唯一约束 + 件数 CHECK 两条，理由见迁移头注）。

| 字段 | 类型 | 口径 |
|---|---|---|
| doc_no | varchar(32) 非空 | 任务号（FRST + 8 位流水，InboundDocNoGenerator 序列表生成） |
| return_order_id / return_line_id | bigint 非空 | 来源退件单 / 退件行（无外键） |
| customer_id / warehouse_id / product_id | bigint 非空 | 自退件单冗余（队列、客户读面与计费事实组装免回查） |
| new_fnsku / new_fnsku_barcode | varchar(64) | 换标目标 FNSKU 与条码（OMS FBA 退货表单录入项，建单时录入） |
| planned_qty | integer 非空 | 计划换标件数（建单守卫：≥1 且 ≤ 该行清点正品数） |
| completed_qty | integer 非空 | 实际换标件数（完成时录入，0 ~ planned_qty；计费触发量） |
| status | varchar(16) 非空 | 状态（CHECK）：`PENDING` 待处理 / `TO_PICK` 待拣货 / `PROCESSING` 处理中 / `COMPLETED` 已处理 |

约束：`uq_in_relabel_work_record_doc_no`（tenant_id, doc_no）唯一；`ck_in_relabel_work_record_planned_qty`（planned_qty ≥ 1）；`ck_in_relabel_work_record_completed_qty`（0 ≤ completed_qty ≤ planned_qty）；`ck_in_relabel_work_record_status`（status 四值，见上）。

索引：`idx_in_relabel_work_record_queue`（tenant_id, warehouse_id, status）、`idx_in_relabel_work_record_order`（tenant_id, return_order_id）、`idx_in_relabel_work_record_line`（tenant_id, return_line_id, status）、`idx_in_relabel_work_record_customer`（tenant_id, customer_id）。
