# 计费基础十三表结构与字段口径（WP-07 计费基础）+ 三张存量表扩展

> 对应迁移：`database/migrations/V20261206171131__add_billing_base_tables.sql`（本仓库第六支迁移）
> 结构来源：fleex-billing / fleex-masterdata / fleex-inbound 模块实体（Backend 设计说明见 worktree `backend/README-后端进度.md` §10.4），Infra 评审 2026-12-06。
> 口径依据：完整开发规格 §4.1 / §4.4 / §5.7 / §7.1 / §7.2 / §7.3、决策 D0006 ②、补丁 P0004、裁定 F14、批次 C / I / K / M 实测与修正口径。
> 状态：**已落定（2026-12-06，WP-07 经 QA 第 10 轮有条件通过、S3 条件补断言后合入 main，总控确认落定）**。

## 全表通用约定

| 项 | 口径 |
|---|---|
| 公共列 | 实体表每表含 `id`（bigint identity 主键）、`tenant_id`（bigint，非空）、`created_at` / `updated_at`（timestamptz）、`created_by` / `updated_by`（varchar(64)），来自 BaseEntity。例外：`bl_fee_item_channels`、`bl_billing_settings_pre_charge_customers` 是 @ElementCollection 集合表，无公共列、无 tenant_id、无主键（与 Hibernate DDL 一致，先例 `in_claim_order_images`），租户范围经父表限定 |
| tenant_id | 全表预留、一期单租户先行；不可改目前由 JPA `updatable=false` 在**应用层**保证，**数据库层无约束兜底**，表述不得升级为「DB 层强制」（与 WP-03/WP-04/WP-05 同口径备案） |
| 时间存储 | 一律 UTC 存储、按查看端时区渲染（规格 §2.3）；日期列（有效期、到期日、业务日期）为 date，按仓库时区日历日解释 |
| 金额 | numeric(19,4)（费用项费率、授信额度、费用单金额）；方案级百分比与仓租费率为 numeric(19,6)（燃油 %、调整值、费率矩阵需更高精度）。金额列不加非负 CHECK（口径同 WP-04：WP-09 调整/冲销语义未定案前不抢跑） |
| 枚举 | varchar + CHECK 约束落库，取值见各表 |
| 跨表引用 | 一律 id 列、**无数据库外键**（全仓既定约定，引用完整性由应用层维护）。Hibernate DDL 与本迁移的已知差异（FK 不落、Infra 追加的索引与领域 CHECK 为 Hibernate 不生成项）按前轮备案，Flyway 接通做 pg_dump 双向 diff 时按备案对齐 |
| 默认值 | 状态字段的 Java 初始化默认值不落 DB DEFAULT，与 Hibernate DDL 一致。**唯一例外**：存量表 ALTER 加列的兼容默认（`in_fee_document.cost_status` default 'NOT_CALCULATED'、`in_fee_document_line.side` default 'RECEIVABLE'）——存量行回填必需且与实体 Java 默认值同值，属已知差异备案新增一项（仅限存量表加列场景） |
| 索引 | 迁移内含 Infra 评审追加的二级索引 12 个（Hibernate DDL 不生成），逐表注明用途；另有唯一约束 4 处（§10.4 指定） |

## md_customer_credit_limit — 客户授信额度行（fleex-masterdata）

唯一约束 `uq_md_customer_credit_limit_customer_currency`（tenant_id + customer_id + currency，§10.4 指定）：授信按「客户 × 币种」逐行建模（规格 §4.1 补丁 P0004 / 决策 D0006 ②），每币种至多一行。

| 字段 | 类型 | 口径 |
|---|---|---|
| customer_id | bigint 非空 | 客户（无外键） |
| currency | varchar(8) 非空 | 币种，与 Customer 多币种余额同口径对齐 |
| limit_amount | numeric(19,4) 非空 | 该币种授信额度；可下单金额（币种 C）= 该币种余额 + 本行额度，无该币种行按 0 计 |
| expiry_date | date | 到期日（空 = 长期有效）；到期清零逐行执行：仅该行 limit → 0 且清空到期日，其余币种行不受影响（规格 §5.7） |

