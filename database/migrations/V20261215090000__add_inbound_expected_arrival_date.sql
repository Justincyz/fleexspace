-- ============================================================================
-- 第二十八支迁移（已落定，2026-12-15 Infra 审核独立复验通过）
-- V20261215090000__add_inbound_expected_arrival_date.sql
-- 来源：A25 前置后端包（backend/README §95，盘点 A25/B11，QA 第 65 轮
-- 未覆盖登记）Backend 提出草案，Infra 审核落定。
-- 入库预计到达日期服务端落库：in_inbound_order 新增 expected_arrival_date
-- （date，可空，无 DB DEFAULT；省略 = 未申报 null，不回填、不伪造）；
-- int_forecast_pool 同步新增 expected_arrival_date（入库预报申报值，
-- 放行转核心入库单同源落库；退件预报恒空）。
-- 无新表，表数不变（28 支覆盖全部 128 实体/集合表）。
-- 落定修正一项（草案 DDL 有别）：类型互斥 CHECK 补退件预报
-- expected_arrival_date is null（预计到达为入库预报专属字段，与第二十五支
-- 落定修正② fba=false 同口径，不变量落 DB 兜底；服务层 pushReturn 本就
-- 传 null）；除此一项外 DDL 与草案一字未动。存量行新列全 null，
-- 约束重建不触存量。
-- 复验摘要：隔离实例空库全链 28 支 success、public 表 129、
-- ddl-auto=validate 启动 UP、种子 + dev-smoke SMOKE ALL PASS、真服务
-- OMS 建单预计到达落库三端同源回读、pg_catalog 两列 date/可空/无默认值
-- 与互斥 CHECK 定义逐项相符、约束探针全符、存量库（27 支）升级恰应用
-- 1 支且存量行新列为空。记录见 database/README-Infra进度.md
-- 2026-12-15 第二十八支条目。
-- ============================================================================

alter table in_inbound_order
    add column expected_arrival_date date;

alter table int_forecast_pool
    add column expected_arrival_date date;

-- 类型互斥 CHECK 扩展：退件预报无预计到达日期（落定修正，见头注）
alter table int_forecast_pool
    drop constraint ck_int_fpool_type_fields;

alter table int_forecast_pool
    add constraint ck_int_fpool_type_fields check (
        (forecast_type = 'INBOUND' and return_type is null and removal_order_no is null
            and fba = false)
        or (forecast_type = 'RETURN' and arrival_type is null and loading_type is null
            and expected_arrival_date is null
            and return_type is not null)
        or forecast_type not in ('INBOUND', 'RETURN')
    );
