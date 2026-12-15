# 物流费引擎十三表结构与字段口径（WP-08 物流费引擎）+ 存量表扩展一处

> 对应迁移：`database/migrations/V20261206175103__add_freight_engine_tables.sql`（本仓库第七支迁移）
> 结构来源：fleex-billing freight 包实体（Backend 设计说明见 worktree `backend/README-后端进度.md` §11.4），Infra 评审 2026-12-06。
> 口径依据：完整开发规格 §7.4 / §7.5、补丁 P0001（计费方式三选一）/ P0002（附加费日期窗、互斥组、外挂燃油）、决策 D0005（税费按附加费处理）、批次 O / P / Q / T / U / V 实测与修正口径。
> 状态：**Infra 已评审、空库验证通过，已落定（2026-12-06，WP-08 经 QA 第 11 轮通过、合入 main，总控确认落定）**（同 WP-04 / WP-05 / WP-07 落定前纪律）。

## 全表通用约定

| 项 | 口径 |
|---|---|
| 公共列 | 13 张新表均为实体表，每表含 `id`（bigint identity 主键）、`tenant_id`（bigint，非空）、`created_at` / `updated_at`（timestamptz）、`created_by` / `updated_by`（varchar(64)），来自 BaseEntity；本支无 @ElementCollection 集合表 |
| tenant_id | 全表预留、一期单租户先行；不可改目前由 JPA `updatable=false` 在**应用层**保证，**数据库层无约束兜底**，表述不得升级为「DB 层强制」（与前轮同口径备案） |
| 时间存储 | 一律 UTC 存储、按查看端时区渲染（规格 §2.3）；日期列（日期窗、费率周期）为 date，按仓库时区日历日解释，日期窗判定以计费日期（物流费附加费 = 出库完成日）为准 |
| 金额与精度 | 段价/金额列 numeric(19,4)；费率、单价、折扣系数 numeric(19,6)（燃油 %、续重单价需更高精度）；重量列 numeric(12,3)（段界 ≤3 位小数，与导入校验口径一致）。金额/度量列不加非负 CHECK（口径同 WP-04 / WP-07） |
| 枚举 | varchar + CHECK 约束落库，取值见各表 |
| 跨表引用 | 一律 id 列、**无数据库外键**（全仓既定约定，引用完整性由应用层维护）。Hibernate DDL 与本迁移的已知差异（FK 不落、Infra 追加的索引与唯一约束为 Hibernate 不生成项）按前轮备案，Flyway 接通做 pg_dump 双向 diff 时按备案对齐 |
| 默认值 | Java 字段初始化默认值不落 DB DEFAULT，与 Hibernate DDL 一致（method / unit_system / divisor / category 等默认值由应用层写入）；本支存量表 ALTER 加的是可空列，无存量回填默认问题 |
| 索引 | 迁移内含 Infra 评审追加的二级索引 8 个（§11.4 指定口径，Hibernate DDL 不生成），逐表注明；唯一约束 2 处（见 bl_freight_zone_param、bl_plan_freight） |

## bl_zone_scheme — 分区方案

独立主数据：国家 + 分区行集合，被运费模板引用、被物流费以快照方式「引入分区规则」。

| 字段 | 类型 | 口径 |
|---|---|---|
| name | varchar(128) 非空 | 方案名 |
| country | varchar(64) 非空 | 适用国家 |

## bl_zone_row — 分区行

索引 `idx_bl_zone_row_scheme`（tenant_id + scheme_id，§11.4 指定）：按方案取行。