索引：`idx_md_customer_credit_limit_expiry`（tenant_id, expiry_date）供到期清零扫描；按客户取行由唯一约束背书索引覆盖。

## bl_fee_item — 费用项主数据

| 字段 | 类型 | 口径 |
|---|---|---|
| name | varchar(128) 非空 | 费用项名称（实体与设计均未设唯一约束，DB 不设） |
| category | varchar(24) 非空 | 类目：`INBOUND_OPERATION` 入库操作费 / `OUTBOUND_OPERATION` 出库操作费 / `RETURN_OPERATION` 退件处理类 / `VALUE_ADDED` 增值服务（不绑方案、永不自动计费，仅费用单手动调整勾选）。枚举中没有包材类目——包材费无费率入口为正确形态（复核 F2，TC-WP07-022） |
| calc_variable | varchar(24) 非空 | 计费变量（1 个）：`QTY` 件数 / `BOX_QTY` 箱数 / `ELIGIBLE_BOX_QTY` 合格箱数（单箱重量 ≤ box_weight_limit_lb）/ `SKU_KIND_COUNT` SKU 种数 / `TICKET_WEIGHT` 票总重 / `MAX_SKU_WEIGHT` 最重单件 SKU 重量 / `RELABEL_QTY` 实际换标件数 / `COUNTED_QTY` 清点件数 / `DISPOSED_QTY` 弃置件数 / `DISPOSITION_QTY` 按处置状态计费量（第十四支 V20261208101500 扩，后两值 D0010）/ `TICKET` 每票 |
| disposition_action | varchar(32) | 计费动作标识（第十四支新增）：`calc_variable = DISPOSITION_QTY` 时必填非空白（第三十三支 `ck_bl_fee_item_disposition_action` 落库兜底），命中处置状态 `billing_action` 相同的事实量 |
| pricing_mode | varchar(16) 非空 | `PER_UNIT` 单价 × 计费量 / `FLAT_PER_TICKET` 每票固定额 |
| weight_unit | varchar(8) | `KG` / `LB`（重量类计费变量用） |
| weight_basis | varchar(24) | `ACTUAL` 实重 / `MAX_ACTUAL_VOLUMETRIC` 实重与体积重取大（操作费分档必须真正兑现，规格 §7.2 修正口径，TC-WP07-009 ★） |
| dim_divisor | numeric(19,4) | 体积重除数（cm³/kg 口径，如 5000；weight_basis = MAX_ACTUAL_VOLUMETRIC 时生效） |
| box_weight_limit_lb | numeric(19,4) | ELIGIBLE_BOX_QTY 的单箱重量上限（lb，含等于） |
| free_qty | numeric(19,4) | 减免量：计费量先扣减免量再计价 |
| min_charge / max_charge | numeric(19,4) | 最低/最高收费（空 = 不设限；最低收费在命中且金额 > 0 时生效） |
| enabled | boolean 非空 | 启用标记（停用走 enabled = false，无删除） |

## bl_fee_item_channels — 费用项适用渠道（集合表）

仅 `fee_item_id`（bigint 非空）+ `channel_code`（varchar(64)）两列，无公共列、无主键。适用渠道必填非空（F14 定论）：「全部渠道」为显式取值 `ALL_CHANNELS`，不得以空集合表示；空集合在保存时被应用层校验拦截，DB 层只存集合本身。索引 `idx_bl_fee_item_channels_item`（fee_item_id）。

## bl_fee_item_rule — 费用项规则行

| 字段 | 类型 | 口径 |
|---|---|---|
| fee_item_id | bigint 非空 | 所属费用项（无外键） |
| sort_order | integer 非空 | 规则行顺序；同费用项多行规则命中后叠加计费 |

索引 `idx_bl_fee_item_rule_item`（tenant_id, fee_item_id）。

## bl_fee_item_condition — 费用项条件

