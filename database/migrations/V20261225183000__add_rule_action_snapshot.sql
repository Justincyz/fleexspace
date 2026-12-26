-- 第四十五支迁移（深挖三十二轮 2026-12-25，Backend 提出，
-- Infra 已评审、独立复验通过，已落定 2026-12-25）：无新表，int_order_pool 增
-- rule_action_snapshot_json（varchar(1024) 可空、无 DB DEFAULT）。
-- 背景：§151 动作漂移登记——延时规则到期此前按现行规则落仓/渠道/
-- 面单/自动审核，摄入后改规则静默改道存量单。本轮口径裁定动作
-- 摄入定版快照、到期按快照落动作（停用/条件漂移/快照仓出范围
-- 仍拦截），快照落本列。存量池单新列为空、不回填，维持现行规则
-- 口径；新命中单恒落快照。
-- 回滚：drop 本列即可（到期面回现行规则口径）。
alter table int_order_pool
    add column rule_action_snapshot_json varchar(1024);
