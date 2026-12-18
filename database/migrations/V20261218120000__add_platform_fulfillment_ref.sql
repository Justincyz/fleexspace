-- 第三十四支迁移（剩余登记项清扫 2026-12-18，Backend 提出草案，
-- backend/README §115；Infra 已评审、独立复验通过，已落定 2026-12-18）：
-- int_order_pool 增 platform_fulfillment_ref 列（平台履约引用，
-- varchar(256) 可空、无 DB DEFAULT）。拉单/webhook 摄入时持久化
-- PlatformOrderRecord 的 platformFulfillmentRef，自动发货确认回传原样
-- 携带（Shopify FulfillmentOrder gid 等）；存量行与 ERP 单为空、
-- 不回填、不伪造。无新表，表数不变（130 实体/集合表）。
-- 审核结论：与 OrderPoolEntry.platformFulfillmentRef（length=256、可空）
-- 逐项一致；落定修正：无（DDL 与草案一字未动，仅头注转落定）。
-- 复验：隔离库 fleex_m34 空库全链 34 支 success、validate UP、种子 +
-- dev-smoke SMOKE ALL PASS；存量库 fleex_m34_stock（33 支 + 存量池单
-- 1 行）升级恰应用 1 支、存量行引用为空、validate 冷启通过；探针
-- 写入 gid 引用放行、257 字符超长明示拒绝。记录见
-- database/README-Infra进度.md 2026-12-18 第三十四支节。
alter table int_order_pool
    add column platform_fulfillment_ref varchar(256);
