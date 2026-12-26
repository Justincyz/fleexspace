-- 第四十六支迁移（深挖三十二轮 2026-12-25，Backend 提出，
-- Infra 已评审、独立复验通过，已落定 2026-12-25）：int_message 增 SENDING 状态与认领字段三列
-- claimed_by varchar(64)/claimed_at/lease_until（均可空）。
-- 背景：§148 登记——lease-CAS 认领此前以 PENDING+未来 next_retry_at
-- +outcome='LEASE_CLAIMED' 标记兼表认领中，运营视图与退避等待
-- 不可区分、无认领人/租约字段。本轮认领置 SENDING+认领字段，
-- 围栏回写清认领字段，SENDING 租约过期可接管。
-- 存量口径：status CHECK 与 shape CHECK 同名重建扩 SENDING
-- （出站、sent_at 空、lease_until 非空）；存量 outcome='LEASE_CLAIMED'
-- 的 PENDING 行回填 SENDING（lease_until=next_retry_at、
-- claimed_by=updated_by、claimed_at=updated_at、outcome 清空）；
-- 其余存量行零改动。
-- 落定修正（Infra）：两 CHECK 的 drop 前移至回填 UPDATE 之前——
-- 草案顺序下存量 LEASE_CLAIMED 行回填 SENDING 撞旧 status CHECK
-- 整支失败（存量回填腿实测复现），修正后回填在新 CHECK 重建前完成。
-- 回滚：SENDING 行先回 PENDING 再 drop 三列并还原两 CHECK。
alter table int_message
    add column claimed_by varchar(64),
    add column claimed_at timestamp(6) with time zone,
    add column lease_until timestamp(6) with time zone;

alter table int_message drop constraint ck_int_message_status;
alter table int_message drop constraint ck_int_message_shape;

update int_message
set status = 'SENDING',
    lease_until = next_retry_at,
    claimed_by = updated_by,
    claimed_at = updated_at,
    outcome = null
where direction = 'OUTBOUND' and status = 'PENDING'
  and outcome = 'LEASE_CLAIMED' and next_retry_at is not null;

alter table int_message add constraint ck_int_message_status
    check (status in ('RECEIVED', 'PROCESSED', 'PENDING', 'SENDING', 'SENT',
                      'WAITING_ENDPOINT', 'DEAD_LETTER', 'ABANDONED'));

alter table int_message add constraint ck_int_message_shape check (
    (direction = 'INBOUND' and status in ('RECEIVED', 'PROCESSED') and sent_at is null)
    or (direction = 'OUTBOUND' and status = 'SENT' and sent_at is not null)
    or (direction = 'OUTBOUND' and status = 'SENDING'
        and sent_at is null and lease_until is not null)
    or (direction = 'OUTBOUND'
        and status in ('PENDING', 'WAITING_ENDPOINT', 'DEAD_LETTER', 'ABANDONED')
        and sent_at is null)
    or direction not in ('INBOUND', 'OUTBOUND')
    or status not in ('RECEIVED', 'PROCESSED', 'PENDING', 'SENDING', 'SENT',
                      'WAITING_ENDPOINT', 'DEAD_LETTER', 'ABANDONED')
);
