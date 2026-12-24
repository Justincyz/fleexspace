-- 第四十一支迁移（深挖十七轮 2026-12-24，backend/README §143）：
-- 移库单状态约束放宽含 CANCELLED。
-- 背景：§142 登记「移库取消/超时」本轮落地——InventoryService.cancelTransfer
-- 在途量全量退回源行、单据入终态 CANCELLED；第一支库存表迁移
-- V20261206133618 的 ck_inv_transfer_status 只允许 IN_TRANSIT/COMPLETED，
-- 真 PG/Flyway 栈落库会被拒（D-112-01 同型教训：新终态必同步约束）。
-- 本支只追加向前修正（AGENTS.md §8.3，已应用迁移不改）：
--   drop 旧 status 值域 CHECK，按三值重建（约束名不变）。
-- 存量口径：不回填、不修正存量；存量行 status 均在旧两值内，
-- 放宽约束对存量恒成立，升级不会因存量行失败。
-- 回滚：drop 本约束按旧两值重建即可（须先处置已落库的
-- CANCELLED 行，否则重建明示失败、不静默改数据）。
alter table inv_transfer_order
    drop constraint ck_inv_transfer_status;
alter table inv_transfer_order
    add constraint ck_inv_transfer_status
        check (status in ('IN_TRANSIT', 'COMPLETED', 'CANCELLED'));
