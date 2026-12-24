-- 第四十支迁移（D-112-01 修复 2026-12-23，Infra Owner 提出，
-- QA 第 112 轮报告 qa/reports/QA核验报告-第112轮-深挖十六轮黑盒.md）：
-- 截单状态约束放宽含 CANCELLED。
-- 背景：深挖十六轮（backend/README §142）新增
-- InterceptionRequest.Status.CANCELLED——异常处置 RELEASE_AND_CANCEL
-- 同事务收口 REQUESTED 截单单为 CANCELLED（OutboundExceptionService），
-- 但未追加迁移更新第一支截单表迁移
-- V20261206181505__add_interception_tables.sql 的
-- ck_out_interception_request_status（仍只允许
-- REQUESTED/COMPLETED/REJECTED），真 PG/Flyway 栈落库被拒
-- （后端单测走 H2 ddl-auto 未暴露，QA112 R112-05 隔离 D-112-01）。
-- 本支只追加向前修正（AGENTS.md §8.3，已应用迁移不改）：
--   drop 旧 status 值域 CHECK，按四值重建（约束名不变）。
-- rejected_reason 条件约束复核（第三十三支
-- ck_out_interception_rejected_reason：status='REJECTED' ⇒
-- reject_reason 非空白）：CANCELLED 路径服务层以 reject_reason
-- 留痕收口原因（非空白），该约束只对 REJECTED 设必填、不限制
-- 其他状态携带 reject_reason，故 CANCELLED 行天然合规、无需改动；
-- 同理 ck_out_interception_completed_mode（COMPLETED ⇒
-- completion_mode 非空）与 ck_out_interception_return_doc_no
-- （RETURN_TO_STOCK ⇒ return_to_stock_doc_no 非空白）在
-- CANCELLED 行（completion_mode/return_to_stock_doc_no 均为空）
-- 下均成立，三条条件约束本支不动。
-- 存量口径：不回填、不修正存量；存量行 status 均在旧三值内，
-- 放宽约束对存量恒成立，升级不会因存量行失败。
-- 回滚：drop 本约束按旧三值重建即可（须先处置已落库的
-- CANCELLED 行，否则重建明示失败、不静默改数据）。
alter table out_interception_request
    drop constraint ck_out_interception_request_status;
alter table out_interception_request
    add constraint ck_out_interception_request_status
        check (status in ('REQUESTED', 'COMPLETED', 'REJECTED', 'CANCELLED'));
