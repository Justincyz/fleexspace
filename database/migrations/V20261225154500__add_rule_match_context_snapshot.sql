-- 第四十三支迁移（深挖三十一轮 2026-12-25，Backend 提出草案，
-- Infra 已评审、独立复验通过，已落定 2026-12-25：空链 44 支/存量升级/
-- 约束探针全符，DDL 与草案一字未动，记录见 database/README-Infra进度.md）：无新表，int_order_pool 增
-- rule_match_context_json（varchar(8192) 可空、无 DB DEFAULT）。
-- 背景：延时平台订单规则到期应用此前只复检状态/enabled/规则仓范围
-- （§150），摄入后规则条件被改仍按新条件分仓——摄入事实
-- MatchContext 快照落列，到期以快照复检现行条件，漂移清痕+异常落点。
-- 存量口径：存量池单新列为空、不回填，维持 §150 口径（无快照不复检
-- 条件）；新摄入单恒落快照（超 8192 字符落空，同存量口径登记）。
-- 回滚：drop 本列即可，池单其余字段不受影响。
alter table int_order_pool
    add column rule_match_context_json varchar(8192);