| 字段 | 类型 | 口径 |
|---|---|---|
| scheme_id | bigint 非空 | 所属分区方案（无外键） |
| zone_code | varchar(32) 非空 | 分区编码（如 Z2 / Z8） |
| zip_from / zip_to | varchar(32) | 邮编段 [起, 止]；**双空 = 无范围行：禁止通配、不参与匹配**（领星批次 O「空行全国通配 + 行序首命中」缺陷的复刻修正，保存时应用层报警）；哨兵段 `00000-00000` 是合法普通行，只命中字面邮编 00000，不再承担占位通配语义 |
| sort_order | integer 非空 | 行序；匹配按**最具体优先**（段宽最小）裁决，不按行序首命中（应用层 ZoneMatcher） |
| match_type | varchar(8) 非空，默认 `RANGE` + CHECK `ck_bl_zone_row_match_type`（RANGE / PREFIX / LIST） | 行匹配方式（P0005 扩展，见文末节）：RANGE 区间（现行）/ PREFIX 前缀（前缀存 zip_from，不区分大小写、空前缀永不命中）/ LIST 清单（值集存 match_values）；同方案内可混用，命中优先级 清单精确 > 前缀（长者优先）> 区间（窄者优先）> 无范围行 |
| match_values | text | LIST 时的邮编枚举值集：换行分隔存储（解析兼容逗号/分号），须承载千行级清单（如偏远/岛屿邮编表）；非 LIST 时为空 |

## bl_freight_template — 运费模板

枚举 CHECK：`ck_bl_freight_template_method`（BAND_TOTAL / FORMULA / FIRST_CONTINUED）、`ck_bl_freight_template_unit_system`（KG / LB）。

| 字段 | 类型 | 口径 |
|---|---|---|
| name | varchar(128) 非空 | 模板名 |
| method | varchar(16) 非空 | 计费方式三选一（规格 §7.4，补丁 P0001）：BAND_TOTAL 段总价 / FORMULA 公式型 max（基础费 + 单价 × 计费重，最低收费）/ FIRST_CONTINUED 首续重；纯线性是公式型特例，不另设方式 |
| unit_system | varchar(8) 非空 | 重量单位制：KG（公制，除数以 cm³/kg 表达）/ LB（英制，in³/lb） |
| divisor | integer 非空 | 体积重除数：公制 5000；英制 166（FedEx 类 250） |
| weight_carry | boolean 非空 | 重量进位开关（规格 §7.4 二值口径）：开 = 计费重向上取整到整数单位；关 = 真实重量落段 |
| zone_scheme_id | bigint | 引用的分区方案（可空） |
| overage_unit_price | numeric(19,6) | 段总价方式的超段续重单价（/单位重）：计费重超最大段时，基础运费 = 最大段价 +（计费重 − 最大段结束重量）× 本单价 |
| overage_max_weight | numeric(12,3) | 超段续重的计费重上限：超过即超段，校验落异常 |
| volumetric_trigger_mode | varchar(24) 非空，默认 `ALWAYS` + CHECK `ck_bl_freight_template_volumetric_trigger_mode`（四值） | 体积重触发模式（P0005 扩展，见文末节）：ALWAYS 总是取大（现行口径）/ VOLUME_THRESHOLD 体积阈值 / MULTIPLE_THRESHOLD 倍数阈值 / ACTUAL_WEIGHT_THRESHOLD 实重阈值 |
| volumetric_volume_threshold | numeric(19,3) | 体积阈值（模式 = VOLUME_THRESHOLD 时）：单位随本模板体积单位（KG 制 cm³ / LB 制 in³），包裹体积 > 本值才计算体积重并取大 |
| volumetric_multiple_threshold | numeric(19,6) | 倍数阈值（模式 = MULTIPLE_THRESHOLD 时）：体积重 ≥ 实重 × 本倍数（临界含等号）才按体积重计（云途新西兰式机制） |
| volumetric_actual_threshold | numeric(12,3) | 实重阈值（模式 = ACTUAL_WEIGHT_THRESHOLD 时）：单位随本模板重量单位，实重 > 本值（不含等号）才与体积重取大 |
| carry_step | numeric(12,3) | 进位步长（本模板重量单位，如 1 / 0.5 / 0.1 / 0.001 克级）：非空时以步长 CEILING 取整为准、覆盖二值开关；为空沿用 weight_carry 二值口径 |
| min_billing_weight | numeric(12,3) | 模板级最低计费重（空 = 不设）：计费重管线 ② 生效，与命中附加费携带值一并取大 |

