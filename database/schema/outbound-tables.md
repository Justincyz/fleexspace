# 出库链十二表结构与字段口径（WP-05 一件代发出库链）

> 对应迁移：`database/migrations/V20261206161520__add_outbound_tables.sql`（本仓库第五支迁移）
> 结构来源：fleex-outbound 模块实体（Backend 设计说明见 worktree `backend/README-后端进度.md` §9.5），Infra 评审 2026-12-06。
> 口径依据：完整开发规格 §5.2 / §5.3 / §5.5 / §6.2 / §10.1、批次 B / H / R 实测与修正口径、裁定 F1、决策 D0007（提交校验过渡态）。
> 状态：**已落定（2026-12-06，WP-05 经 QA 第 8 轮通过并合入 main，总控确认落定）**。

## 全表通用约定

| 项 | 口径 |
|---|---|
| 公共列 | 每表含 `id`（bigint identity 主键）、`tenant_id`（bigint，非空）、`created_at` / `updated_at`（timestamptz）、`created_by` / `updated_by`（varchar(64)），来自 BaseEntity，无一例外（本组无集合表） |
| tenant_id | 全表预留、一期单租户先行；不可改目前由 JPA `updatable=false` 在**应用层**保证，**数据库层无约束兜底**，表述不得升级为「DB 层强制」（与 WP-03/WP-04 同口径备案） |
| 时间存储 | 一律 UTC 存储、按查看端时区渲染（规格 §2.3） |
| 数量 | 一律 integer 件数；纯件数列已加非负 CHECK（Infra 评审追加，见各表）。重量/尺寸为 numeric 度量列（kg 存 3 位小数、cm 存 2 位小数），值域由应用层校验（如称重 0.001–9999.999kg），DB 不加值域 CHECK（口径同 WP-04 对度量列的处理） |
| 枚举 | varchar + CHECK 约束落库，取值见各表 |
| 跨表引用 | 一律 id 列、**无数据库外键**（全仓既定约定，引用完整性由应用层维护）。Hibernate DDL 与本迁移的已知差异（FK 不落、Infra 追加的索引与数量 CHECK 为 Hibernate 不生成项）按 WP-03/WP-04 备案，Flyway 接通做 pg_dump 双向 diff 时按备案对齐 |
| 默认值 | 状态字段的 Java 初始化默认值（如 DRAFT、PACKED、OPEN）不落 DB DEFAULT，与 Hibernate DDL 一致，由应用层写入 |
| 索引 | 迁移内含 Infra 评审追加的二级索引 21 个（Hibernate DDL 不生成），逐表注明用途 |

## out_outbound_order — 出库单

唯一约束 `uq_out_outbound_order_doc_no`（tenant_id + doc_no，租户内唯一，§9.5 指定）。

| 字段 | 类型 | 口径 |
|---|---|---|
| doc_no | varchar(32) 非空 | 出库单号，租户内唯一 |
| customer_id / warehouse_id | bigint 非空 | 客户与出库仓（无外键） |
| channel_code | varchar(64) 非空 | 物流渠道编码，分区/称重校验按 out_channel_coverage 判定 |
| channel_type | varchar(24) 非空 | 取面单方式：`WAREHOUSE_LABEL` 仓库面单 / `UPLOAD_LABEL` 自上传面单 / `NO_SERVICE` 无需物流服务（异常单改渠道校验用；UPLOAD_LABEL 时 label_file_ref 必填非空白，应用层校验 + 第三十三支 `ck_out_outbound_upload_label_file` 落库兜底） |
| recipient_name / country / state / city / address | varchar(128/64/64/64/256) | 收件人信息 |
| recipient_zip | varchar(32) | 收件邮编，分区校验命中键 |
| currency | varchar(8) 非空 | 单据币种（可下单金额按币种口径判定） |
| oms_status | varchar(24) 非空 | OMS 侧状态：`DRAFT` → `PENDING_SUBMIT` → `WAREHOUSE_PROCESSING` → `SHIPPED`；异常旁支 `ABNORMAL`；`CANCELLED` |
| wms_status | varchar(24) 非空 | WMS 侧状态：`NOT_SYNCED` → `PENDING` → `PICKING` → `PENDING_REVIEW` → `PENDING_OUTBOUND` → `SHIPPED`；波次异常冻结 `ABNORMAL_HOLD`。两端状态同一事务同步推进（规格 §5.2 秒级一致，不做领星分钟级滞后） |
| interception_status | varchar(16) 非空 | 截单状态位：`NONE` / `REQUESTED` / `PROCESSING`。本包只落字段与波次硬排除，截单流程属 WP-06 |
| reviewed | boolean 非空 | 已复核标记：包裹复核（扫码）与复核/验货两路共写，出库完成（含快捷出库）硬门槛（TC-WP05-007 ★，严于领星实测的「未复核不拦截」，以用例库复刻修正为准） |
| review_channel | varchar(24) | 最近一次复核路径留痕，不改变 reviewed 语义 |
| actual_weight_kg | numeric(12,3) | 称重实重（kg），称重台录入后成为计费依据 |
| billing_weight_kg | numeric(12,3) | 计费重（kg）= max(实重, 体积重)，提交校验与费用接缝共同输入 |
| truncation_notice | varchar(1024) | 超量截断提示（逐行「申请 N → 截断至可用 M」明示，未截断为空；绝不静默截断） |
| truncation_confirmed | boolean 非空 | 客户已确认截断口径（确认后按可用量成单） |
| label_file_ref | varchar(256) | 自上传面单文件引用 |
| wave_id | bigint | 当前所属波次（可空：未入波/移出波次/波次消散时为空，与实体无 nullable=false 一致） |

