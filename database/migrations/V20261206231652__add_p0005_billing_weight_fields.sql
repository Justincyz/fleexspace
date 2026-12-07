-- ============================================================================
-- 状态：Infra 已评审、空库验证通过，已落定（2026-12-06，QA 第 17 轮 P0005 通过，总控确认落定）
-- （2026-12-06，同 WP-04 ~ WP-09 落定前纪律：
-- 落定前不应用于任何共享环境；本迁移不径行落定。）
-- ----------------------------------------------------------------------------
-- V20261206231652__add_p0005_billing_weight_fields.sql
-- P0005 计费重三缺与分区匹配扩展（规格 §7.4 / §7.6，用户 2026-12-06
-- 批准并入规格）：存量五表加列，无新表、表数不变（66）：
--   bl_freight / bl_freight_template 各加 6 列（体积重触发模式四选一
--     + 三个触发阈值 + 进位步长 + 物流费/模板级最低计费重）；
--   bl_freight_surcharge 加 1 列（附加费携带最低计费重）；
--   bl_zone_row / bl_freight_zone_row 各加 2 列（行匹配方式三选一
--     + 清单值集）。
-- 提出：Backend（分支 feat/backend-p0005-billing-weights @ 63697ae，
-- 已合入 main @ 9086870，迁移草案与设计说明见
-- backend/README-后端进度.md §15）；审核：Infra Owner（2026-12-06）。
-- 结构来源：fleex-billing freight 包实体 Freight / FreightTemplate /
-- FreightSurcharge / ZoneRow / FreightZoneRow 的 P0005 新字段定义
-- （现行 Hibernate DDL 的 Flyway 转写），逐列比对一致；字段口径见
-- database/schema/freight-tables.md 文末「P0005 扩展」节。
-- 约定（与 WP-03 ~ WP-09 迁移一致）：
--   * 枚举以 varchar + CHECK 落库（与 Hibernate 6 DDL 口径一致）；
--     本支两个新枚举列均落列举式 CHECK（判断理由见评审发现 2）。
--   * 存量表加 NOT NULL 列必须带 DB DEFAULT 回填存量行（WP-07 /
--     WP-09 先例）：'ALWAYS' / 'RANGE' 与实体 Java 默认值同值，
--     存量行靠 DEFAULT 即旧语义（无条件取大 + 区间匹配），无数据
--     回填（见评审发现 1）。
--   * 可空数值列不带 DEFAULT（实体 Java 默认 null，同 Hibernate
--     DDL）。
-- Infra 评审追加：无。本支不新增索引与唯一约束——新列均为行内计费
-- 参数，不构成查询键；既有二级索引不受加列影响。
-- Infra 评审发现（详见 README-Infra进度.md 本轮条目）：
--   1.（备案）NOT NULL 加列的 DB DEFAULT 与「Java 字段默认值不落
--     DB DEFAULT」约定形成已知差异（仅限存量表加列场景，同 WP-07
--     cost_status / WP-09 adjusted 先例）；两默认值与实体 Java
--     默认值逐值相同，Flyway 双向 diff 时勿误判为实体漂移。
--   2.（本轮判断）新枚举列落列举式 CHECK：先例——同表 method /
--     unit_system 已在 WP-08 落列举式 CHECK，本支与之同形；教训
--     ——WP-05 / WP-09 两轮已证「实体枚举扩值 ≠ 存量 CHECK 无需
--     扩值」，本仓枚举以 CHECK 列举为常态。后续枚举扩值（触发
--     模式或匹配方式新增取值）须随新迁移 ALTER 换约束（同
--     source_type / status 扩值先例）。
--   3.（不阻塞）「阈值与模式配套」的条件必填语义未落 DB 约束：
--     非 ALWAYS 模式未配对应阈值时，引擎按设计回落总是取大并在
--     calc_trace 注明（Backend §15 取舍，前端表单必填约束兜底）；
--     跨列 CHECK 与该回落语义相悖，故不落，由应用层维护（全仓
--     既定约定）。
--   4.（不阻塞）新数值列不加非负 CHECK（金额/度量列既定口径，
--     同 freight-tables.md 通用约定）；步长 / 最低计费重 / 阈值的
--     取值合理性由应用层校验。
-- 回滚：先 drop 两处（四条）新 CHECK，再按逆序 drop 全部新列；
-- 均为加列、无数据迁移，回滚无结构损失，但会丢失已写入的新参数
-- 值，共享环境回滚前须确认无 P0005 参数在用。
-- ============================================================================

