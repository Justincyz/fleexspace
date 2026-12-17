-- 第三十二支迁移（操作审计日志查询面 2026-12-17，Backend 提出草案，backend/README §112；
-- Infra 已评审、独立复验通过，已落定 2026-12-17，落定修正：无，DDL 与草案一字未动）：
-- platform_audit_log 增 category 查询分类（BATCH/CONFIGURATION/CONNECTION/
-- OPERATION），存量按动作口径回填（回填 CASE 与 AuditService.classify 同序同口径：
-- 批量优先、其次连接管理、再次配置变更、其余一般操作）；补分类/操作者/动作查询索引。
-- detail 敏感字段脱敏在应用层写入与回读双重执行，本支不改写存量 detail。
-- 复验：隔离库 fleex_m32 空库全链 32 支 success、validate UP、dev-smoke SMOKE ALL PASS，
-- 约束探针 3 路全符（四值放行/省略回默认 OPERATION/非法值按名拦截，事务回滚零残留）；
-- 存量库 fleex_m32_stock 先应用 31 支植入旧口径审计行 9 行，再全链恰应用 1 支，
-- 回填 BATCH×2/CONNECTION×2/CONFIGURATION×3/OPERATION×2 逐项正确、validate 冷启通过。
-- 审核记录见 database/README-Infra进度.md 2026-12-17 节。
alter table platform_audit_log
    add column category varchar(24) not null default 'OPERATION';

update platform_audit_log
set category = case
    when upper(action) like 'BATCH\_%' escape '\'
        or upper(action) like '%\_BATCH\_%' escape '\'
        or upper(coalesce(target_type, '')) like '%BATCH%' then 'BATCH'
    when upper(action) like '%CONNECTION%'
        or upper(action) like 'PLATFORM\_%' escape '\'
        or upper(coalesce(target_type, '')) like '%CONNECTION%' then 'CONNECTION'
    when upper(action) like '%CONFIG%'
        or upper(action) like '%SETTING%'
        or upper(action) like '%ROUTING%'
        or upper(action) like '%ZONE%'
        or upper(action) like '%EXCHANGE\_RATE%' escape '\'
        or upper(action) like '%BRAND%'
        or upper(action) like '%DASHBOARD%'
        or upper(action) like '%WARNING\_RULE%' escape '\'
        or upper(action) like '%SYNC\_SETTINGS%' escape '\'
        or upper(coalesce(target_type, '')) like '%CONFIG%'
        or upper(coalesce(target_type, '')) like '%SETTING%'
        or upper(coalesce(target_type, '')) like '%ROUTING%' then 'CONFIGURATION'
    else 'OPERATION'
end;

alter table platform_audit_log
    add constraint ck_platform_audit_log_category
        check (category in ('BATCH', 'CONFIGURATION', 'CONNECTION', 'OPERATION'));

create index idx_platform_audit_log_tenant_category_id
    on platform_audit_log (tenant_id, category, id desc);
create index idx_platform_audit_log_tenant_actor_id
    on platform_audit_log (tenant_id, actor_type, actor_account, id desc);
create index idx_platform_audit_log_tenant_action_id
    on platform_audit_log (tenant_id, action, id desc);