| 字段 | 类型 | 口径 |
|---|---|---|
| rule_id | bigint 非空 | 所属规则行（无外键） |
| field | varchar(24) 非空 | 条件字段：`ARRIVAL_TYPE` 到仓方式 / `LOADING_TYPE` 装柜方式 / `CHANNEL_CODE` 物流渠道代码 / `CHANNEL_TYPE` 渠道类型 / `MAX_SKU_WEIGHT_KG`、`MAX_SKU_WEIGHT_LB` 最重单件 SKU 重量 / `HAS_RELABEL_WORK` 是否有换标作业记录（触发凭证）/ `CONTAINER_NO` 柜号 |
| operator | varchar(8) 非空 | `EQ` / `NE` / `GT` / `GTE` / `LT` / `LTE` |
| value | varchar(128) 非空 | 条件值（字符串落库，与单据事实比对） |

条件变量 ≤3 个、同规则内 AND 关系（应用层校验）。条件字段必须与单据可录入字段一一对应：`CONTAINER_NO` 无录入字段、注册表标记不可达，引用即在保存时被死规则校验拦截（批次 K 定论，TC-WP07-011）——拦截在应用层，DB 枚举落库含该值只管值域。索引 `idx_bl_fee_item_condition_rule`（tenant_id, rule_id）。

## bl_fee_item_tier — 费用项分档价格行

| 字段 | 类型 | 口径 |
|---|---|---|
| rule_id | bigint 非空 | 所属规则行（无外键） |
| range_from / range_to | numeric(19,4) | 计费量落入 (range_from, range_to] 时取 unit_price；range_from 空 = 无下限，range_to 空 = 无上限。档位不重叠由应用层保存校验 |
| unit_price | numeric(19,4) 非空 | 档位单价（FLAT_PER_TICKET 时即每票金额） |

索引 `idx_bl_fee_item_tier_rule`（tenant_id, rule_id）。

## bl_pricing_plan — 总报价方案

| 字段 | 类型 | 口径 |
|---|---|---|
| code | varchar(32) 非空 | 方案号（如 QS26112100）。实体与 §10.4 均未设唯一约束，DB 不设——唯一性目前仅应用层保证（Infra 评审发现 2 备案） |
| name | varchar(128) 非空 | 方案名称 |
| type | varchar(16) 非空 | `RECEIVABLE` 应收 / `PAYABLE` 应付；应收与应付同表管理、类型区分，费用项主数据共享、两侧分别组价（规格 §7.1） |
| customer_id / warehouse_id | bigint 非空 | 绑定客户 × 仓库（无外键） |
| currency | varchar(8) 非空 | 方案币种 |
| valid_from / valid_to | date 非空 | 有效期（业务日期落入生效期取价，含首尾） |
| status | varchar(16) 非空 | `DRAFT` 待审核 / `APPROVED` 已审核（生效中）/ `DISCARDED` 已废弃 / `EXPIRED` 已过期（到期自动流转 + 预警，显示与计费一致——关闭批次 K2/J11 的「已审核却未计费」分裂，TC-WP07-016 ★） |
| fuel_pct | numeric(19,6) | 方案级燃油 %（与附加费式燃油二选一，WP-08 物流费计费时使用） |

同客户 × 同仓 × 同时段同类型唯一由应用层在创建与审核双重拦截（PLAN_OVERLAP），DB 不设唯一（时段重叠为区间关系，唯一约束无法表达）。索引 `idx_bl_pricing_plan_resolution`（tenant_id, customer_id, warehouse_id, type, status，§10.4 建议）。

方案编码 `code` 租户内唯一：第十九支迁移 `V20261210170000` 已落唯一约束 `uq_bl_pricing_plan_code`（tenant_id + code，2026-12-10 已落定）。服务层配合已闭环（Backend 完整性兜底服务层配合包，backend/README §70）：`PricingPlanService.createPlan` 前置查重回 409 DUPLICATE_CODE（不分状态、编码不复用），撞库残窗由 GlobalExceptionHandler 的 DataIntegrityViolationException 翻译承接、不回 500；落定轮 REST 实证同码第二份回 409 DUPLICATE_CODE 业务原文。

## bl_plan_fee_item — 方案 × 费用项挂载行

唯一约束 `uq_bl_plan_fee_item_plan_item`（tenant_id + plan_id + fee_item_id，§10.4 指定）。

