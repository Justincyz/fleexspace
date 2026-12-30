-- 深挖五十八轮·后端（2026-12-29，Backend 提出草案，backend/README §178）：
-- 预警推送 SENDING claim（§176 登记接续）——platform_warning_message 增
-- push_claimed_at（认领时刻，SENDING 租约锚点）；push_status 值域扩 SENDING
-- （原列 varchar(12) 无值域 CHECK，SENDING 长度合规，无需改列）。
-- 多实例并发冲刷以条件更新认领防同一聚合双发；认领过期（发送实例崩溃）
-- 由冲刷回收重发。存量行新列为空、无回填，存量 PENDING/SENT/FAILED 不变。
-- Infra 已评审、独立复验通过，已落定（2026-12-29）：空链 52 支全 success、
-- public BASE TABLE 141（表数不变）；存量 51 支升级恰 1 支、存量行新列为空
-- 零回填；探针 20/20（条件认领恰一赢家、陈旧 SENDING 可回收、重复应用被拒、
-- drop 列回滚后可再应用）。DDL 与草案一字未动，仅头注转落定。
alter table platform_warning_message
    add column push_claimed_at timestamp(6) with time zone;