与物流费是**快照关系**：模板改动不传播到已建物流费；物流费侧提供差异提示与一键同步显式对齐。

## bl_freight — 物流费

索引 `idx_bl_freight_channel`（tenant_id + channel_code，§11.4 指定）：按渠道取物流费。枚举 CHECK 与模板同（`ck_bl_freight_method`、`ck_bl_freight_unit_system`）。

| 字段 | 类型 | 口径 |
|---|---|---|
| name | varchar(128) 非空 | 物流费名 |
| channel_code | varchar(64) 非空 | 绑定渠道编码；建置顺序上物流费新建须先选渠道 |
| method / unit_system / divisor / weight_carry | 同模板 | 由模板建置时深拷贝，此后独立演进 |
| volumetric_trigger_mode / volumetric_volume_threshold / volumetric_multiple_threshold / volumetric_actual_threshold / carry_step / min_billing_weight | 同模板（P0005 六参数，CHECK 为 `ck_bl_freight_volumetric_trigger_mode`） | 由模板建置时深拷贝；触发判定、各阶段重量、进位步长与最低来源逐步写入费用单 calc_trace；非 ALWAYS 模式未配对应阈值时回落总是取大并在 trace 注明（不静默按 0） |
| source_template_id | bigint | 来源模板（快照出处；手工建置为空） |
| source_zone_scheme_id | bigint | 来源分区方案（「引入分区规则」出处；分区行本身是本物流费的快照，见 bl_freight_zone_row） |
| overage_unit_price / overage_max_weight | 同模板 | 快照拷贝 |

一条物流费可被多个方案共享（bl_plan_freight）；一个方案可挂多条物流费（按渠道）。

## bl_freight_zone_row — 物流费分区行快照

索引 `idx_bl_freight_zone_row_freight`（tenant_id + freight_id，§11.4 指定）。字段与 bl_zone_row 同构（freight_id 替代 scheme_id）：由「引入分区规则」从分区方案深拷贝，此后独立于方案演进；匹配口径相同（无范围行不通配、最具体优先、哨兵段字面命中）。P0005 扩展同 bl_zone_row：`match_type`（varchar(8) 非空，默认 `RANGE`，CHECK `ck_bl_freight_zone_row_match_type`）与 `match_values`（text）随行深拷贝（见文末节）。

## bl_freight_band — 重量段

索引 `idx_bl_freight_band_owner_zone`（tenant_id + owner_type + owner_id + zone_code，§11.4 指定）。枚举 CHECK：`ck_bl_freight_band_owner_type`（TEMPLATE / FREIGHT）。段界唯一约束 `uq_bl_freight_band_owner_zone_end`（tenant_id + owner_type + owner_id + zone_code + end_weight）已由第十九支迁移 `V20261210170000` 落入（2026-12-10 已落定；段以 end_weight 为唯一键界、无独立起止列对，区间排斥约束不适用，end_weight 唯一即段界唯一的完整表达）。

| 字段 | 类型 | 口径 |
|---|---|---|
| owner_type | varchar(16) 非空 | 归属：TEMPLATE 运费模板 / FREIGHT 物流费快照，结构相同、独立演进 |
| owner_id | bigint 非空 | 归属对象 id（无外键） |
| zone_code | varchar(32) 非空 | 分区编码 |
| end_weight | numeric(12,3) 非空 | 结束重量（本归属对象的重量单位）：段 =（上一段结束重量，本段结束重量]；导入校验 ≤3 位小数、整文件原子回滚（应用层 BandImportService） |
| price | numeric(19,4) 非空 | 该分区该段的每票总价（段总价方式） |

**段界表示敏感性**：落段按段表结束重量的小数位数对计费重定标后再命中（应用层 BandMatcher；段界全整数 → 整数位定标，含小数段界 → 3 位定标），段表结构变更须重跑临界重量回归。

