-- ============================================================================
-- Backend 在「Shopify custom app token 接入包（Justin 2026-12-15 定案：
-- 不是 public app，只取客户 Shopify 发货信息）」中按 AGENTS.md §8 提出
-- 草案，Infra 已评审、独立复验通过，已落定（2026-12-15）。
-- 审核结论：两列与 PlatformConnection 实体逐项对齐（auth_method
-- varchar(16) 非空默认 OAUTH、webhook_secret_cipher varchar(2048) 可空），
-- 落定修正：无（DDL 与草案一字未动，仅头注转落定）。复验：隔离库
-- fleex_m2930 空库全链 30 支 success、public 表 131、validate 启动 UP、
-- dev-smoke SMOKE ALL PASS、真服务登记回 authMethod=OAUTH；约束探针
-- 平台连接 4 路全符；存量库（28 支 + 旧连接行）应用 29/30 两支后
-- auth_method 回填 OAUTH、secret 为空。记录见 database/README-Infra进度.md。
-- V20261215110000__add_platform_custom_token.sql
-- 平台连接接入方式（决策 D0017 B2 补注记 / backend/README §96）：
-- int_platform_connection 增两列——auth_method（OAUTH/CUSTOM_TOKEN，
-- 存量默认 OAUTH 回填）与 webhook_secret_cipher（custom app 的 app
-- secret AES-GCM 密文，永不回显，OAuth 路径为空）；解绑无令牌形状
-- CHECK 扩展覆盖 webhook secret。无新表，表数不变（128）。
-- ============================================================================

alter table int_platform_connection
    add column auth_method varchar(16) not null default 'OAUTH';

alter table int_platform_connection
    add column webhook_secret_cipher varchar(2048);

alter table int_platform_connection
    add constraint ck_int_platform_conn_auth_method
        check (auth_method in ('OAUTH', 'CUSTOM_TOKEN'));

alter table int_platform_connection
    drop constraint ck_int_platform_conn_disabled_no_token;

alter table int_platform_connection
    add constraint ck_int_platform_conn_disabled_no_token check
        (status <> 'DISABLED' or (access_token_cipher is null
            and refresh_token_cipher is null and webhook_secret_cipher is null));
