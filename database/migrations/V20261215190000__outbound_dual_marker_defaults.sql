-- 第三十一支迁移（A 类收口包 2026-12-15，Backend 提出草案，盘点 A9 / QA56 观察项；
-- Infra 已评审、独立复验通过，已落定 2026-12-15，落定修正：无，DDL 与草案一字未动）：
-- 迁移 23 双标记三列补 DB 默认值，直写 SQL 不再须自带三列。
-- 默认值与迁移 23 存量回填同口径：OMS_MANUAL / SELF_OPERATED_WAREHOUSE / PLATFORM_SETTLED。
-- 无新表、无列变更。复验：隔离库空库全链 31 支 success、validate UP、dev-smoke
-- SMOKE ALL PASS，直写探针省略三列回 OMS_MANUAL/SELF_OPERATED_WAREHOUSE/PLATFORM_SETTLED；
-- 存量 30 支升级恰应用 1 支至 v20261215190000。审核记录见 database/README-Infra进度.md。
alter table out_outbound_order alter column source_type set default 'OMS_MANUAL';
alter table out_outbound_order alter column execution_type set default 'SELF_OPERATED_WAREHOUSE';
alter table out_outbound_order alter column settlement_mode set default 'PLATFORM_SETTLED';