**唯一性备案（2026-12-14 对齐，盘点 A10）**：end_weight 是段的业务键；应用层唯一性保证不变——导入时归一后段界严格递增校验（撞界报「重量段不连续」）+ 写入全量替换；DB 层兜底唯一约束 `uq_bl_freight_band_owner_zone_end` 已由第十九支迁移 `V20261210170000` 落入（2026-12-10 已落定，见本节首段），并发双写同一归属的理论竞态窗口已由该约束关闭（原「待 Backend 确认是否需 DB 层兜底」备案至此销项）。

## bl_freight_zone_param — 分区行参数（公式型 / 首续重）

唯一约束 `uq_bl_freight_zone_param_owner_zone`（tenant_id + owner_type + owner_id + zone_code，§11.4 指定）：仓储按此四元组 Optional 取行，语义即唯一；实体未声明 @UniqueConstraint，属已知差异备案（Hibernate DDL 不生成）。枚举 CHECK：`ck_bl_freight_zone_param_owner_type`（TEMPLATE / FREIGHT）。

| 字段 | 类型 | 口径 |
|---|---|---|
| owner_type / owner_id / zone_code | 同 bl_freight_band | 归属 × 分区一行 |
| base_fee | numeric(19,4) | 公式型：基础费（/票） |
| unit_price | numeric(19,6) | 公式型：计费重单价（/单位重） |
| min_charge | numeric(19,4) | 公式型：最低收费（/票；空 = 不设下限） |
| first_weight | numeric(12,3) | 首续重：首重重量 |
| first_price | numeric(19,4) | 首续重：首重价 |
| continued_unit_price | numeric(19,6) | 首续重：续重单价（/单位重） |

## bl_freight_surcharge — 物流费附加费

索引 `idx_bl_freight_surcharge_freight`（tenant_id + freight_id，§11.4 指定）。枚举 CHECK 六处：category（GENERAL / FUEL / TAX）、calc_type（FIXED / PER_WEIGHT / PERCENT）、pct_base（BASE_FREIGHT / FREIGHT_INCL_SURCHARGES / FREIGHT_INCL_SURCHARGES_AND_FUEL / INSURED_AMOUNT）、condition_type（ALL / ADDRESS_TYPE）、mutex_mode（MAX_AMOUNT / PRIORITY）、rate_source（FIXED / EXTERNAL）。

| 字段 | 类型 | 口径 |
|---|---|---|
| freight_id | bigint 非空 | 所属物流费（无外键） |
| name | varchar(128) 非空 | 附加费名（领星 17 类系统附加费均为本框架的预置组合，引擎不按类名分支） |
| category | varchar(16) 非空 | 类目：GENERAL 一般 / FUEL 燃油 / TAX 税费（税费按附加费处理、不单设税费层，决策 D0005） |
| calc_type | varchar(16) 非空 | 计算方式：FIXED 固定金额（/票）/ PER_WEIGHT 按重量（/单位重 × 计费重）/ PERCENT 按比例（× 基数） |
| amount | numeric(19,4) | FIXED 的金额；PER_WEIGHT 的单价 |
| rate_pct | numeric(19,6) | PERCENT 的比例（百分数，如 29 = 29%）；TAX 百分比形态的默认比例（省州未命中时回退） |
| pct_base | varchar(40) | 比例基数：BASE_FREIGHT 仅基础运费 / FREIGHT_INCL_SURCHARGES 运费（含附加费）/ FREIGHT_INCL_SURCHARGES_AND_FUEL 运费（含附加费+燃油）/ INSURED_AMOUNT 保险金额 |
| condition_type | varchar(16) 非空 | 触发条件：ALL 每票必收 / ADDRESS_TYPE 按地址类型区分定价 |
| residential_amount / commercial_amount | numeric(19,4) | condition_type = ADDRESS_TYPE 时的住宅价 / 商业价（替代 amount）；地址类型来源为 out_outbound_order.address_type（见文末扩展节） |
| calc_fuel | boolean 非空 | 「计算燃油」标记：勾选后本项参与燃油计费体系；保存时若所属物流费无任何燃油规则，应用层拦截保存（批次 V 口径） |
| mutex_group | varchar(64) | 互斥组名（同物流费内同名成组；空 = 不入组、按叠加语义计费） |
| mutex_seq | integer | 组内序号（优先级裁决时取最小者） |
| mutex_mode | varchar(16) | 组级裁决方式：MAX_AMOUNT 取大 / PRIORITY 优先级（组内各项须一致，保存时应用层校验） |
| rate_source | varchar(16) | 燃油费率来源（category = FUEL 时有效）：FIXED 固定费率 / EXTERNAL 外挂费率 |
| rate_table_id | bigint | 外挂费率表（rate_source = EXTERNAL 时） |
| discount_factor | numeric(19,6) | 折扣系数（如官网费率打八折 = 0.8） |
| min_billing_weight | numeric(12,3) | 附加费携带最低计费重（P0005 扩展，见文末节；空 = 不携带）：仅当本项**命中且在互斥裁决中胜出**、且携带值高于物流费级最低时承载——作废第一遍结果、以生效最低重跑计费重管线（trace 留「最低计费重改写」与来源附加费名）；只改写计费重下限，不改变本项金额计算（金额层与重量层互不改写） |
| sort_order | integer 非空 | 计费时序：一般附加费 → 互斥裁决 → 燃油 → 税费（同类内按行序） |
| enabled | boolean 非空 | 启用开关 |

