-- ============================================================================
-- 【已落定】Infra 审核通过（2026-12-10，Infra Owner，分支
-- infra/migration-19-finalize）：本支自落定起为已落定迁移，后续修正只走
-- 追加新迁移（AGENTS.md §8.3）。本支由 Infra Owner 于「DB 完整性兜底
-- 补强包」（2026-12-10，分支 infra/db-integrity-backstops）按 §8 提出
-- （草案 + JDBC 直应自验），本轮独立复验后落定。
-- 本支未应用于任何共享/生产环境：草案自验为 JDBC 直应口径、从未经
-- Flyway 应用；落定当日实查本机共享 dev 库——其数据目录
-- （/tmp/fleex-dev-pgdata）在本环境不存在、flyway_schema_history 无从
-- 谈起，第十九支未曾以草案形态应用，无校验和冲突、无需 reset。任一
-- 其他环境如曾以草案形态应用过本支，落定后校验和变化（本轮仅头注
-- 修订、DDL 与草案一字未动），须 reset 该库后重跑全链（QA run-all
-- 自带 reset，不受影响）。
-- 审核结论摘要（全文见 database/README-Infra进度.md 2026-12-10 第十九支
-- 落定条目）：版本号 V20261210170000 全目录唯一、衔接第十八支
-- V20261210130000 之后；无新表、无列变更，只加约束 6 条（盘点
-- counted_qty 非负 CHECK、方案编码 (tenant_id, code) 唯一、仓租表
-- (plan, type) 唯一、仓租档 (table, age_from_day) 唯一、运费分档段界
-- 唯一、附加费省州行唯一），DDL 前置存量断言检查段逐项点名、违反即
-- 明示失败、不修正存量。**落定修正：无**——DDL（含 DO 断言段）与草案
-- 一字未动，本轮仅头注转落定与本节注记更新（方案编码服务层配合已由
-- Backend 完整性兜底服务层配合包合入，见下文第 2 项注记更新）。
-- Infra 独立复验：一次性 PG 16.4 实例空库全链 19 支 Flyway 全数
-- success、public 表 110（实体/集合表 109，表数不变）、
-- ddl-auto=validate 全应用启动、devseed + dev-smoke ALL PASS；
-- pg_catalog 六约束定义回读与草案逐字相符，约束探针六路拦截按名 +
-- 放行腿全符（counted null/0、异租户同码、异类型仓租表、异起始日档、
-- 10.500=10.5 numeric 相等拦截、异分区/异 owner_type、异省州行）；
-- 存量升级路径（18 支 + 合法存量）应用恰 1 支、存量完好；前置断言
-- 负向腿（同租户同 code 脏数据）DO 块按名拦截、整支回滚、无半成品；
-- 真实撞库集成（落定环境经 REST 建同码方案第二份）回 409
-- DUPLICATE_CODE 业务原文而非 500，服务层配合闭环实证。
-- ----------------------------------------------------------------------------
-- V20261210170000__add_db_integrity_backstops.sql
-- 性质：五项登记在案的「服务层已有校验（或模型假设）、DB 无兜底」缺口
-- 集中补强。只加约束、不改列、不改数据、不改任何业务口径；约束形态与
-- 既有同类兜底同例（第四支数量非负 CHECK、第七支 tier_rate 单元格唯一、
-- 第十七/十八支「不变量落 DB 兜底」口径）。Hibernate DDL 不生成此类
-- 约束、validate 模式不校验约束细节，属已知差异备案范畴。
-- 逐项实读结论（表/列/现行约束/服务层校验点，2026-12-10 实读）：
-- 1. counted_qty 非负——inv_stocktake_line.counted_qty（可空整数）无
-- CHECK；服务层 InventoryService.submitStocktake 已拦 counted < 0
-- （实盘数为物理量、负数无合法语义）。第四支迁移曾明示「待 Backend
-- 盘点流程口径确认暂不抢跑」，现口径已定，补 DB 兜底（NULL 照旧
-- 通过，保留「未盘」语义；diff_qty 盘亏合法为负，不在本支范围）。
-- 2. 方案编码租户内唯一——bl_pricing_plan.code 无 DB 唯一。实读另
-- 发现：服务层 PricingPlanService.createPlan **亦无查重**（编码由
-- 请求方传入、控制器仅 @NotBlank 非空校验），即该项实为服务层与
-- DB 双缺。本支先落 DB 兜底 uq (tenant_id, code)；服务层配合已由
-- Backend「完整性兜底服务层配合包」（backend/README §70，后端 591）
-- 合入闭环：createPlan 前置查重回 409 DUPLICATE_CODE +
-- GlobalExceptionHandler 新增 DataIntegrityViolationException 翻译
-- 承接六约束撞库残窗（一律不回 500）；落定轮已实证（REST 建同码
-- 方案第二份回 409 DUPLICATE_CODE 业务原文）。
-- 3. 租金表关键维度唯一——bl_plan_rent_table 无 (plan_id,
-- inventory_type) 唯一：读面 findByTenantIdAndPlanIdAndInventoryType
-- 返回 Optional（模型假设同方案同库存类型至多一行）、写面
-- RentService.saveRentTable 为 find-or-create，并发双写可落双行使
-- Optional 读面抛错。bl_plan_rent_tier 无 (rent_table_id,
-- age_from_day) 唯一：费率命中按 ageFromDay 排序后 findFirst
-- containsAge，同起始日两档命中不确定。单元格表
-- bl_plan_rent_tier_rate 已有 (tenant_id, tier_id, month) 唯一，
-- 不在本支范围。两处一并补唯一兜底。
-- 4. 运费分档段界唯一——bl_freight_band 段以 end_weight 为唯一键界
-- （段 =（上一段 end，本段 end]），表内无独立起止列对，区间重叠
-- 在结构上只能表现为同归属 × 分区 end_weight 重复（同段两价、
-- BandMatcher 命中不确定）。第七支文件头「Infra 评审发现 1」即
-- 登记此项仅应用层保证（导入严格递增校验 + 全量替换先删后插；
-- 模板 → 物流费拷贝同为先删后拷，与唯一约束不冲突）。真正的区间
-- 排斥约束（排斥约束/范围类型）不适用——本表无区间列对，
-- end_weight 唯一即段界唯一的完整表达，不强行造约束。补
-- uq (tenant_id, owner_type, owner_id, zone_code, end_weight)
-- （numeric 相等语义：10.5 与 10.500 视为同值拦截，正确）。
-- 5. 附加费省州费率行唯一——bl_surcharge_province_rate 无
-- (surcharge_id, province) 唯一：保存路径 FreightService.
-- saveSurcharge 只校验省份/费率非空、不去重，计费命中
-- FreightCalculationService 以 stream findFirst 按 province 等值
-- 取行，同省两行命中不确定。写面全量替换先删后插，与唯一约束
-- 不冲突。补 uq (tenant_id, surcharge_id, province)（varchar
-- 精确等值，与应用层 String.equals 命中口径一致）。
-- 存量前置检查口径：加约束前若存量已有违反行，ALTER 将以约束名报错
-- 使整支回滚（Flyway 事务内，不静默失败、不落半成品）；为使失败原因
-- 明示，本支在 DDL 前置一段断言检查（下方 DO 块）：逐项点名检查、
-- 命中即 RAISE EXCEPTION 写明项名与违反行数，处置办法为先行清理/
-- 合并存量重复行后重跑本支，不在本支内做任何存量数据修正。
-- 前置：V20261210130000 已应用。
-- 回滚：逐条执行——
-- alter table inv_stocktake_line
-- drop constraint ck_inv_stocktake_line_counted_qty_nonneg;
-- alter table bl_pricing_plan
-- drop constraint uq_bl_pricing_plan_code;
-- alter table bl_plan_rent_table
-- drop constraint uq_bl_plan_rent_table_plan_type;
-- alter table bl_plan_rent_tier
-- drop constraint uq_bl_plan_rent_tier_table_from;
-- alter table bl_freight_band
-- drop constraint uq_bl_freight_band_owner_zone_end;
-- alter table bl_surcharge_province_rate
-- drop constraint uq_bl_surcharge_province_rate_surcharge_province;
-- ============================================================================

