-- 第四十七支迁移（深挖三十二轮 2026-12-25，Backend 提出，
-- Infra 已评审、独立复验通过，已落定 2026-12-25）：bl_recharge_voucher_attachment 增 REMOVED 状态与
-- removed_at/removed_by 两列（可空）。
-- 背景：§148 登记——凭证无 REMOVED 态/无删除面，容量分项只增
-- 不减。本轮保留期清理（终态充值单+超保留期，默认关/dry-run 开）
-- 标 REMOVED+删文件体、行留痕，容量随之释放。
-- 存量口径：status CHECK 扩 REMOVED；shape CHECK 同名重建——
-- READY/QUARANTINED 形状不变，REMOVED 须 removed_at 非空
-- （storage_key 保留举证、scan_status 不限）；存量行零改动。
-- 回滚：REMOVED 行先处置再 drop 两列并还原两 CHECK。
alter table bl_recharge_voucher_attachment
    add column removed_at timestamp(6) with time zone,
    add column removed_by varchar(64);

alter table bl_recharge_voucher_attachment
    drop constraint ck_bl_recharge_voucher_status;
alter table bl_recharge_voucher_attachment
    add constraint ck_bl_recharge_voucher_status
    check (status in ('READY', 'QUARANTINED', 'REMOVED'));

alter table bl_recharge_voucher_attachment
    drop constraint ck_bl_recharge_voucher_status_shape;
alter table bl_recharge_voucher_attachment
    add constraint ck_bl_recharge_voucher_status_shape check (
        (status = 'READY' and storage_key is not null and scan_status <> 'INFECTED')
        or (status = 'QUARANTINED' and storage_key is not null and scan_status = 'INFECTED')
        or (status = 'REMOVED' and removed_at is not null)
    );
