-- ============================================================================
-- 【已落定】（2026-12-13）：本文件由 Backend 在「登记小项清理包（二）」中
-- 按 AGENTS.md §8 提出草案，经 Infra Owner 审核与独立复验后落定。
-- 审核结论：版本号全目录唯一、衔接第二十三支 V20261213180000 之后；
-- generate_date（date、可空、无 DB DEFAULT）与 Bill.generateDate
-- （LocalDate、@Column 未声明 nullable=false）逐项对齐；未来日拦截维持
-- 服务层口径，不新增 CHECK。落定修正：无，DDL 与草案一字未动，仅本头注
-- 转落定。独立复验：一次性 PG 16.4 空库全链 24 支 success、public 表 122
-- （121 实体/集合表 + 历史表）、ddl-auto=validate + devseed + dev-smoke
-- SMOKE ALL PASS；存量库（23 支 + 旧口径账单 3 行）升级恰应用本支，
-- generate_date 回填 3/3、nulls=0、与 cast(created_at as date) 不一致 0
-- （复验库 TimeZone=Etc/UTC）；探针 6 路全符且事务回滚零残留。回滚口径：
-- drop generate_date 列（存量账单本体不动）。任一环境如曾以草案形态应用
-- 本支，头注变化将改变校验和，须 reset 后重跑全链；本机共享 dev 经只读
-- 实查为 23 支且无 generate_date 列，未以草案形态应用，无校验和冲突。
-- V20261213210000__add_bill_generate_date.sql
-- 账单生成日期持久化（规格 §9.1 日期选择面；frontend/README §53 登记缺口；
-- 契约 OMP v1.0.29）：bl_bill 新增 generate_date 列（运营生成账单时选定的
-- 生成日期，允许选今日、未来日服务端拒绝；请求省略 = 服务端当日）。
-- 存量行回填 created_at 的日期（生成时点业务日期的最接近存量口径）。
-- 列保持可空：存量兼容 + 实体未声明 NOT NULL；新生成账单恒由服务层落值。
-- 无新表、无约束变更（未来日拦截在服务层，与页面同口径）。
-- ============================================================================

alter table bl_bill add column generate_date date;

update bl_bill
   set generate_date = cast(created_at as date)
 where generate_date is null;