| 字段 | 类型 | 口径 |
|---|---|---|
| plan_id / fee_item_id | bigint 非空 | 方案与费用项（无外键） |
| adjustment_type | varchar(16) 非空 | 方案级「调整」，仅三型（TC-WP07-003）：`NONE` / `ADD` 加 / `SUBTRACT` 减 / `MULTIPLY` 乘；按件逐件字面执行（批次 M §M2 实测） |
| adjustment_value | numeric(19,6) | 调整原始输入值（加/减 = 金额；乘 LITERAL = 倍率、PERCENT = 百分比数） |
| adjustment_input | varchar(16) | `LITERAL` 直接数值 / `PERCENT` 百分比数（仅乘）。乘的百分比陷阱（TC-WP07-005 ★）：输入 1.20（%）→ 有效倍率 0.012，按字面执行（领星实扣 $10 → $0.12），系统不得擅自「纠正」 |
| adjustment_confirmed | boolean 非空 | 配置期二次确认标记：未确认（明示换算结果前）不得保存生效，保存被 CONFIRMATION_REQUIRED 拦截 |

索引 `idx_bl_plan_fee_item_item`（tenant_id, fee_item_id）供按费用项反查挂载方案；按方案取行由唯一约束背书索引覆盖。

## bl_plan_rent_table — 方案仓租表

| 字段 | 类型 | 口径 |
|---|---|---|
| plan_id | bigint 非空 | 所属方案（无外键） |
| inventory_type | varchar(16) 非空 | `PRODUCT` 产品库存 / `BOX` 箱库存 / `RETURN` 退货库存，按库存类型分别定价。「同方案同类型至多一张」原由 RentService find-or-create 口径保证、DB 未设（Infra 评审发现 2 备案）；第十九支迁移 `V20261210170000` 已落唯一约束 `uq_bl_plan_rent_table_plan_type`（tenant_id + plan_id + inventory_type，2026-12-10 已落定） |
| min_billable_volume_cbm | numeric(19,6) | 最小计费体积（CBM）：当日计费体积低于此值按此值计（空 = 不设） |

索引 `idx_bl_plan_rent_table_plan`（tenant_id, plan_id）。

## bl_plan_rent_tier — 仓租库龄分档

| 字段 | 类型 | 口径 |
|---|---|---|
| rent_table_id | bigint 非空 | 所属仓租表（无外键） |
| age_from_day | integer 非空 | 库龄起（天）；库龄自上架日为第 1 天。同表内起始日唯一约束 `uq_bl_plan_rent_tier_table_from`（tenant_id + rent_table_id + age_from_day）已由第十九支迁移 `V20261210170000` 落入（2026-12-10 已落定；费率命中按起始日排序 findFirst，同起始日两档命中不确定，故落兜底） |
| age_to_day | integer | 库龄止（天，含）；空 = 无上限。age_to_day >= age_from_day 的跨列关系不落 DB 约束（口径同 WP-05），由应用层维护 |

索引 `idx_bl_plan_rent_tier_table`（tenant_id, rent_table_id）。

## bl_plan_rent_tier_rate — 仓租费率矩阵单元格

唯一约束 `uq_bl_plan_rent_tier_rate_tier_month`（tenant_id + tier_id + month，§10.4 指定）。

| 字段 | 类型 | 口径 |
|---|---|---|
| tier_id | bigint 非空 | 所属库龄档（无外键） |
| month | integer 非空 | 日历月 1–12（CHECK `ck_bl_plan_rent_tier_rate_month` 值域 1–12，Infra 评审追加：实体注释明示的单列值域） |
| rate | numeric(19,6) | 费率（币种/CBM/天）。某月无行或费率为空 = 缺月：保存时报警、出单时该月仓租为 0 且单据标注「无费率」，禁止静默 0（TC-WP07-018）。免费期以低库龄档费率 = 0 表达 |

按档取费率由唯一约束背书索引覆盖。

## bl_billing_settings — 计费全局设置

唯一约束 `uq_bl_billing_settings_tenant`（tenant_id，§10.4 指定）：租户级一行。

