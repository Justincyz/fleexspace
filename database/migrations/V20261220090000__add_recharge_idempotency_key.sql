-- V20261220090000__add_recharge_idempotency_key.sql
-- 深挖三轮·后端（2026-12-20，Backend 提出草案，backend/README §122；
-- Infra 已评审、独立复验通过，已落定 2026-12-20，落定修正：无，DDL 与
-- 草案一字未动，仅头注转落定；审核记录见 database/README-Infra进度.md）：
-- 充值重复提交幂等键。bl_recharge_order 增 idempotency_key（varchar(128)
-- 可空、无 DB DEFAULT；OMS 经 Idempotency-Key 头携带，未携带为空维持原
-- 口径）+ 部分唯一索引（tenant_id, customer_id, idempotency_key）
-- WHERE idempotency_key IS NOT NULL——同租户同客户同键至多一单的 DB 兜底，
-- 服务层同键同载荷回原单、同键异载荷 409（RechargeService）。
-- 存量口径：存量行新列为空、不回填（历史提交无幂等键事实，不伪造）。
-- 无新表，表数不变（36 支覆盖全部 131 实体/集合表）。空库全链 36 支
-- success + validate + dev-smoke、存量升级恰应用 1 支、探针 10 路全符。
-- 回滚：drop index uq_bl_recharge_order_idempotency_key 后 drop column。

alter table bl_recharge_order
    add column idempotency_key varchar(128);

create unique index uq_bl_recharge_order_idempotency_key
    on bl_recharge_order (tenant_id, customer_id, idempotency_key)
    where idempotency_key is not null;
