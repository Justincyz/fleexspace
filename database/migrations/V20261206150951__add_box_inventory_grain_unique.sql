-- ============================================================================
-- V20261206150951__add_box_inventory_grain_unique.sql
-- in_box_inventory 粒度唯一约束（DB 层兜底）：同一租户内
--   客户 × 仓 × 产品 × 库位 × 批次 × 箱条码 至多一行。
-- 提出 / 审核：Infra Owner（2026-12-06）。
-- 目的：销 WP-04 评审异议② 的 DB 层部分。Backend 已确认粒度语义（同粒度
--   应至多一行，与 inv_inventory 账本粒度同理），并已在应用层实现同粒度
--   并入——putawayBox 命中既有行则箱数累加、行 id 不变，同粒度每箱件数
--   不一致则拒绝（见 backend/README-后端进度.md §8.6；QA 第 7 轮已按应用
--   层口径销项）。但应用层「先查后写」在并发双写下仍有竞态窗口，本迁移
--   以 DB 唯一约束兜底，使同粒度第二行在 DB 层不可能落库。
-- 前置：V20261206142422（in_box_inventory 建表）已应用。
-- 注意：若存量数据已有同粒度重复行，本迁移会因建约束失败而中止——须先
--   按应用层并入口径合并重复行（箱数累加；每箱件数冲突的行人工裁定）
--   后再应用。当前各环境尚无箱库存存量数据，无此风险（2026-12-06）。
-- 回滚：alter table in_box_inventory
--         drop constraint uq_in_box_inventory_grain;
--   回滚后回到应用层防重口径，不丢数据。
-- ============================================================================

alter table in_box_inventory
    add constraint uq_in_box_inventory_grain
    unique (tenant_id, customer_id, warehouse_id, product_id, location_id,
            batch_no, box_barcode);