索引：`idx_out_outbound_order_wh_wms_status`（WMS 按仓列表与波次候选）、`idx_out_outbound_order_customer_oms_status`（OMS 按客户列表）、`idx_out_outbound_order_wave`（按波次取成员单）。

## out_outbound_line — 出库单行

| 字段 | 类型 | 口径 |
|---|---|---|
| outbound_order_id / product_id | bigint 非空 | 所属出库单与产品（无外键） |
| sku | varchar(64) 非空 | 下单时 SKU 快照 |
| requested_qty | integer 非空 | 客户申请量 |
| confirmed_qty | integer 非空 | 成单量：提交锁定与出库扣减依据；草稿期 = 申请量，截断确认后 = 可用量 |
| reviewed_qty | integer 非空 | 复核已扫/已验件数（扫码与验货两路共写） |

三量非负 CHECK `ck_out_outbound_line_qty`。跨列关系（confirmed ≤ requested、reviewed ≤ confirmed）不落 DB 约束，应用层维护（全仓约定，Infra 异议④备案）。

索引：`idx_out_outbound_line_order`（按单取行）、`idx_out_outbound_line_product`（按产品聚合）。

## out_outbound_parcel — 出库包裹

| 字段 | 类型 | 口径 |
|---|---|---|
| outbound_order_id | bigint 非空 | 所属出库单（无子单号，包裹记于同一单） |
| parcel_no | integer 非空 | 包裹序号 1..n（同单续编）；非负 CHECK `ck_out_outbound_parcel_no` |
| weight_kg | numeric(12,3) 非空 | 每箱必填重量（kg）；基础运费按包裹逐个计，包裹清单整体经费用接缝传 WP-07/WP-08 |
| length_cm / width_cm / height_cm | numeric(10,2) 非空 | 每箱必填尺寸（cm） |
| tracking_no | varchar(64) | 包裹跟踪号 |
| status | varchar(16) 非空 | `PACKED` 已打包 / `SHIPPED` 已出库 / `REMOVED` 已移除（OMS 可单独移除单个包裹） |

索引：`idx_out_outbound_parcel_order`（按单取包裹）、`idx_out_outbound_parcel_tracking`（按跟踪号反查）。

## out_wave_order — 波次

唯一约束 `uq_out_wave_order_doc_no`（tenant_id + doc_no，§9.5 指定）。

| 字段 | 类型 | 口径 |
|---|---|---|
| doc_no | varchar(32) 非空 | 波次号，租户内唯一 |
| warehouse_id | bigint 非空 | 所属仓 |
| type | varchar(12) 非空 | `MANUAL` 手工勾选 / `RULE` 规则生成 |
| rule_name | varchar(64) | 规则波次的规则名；手动波次为空属正常形态（TC-WP05-004） |
| status | varchar(16) 非空 | `OPEN` → `PICKING_DONE` → `COMPLETED`；波内订单全部移出后自动 `DISSOLVED` 消散 |

索引：`idx_out_wave_order_wh_status`（WMS 波次列表）。

## out_wave_pick_line — 波次拣货行

| 字段 | 类型 | 口径 |
|---|---|---|
| wave_id | bigint 非空 | 所属波次 |
| view_type | varchar(12) 非空 | `SUMMARY` 汇总拣货（同波次同 SKU 同库位合并一行）/ `PER_ORDER` 分拣拣货（逐单成行）；两视图同源生成 |
| outbound_order_id | bigint | 仅 PER_ORDER 行非空，SUMMARY 行为空（与实体一致） |
| product_id / sku | bigint / varchar(64) 非空 | 产品与 SKU |
| location_id | bigint 非空 | 拣货库位，来自锁定分配（inv_inventory_lock），与实际锁定一一对应 |
| qty | integer 非空 | 拣货件数；非负 CHECK `ck_out_wave_pick_line_qty` |