## bl_surcharge_window — 附加费生效日期窗

索引 `idx_bl_surcharge_window_surcharge`（tenant_id + surcharge_id，§11.4 指定）。

| 字段 | 类型 | 口径 |
|---|---|---|
| surcharge_id | bigint 非空 | 所属附加费（无外键） |
| from_date / to_date | date 非空 | 生效区间（含首尾），按仓库时区、以计费日期判定；附加费可挂 0 至多个窗，落在任一窗外不计费且不生成费用行；跨年窗（起月日 > 止月日，如旺季 11-15 → 次年 01-15）按月日循环语义判定（应用层） |

## bl_surcharge_province_rate — 税费省州比例行

索引 `idx_bl_surcharge_province_rate_surcharge`（tenant_id + surcharge_id，§11.4 指定）。同附加费同省州唯一约束 `uq_bl_surcharge_province_rate_surcharge_province`（tenant_id + surcharge_id + province）已由第十九支迁移 `V20261210170000` 落入（2026-12-10 已落定；计费命中按 province 等值 findFirst，同省两行命中不确定，故落兜底）。

| 字段 | 类型 | 口径 |
|---|---|---|
| surcharge_id | bigint 非空 | 所属税费附加费项（无外键） |
| province | varchar(64) 非空 | 目的地省/州 |
| rate_pct | numeric(19,6) 非空 | 该省州比例（百分数）；目的地不在表内时回退附加费项默认 rate_pct 并在 calc_trace 留痕，不静默按 0、也不按最高档 |

## bl_fuel_rate_table — 外挂燃油费率表

| 字段 | 类型 | 口径 |
|---|---|---|
| name | varchar(128) 非空 | 表名 |
| source_code | varchar(64) 非空 | 费率来源标识（如 FEDEX_OFFICIAL） |

## bl_fuel_rate_row — 外挂费率周期行

索引 `idx_bl_fuel_rate_row_table`（tenant_id + table_id，§11.4 指定）。

| 字段 | 类型 | 口径 |
|---|---|---|
| table_id | bigint 非空 | 所属费率表（无外键） |
| period_from | date 非空 | 周期起（含） |
| period_to | date 非空 | 周期止（含）；**保持非空**——开放区间以 `9999-12-31` 哨兵行表达（与实体 nullable=false 及 Backend §11.4 口径对齐核对一致），服务层 covers 语义不变 |
| rate_pct | numeric(19,6) 非空 | 费率值（百分数，如 36.25 = 36.25%） |

费率行**只追加新周期、不改历史行**（应用层口径）；计费时按计费日期命中当期行，实际费率 = 当期值 × 折扣系数，三者快照进费用单 calc_trace，历史账单不随费率表更新漂移。

