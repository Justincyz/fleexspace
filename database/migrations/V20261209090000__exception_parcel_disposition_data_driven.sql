-- ============================================================================
-- 【已落定】Infra 审核通过（2026-12-09，Infra Owner，分支 feat/infra-migration
-- 16-review）：本支自落定起为已落定迁移，后续修正只走追加新迁移（AGENTS.md
-- §8.3）。本文件由 Backend 在「异常件处置数据驱动化包」中提出（§8：Backend
-- 提草案、Infra 审核落定）；落定仅改本头注，DDL 与草案一字未动。本支未应用
-- 于任何共享/生产环境；本机 dev 库如曾以草案形态应用过，头注变更后校验和
-- 变化，须 reset 该库后重跑全链（QA run-all 自带 reset，不受影响）。
-- 审核结论摘要（全文见 database/README-Infra进度.md 2026-12-09 条目）：
-- 版本号 V20261209090000 全目录唯一、衔接第十五支 V20261208214500 之后；
-- 三处存量扩展与 DispositionState / ExceptionParcel / FeeDocument 实体逐项
-- 一致（scope 枚举与列宽、disposition_code 32 可空、source_type 值集与枚举
-- 逐字相符）；存量四值映射覆盖旧 CHECK 全集、null 保持，懒种子代码与映射
-- 逐项一致。Infra 独立复验：一次性 PG 16.4 实例空库全链 16 支 Flyway 全数
-- success、public 表 107（本支无新表）、ddl-auto=validate 全应用启动、
-- devseed + dev-smoke ALL PASS；另以存量库（15 支 + 旧口径存量行）实测第
-- 16 支应用后映射逐项回读正确、新值写入与负向拦截符合预期。回滚口径见
-- 下方正文头注。
-- ----------------------------------------------------------------------------
-- V20261209090000__exception_parcel_disposition_data_driven.sql
-- 异常件处置数据驱动化（D0010 同一模型：处置状态为动态可扩展配置集——
-- P0007 落地时退货面已数据化，异常件面处置仍为写死枚举，本支收口）：
-- 3 处存量扩展，无新表：
-- ① in_disposition_state 扩适用面：新增 scope varchar(16)（RETURN_LINE 退货面 /
-- EXCEPTION_PARCEL 异常件面），存量行全为退货面状态、回填 RETURN_LINE 后
-- 置 NOT NULL 并落 CHECK；action_type 值域扩 RESTORE（异常件面专属落点
-- 动作：移除异常恢复，包裹未入账、无库存/出仓流水）。
-- ② in_exception_parcel 处置列数据化（口径同第十四支对 in_return_line 的处置）：
-- disposition（枚举 + CHECK）改 disposition_code varchar(32) 可空、去 CHECK
-- （取值由处置状态配置集 EXCEPTION_PARCEL 面治理）；新增
-- disposition_destination varchar(128)（处置去向留痕）。存量值映射（旧枚举
-- 四值 → 异常件面内置态代码，与 DispositionStateService 懒种子逐项一致）：
-- 'TO_DEFECTIVE' → 'EXC_TO_DEFECTIVE'、'DESTRUCTION' → 'EXC_DISPOSE'、
-- 'RETURNED' → 'EXC_RETURNED'、'RESTORED' → 'EXC_RESTORED'；null 保持 null
-- （未关闭或转认领关闭）。
-- ③ in_fee_document.source_type 扩 EXCEPTION_PARCEL（异常件处置费用单来源
-- 类型）：处置状态带计费标识且异常件有客户时，关闭同事务生成处置费用单；
-- 列宽已于第十四支扩至 varchar(32)，本支仅换 CHECK 值集。
-- 约定（与既有迁移一致）：
-- * 跨表引用一律 id 列、无数据库外键；枚举以 varchar + CHECK 落库；
-- 配置集治理的代码列（disposition_code）不落 CHECK（第十四支先例）。
-- * 懒种子由应用层写入（DispositionStateService 按面判定），本迁移不预置数据。
-- 提议方建议（请 Infra 审核裁定）：
-- * scope 列回填后置 NOT NULL（存量行面归属唯一确定，无歧义）；如 Infra 倾向
-- 全仓「新增列不落 DB DEFAULT」先例，本支以 update 回填实现、未用 DEFAULT。
-- 回滚：③ CHECK 改回原值集前须确认无 source_type = 'EXCEPTION_PARCEL' 的
-- 费用单存量行；② 处置列回滚须先把 disposition_code 值映射回旧枚举集
-- （EXC_TO_DEFECTIVE → TO_DEFECTIVE、EXC_DISPOSE → DESTRUCTION、EXC_RETURNED →
-- RETURNED、EXC_RESTORED → RESTORED）并改名回 disposition 与恢复 CHECK，
-- **不可逆点**：迁移后由运营自定义处置状态写入的代码（如自定义 code）无旧
-- 枚举对应值，回滚前须逐行人工裁定其归属，否则不得回滚；
-- disposition_destination 留痕列随回滚一并 drop（已记录去向留痕将丢失，
-- 回滚前应先导出留档）；① scope 列与 RESTORE 值域随回滚 drop/改回，
-- drop scope 前须确认无 EXCEPTION_PARCEL 面状态行与 RESTORE 动作行
-- （有则先行处置，同上人工裁定）。
-- ============================================================================