-- ----------------------------------------------------------------------------
-- 物流费（规格 §7.4，补丁 P0005）：计费重管线参数——触发模式四选一
-- （ALWAYS 现行无条件取大 / VOLUME_THRESHOLD 体积阈值 / MULTIPLE_
-- THRESHOLD 倍数阈值 / ACTUAL_WEIGHT_THRESHOLD 实重阈值）、进位步长
-- （空 = 沿用二值开关 weight_carry）、最低计费重（空 = 不设）。
-- ----------------------------------------------------------------------------
alter table bl_freight
    add column volumetric_trigger_mode   varchar(24) not null default 'ALWAYS',
    add column volumetric_volume_threshold   numeric(19,3),
    add column volumetric_multiple_threshold numeric(19,6),
    add column volumetric_actual_threshold   numeric(12,3),
    add column carry_step                    numeric(12,3),
    add column min_billing_weight            numeric(12,3),
    add constraint ck_bl_freight_volumetric_trigger_mode check (
        volumetric_trigger_mode in (
            'ALWAYS', 'VOLUME_THRESHOLD', 'MULTIPLE_THRESHOLD',
            'ACTUAL_WEIGHT_THRESHOLD'));

-- ----------------------------------------------------------------------------
-- 运费模板（规格 §7.4，补丁 P0005）：与物流费同构的六参数；模板 →
-- 物流费快照深拷贝携带，同步差异检出含触发模式 / 生效步长 / 最低
-- 计费重三项。
-- ----------------------------------------------------------------------------
alter table bl_freight_template
    add column volumetric_trigger_mode   varchar(24) not null default 'ALWAYS',
    add column volumetric_volume_threshold   numeric(19,3),
    add column volumetric_multiple_threshold numeric(19,6),
    add column volumetric_actual_threshold   numeric(12,3),
    add column carry_step                    numeric(12,3),
    add column min_billing_weight            numeric(12,3),
    add constraint ck_bl_freight_template_volumetric_trigger_mode check (
        volumetric_trigger_mode in (
            'ALWAYS', 'VOLUME_THRESHOLD', 'MULTIPLE_THRESHOLD',
            'ACTUAL_WEIGHT_THRESHOLD'));

-- ----------------------------------------------------------------------------
-- 物流费附加费（规格 §7.4，补丁 P0005）：附加费携带最低计费重——仅当
-- 本项命中且在互斥裁决中胜出时承载，作废物流费级结果重跑管线（金额
-- 层裁决决定重量层承载，两层互不改写）。
-- ----------------------------------------------------------------------------
alter table bl_freight_surcharge
    add column min_billing_weight numeric(12,3);

-- ----------------------------------------------------------------------------
-- 分区行（规格 §7.4，补丁 P0005）：行匹配方式三选一——RANGE 区间
-- （现行）/ PREFIX 前缀（前缀存 zip_from）/ LIST 清单（值集存
-- match_values，换行分隔，须承载千行级清单）；同方案内可混用，
-- 命中优先级：清单精确 > 前缀（长者优先）> 区间（窄者优先）>
-- 无范围行（不参与匹配）。
-- ----------------------------------------------------------------------------
alter table bl_zone_row
    add column match_type   varchar(8) not null default 'RANGE',
    add column match_values text,
    add constraint ck_bl_zone_row_match_type check (
        match_type in ('RANGE', 'PREFIX', 'LIST'));

-- ----------------------------------------------------------------------------
-- 物流费分区行快照（规格 §7.4，补丁 P0005）：与 bl_zone_row 同义，
-- 引入分区规则时随行深拷贝。
-- ----------------------------------------------------------------------------
alter table bl_freight_zone_row
    add column match_type   varchar(8) not null default 'RANGE',
    add column match_values text,
    add constraint ck_bl_freight_zone_row_match_type check (
        match_type in ('RANGE', 'PREFIX', 'LIST'));