索引：`idx_out_wave_pick_line_wave`（按波次取行）、`idx_out_wave_pick_line_order`（按单反查）。

## out_wave_rule — 规则波次参数

| 字段 | 类型 | 口径 |
|---|---|---|
| name | varchar(64) 非空 | 规则名 |
| warehouse_id | bigint 非空 | 适用仓 |
| max_orders_per_wave | integer 非空 | 每波最多单量；非负 CHECK `ck_out_wave_rule_max_orders` |
| allow_partial_wave | boolean 非空 | 是否允许不足量单独成波；未勾且候选不足时生成失败且提示须写明真实单量与上限（不得报不符实情的错误，领星缺陷修正口径） |
| enabled | boolean 非空 | 启用标记 |

索引：`idx_out_wave_rule_wh_enabled`（按仓取启用规则）。

## out_exception — 出库异常单

唯一约束 `uq_out_exception_doc_no`（tenant_id + doc_no，§9.5 指定）。

| 字段 | 类型 | 口径 |
|---|---|---|
| doc_no | varchar(32) 非空 | 异常单号，租户内唯一 |
| outbound_order_id | bigint 非空 | 所属出库单 |
| type | varchar(28) 非空 | `ZONE_WEIGH_VALIDATION` 分区/称重校验失败（未分区、计费重超段；不出仓、不锁库存）/ `ABNORMAL_CONFIRMED` 波次内确认异常 |
| reason | varchar(512) 非空 | 异常原因原文（如「分区称重校验：收件邮编超出物流渠道的分区范围」；波次确认异常必填原因） |
| status | varchar(12) 非空 | `OPEN` 待处置 / `RESOLVED` 已出清 / `CANCELLED` 已取消 |
| oms_visible | boolean 非空 | OMS 异常队列可见（客户侧可见性） |
| disposition | varchar(24) | 出清动作：`RETURN_TO_PENDING` 回主线 / `RELEASE_AND_CANCEL` 释放锁定并取消；未处置为空（CHECK 对空值放行，与实体可空一致） |
| disposition_note | varchar(512) | 处置说明 |

索引：`idx_out_exception_order`（按单取异常）、`idx_out_exception_queue`（WMS 处理队列按状态）、`idx_out_exception_oms_queue`（OMS 队列可见 + 状态）。

## out_channel_coverage — 渠道校验覆盖

| 字段 | 类型 | 口径 |
|---|---|---|
| channel_code | varchar(64) 非空 | 物流渠道编码 |
| zip_from / zip_to | varchar(32) 非空 | 邮编段下/上界（含界，定长邮编字符串序与数值序一致） |
| max_billing_weight_kg | numeric(12,3) 非空 | 该段计费重上限（kg），计费重超过即超段校验失败 |
| volumetric_divisor | integer 非空 | 体积重除数（cm³/kg），默认 5000（QS26112100 模板口径），渠道可独立配置；非负 CHECK `ck_out_channel_coverage_divisor`（严格为正由应用层保证） |

本表是 WP-08 物流费引擎落地前的校验模型：WP-08 以真实分区方案 + 重量段替换数据源、校验语义不变，届时本表退役或迁移。邮编段允许重叠、命中顺序由应用层判定，故不设（渠道 × 邮编段）唯一约束（Infra 异议⑥备案）。

索引：`idx_out_channel_coverage_channel`（提交校验按渠道取段）。

## out_transshipment_order — 转运单

唯一约束 `uq_out_transshipment_order_doc_no`（tenant_id + doc_no，§9.5 指定）。

| 字段 | 类型 | 口径 |
|---|---|---|
| doc_no | varchar(32) 非空 | 转运单号，租户内唯一 |
| customer_id / warehouse_id | bigint 非空 | 客户与仓（无外键） |
| destination_type | varchar(16) 非空 | 目的地类型（FBA 建单附件守卫用）。**实体为自由字符串、无枚举**，DB 层不落 CHECK，取值词表由应用层维护（复用 WP-04 TransshipmentGuardService 口径）——Infra 异议②备案 |
| attachment_count | integer 非空 | 附件数（守卫判定输入）；非负 CHECK `ck_out_transshipment_order_attachment` |
| status | varchar(24) 非空 | `DRAFT` → `PENDING_RECEIPT` 待收 → `PARTIALLY_RECEIVED` 部分收货（此状态禁止出库关单）→ `RECEIVED` 已收齐 → `PARTIALLY_SHIPPED` 部分转运 → `SHIPPED` 已转运关闭 |

全程不生成费用记录、不产生库存（实测口径），流程留痕走 out_transshipment_trace。

索引：`idx_out_transshipment_order_wh_status`（WMS 按仓列表）、`idx_out_transshipment_order_customer_status`（OMS 按客户列表）。