## bl_plan_freight — 方案 × 物流费挂载行

唯一约束 `uq_bl_plan_freight_plan_freight`（tenant_id + plan_id + freight_id，实体声明 + §11.4 指定）。

| 字段 | 类型 | 口径 |
|---|---|---|
| plan_id | bigint 非空 | 总报价方案（bl_pricing_plan，无外键） |
| freight_id | bigint 非空 | 物流费（bl_freight，无外键） |

## 存量表扩展：out_outbound_order 增 address_type

| 字段 | 类型 | 口径 |
|---|---|---|
| address_type | varchar(16)，可空 + CHECK `ck_out_outbound_order_address_type`（RESIDENTIAL / COMMERCIAL） | 收件地址类型（住宅 / 商业）：区分商住附加费（bl_freight_surcharge.condition_type = ADDRESS_TYPE）的来源字段；OMS 建单未区分时为空，空值按附加费「不区分」口径计费。存量行为空、语义无损，无需回填默认。回滚：drop 该 CHECK 后 drop 列 |

## P0005 扩展：计费重三缺与分区匹配（存量五表加列）

> 对应迁移：`database/migrations/V20261206231652__add_p0005_billing_weight_fields.sql`（本仓库第十支迁移）
> 结构来源：fleex-billing freight 包实体 P0005 新字段（Backend 设计说明见 `backend/README-后端进度.md` §15，分支 feat/backend-p0005-billing-weights @ 63697ae、已合入 main @ 9086870），Infra 评审 2026-12-06。
> 口径依据：完整开发规格 §7.4 / §7.6、补丁 P0005（用户 2026-12-06 批准并入）。
> 状态：**Infra 已评审、空库验证通过，已落定（2026-12-06，QA 第 17 轮 P0005 通过，总控确认落定）**（落定前不应用于任何共享环境）。

| 表 | 新增列 | 口径要点 |
|---|---|---|
| bl_freight / bl_freight_template | volumetric_trigger_mode + 三阈值 + carry_step + min_billing_weight（各 6 列） | 计费重四步管线（①触发取大 → ②最低计费重 → ③步长进位 → ④落段/代入）参数面；字段口径见两表字段表新增行 |
| bl_freight_surcharge | min_billing_weight | 附加费携带最低计费重，命中且互斥胜出才承载（见该表字段行） |
| bl_zone_row / bl_freight_zone_row | match_type + match_values | 行匹配三方式（区间/前缀/清单），同方案可混用（见 bl_zone_row 字段行） |

- **存量语义**：两 NOT NULL 列带 DB DEFAULT（`volumetric_trigger_mode = 'ALWAYS'`、`match_type = 'RANGE'`）回填存量行，与实体 Java 默认值逐值相同，存量行即旧语义（无条件取大 + 区间匹配 + 无步长/最低），无数据回填。此为「存量表加 NOT NULL 列」既定例外（同 WP-07 / WP-09 先例），Flyway 双向 diff 时勿误判为实体漂移；可空数值列不带 DEFAULT（实体 null 默认）。
- **枚举 CHECK 判断**：两个新枚举列均落列举式 CHECK（`ck_bl_freight_volumetric_trigger_mode` / `ck_bl_freight_template_volumetric_trigger_mode` 四值、`ck_bl_zone_row_match_type` / `ck_bl_freight_zone_row_match_type` 三值）——与同表 method / unit_system 的 WP-08 既有 CHECK 同形，且 WP-05 / WP-09 两轮教训表明本仓枚举以 CHECK 列举为常态；后续枚举扩值须随新迁移 ALTER 换约束。
- **未落 DB 的语义**：「阈值与模式配套」条件必填不落跨列 CHECK——非 ALWAYS 未配阈值时引擎按设计回落总是取大并 trace 注明，跨列 CHECK 与回落语义相悖，前端表单必填兜底；新数值列不加非负 CHECK（度量列既定口径）。
- **回滚**：先 drop 四条新 CHECK，再按逆序 drop 全部新列；无数据迁移，但会丢失已写入的新参数值。