| 字段 | 类型 | 口径 |
|---|---|---|
| pre_charge_enabled | boolean 非空 | 前置计费开关（TC-WP07-025 设置侧）：开启后 FBA 退货入库/出库/换标单提交时按方案预扣、完结时实扣轧差；预扣/轧差的执行属 WP-09，本表只落设置 |

## bl_billing_settings_pre_charge_customers — 前置计费指定客户（集合表）

仅 `settings_id`（bigint 非空）+ `customer_id`（bigint）两列，无公共列、无主键。空集 = 开关开启时对全客户生效；非空 = 仅名单内客户启用前置计费。索引 `idx_bl_billing_settings_pre_customers_settings`（settings_id）。

## 存量表扩展（本迁移文末 ALTER 节）

### in_fee_document 增五列 + source_type 扩 RENT

| 新增列 | 类型 | 口径 |
|---|---|---|
| plan_id | bigint | 定价所用应收总报价方案（无方案计费时为空，金额 0） |
| business_date | date | 业务日期（计费所属日期：入库 = 上架完成日、出库 = 出库完成日、仓租 = 归属日；方案按此日期落生效期取价） |
| cost_status | varchar(16) 非空 default 'NOT_CALCULATED' | 成本侧计费状态：`NOT_CALCULATED` 未计成本 / `CALCULATED` 已计（CHECK `ck_in_fee_document_cost_status`）。加列带 DB default 是存量行回填必需（见通用约定「默认值」行备案） |
| cost_total_amount | numeric(19,4) | 成本合计（应付侧；cost_status = CALCULATED 时有值，成本行以 in_fee_document_line.side = COST 落同一单据） |
| cost_note | varchar(255) | 成本口径标注：未计成本时必须明示原因（如「未计成本：无生效应付方案，利润口径不可用」），禁止以收入充利润（批次 M3 复刻修正） |

生成幂等键 DB 兜底（迁移第三十七支 V20261220180000，2026-12-20 已落定）：部分唯一索引 `uq_in_fee_document_source_key`（tenant_id + source_type + source_id + source_ref，WHERE source_ref IS NOT NULL），同租户同来源至多一单防并发双单双扣，source_ref 为空行不约束。

另：`ck_in_fee_document_source_type` 取值集由（'INBOUND','RETURN','OUTBOUND'）扩为含 'RENT'（仓租日结出单的 source_type）；索引 `idx_in_fee_document_plan`（tenant_id, plan_id）供按方案对账。回滚方式见迁移文件注释。

### in_fee_document_line 增三列

| 新增列 | 类型 | 口径 |
|---|---|---|
| side | varchar(16) 非空 default 'RECEIVABLE' | 双面口径：`RECEIVABLE` 费用详情（应收）/ `COST` 成本详情（应付）（CHECK `ck_in_fee_document_line_side`）。default 为存量行兼容（存量行均为应收口径，与实体 Java 默认值一致）；费用单总额只计应收行 |
| fee_item_id | bigint | 定价所用费用项（方案驱动行落痕；手工/占位行可空） |
| calc_trace | varchar(2048) | 计算留痕：命中规则、代入参数、计费重与裁决过程，逐票可重演（规格 §7.4/§7.5） |

索引 `idx_in_fee_document_line_fee_item`（tenant_id, fee_item_id）供按费用项分析。

### in_inbound_order 增 loading_type + arrival_type 扩两值

| 变更 | 口径 |
|---|---|
| 新增列 loading_type | varchar(24)，可空（存量单据无此值）。取值 `PALLETIZED` 打板 / `FLOOR_LOADED` 地堆（CHECK `ck_in_inbound_order_loading_type`）。装柜方式是整柜卸货费的条件变量，领星三端无录入入口致 8 条规则 AND 永假成死规则（批次 K 定论）——复刻补此录入字段使规则可达（TC-WP07-011 ★） |
| arrival_type CHECK 扩值 | `ck_in_inbound_order_arrival_type` 取值集由（'EXPRESS_PARCEL','FCL_20GP','FCL_40HQ','FCL_45HQ'）扩为含 'CARTON'（散货）与 'FCL_40GP'，与实体 ArrivalType 枚举六值对齐 |