-- ----------------------------------------------------------------------------
-- 存量扩展 1：in_disposition_state 扩适用面 scope + action_type 扩 RESTORE。
-- ----------------------------------------------------------------------------
alter table in_disposition_state
add column scope varchar(16);
update in_disposition_state set scope = 'RETURN_LINE';
alter table in_disposition_state
alter column scope set not null;
alter table in_disposition_state
add constraint ck_in_disposition_state_scope check (scope in (
'RETURN_LINE', 'EXCEPTION_PARCEL'));
alter table in_disposition_state
drop constraint ck_in_disposition_state_action;
alter table in_disposition_state
add constraint ck_in_disposition_state_action check (action_type in (
'PUTAWAY_POSITIVE', 'PUTAWAY_DEFECTIVE', 'RETURN_TO_MERCHANT', 'DISPOSE',
'RESTORE'));

-- ----------------------------------------------------------------------------
-- 存量扩展 2：in_exception_parcel 处置列数据化（去 CHECK、改名、扩宽、映射、
-- 新增去向留痕列）。
-- ----------------------------------------------------------------------------
alter table in_exception_parcel
drop constraint ck_in_exception_parcel_disposition;
update in_exception_parcel set disposition = 'EXC_TO_DEFECTIVE'
where disposition = 'TO_DEFECTIVE';
update in_exception_parcel set disposition = 'EXC_DISPOSE'
where disposition = 'DESTRUCTION';
update in_exception_parcel set disposition = 'EXC_RETURNED'
where disposition = 'RETURNED';
update in_exception_parcel set disposition = 'EXC_RESTORED'
where disposition = 'RESTORED';
alter table in_exception_parcel
rename column disposition to disposition_code;
alter table in_exception_parcel
alter column disposition_code type varchar(32);
alter table in_exception_parcel
add column disposition_destination varchar(128);

-- ----------------------------------------------------------------------------
-- 存量扩展 3：in_fee_document.source_type 扩 EXCEPTION_PARCEL（列宽已于
-- 第十四支扩至 varchar(32)，本支仅换 CHECK 值集）。
-- ----------------------------------------------------------------------------
alter table in_fee_document
drop constraint ck_in_fee_document_source_type;
alter table in_fee_document
add constraint ck_in_fee_document_source_type check (source_type in (
'INBOUND', 'RETURN', 'OUTBOUND', 'RENT', 'DEFECTIVE_DISPOSAL',
'EXCEPTION_PARCEL'));