## out_transshipment_line — 转运单行

| 字段 | 类型 | 口径 |
|---|---|---|
| transshipment_order_id / product_id | bigint 非空 | 所属转运单与产品 |
| sku | varchar(64) 非空 | SKU |
| box_count | integer 非空 | 本行箱数（预报，单行多箱） |
| received_box_count | integer 非空 | 已收箱数 |
| relabel_qty | integer 非空 | 实际换标件数（出库时登记，贴换标费按实际件数计的事实基数） |
| status | varchar(20) 非空 | `PENDING_RECEIPT` / `RECEIVING` / `RECEIVED` / `SHIPPED` |
| fee_trace_note | varchar(512) | 计费留痕：出库时写入的基数说明（箱重档位基数、换标件数、散箱标记），金额由 WP-07 计算，本表只落基数事实 |

三量非负 CHECK `ck_out_transshipment_line_qty`。原始行不可删（应用层无删除路径，正确约束保留）。

索引：`idx_out_transshipment_line_order`（按单取行）、`idx_out_transshipment_line_product`（按产品聚合）。

## out_transshipment_box — 转运箱

| 字段 | 类型 | 口径 |
|---|---|---|
| transshipment_line_id | bigint 非空 | 所属转运行 |
| box_no | integer 非空 | 行内箱序号；非负 CHECK `ck_out_transshipment_box_no` |
| box_weight_kg | numeric(12,3) | 逐箱重量（kg），收货时登记，为拣货费分档基数（可空） |
| received | boolean 非空 | 已收货标记——收货入口按箱保留，未收箱在整单出库后仍可继续收货（因整单未收齐根本不允许出库关单） |
| shipped | boolean 非空 | 已随行出库标记 |

索引：`idx_out_transshipment_box_line`（按行取箱）。

## out_transshipment_trace — 转运流程留痕

| 字段 | 类型 | 口径 |
|---|---|---|
| transshipment_order_id | bigint 非空 | 所属转运单 |
| action | varchar(32) 非空 | 动作（收货/出库/拦截等关键动作与状态迁移） |
| from_status / to_status | varchar(24) | 迁移前后状态（非状态迁移动作为空） |
| remark | varchar(512) | 备注（如未收齐出库被拦截的事实留痕，经独立事务写入） |

留痕与费用记录分离：转运全程零费用单，本表是「至少留痕」的落点，不是费用记录。

索引：`idx_out_transshipment_trace_order`（按单回放）。

## 附：in_fee_document.source_type 取值集扩展（本迁移 ALTER 节）

WP-05 在实体 `FeeDocument.SourceType` 新增 `OUTBOUND`（出库完成时生成出库费用单）。已落定的 WP-04 迁移把 `ck_in_fee_document_source_type` 落成列举式 CHECK（`'INBOUND','RETURN'`），本迁移以 ALTER 换约束扩为（`'INBOUND','RETURN','OUTBOUND'`），不改已落定文件原文（AGENTS.md §8.3）。详见迁移文件文末节与 Infra 评审发现 1。

## out_warehouse_routing_config — 多仓选仓配置（第三十支落定，D0018 / 规格 §5.9）

| 字段 | 类型 | 口径 |
|---|---|---|
| customer_id | bigint 非空 | 按客户一份，`(tenant_id, customer_id)` 唯一 `uk_out_routing_config_customer` |
| enabled | boolean 非空 | 策略开关；停用/未配置回落指定仓口径 |
| carrier_code | varchar(32) 非空 | 比较用承运商（如 USPS/UPS，第一阶段只做美国） |
| priority_warehouse_ids | varchar(1024) | 仓库优先级 warehouseId 逗号序列表，同 zone 定序 |

## out_carrier_zone_rule — 承运商 zone 规则（第三十支落定）

| 字段 | 类型 | 口径 |
|---|---|---|
| warehouse_id | bigint 非空 | 发货仓 |
| carrier_code | varchar(32) 非空 | 承运商编码 |
| zip_from / zip_to | varchar(32) 非空 | 收件邮编段起止（含），`zip_from <= zip_to` CHECK `ck_out_carrier_zone_rule_zip` |
| zone | integer 非空 | zone 正整数 CHECK `ck_out_carrier_zone_rule_zone`，越小越近 |

段唯一 `uk_out_carrier_zone_rule_segment`（tenant/仓/承运商/邮编段）；索引 `idx_out_carrier_zone_rule_lookup`。zone 表数据由运营按承运商官方表维护/导入，系统不臆造（D0018 待定项）。同批 `out_outbound_order` 增选仓留痕三列 routing_carrier/routing_zone/routing_trace（可空），`out_exception.type` 扩 `ROUTING_FAILED`。
