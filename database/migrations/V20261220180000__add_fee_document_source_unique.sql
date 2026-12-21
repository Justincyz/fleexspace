-- V20261220180000__add_fee_document_source_unique.sql
-- 深挖四轮·后端（2026-12-20，Backend 提出草案，backend/README §123；
-- Infra 已评审、独立复验通过，已落定 2026-12-20，落定修正：无）：费用单生成幂等键 DB 兜底。生成全系先查后插
-- （入库/补收/退件/次品弃置/异常件/出库/仓租日结），并发下可双单
-- 双扣（仓租调度与手动触发并发尤甚）。同租户同来源类型/来源单/
-- 来源引用至多一单，与服务层去重键逐字一致；source_ref 为空行不
-- 入索引（无引用事实不伪造唯一性）。存量若已有重复来源单，建索引
-- 将失败明示——落定前须先排查重复（运营处置，不静默删单）。
-- 无新表，表数不变（37 支覆盖全部 131 实体/集合表）。
-- 回滚：drop index uq_in_fee_document_source_key。

create unique index uq_in_fee_document_source_key
    on in_fee_document (tenant_id, source_type, source_id, source_ref)
    where source_ref is not null;