-- ----------------------------------------------------------------------------
-- 0. 存量前置断言：逐项点名，违反即明示失败（不静默、不修正存量）。
-- ----------------------------------------------------------------------------
do $$
declare
n bigint;
begin
select count(*) into n from inv_stocktake_line where counted_qty < 0;
if n > 0 then
raise exception '第十九支前置检查失败[1 counted_qty 非负]：inv_stocktake_line 存在 % 行 counted_qty < 0，请先行清理后重跑', n;
end if;

select count(*) into n from (
select 1 from bl_pricing_plan
group by tenant_id, code having count(*) > 1) d;
if n > 0 then
raise exception '第十九支前置检查失败[2 方案编码唯一]：bl_pricing_plan 存在 % 组同租户同 code 重复，请先行清理后重跑', n;
end if;

select count(*) into n from (
select 1 from bl_plan_rent_table
group by tenant_id, plan_id, inventory_type having count(*) > 1) d;
if n > 0 then
raise exception '第十九支前置检查失败[3a 仓租表唯一]：bl_plan_rent_table 存在 % 组同方案同库存类型重复，请先行清理后重跑', n;
end if;

select count(*) into n from (
select 1 from bl_plan_rent_tier
group by tenant_id, rent_table_id, age_from_day having count(*) > 1) d;
if n > 0 then
raise exception '第十九支前置检查失败[3b 仓租档起始日唯一]：bl_plan_rent_tier 存在 % 组同表同 age_from_day 重复，请先行清理后重跑', n;
end if;

