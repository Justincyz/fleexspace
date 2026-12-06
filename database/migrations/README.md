# migrations — Flyway 版本迁移

规则（AGENTS.md §7）：

- 文件名一律时间戳版本号：`V<yyyyMMddHHmmss>__<desc>.sql`，例：`V20261206120000__add_order_table.sql`。
- 任一 Agent 可提出迁移草案，**统一由 Infra 审核**（版本号唯一性、与既有迁移衔接、回滚影响）后才落入本目录。
- **已应用到共享环境的迁移禁止直接修改**，只能追加新迁移向前修正。
- CI 在合并前自动执行迁移验证（当前为占位步骤，首个迁移落地时接通真实校验）。

当前状态：已落七支迁移——`V20261206133618__add_inventory_core_tables.sql`（WP-03 库存六表，2026-12-06 已落定生效）、`V20261206142422__add_inbound_tables.sql`（WP-04 入库链十五表，2026-12-06 已落定生效：QA 第 5 轮通过、第 7 轮条件全销项、合入 main aa18f97）、`V20261206150951__add_box_inventory_grain_unique.sql`（箱库存粒度唯一约束，WP-04 异议② DB 层兜底）、`V20261206150953__add_inventory_qty_nonnegative_checks.sql`（WP-03 三列数量非负 CHECK 补课）、`V20261206161520__add_outbound_tables.sql`（WP-05 出库链十二表 + in_fee_document.source_type 扩 OUTBOUND；**2026-12-06 已落定生效：QA 第 8 轮通过、合入 main，总控确认落定**）、`V20261206171131__add_billing_base_tables.sql`（WP-07 计费基础十三表 + in_fee_document 增五列且 source_type 扩 RENT、in_fee_document_line 增三列、in_inbound_order 增 loading_type 且 arrival_type 扩 CARTON/FCL_40GP；**Infra 已评审、空库验证通过，已落定（2026-12-06，QA 第 10 轮有条件通过、条件已补断言、合入 main）**，落定前不应用于任何共享环境）、`V20261206175103__add_freight_engine_tables.sql`（WP-08 物流费引擎十三表 + out_outbound_order 增 address_type 列及枚举 CHECK；**Infra 已评审、空库验证通过，已落定（2026-12-06，QA 第 11 轮通过、合入 main）**，落定前不应用于任何共享环境）、`V20261206181505__add_interception_tables.sql`（WP-06 截单三表：out_interception_request / out_return_to_stock_order / out_return_to_stock_line，无存量表变更；**Infra 已评审、空库验证通过，已落定（2026-12-06，QA 第 12 轮有条件通过、S3 条件补断言后合入 main，总控确认落定）**，落定前不应用于任何共享环境）、`V20261206190036__add_billing_closeout_tables.sql`（WP-09 收口四表：bl_bill / bl_balance_flow / bl_async_task / bl_recharge_order + in_fee_document 增四列且 status 扩 BILLED/POSTED、in_fee_document_line 增 adjustment 列、out_exception 的 type 扩 BALANCE_NEGATIVE/ORDER_LIMIT_EXCEEDED；**Infra 已评审、空库验证通过，已落定（2026-12-06，QA 第 13 轮有条件通过、S3 条件补断言后合入 main，总控确认落定）**，落定前不应用于任何共享环境）。九支迁移已在 PG 16.4 空库全量链验证通过（66 表、约束冒烟 28/28，记录见 `database/README-Infra进度.md` 文末条目）。其余一期表仍以 Hibernate 自动建表过渡。
