-- 第四十四支迁移（深挖三十一轮 2026-12-25，Backend 提出草案，
-- Infra 已评审、独立复验通过，已落定 2026-12-25：空链 44 支/存量升级/
-- 约束探针/重复存量负向腿全符，DDL 与草案一字未动，记录见
-- database/README-Infra进度.md）：无新表、无列变更，
-- int_platform_connection 店铺唯一约束去 customer_id——
-- uq_int_platform_conn_shop 由 (tenant_id, customer_id, platform_code,
-- shop_code) 收紧为 (tenant_id, platform_code, shop_code)。
-- 背景：webhook/OAuth 按（平台,店铺）全局路由（§149 实锤），两客户
-- 同店登记会串店/定位多行崩溃；应用层创建期全局查重已在 §149 落地，
-- 本支补 DB 兜底防并发双登记。
-- 存量口径：不删不改存量；若存量已有跨客户同店重复行，本支明示
-- 失败并回滚（下方预检报重复组数），须运营先处置重复连接再升级，
-- 不静默合并（令牌/映射归属不可自动裁决）。
-- 回滚：drop 新约束、按旧四列重建同名约束即可。
do $$
declare
    dup_groups integer;
begin
    select count(*) into dup_groups from (
        select 1 from int_platform_connection
        group by tenant_id, platform_code, shop_code
        having count(*) > 1
    ) d;
    if dup_groups > 0 then
        raise exception 'int_platform_connection 跨客户同店重复 % 组，须先处置重复连接再升级（uq_int_platform_conn_shop 收紧）', dup_groups;
    end if;
end $$;
alter table int_platform_connection
    drop constraint uq_int_platform_conn_shop;
alter table int_platform_connection
    add constraint uq_int_platform_conn_shop
        unique (tenant_id, platform_code, shop_code);
