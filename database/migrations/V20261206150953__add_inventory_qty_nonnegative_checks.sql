-- ============================================================================
-- V20261206150953__add_inventory_qty_nonnegative_checks.sql
-- WP-03 库存表数量列非负 CHECK 补课：为以下三列补 >= 0 约束——
--   inv_inventory_lock.qty / inv_transfer_order.qty /
--   inv_stocktake_line.book_qty。
-- 提出 / 审核：Infra Owner（2026-12-06）。
-- 依据：README-Infra进度.md WP-03 评审追加第 3 条欠账——三列在
--   V20261206133618 中无非负 CHECK、仅应用层保证。本轮评估三列口径
--   明确、无合法负值路径，故落 DB 兜底：
--   * inv_inventory_lock.qty：锁定量，建锁时为正数；释放/扣减走 status
--     三态（ACTIVE/RELEASED/DEDUCTED）流转、不改写 qty（规格 §6.2、F1）；
--   * inv_transfer_order.qty：移库量，创建时取自源账本行可用量（> 0）；
--   * inv_stocktake_line.book_qty：盘点开始时冻结的账面数快照，源头
--     inv_inventory.qty_total 已有非负 CHECK（ck_inv_inventory_qty）
--     兜底，快照不可能为负。
-- 明确不纳入本迁移：
--   * inv_stocktake_line.diff_qty（= 实盘 - 账面）：盘亏时合法为负
--     （D0002 口径），不得加非负约束；
--   * inv_stocktake_line.counted_qty：可空、盘点进行中语义（未盘时为
--     NULL）属 Backend 盘点流程口径，本轮不抢跑，维持应用层保证。
-- 类别：与 WP-04 迁移的数量非负 CHECK 同类——Hibernate DDL 不生成、
--   validate 模式不校验约束细节，属已知差异备案范畴，不影响后续
--   validate 对齐。
-- 前置：V20261206133618 已应用。
-- 回滚：逐条执行——
--   alter table inv_inventory_lock
--       drop constraint ck_inv_lock_qty_nonneg;
--   alter table inv_transfer_order
--       drop constraint ck_inv_transfer_qty_nonneg;
--   alter table inv_stocktake_line
--       drop constraint ck_inv_stocktake_line_book_qty_nonneg;
-- ============================================================================

alter table inv_inventory_lock
    add constraint ck_inv_lock_qty_nonneg check (qty >= 0);

alter table inv_transfer_order
    add constraint ck_inv_transfer_qty_nonneg check (qty >= 0);

alter table inv_stocktake_line
    add constraint ck_inv_stocktake_line_book_qty_nonneg check (book_qty >= 0);
