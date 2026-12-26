-- 第四十二支迁移（深挖二十九轮 2026-12-25）：
-- OMS 二次验证挑战加错码计数列 attempt_count。
-- 背景：此前错码无计数、无锁定，6 位验证码在 10 分钟有效期内可在线爆破；
-- 本轮错码独立事务递增 attempt_count，达 5 次置 status=EXPIRED。
-- 存量口径：not null default 0，存量行一律 0（未错过码），升级不因存量行失败；
-- 非负 CHECK 防计数被写坏。
-- 回滚：drop 本列（含其 CHECK）即可，存量 status 不受影响。
alter table oms_verification_challenge
    add column attempt_count integer not null default 0;
alter table oms_verification_challenge
    add constraint ck_oms_verification_challenge_attempt_count
        check (attempt_count >= 0);
