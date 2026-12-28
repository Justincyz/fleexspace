-- 第五十一支（深挖三十八轮 2026-12-27，Backend 提出草案，backend/README §158；
-- Infra 已评审、独立复验通过，已落定 2026-12-27）：
-- PDA bind-token 撤销面：wms_pda_bind_token 增 revoked_at/revoked_by（均可空）
-- + 形状 CHECK（撤销与消费互斥、revoked_by 须随 revoked_at 同有同无）。
-- 存量口径：存量行两列为空、无回填；撤销即失效由服务层 register 复查。
-- 落定修正一处：形状 CHECK 第二分支补 revoked_by is not null——草案仅钉
-- revoked_at 非空 + consumed_at 为空，revoked_at 非空而 revoked_by 为空
-- 仍可放行，与「同有同无」口径不符（服务层撤销恒双写，收紧不破现行写入）。
-- 回滚：drop constraint ck_wms_pda_bind_token_revoke_shape + drop 两列。
alter table wms_pda_bind_token add column revoked_at timestamp(6) with time zone;
alter table wms_pda_bind_token add column revoked_by varchar(64);
alter table wms_pda_bind_token add constraint ck_wms_pda_bind_token_revoke_shape
    check ((revoked_at is null and revoked_by is null)
        or (revoked_at is not null and revoked_by is not null and consumed_at is null));
