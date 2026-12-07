# schema — 表结构与字段口径

存放表结构说明、字段口径（含义、单位、时区、精度）与 ER 图，与 `migrations/` 保持同步。

规则：
- 字段口径以完整开发规格为准；迁移改变结构时，本目录说明同批更新。
- 金额、时间、重量等字段必须写明存储口径（如金额存 6 位小数、时间按仓库时区解释），不留口头约定。

当前状态：已补入 WP-03 库存六表说明 [`inventory-tables.md`](inventory-tables.md)（对应迁移 V20261206133618，2026-12-06 已落定）、WP-04 入库链十五表说明 [`inbound-tables.md`](inbound-tables.md)（对应迁移 V20261206142422，2026-12-06 已落定；箱库存粒度唯一约束已由追加迁移 V20261206150951 补入，本目录注记已同步）、WP-05 出库链十二表说明 [`outbound-tables.md`](outbound-tables.md)（对应迁移 V20261206161520，2026-12-06 已落定）与 WP-07 计费基础十三表说明 [`billing-tables.md`](billing-tables.md)（对应迁移 V20261206171131，Infra 已评审、空库验证通过，已落定（2026-12-06，QA 第 10 轮有条件通过、条件已补断言、合入 main））与 WP-08 物流费引擎十三表说明 [`freight-tables.md`](freight-tables.md)（对应迁移 V20261206175103，Infra 已评审、空库验证通过，已落定（2026-12-06，QA 第 11 轮通过、合入 main））与 WP-06 截单三表说明 [`interception-tables.md`](interception-tables.md)（对应迁移 V20261206181505，Infra 已评审、空库验证通过，已落定（2026-12-06，QA 第 12 轮有条件通过、S3 条件补断言后合入 main，总控确认落定））与 WP-09 收口四表及费用单/异常单扩展说明 [`closeout-tables.md`](closeout-tables.md)（对应迁移 V20261206190036，Infra 已评审、空库验证通过，已落定（2026-12-06，QA 第 13 轮有条件通过、S3 条件补断言后合入 main，总控确认落定））与 P0005 计费重扩展说明（[`freight-tables.md`](freight-tables.md) 文末「P0005 扩展」节及五表字段行，对应迁移 V20261206231652，Infra 已评审、空库验证通过，已落定（2026-12-06，QA 第 17 轮 P0005 通过，总控确认落定））；WP-01/WP-02 基线 33 表说明 [`platform-masterdata-baseline-tables.md`](platform-masterdata-baseline-tables.md)（对应迁移 V20261207080857，Infra 已评审、独立复验通过，已落定（2026-12-07），空库全链与结构比对已实跑）。其余表待后续迁移同批补入。
