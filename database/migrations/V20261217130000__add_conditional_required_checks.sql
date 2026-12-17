-- 第三十三支迁移（B16 后端小项 2026-12-17，Backend 提出草案，决策 D0019
-- B16⑧；Infra 已评审、独立复验通过，已落定 2026-12-17，落定修正：无，
-- DDL 与草案一字未动）：条件必填落库兜底——状态条件 CHECK 7 条，应用层
-- 校验不放松。复验：隔离库空库全链 33 支 success / validate UP / 种子 +
-- dev-smoke SMOKE ALL PASS；pg_catalog 7 约束逐项相符；约束探针 20 路
-- （放行 13 / 按名拦截 7，事务回滚零残留）；合规存量（32 支 + 5 行）
-- 升级恰应用 1 支、validate 冷启通过；违反存量（COMPLETED 无
-- completion_mode）升级明示失败并回滚（约束名见错误原文），不静默改
-- 数据。审核记录见 database/README-Infra进度.md 2026-12-17 第三十三支节。
-- 范围只收应用层已无条件维护、且无回落语义的条件必填：
--   1. out_interception_request：COMPLETED ⇒ completion_mode 非空；
--      REJECTED ⇒ reject_reason 非空白；completion_mode=RETURN_TO_STOCK
--      ⇒ return_to_stock_doc_no 非空白（InterceptionService 确认/拒绝事务内维护）。
--   2. in_exception_parcel：CLOSED ⇒ disposition_code 与
--      converted_claim_doc_no 必居其一非空白（关闭必有去向，异常必有落点）。
--   3. bl_fee_item：calc_variable=DISPOSITION_QTY ⇒ disposition_action
--      非空白（FeeItemService 保存校验，D0010 计费动作绑定）。
--   4. md_product：status=REJECTED ⇒ review_reason 非空白
--      （ProductService 驳回原因必填、OMS 可见，TC-WP02-004）。
--   5. out_outbound_order：channel_type=UPLOAD_LABEL ⇒ label_file_ref
--      非空白（OutboundService 建单/改渠道校验，TC-WP05-011）。
-- 不收（语义相悖或非列级）：物流费「阈值与模式配套」未配阈值时引擎按设计
-- 回落总是取大并 trace 注明，跨列 CHECK 与回落语义相悖（database/schema/
-- freight-tables.md 备案维持）；预警阈值在条件集 JSON 内、非列级条件。
-- 存量口径：不回填、不修正存量；存量若有违反行，加约束即明示失败，
-- 由 Infra 落定时探针核查后另行处置，不静默改数据。
alter table out_interception_request
    add constraint ck_out_interception_completed_mode
        check (status <> 'COMPLETED' or completion_mode is not null);
alter table out_interception_request
    add constraint ck_out_interception_rejected_reason
        check (status <> 'REJECTED'
            or (reject_reason is not null and btrim(reject_reason) <> ''));
alter table out_interception_request
    add constraint ck_out_interception_return_doc_no
        check (completion_mode is null or completion_mode <> 'RETURN_TO_STOCK'
            or (return_to_stock_doc_no is not null and btrim(return_to_stock_doc_no) <> ''));

alter table in_exception_parcel
    add constraint ck_in_exception_parcel_closed_destination
        check (status <> 'CLOSED'
            or (disposition_code is not null and btrim(disposition_code) <> '')
            or (converted_claim_doc_no is not null and btrim(converted_claim_doc_no) <> ''));

alter table bl_fee_item
    add constraint ck_bl_fee_item_disposition_action
        check (calc_variable <> 'DISPOSITION_QTY'
            or (disposition_action is not null and btrim(disposition_action) <> ''));

alter table md_product
    add constraint ck_md_product_rejected_reason
        check (status <> 'REJECTED'
            or (review_reason is not null and btrim(review_reason) <> ''));

alter table out_outbound_order
    add constraint ck_out_outbound_upload_label_file
        check (channel_type <> 'UPLOAD_LABEL'
            or (label_file_ref is not null and btrim(label_file_ref) <> ''));