select count(*) into n from (
select 1 from bl_freight_band
group by tenant_id, owner_type, owner_id, zone_code, end_weight
having count(*) > 1) d;
if n > 0 then
raise exception '第十九支前置检查失败[4 分档段界唯一]：bl_freight_band 存在 % 组同归属同分区同 end_weight 重复，请先行清理后重跑', n;
end if;

select count(*) into n from (
select 1 from bl_surcharge_province_rate
group by tenant_id, surcharge_id, province having count(*) > 1) d;
if n > 0 then
raise exception '第十九支前置检查失败[5 省州费率行唯一]：bl_surcharge_province_rate 存在 % 组同附加费同省州重复，请先行清理后重跑', n;
end if;
end $$;

-- ----------------------------------------------------------------------------
-- 1. 盘点行实盘数非负（NULL = 未盘，照旧通过）。
-- ----------------------------------------------------------------------------
alter table inv_stocktake_line
add constraint ck_inv_stocktake_line_counted_qty_nonneg
check (counted_qty >= 0);

-- ----------------------------------------------------------------------------
-- 2. 报价方案编码租户内唯一。
-- ----------------------------------------------------------------------------
alter table bl_pricing_plan
add constraint uq_bl_pricing_plan_code
unique (tenant_id, code);

-- ----------------------------------------------------------------------------
-- 3a. 方案仓租表：同方案同库存类型至多一行。
-- ----------------------------------------------------------------------------
alter table bl_plan_rent_table
add constraint uq_bl_plan_rent_table_plan_type
unique (tenant_id, plan_id, inventory_type);

-- ----------------------------------------------------------------------------
-- 3b. 仓租库龄分档：同表内起始日唯一。
-- ----------------------------------------------------------------------------
alter table bl_plan_rent_tier
add constraint uq_bl_plan_rent_tier_table_from
unique (tenant_id, rent_table_id, age_from_day);

-- ----------------------------------------------------------------------------
-- 4. 重量段段界：同归属 × 分区内 end_weight 唯一。
-- ----------------------------------------------------------------------------
alter table bl_freight_band
add constraint uq_bl_freight_band_owner_zone_end
unique (tenant_id, owner_type, owner_id, zone_code, end_weight);

-- ----------------------------------------------------------------------------
-- 5. 税费省州比例行：同附加费同省州至多一行。
-- ----------------------------------------------------------------------------
alter table bl_surcharge_province_rate
add constraint uq_bl_surcharge_province_rate_surcharge_province
unique (tenant_id, surcharge_id, province);
