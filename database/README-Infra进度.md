# Infra 进度（Database / Infrastructure Owner）

## 2026-12-06 · 仓库骨架初始化

### git 状态
- 本地仓库已初始化：`~/workspace/fleexspace-system/`（分支 `main`，git 2.43.0）。
- 首次本地提交：**`e57b31c8bdee70b698b3d9fe71c8f7edb7fb861d`**「chore: 仓库骨架初始化（Infra）」，共 153 个文件，提交后工作区干净。
- `.gitignore` 已覆盖：`target/`、`node_modules/`、`dist/`、`build/`、`*.log`、`tmp/`、本地工具链与运行时产物（`/tools/`、`*.txz`、`pgdata/`、`embedded-pg/`）、`.env*`、IDE/OS 文件。
- 未推 GitHub（按 AGENTS.md §8 口径②，推送由主 Muse 攒批经连接器推 main）。
- 此后各 Agent 按 §8 在本地独立分支作业，集成由总控把关。

### 已建结构
- `database/`：migrations / schema / seed / fixtures / golden-dataset 五个子目录，各有 README 写明口径与禁改规则；`database/README.md` 已按 AGENTS.md §2/§6/§7 更新（原占位版「黄金数据集放 seed」的说法已纠正为独立目录、禁止混入 seed）。
- `database/golden-dataset/`：总 README（禁改规则摘要 + 数据集索引）；`appendix-a/` 四件套**空模板**已建：
  - `source-data.json` / `expected-results.json`：`entries: []`，version 0.0.0，含不可原地改值与输入/预期分离的规则注记；
  - `calculation-rules.md`：口径 / 进位舍入 / 命中顺序 / 条目对应关系四节模板；
  - `manifest.json`：字段结构含 version、source（specRef + evidence 登记位）、generatedDate、entryCount、entries 索引、changeLog，以及唯一 ID 规范 `GDS-APPXA-<NNNN>`（如 GDS-APPXA-0001，永不复用、输入预期同 ID 对应）。
  - **本轮只建结构，未填任何真实报价数据。**
- `qa/`：automation（api / e2e / regression / fixtures，各含占位）+ reports + config，各目录 README 已按 §5 口径更新。
- `scripts/`：README 写明 dev-/build-/test-/deploy- 四类脚本分类口径与登记约定。
- 仓库根 `README.md`：项目一句话介绍 + 目录索引（含主负责人）+ 指向 AGENTS.md 与「开发文档」。

### CI 骨架（.github/workflows/ci.yml）
- 触发：push 到 main、pull_request。
- Job 1 `backend-test`：JDK 21（Temurin）+ Maven 缓存，`backend/` 下 `mvn -B -ntp test`。
- Job 2 `frontend-test-build`：Node 20 + npm 缓存，`frontend/` 下 `npm ci` → `npm test` → `npm run build`。
- Job 3 `flyway-validate`（占位）：无 `database/migrations/*.sql` 时输出说明并 0 退出优雅跳过；有迁移文件时发 warning 并列出文件（真实 Flyway validate/migrate 待首个迁移落地时接通，见待办）。
- `.github/CODEOWNERS`：按 §4 权责表生成，文件头注明现阶段为权责文档（§8 口径②），唯一 GitHub 账号 @Justincyz 为最终批准人，各行注释标注职责 Owner。

## 2026-12-06 · WP-03 库存六表迁移评审（Infra）

评审对象：Backend 在 worktree `~/workspace/fleexspace-wp03`（分支 `feat/wp-03-inventory-core`）交付的六表——inv_inventory / inv_inventory_transaction / inv_inventory_lock / inv_transfer_order / inv_stocktake_order / inv_stocktake_line（设计说明见其 `backend/README-后端进度.md` §6.2，实体在 fleex-inventory 模块）。**评审结论：通过（结构口径与规格一致），迁移已落 `database/migrations/`。落定确认（2026-12-06）：QA 第 3 轮核验 WP-03 结论「有条件通过」已出，总控两处挂账口径已裁定，本迁移正式落定生效。**

### 结构与口径核对（对规格 §4.2/§4.3/§5.8/§6.1/§6.2、F1/F4）

- ✅ 账本粒度 = 客户×仓×产品×库位×批次×质量，唯一约束含 tenant_id；批次号 = 上架日期（date）；按仓独立记账。
- ✅ 恒等式 CHECK 与实体 @Check 逐字一致（总=可用+锁定，三量非负），在途不计入恒等式；在途另由移库单承载（两段式），与 TC-WP03-007 口径一致。
- ✅ 流水 12 种一等类型齐全（含次品生成/销毁/处置与锁定/释放，F4 + 领星缺陷修正）；before/after 三维快照、单据号、操作人齐备；时间双存 occurred_at（UTC timestamptz）+ warehouse_local_time（仓库时区）符合 §2.3/§4.2。
- ✅ 锁定明细支撑按单释放/扣减（doc_no + status 三态 + release_reason 留痕，F1）；盘点冻结标记 stocktake_id 落账本行、盘点行 book/counted/diff 留痕，符合 §5.8 正置口径。
- ✅ 全表 tenant_id 非空；定性与 QA G3 备案一致——不可改目前是 JPA 应用层保证、DB 层无兜底，schema 文档已如实标注，未升级表述。
- ✅ 与全仓既定约定一致：跨表引用一律 id 列、无数据库外键；枚举 varchar + CHECK。

### Infra 评审追加与提示（不阻塞本草案）

1. **二级索引**：实体层无任何二级索引（Hibernate DDL 只生成主键/唯一约束），已在迁移中按查询模式补 11 个——FIFO 锁定候选（等值维度+失效日期/批次排序）、按单释放（doc_no+status）、流水重演与三端查询、在途/盘点列表、盘点解冻反查（部分索引）。Hibernate validate 模式不校验索引，追加索引不影响后续 validate 对齐。
2. **枚举 CHECK**：迁移按 Hibernate 6 DDL 口径为每个枚举列加了取值 CHECK；Flyway 正式接通时须做一次 pg_dump 双向 diff（Hibernate 建库 vs Flyway 建库）对齐约束名与细节，此为接通 Flyway 的既定动作。
3. **数量非负 CHECK 建议**（后续与 Backend 协商的新迁移，不塞进本草案以保持与实体 DDL 等价）：inv_inventory_lock.qty、inv_transfer_order.qty、inv_stocktake_line.book_qty 目前无 `>= 0` 约束，仅应用层保证。
4. **提示总控**：inv_stocktake_order 无单据号字段，与规格 §4.3 一致、非缺陷；若 WMS 页面需要人读盘点单号，再走新迁移追加。
5. FIFO「可用数量 ASC」方向系 Backend 按规格字面实现、待总控复核（其 §6.4 已挂账）；索引对两方向均可支撑，**无结构影响**，不阻塞本评审。

### 迁移脚本

- 文件：`database/migrations/V20261206133618__add_inventory_core_tables.sql`（本仓库**首个**迁移，migrations/ 此前无脚本，版本号时间戳唯一、无衔接冲突）；文件头注明「草案-待 QA 核验 WP-03 后落定」。
- schema 文档同步：新增 `database/schema/inventory-tables.md`（六表字段口径、枚举取值、索引用途）；migrations/schema 两处 README 状态行已更新。
- **空库验证（嵌入式 PG 16.4，证据见本轮交付单）**：新建空库 → 全量执行迁移成功 → 6 表 / 19 索引 / 17 约束就位 → 13 项约束冒烟全过（恒等式与非负 CHECK、账本粒度唯一、盘点行唯一、枚举 CHECK×4、六表合法写入含流水 operator 列）。
- 落定动作（待 QA 结论）：去掉草案头注、更新本文件与两处 README 状态为已落定；落定前本文件不得被任何环境实际应用。CI 的 flyway-validate 占位步骤在落定时同步换成真实校验。

## 2026-12-06 · WP-04 入库链十五表迁移评审（Infra）

评审对象：Backend 在 worktree `~/workspace/fleexspace-wp04`（分支 `feat/wp-04-inbound` @ 7f31d27）交付的入库链表组——设计说明见其 `backend/README-后端进度.md` §7.4，实体在 fleex-inbound 模块（15 个实体文件逐个核对）。**评审结论：通过（结构口径与规格 §5.2/§5.4/§5.6/§6.1 及批次 A/D/J/T 修正口径一致），迁移已落 `database/migrations/`。落定确认（2026-12-06）：WP-04 经 QA 第 5 轮核验「通过」、第 7 轮条件全销项并合入 main（aa18f97），本迁移正式落定生效（详见文末本日收尾条目）。**

### 结构与口径核对（对规格 §5.2/§5.4/§5.6/§6.1、复核 F3、批次 A/D/J8 修正口径）

- ✅ 15 张物理表与实体逐列对齐（列数逐表核对一致：15/11/13/15/11/14/8/16/11/18/2/16/14/15/15）；设计称「14 表组」系认领单 + 其图片集合表计一组，物理表 15 张。
- ✅ 入库单状态机 10 态、退件 arrival_status 由收货登记事件驱动（F3）、认领失效日期单字段 date 存储（三端同源、无 ±1 天漂移）、销毁审批留痕五要素（落点/数量/操作人/审批人/双时间）齐备。
- ✅ §7.4 指定约束全部落库：docNo 租户内唯一 ×5（入库/上架/费用/认领/退件）、仓库设置租户内唯一；枚举全部 varchar + CHECK（15 个）；跨表引用一律 id 列、无数据库外键，与全仓约定一致。
- ✅ tenant_id 全表非空（集合表 in_claim_order_images 例外：@ElementCollection 无公共列，租户范围经父表限定，schema 文档已如实标注）；定性与 G3 备案一致——不可改目前为 JPA 应用层保证、DB 层无兜底。

### Infra 评审追加与异议

1. **二级索引**：实体层无二级索引，已在迁移中按查询模式补 29 个——按单/按行归属、三端列表（仓/客户 × 状态）、到仓扫描命中（跟踪号 ×3、箱唛、箱条码）、补收队列（仓/客户双视角）、费用单按来源反查（生成幂等核对）、认领到期扫描（状态 + 失效日期）、销毁审批队列、箱库存粒度与条码定位。
2. **数量非负 CHECK**（本轮口径，与 WP-03 评审第 3 条的「先协商」处理不同，按本轮评审决定直接落）：纯件数列 7 处组合 CHECK（入库行三量、入库箱、差异三量、上架行、退件行三量、销毁量、箱库存两量）。费用两表（in_fee_document*）金额与数量**故意不加**——WP-07/WP-09 可能引入调整/冲销行，负数语义未定，待其口径定后另行追加迁移。WP-03 六表的同类 CHECK 仍欠账，建议后续与 Backend 协商一支补齐迁移（已应用迁移只追加不改）。
3. **异议①（实体口径与设计不一致，不阻塞）**：in_warehouse_settings 实体标注 `@Column(unique=true)` = warehouse_id **全局唯一**，§7.4 设计为**租户内唯一**。迁移按设计落 (tenant_id, warehouse_id)；仓库主数据本身带 tenant_id、同一 warehouse_id 不可能跨租户复用，两口径实际等价。建议 Backend 后续把实体改对齐为 @Table 组合唯一约束，免得将来 Hibernate 建库与 Flyway 建库在该约束上分叉。
4. **异议②（粒度唯一性待确认，不阻塞）**：in_box_inventory 实体与 §7.4 均未声明粒度唯一约束，迁移未擅自追加。若同一粒度（客户×仓×产品×库位×批次×箱条码）应至多一行（与 inv_inventory 账本粒度同理），需 Backend 确认语义后另行追加迁移；当前重复行靠应用层防重，QA 核验 WP-04 时请留意 TC-WP04-016 的落行方式。
5. **已知差异备案**：Hibernate DDL 会为 FeeDocument 的 @OneToMany JoinColumn 与 ClaimOrder 的 @ElementCollection 集合表生成数据库 FK 约束，本迁移按全仓「无数据库外键」约定不落；Flyway 正式接通做 pg_dump 双向 diff 时按此备案对齐，不要误判为迁移漏写。另：费用金额按实体落 numeric(19,4)（4 位小数，领星费用单口径），与本目录早期「金额存 6 位小数」的笼统表述不一致，以实体与领星实测口径为准。

### 迁移脚本

- 文件：`database/migrations/V20261206142422__add_inbound_tables.sql`（本仓库**第二支**迁移，时间戳版本号唯一，与首支无衔接冲突）；文件头注明结构来源、Infra 追加项与备案差异。
- schema 文档同步：新增 `database/schema/inbound-tables.md`（十五表字段口径、枚举取值、索引用途、两处异议）；migrations/schema 两处 README 状态行已更新。
- **空库验证（PG 16.4 实跑，证据见本轮交付单）**：新建空库 → 按序全量执行两支迁移成功 → 21 表（6 + 15）/ 68 索引（in_ 组 49 = 二级 29 + 主键 14 + 唯一 6）/ 59 约束（in_ 组 42 = 主键 14 + 唯一 6 + 枚举 CHECK 15 + 数量 CHECK 7）就位 → 约束冒烟 31/31 全过（docNo 租户内唯一 ×3 组、设置租户内唯一含跨租户放行、枚举 CHECK ×7、数量非负 CHECK ×4、十五表合法写入含费用单行与认领图片集合行）。
- 落定条件：QA 独立核验 WP-04 通过后，由总控确认、Infra 更新本文件与两处 README 状态为已落定；落定前本迁移不应用于任何共享环境（与 WP-03 同纪律）。**已满足并于 2026-12-06 落定**（QA 第 5 轮通过、第 7 轮条件全销项、合入 main aa18f97；迁移文件头已加落定块，两处 README 状态已同步）。

### 待办（下一轮及以后）
1. **黄金数据集 appendix-a 数据迁入**：Infra + QA 按 §6.2 批准路径执行（差异说明 → 总控审核 → 用户/总控批准 → Infra 落库 → QA 逐条复验）；附录 A 预期结果变更须经用户本人批准。
2. **Flyway 接通**：首个迁移（WP-03 库存内核预计首批）落地时，Infra 审核时间戳版本号与衔接，并在 CI 中把占位步骤换成真实 validate + 空库 migrate 验证（§7.4）。
3. **PG 版本复验**：现开发/测试用内嵌 PostgreSQL 14.10 顶替定案 16，正式环境须补 PG 16 复验（与 Backend 协同）。
4. **Redis 落地**：二进制现位于 /tmp（VM 重启会清），正式使用前由 Infra 固化到 `~/workspace/tools/` 并验证 Java 客户端连通方式（TCP 受限时走既定备选方案）。
5. CI 骨架尚未在 GitHub 上实际运行验证（本地仓库未推送）；推送后首个 CI 结果由 Infra 跟踪确认。

## 2026-12-06 · WP-04 迁移落定 + 箱库存粒度唯一约束 + WP-03 数量非负 CHECK 补课（Infra）

WP-04 已通过 QA（第 5 轮「通过」、第 7 轮条件 S3-1/S3-2 与 Infra 异议①②全销项）并合入 main（`aa18f97`，合并后后端全量回归 BUILD SUCCESS），本轮做迁移收尾三项。

### 一、WP-04 迁移落定

- `V20261206142422__add_inbound_tables.sql` 文件头已加落定块（格式与 WP-03 落定一致）：WP-04 经 QA 第 5/7 轮通过并合入 main aa18f97，Infra 于 2026-12-06 确认落定、正式生效。
- 本文件 WP-04 评审条目的评审结论与落定条件行已同步为已落定；`database/migrations/README.md`、`database/schema/README.md` 两处状态行同步更新。

### 二、新迁移 1：箱库存粒度唯一约束（异议② DB 层销项）

- 文件：`database/migrations/V20261206150951__add_box_inventory_grain_unique.sql`（只追加，未改任何已落定文件）。
- 内容：`in_box_inventory` 加唯一约束 `uq_in_box_inventory_grain`（tenant_id, customer_id, warehouse_id, product_id, location_id, batch_no, box_barcode）。
- 依据：Backend 已确认粒度语义（同粒度至多一行）并已在应用层实现同粒度并入（命中既有行箱数累加、件数冲突拒绝，见 backend/README-后端进度.md §8.6），QA 第 7 轮已按应用层口径销项异议②；应用层「先查后写」在并发双写下仍有竞态窗口，本约束为 DB 层兜底。schema 文档 `inbound-tables.md` 箱库存小节注记已同步。
- 回滚方式与存量重复行注意事项已写入迁移文件头（当前各环境无箱库存存量数据，无合并风险）。

### 三、新迁移 2：WP-03 数量非负 CHECK 补课（任务三判断：做，另起一支）

- 文件：`database/migrations/V20261206150953__add_inventory_qty_nonnegative_checks.sql`。
- **判断：风险低、口径明确，本轮落定，不延期。** 补三列（WP-03 评审追加第 3 条原欠账清单）：`inv_inventory_lock.qty`（约束名 `ck_inv_lock_qty_nonneg`）、`inv_transfer_order.qty`（`ck_inv_transfer_qty_nonneg`）、`inv_stocktake_line.book_qty`（`ck_inv_stocktake_line_book_qty_nonneg`），均为 `>= 0`。
- 理由：三列均无合法负值路径——锁定量建锁时为正数、释放/扣减走 status 三态流转不改写 qty；移库量取自源行可用量；盘点 book_qty 是账面数快照，源头 `inv_inventory.qty_total` 已有非负 CHECK 兜底。现阶段各环境无存量数据，加约束无数据风险；与 WP-04 迁移已落的同类 CHECK 同口径（Hibernate DDL 不生成、属已知差异备案范畴）。
- **明确不纳入**：`inv_stocktake_line.diff_qty`（= 实盘 − 账面，盘亏合法为负，D0002 口径）；`counted_qty`（可空、盘点进行中语义属 Backend 盘点流程口径，本轮不抢跑，维持应用层保证，留待 Backend 确认后如需再追加）。

### 四、空库验证（zonky PG 16.4，四支迁移全量链）

- 环境：zonky embedded PG 16.4.0 二进制，全新空库；启动前已确认无其他后端测试/内嵌 PG 进程在跑（避跨 worktree 端口同号坑），验证实例用独立端口 15499 与独立 socket 目录，验证后已停机清理。
- 按序应用：V20261206133618（17 语句）→ V20261206142422（44 语句）→ V20261206150951（1 语句）→ V20261206150953（3 语句），全部成功。
- 结果：21 表就位；索引 69 个（pg_indexes 口径，较两支迁移时 68 增 1 = 唯一约束背书索引）；约束冒烟 **16/16 全过**——
  - 箱库存粒度：同粒度首插成功、同粒度重复插入被拒（SQLState 23505）、异箱条码/异租户/异批次均可插入；
  - 数量非负：lock.qty = −1、transfer.qty = −1、stocktake book_qty = −1 均被拒（SQLState 23514），合法正值可插入；
  - 防过度约束：stocktake 行 book_qty = 10、counted_qty = 5、diff_qty = −5（盘亏）可正常插入。

### 待办更新

- 原待办 2「Flyway 接通」不变：CI flyway-validate 仍为占位步骤，真实 validate + 空库 migrate 验证待接通（现四支迁移均已在本地空库实跑通过，接通时以本轮验证口径为准）。
- `counted_qty` 非负与否留 Backend 盘点流程口径确认后再议（见上三）。

## 2026-12-06 · WP-05 出库链十二表迁移评审（Infra）

Backend 在 worktree `feat/wp-05-outbound` @ 412e708 交付 WP-05 一件代发出库链（新模块 fleex-outbound，出库单/波次/复核/称重/打包/异常落点/转运全链），其 `backend/README-后端进度.md` §9.5 提出 12 表迁移草案。本轮 Infra 以 **fleex-outbound 模块实体定义为权威来源逐表比对**，落库第五支迁移。评审结论：**通过**——Infra 已评审、空库验证通过；**2026-12-06 已落定生效**（WP-05 经 QA 第 8 轮通过、合入 main，总控确认落定）。

### 逐表比对结果

12 个实体与迁移逐字段核对一致：表名、列名、类型（varchar 长度按 @Column length、BigDecimal 按 precision/scale 落 numeric(12,3) / numeric(10,2)）、可空性（@Column(nullable=false) 与无标注字段的可空语义）、枚举取值集合（10 处枚举 CHECK 与实体枚举常量逐一对齐，含 OutboundException.type 的 varchar(28) 等长度口径）。公共列 12 表齐备（本组无集合表例外）。§9.5 指定的 docNo 租户内唯一 4 表（out_outbound_order / out_wave_order / out_exception / out_transshipment_order）已落 `uq_*_doc_no`（tenant_id, doc_no）。

### Infra 评审追加

1. **二级索引 21 个**（实体层无二级索引，按仓储层实际查询模式补）：按单/按行归属（出库行、包裹、拣货行、转运行、转运箱、留痕）、三端列表（出库单 仓×WMS 状态 / 客户×OMS 状态、波次 仓×状态、转运单 仓×状态 / 客户×状态）、波次成员（outbound_order.wave_id）、异常双队列（WMS 按状态、OMS 按 oms_visible + 状态）、包裹跟踪号反查、渠道覆盖按渠道命中、规则按仓取启用。
2. **数量非负 CHECK 8 处**（纯件数列，口径同 WP-04）：出库行三量、包裹序号、拣货行 qty、波次规则每波上限、渠道体积重除数、转运单附件数、转运行三量、转运箱序号。重量/尺寸等 numeric 度量列不加（值域应用层校验，如称重 0.001–9999.999kg）。
3. **in_fee_document.source_type CHECK 扩展**：迁移文末以 ALTER 换约束 `ck_in_fee_document_source_type`，取值集由（'INBOUND','RETURN'）扩为含 'OUTBOUND'，回滚方式已写入迁移注释；不改已落定的 V20261206142422 原文。

### Infra 评审异议

1. **【重要发现，非阻塞——本迁移已处理；若未处理即为阻塞】§9.5 表述与已落定迁移的衔接缺口**：§9.5 称 FeeDocument.SourceType 增 OUTBOUND 为「实体枚举扩展，无表结构变更」。对实体层成立，但已落定的 WP-04 迁移把 source_type 取值落成**列举式 CHECK**（仅 'INBOUND','RETURN'）——Flyway 建库口径下，出库费用单（source_type='OUTBOUND'）插入会被 DB 拒绝（空库验证冒烟第 1/2 项即针对此点：扩约束后 OUTBOUND 可插入、BOGUS 仍被拒）。本迁移已以 ALTER 扩约束销项。**建议 Backend**：后续变更设计中区分「实体无变更」与「迁移层存量约束需扩展」两种情形，枚举类字段凡在已落定迁移中落成列举式 CHECK 的，扩枚举必须同步提示 Infra 扩约束（本轮其 §9.6 接续点已点名提示，流程有效，唯 §9.5 正文表述需修正口径）。
2. **（不阻塞）** out_transshipment_order.destination_type 实体为自由字符串（length=16、无枚举），DB 层无法落 CHECK，迁移按实体转写为 varchar(16) 非空；取值词表由应用层维护（复用 WP-04 TransshipmentGuardService 口径）。若后续该字段取值集稳定，建议 Backend 将其收敛为实体枚举，Infra 再追加 CHECK 迁移。
3. **（不阻塞）** OutboundOrder.wave_id、WavePickLine.outbound_order_id 无 @Column(nullable=false)，迁移按实体转写为可空——与语义一致（移出波次/波次消散清 wave_id；SUMMARY 汇总行无订单），备案，无需动作。
4. **（不阻塞）** 跨列关系未落 DB 约束：received_box_count ≤ box_count、confirmed_qty ≤ requested_qty、reviewed_qty ≤ confirmed_qty 等由应用层维护（全仓既定约定）；如后续需要 DB 层兜底，另行追加迁移。
5. **（不阻塞）** out_channel_coverage 不设（渠道 × 邮编段）唯一约束：邮编段允许重叠、命中顺序由应用层判定；且本表为 WP-08 落地前的过渡校验模型（WP-08 以真实分区方案 + 重量段替换数据源后退役或迁移），不擅自加唯一。
6. **（备案）** 已知差异同 WP-03/WP-04：跨表引用无数据库外键（全仓约定）；Infra 追加的二级索引与数量 CHECK 为 Hibernate DDL 不生成项，Flyway 正式接通做 pg_dump 双向 diff 时按备案对齐，勿误判为迁移漏写或实体漂移。

### 迁移脚本

- 文件：`database/migrations/V20261206161520__add_outbound_tables.sql`（本仓库**第五支**迁移，时间戳版本号唯一，与前四支无衔接冲突）；文件头注明状态（待落定）、结构来源、Infra 追加项与评审发现 1/2。
- schema 文档同步：新增 `database/schema/outbound-tables.md`（十二表字段口径、枚举取值、索引用途、异议备案与 source_type 扩展附节）；migrations/schema 两处 README 状态行已更新。
- **空库验证（zonky PG 16.4 实跑）**：启动前确认 QA 第 8 轮后端测试仍在跑（wp05 worktree surefire + 内嵌 PG 占用 15441），**先做案头评审与全部文件落盘，验证放最后**；待其进程退出后，用独立实例（端口 15513、独立 socket 目录 /tmp/pgv、与测试端口错开）全新空库按序执行五支迁移全部成功 → **33 表**（6 + 15 + 12）/ **索引 106**（pg_indexes 口径，较四支时 69 增 37 = 本支二级 21 + 唯一背书 4 + 主键 12）/ 约束 212（pg_constraint 口径）→ 约束冒烟 **17/17 全过**：OUTBOUND 费用单可插入、BOGUS source_type 被拒（23514）、出库单 docNo 同租户重复被拒（23505）/跨租户同号放行、oms_status 非法值被拒（23514）、出库行负数 qty 被拒、拣货行负数 qty 被拒、异常单 disposition 空值放行/非法值被拒、转运单非法 status 被拒、转运行负数 box_count 被拒、其余各表合法写入（含波次规则与转运单/行/箱/留痕全链）。验证后实例已停机清理。
- 落定条件：QA 独立核验 WP-05 通过后，由总控确认、Infra 更新本文件与两处 README 状态为已落定；落定前本迁移不应用于任何共享环境（与 WP-03/WP-04 同纪律）。

### 待办（下一轮及以后）

1. WP-05 落定：待 QA 核验结论与总控确认（见上落定条件）。【已销项：WP-05 经 QA 第 8 轮通过、合入 main，迁移 V20261206161520 已由总控确认落定，见本节首段。】
2. Flyway 接通与 CI 校验：不变（现五支迁移均已本地空库实跑通过）。
3. Backend §9.2 口径异议（提交门槛试算校验升级排期）属总控裁定事项，与本迁移无关，Infra 不介入。

## 2026-12-06 · WP-07 计费基础十三表迁移评审（Infra）

Backend 在 worktree `feat/wp-07-billing-base` @ d6afe21 交付 WP-07 计费基础（新模块 fleex-billing：总报价方案/费用项主数据/操作费引擎/费用单双面/仓租表与日结；fleex-masterdata 增 CustomerCreditLimit 授信行；fleex-inbound 的 FeeDocument/FeeDocumentLine/InboundOrder 扩展），其 `backend/README-后端进度.md` §10.4 提出 13 表 + 3 表扩展迁移草案。本轮 Infra 以 **fleex-billing / fleex-masterdata / fleex-inbound 模块实体定义为权威来源逐表比对**，落库第六支迁移。评审结论：**通过（待落定）**——Infra 已评审、空库验证通过，**已落定（2026-12-06，QA 第 10 轮有条件通过、条件已补断言、合入 main）**（WP-07 的 QA 第 10 轮已出：有条件通过、条件不阻塞合并；落定仍等总控在分支合并后确认，本轮不径行落定；落定前不应用于任何共享环境）。

### 逐表比对结果

13 张新表与实体逐字段核对一致：表名、列名、类型（varchar 长度按 @Column length；BigDecimal 按 precision/scale 落 numeric(19,4) / numeric(19,6)）、可空性（@Column(nullable=false) 与无标注字段的可空语义，如 FeeItem.free_qty 按标注转写为可空、FeeDocument.cost_total_amount 可空）、枚举取值集合（13 处枚举 CHECK 与实体枚举常量逐一对齐：FeeItem 四枚举、FeeItemCondition 两枚举、PricingPlan 两枚举、PlanFeeItem 两枚举、PlanRentTable 库存类型、FeeDocument.CostStatus 与 FeeDocumentLine.Side（存量表 ALTER 节）、InboundOrder.LoadingType 与扩值后的 ArrivalType）。公共列 11 张实体表齐备；2 张集合表（bl_fee_item_channels / bl_billing_settings_pre_charge_customers）按 @ElementCollection 口径转写：仅连接列 + 值列、无公共列、无主键（先例 in_claim_order_images）。§10.4 指定的唯一约束 4 处已落：md_customer_credit_limit（tenant_id, customer_id, currency）、bl_plan_fee_item（tenant_id, plan_id, fee_item_id）、bl_plan_rent_tier_rate（tenant_id, tier_id, month）、bl_billing_settings（tenant_id）。

### Infra 评审追加

1. **二级索引 12 个**（实体层无二级索引，按实际查询模式补）：授信到期清零扫描（expiry_date；按客户取行由唯一约束背书索引覆盖）、费用项子表按父取行 4 个（渠道/规则/条件/档位）、方案解析（tenant_id, customer_id, warehouse_id, type, status，§10.4 建议口径）、方案挂载行按费用项反查、仓租表/档按方案与表取行 2 个、设置客户名单按设置行取行、费用单按方案对账（in_fee_document.plan_id）、费用单行按费用项分析（in_fee_document_line.fee_item_id）。
2. **领域值域 CHECK 1 处**：bl_plan_rent_tier_rate.month 介于 1–12（实体注释明示「日历月 1–12」的单列值域，非跨列关系）。
3. **存量表扩展三处**（均以新迁移 ALTER，不改已落定文件）：in_fee_document 增 plan_id / business_date / cost_status / cost_total_amount / cost_note 五列 + `ck_in_fee_document_cost_status` + source_type CHECK 扩 RENT（换约束，先例同 WP-05 扩 OUTBOUND）；in_fee_document_line 增 side / fee_item_id / calc_trace 三列 + `ck_in_fee_document_line_side`；in_inbound_order 增 loading_type 列 + `ck_in_inbound_order_loading_type` + arrival_type CHECK 扩 CARTON / FCL_40GP（换约束，取值集与实体六值对齐）。回滚方式均已写入迁移注释。

### Infra 评审异议

1. **（非阻塞，本迁移已按任务书口径处理）存量表加 NOT NULL 列的兼容默认与「Java 默认值不落 DB DEFAULT」约定的差异**：in_fee_document.cost_status（实体 nullable=false、Java 默认 NOT_CALCULATED）与 in_fee_document_line.side（同理，默认 RECEIVABLE）——存量表加 NOT NULL 列在 PG 下必须带 DEFAULT 回填存量行，本迁移以 `default 'NOT_CALCULATED'` / `default 'RECEIVABLE'` 加列，两值与实体 Java 默认值一致，费用单存量行均为应收口径、side 回填无语义损失。此处理与 WP-03 以来「状态字段 Java 初始化默认值不落 DB DEFAULT」的约定形成一项**新增已知差异**（仅限存量表加列场景；新表建表仍按原约定不落默认），已在迁移文件头与 schema 文档通用约定中备案。后续若 Flyway 接通做 pg_dump 双向 diff，此两列的 DB default 勿误判为实体漂移。
2. **（不阻塞）bl_pricing_plan.code 无唯一约束**：实体与 §10.4 均未指定方案号唯一，本迁移按实体与设计转写。方案号（如 QS26112100）在业务上是对外标识，若后续确认租户内唯一口径，建议 Backend 在变更设计中明示，Infra 再追加唯一约束迁移（现无存量数据，加约束零风险窗口在落定前）。
3. **（不阻塞）bl_plan_rent_table 的（plan_id, inventory_type）无唯一约束**：实体与 §10.4 均未指定；「同方案同库存类型至多一张仓租表」目前由 RentService 保存时全量替换的口径保证，DB 层不兜底。若后续改为增量维护，建议收敛为唯一约束，Infra 追加迁移。
4. **（不阻塞）跨列关系未落 DB 约束**：bl_plan_rent_tier 的 age_to_day >= age_from_day、bl_fee_item_tier 的 range_from < range_to、bl_pricing_plan 的 valid_from <= valid_to 等由应用层保存校验维护（全仓既定约定，口径同 WP-05）；金额/度量列未加非负 CHECK（口径同 WP-04 对费用单金额的处理：WP-09 调整/冲销语义未定案前不抢跑）。
5. **（备案）** 已知差异同前轮：跨表引用无数据库外键（全仓约定）；Infra 追加的二级索引与领域 CHECK 为 Hibernate DDL 不生成项，Flyway 正式接通做 pg_dump 双向 diff 时按备案对齐。另：bl_fee_item_condition.field 枚举含 CONTAINER_NO——其「保存必被死规则校验拦截」是应用层口径（BillableFieldRegistry），DB 只管值域、允许落库，与实体一致，备案。

### 迁移脚本

- 文件：`database/migrations/V20261206171131__add_billing_base_tables.sql`（本仓库**第六支**迁移，时间戳版本号唯一，与前五支无衔接冲突）；文件头注明状态（待落定）、结构来源、Infra 追加项与评审发现。
- schema 文档同步：新增 `database/schema/billing-tables.md`（十三表字段口径、枚举取值、索引用途、异议备案与三张存量表扩展附节）；migrations/schema 两处 README 状态行已更新。
- **空库验证（zonky PG 16.4 实跑）**：启动前查得 Backend 销项轮正在 wp07 worktree 跑后端测试（surefire + 内嵌 PG 占用 15447），按错峰纪律先完成案头评审与全部文件落盘，验证实例用**独立端口 15531 + 独立 socket 目录**（/tmp/pgv7sock）、以 nobody 用户运行（zonky 二进制自带 initdb/postgres、无 psql 客户端，迁移应用与冒烟经 pgjdbc 42.7.4 直连执行），与测试端口互不干扰，验后已停机清理。全新空库按序执行六支迁移全部成功 → **46 表**（33 + 13）/ **索引 133**（pg_indexes 口径，较五支时 106 增 27 = 本支新建 11 主键 + 唯一背书 4 + 二级 12）/ 约束 243（pg_constraint 口径，较 212 增 31 = 主键 11 + 唯一 4 + CHECK 16，换约束净增 0）→ 约束冒烟 **34/34 全过**：
  - 费用单扩展：source_type = 'RENT' 可插入、BOGUS 被拒（23514）、OUTBOUND 仍可插入；新列 plan_id / business_date / cost_total_amount / cost_note 可空落位，cost_status 默认回填 'NOT_CALCULATED'、BOGUS cost_status 被拒（23514）；
  - 费用单行扩展：最小行插入后 side 默认 'RECEIVABLE'、fee_item_id / calc_trace 列落位，BOGUS side 被拒（23514）；
  - 授信逐行唯一：同客户 USD + EUR 两行可并存、同（客户， 币种）重复被拒（23505）、异租户同币种放行；
  - 入库单扩展：arrival_type = 'CARTON' / 'FCL_40GP' 可插入、loading_type = 'PALLETIZED' / 'FLOOR_LOADED' 可插入、存量四值 FCL_20GP 且 loading_type 空可插入，BOGUS arrival_type / loading_type 均被拒（23514）；
  - 计费十三表：费用项及渠道/规则/条件/档位全链合法写入、BOGUS category 被拒（23514）；方案 + 挂载行合法写入、同（方案， 费用项）重复被拒（23505）；仓租表/档/费率合法写入、同（档， 月）重复被拒（23505）、month = 13 被拒（23514）；计费设置同租户第二行被拒（23505）、前置计费客户名单行可插入。
- 落定条件：QA 独立核验 WP-07 通过后，由总控确认、Infra 更新本文件与两处 README 状态为已落定；落定前本迁移不应用于任何共享环境（与 WP-03/WP-04/WP-05 同纪律）。注：QA 第 10 轮已出（有条件通过、条件不阻塞合并），落定动作待 WP-07 分支合入 main 后由总控触发。

### 待办（下一轮及以后）

1. WP-07 落定：待总控在 WP-07 合并后确认（见上落定条件）。
2. Flyway 接通与 CI 校验：不变（现六支迁移均已本地空库实跑通过）。
3. counted_qty 非负口径（WP-04 轮遗留）：仍待 Backend 盘点流程口径确认，与本轮无关，不变。

## 2026-12-06 · WP-08 物流费引擎十三表迁移评审（Infra）

Backend 在 worktree `feat/wp-08-freight` @ d605c82 交付 WP-08 物流费引擎（fleex-billing 新增 freight 包：分区方案 / 运费模板 / 物流费 / 段表 / 分区参数 / 附加费家族 / 外挂燃油 / 方案挂载；fleex-outbound 的 OutboundOrder 增 addressType），其 `backend/README-后端进度.md` §11.4 提出 13 表 + 1 表扩展迁移草案。本轮 Infra 以 **fleex-billing freight 包实体定义为权威来源逐表比对**，落库第七支迁移。评审结论：**通过（待落定）**——Infra 已评审、空库验证通过，**已落定（2026-12-06，QA 第 11 轮通过、合入 main）**（同 WP-04 / WP-05 / WP-07 落定前纪律，落定前不应用于任何共享环境；本轮不径行落定）。

### 逐表比对结果

13 张新表与实体逐字段核对一致：表名、列名、类型（varchar 长度按 @Column length；BigDecimal 按 precision/scale 落 numeric(19,4) / numeric(19,6) / numeric(12,3)）、可空性（@Column(nullable=false) 与无标注字段的可空语义，如 FreightSurcharge.amount / rate_pct 可空、FuelRateRow.period_to 非空）、枚举取值集合（13 处枚举 CHECK 与实体枚举常量逐一对齐：FreightTemplate / Freight 的 method 与 unit_system、FreightBand / FreightZoneParam 的 owner_type、FreightSurcharge 六枚举、文末 ALTER 的 AddressType）。13 表均含 BaseEntity 公共列，本支无 @ElementCollection 集合表。§11.4 指定项全落：二级索引 8 个、唯一约束 2 处、bl_fuel_rate_row.period_to 保持非空（见异议 4 的对齐核对）。存量表扩展一处：out_outbound_order 增 address_type varchar(16) 可空 + 枚举 CHECK，与实体 @Enumerated(STRING)、length = 16 一致；存量行为空、语义无损，无需回填默认。

### Infra 评审追加

1. **二级索引 8 个**（§11.4 指定，Hibernate DDL 不生成）：bl_zone_row（tenant_id, scheme_id）、bl_freight（tenant_id, channel_code）、bl_freight_zone_row（tenant_id, freight_id）、bl_freight_band（tenant_id, owner_type, owner_id, zone_code）、bl_freight_surcharge（tenant_id, freight_id）、bl_surcharge_window（tenant_id, surcharge_id）、bl_surcharge_province_rate（tenant_id, surcharge_id）、bl_fuel_rate_row（tenant_id, table_id）。
2. **唯一约束 2 处**：bl_plan_freight（tenant_id, plan_id, freight_id，实体声明 + §11.4 指定）；bl_freight_zone_param（tenant_id, owner_type, owner_id, zone_code，§11.4 指定——仓储按此四元组 Optional 取行，语义即唯一；实体未声明 @UniqueConstraint，属已知差异备案，Hibernate DDL 不生成）。

### Infra 评审异议

1. **（不阻塞）bl_freight_band 段界唯一仅应用层保证**：end_weight 是段的业务键（实体注释「以结束重量为键」），但实体与 §11.4 均未设唯一约束，本迁移按实体与设计转写（仅索引）。当前唯一性由应用层保证——导入时归一后段界严格递增校验（撞界报「重量段不连续」，BandImportService）+ 写入全量替换（delete 后 insert）；空库冒烟已实证同归属同分区同段界重复行在 DB 层可插入。并发双写同一归属段表仍有理论竞态窗口，建议 Backend 确认是否需 DB 层兜底唯一（tenant_id, owner_type, owner_id, zone_code, end_weight），需要则 Infra 另行追加迁移（先例：WP-04 箱库存粒度唯一）。
2. **（不阻塞）bl_surcharge_province_rate 同（附加费，省州）无唯一约束**：实体与 §11.4 均未指定；省州行由应用层全量替换维护（仓储 delete 后 insert），DB 不兜底；若后续改增量维护，建议收敛为唯一约束，Infra 追加迁移。
3. **（不阻塞）跨列关系未落 DB 约束**：bl_surcharge_window 的 from_date <= to_date、bl_fuel_rate_row 的 period_from <= period_to、分区行的 zip_from <= zip_to 等由应用层维护（全仓既定约定，口径同 WP-05 / WP-07）；金额 / 度量列未加非负 CHECK（口径同 WP-04）。
4. **（备案）bl_fuel_rate_row.period_to 非空口径已与 Backend 对齐核对**：实体 nullable=false 与 §11.4「保持非空」一致，开放区间以 period_to = 9999-12-31 哨兵行表达、服务层 covers 语义不变（冒烟实证：NULL 插入被拒 23502、哨兵行可插入）；费率行「只追加不改」的不可变性由应用层维护，DB 不落防改约束（全仓约定）。
5. **（备案）** 已知差异同前轮：跨表引用无数据库外键；Infra 追加的二级索引与唯一约束为 Hibernate DDL 不生成项，Flyway 正式接通做 pg_dump 双向 diff 时按备案对齐。约束计数口径注记：本轮「约束 271」为 pg_constraint 全量口径（含 pg_catalog 固有约束，与前轮 212 / 243 同口径衔接）；public 模式实数 159（主键 56 + 唯一 19 + CHECK 84），本支增量 +28 = 主键 13 + 唯一 2 + CHECK 13，两口径可互相复算。

### 迁移脚本

- 文件：`database/migrations/V20261206175103__add_freight_engine_tables.sql`（本仓库**第七支**迁移，时间戳版本号唯一，与前六支无衔接冲突）；文件头注明状态（待落定）、结构来源、Infra 追加项、评审发现与回滚方式。
- schema 文档同步：新增 `database/schema/freight-tables.md`（十三表字段口径、枚举取值、索引用途、段界唯一性备案与 address_type 扩展节）；migrations / schema 两处 README 状态行已更新。
- **空库验证（zonky PG 16.4.0 实跑）**：启动前查得 QA 第 11 轮正在 wp08 worktree 跑后端测试（surefire + 内嵌 PG 占用 15447），按错峰纪律先完成案头评审与全部文件落盘、待其进程退出后才启动验证；验证实例用独立端口 15547 + 独立 socket 目录 /tmp/pgv8sock、以 nobody 用户运行（zonky 二进制自带 initdb / postgres、无 psql，迁移应用与冒烟经 pgjdbc 42.7.4 直连；JVM 须加 `-Djava.net.preferIPv4Stack=true`，否则沙箱网络过滤拦截本地连接、服务端日志无连接记录——本轮实测踩坑，留痕供后续轮次）。全新空库按序执行七支迁移全部成功 → **59 表**（46 + 13）/ **索引 156**（pg_indexes 口径，较六支时 133 增 23 = 本支主键背书 13 + 唯一背书 2 + 二级 8）/ 约束 271（pg_constraint 全量口径，较 243 增 28 = 主键 13 + 唯一 2 + CHECK 13）→ 约束冒烟 **28/28 全过**：
  - 分区：方案 + 哨兵段 00000-00000 行 + 无范围行（zip 双空）均可插入；
  - 模板 / 物流费：全链合法写入，BOGUS method / unit_system 均被拒（23514）；
  - 段表：合法写入、BOGUS owner_type 被拒（23514）；同归属同分区同段界重复行在 DB 层可插入（实证唯一性仅应用层保证，与异议 1 记录一致）；
  - 分区参数：合法写入、同四元组重复被拒（23505）、异分区放行；
  - 附加费：合法写入（含税费项 + 省州行 + 跨年日期窗 2026-11-15 → 2027-01-15），BOGUS category / pct_base 被拒（23514）；
  - 燃油：费率表 + 9999-12-31 哨兵周期行可插入，period_to = NULL 被拒（23502）；
  - 方案挂载：合法写入、同（方案，物流费）重复被拒（23505）；
  - 出库单扩展：address_type 空值可插入、'RESIDENTIAL' 可插入、'BOGUS' 被拒（23514）。
  验证后实例已停机清理。
- 落定条件：QA 独立核验 WP-08 通过后，由总控确认、Infra 更新本文件与两处 README 状态为已落定；落定前本迁移不应用于任何共享环境（与 WP-03 / WP-04 / WP-05 / WP-07 同纪律）。

### 待办（下一轮及以后）

1. WP-08 落定：待 QA 核验结论与总控确认（见上落定条件）。
2. bl_freight_band 段界 DB 唯一兜底：待 Backend 确认口径（异议 1），确认后 Infra 追加迁移。
3. Flyway 接通与 CI 校验：不变（现七支迁移均已本地空库实跑通过）。
4. counted_qty 非负口径（WP-04 轮遗留）：不变，仍待 Backend 盘点流程口径确认。

## 2026-12-06 · WP-06 截单三表迁移评审（Infra）

Backend 在 worktree `feat/wp-06-exception-interception` @ 4838b1c 交付 WP-06 出库异常落点与截单（fleex-outbound 内落截单全流程：InterceptionService 分流确认 / 回库上架闭环 / 硬排除四路 + 停用客户在途标记 + OMS 异常队列语义修正），其 `backend/README-后端进度.md` §12.4 提出 3 表迁移草案。本轮 Infra 以 **fleex-outbound 截单实体定义为权威来源逐表比对**，落库第八支迁移。评审结论：**通过（待落定）**——Infra 已评审、空库验证通过，**已落定（2026-12-06，QA 第 12 轮有条件通过、S3 条件补断言后合入 main，总控确认落定）**（同 WP-04 / WP-05 / WP-07 / WP-08 落定前纪律，落定前不应用于任何共享环境；本轮不径行落定）。

### 逐表比对结果

3 张新表与实体逐字段核对一致：表名、列名、类型（varchar 长度按 @Column length：doc_no / return_to_stock_doc_no 32、stage / status 16、completion_mode 20、reason / reject_reason 512、sku 64）、可空性（@Column(nullable=false) 与可空字段 completion_mode / return_to_stock_doc_no / reason / reject_reason 逐一对齐）、枚举取值集合（3 处枚举 CHECK 与实体枚举常量逐一对齐：InterceptionRequest 的 Stage 四值 / Status 三值 / CompletionMode 两值、ReturnToStockOrder 的 Status 单值）。3 表均含 BaseEntity 公共列，本支无 @ElementCollection 集合表。§12.4 指定项全落：doc_no 租户内唯一（2 表，§12.4 为「建议」措辞，Infra 按 WP-05 先例采纳）、队列与关联索引（见下）。无既有表结构变更：OutboundOrder.interceptionStatus 的 CHECK（NONE / REQUESTED / PROCESSING）已在 WP-05 迁移落库，本轮只用 REQUESTED 与 NONE、PROCESSING 保留未用，与 §12.4 口径一致，本支无 ALTER。

### Infra 评审追加

1. **唯一约束 2 处**（§12.4 建议，Hibernate DDL 不生成）：out_interception_request（tenant_id, doc_no）、out_return_to_stock_order（tenant_id, doc_no）。
2. **二级索引 5 个**（§12.4 指定口径）：out_interception_request 队列索引（tenant_id, warehouse_id, status, created_at——在 §12.4 的 tenant+warehouse+status 基础上加 created_at 第四列支撑 WMS 截单处理队列 FIFO 先进先出排序，前缀兼容 §12.4 口径）、out_interception_request 按单反查（tenant_id, outbound_order_id）、out_return_to_stock_order 按截单单（tenant_id, interception_request_id）与按出库单（tenant_id, outbound_order_id）、out_return_to_stock_line 按单取行（tenant_id, return_order_id）。
3. **数量非负 CHECK 1 处**：out_return_to_stock_line.qty（纯件数列，负数无业务语义，口径同 WP-05）。

### Infra 评审异议

1. **（不阻塞）条件必填语义未落 DB 约束**：completion_mode「COMPLETED 时必填」、reject_reason「REJECTED 时必填」、return_to_stock_doc_no「RETURN_TO_STOCK 时回填」均为状态条件语义，实体以注释表达、应用层（InterceptionService）在确认 / 拒绝事务内维护；DB 只落值域 CHECK，不落条件 CHECK（全仓既定约定，口径同 WP-05 / WP-07 跨列关系处理）。若后续需要 DB 兜底，Infra 可追加条件 CHECK 迁移。
2. **（不阻塞）out_return_to_stock_order.status 单值枚举**：实体 Status 仅 COMPLETED 一个取值（生成即完成、无中间态——对领星「回库上架永冻」的修正设计），CHECK 按单值落库；后续若 WP-10 两段式交互启用中间态（或启用 InterceptionStatus.PROCESSING 取值），须随枚举扩展另行 ALTER 扩 CHECK（先例：WP-05 扩 in_fee_document.source_type、WP-07 扩 arrival_type）。
3. **（不阻塞）回库单与截单单双路关联无 DB 一致性约束**：out_return_to_stock_order 同时存 interception_request_id（id 关联）与 interception_doc_no（单号冗余留痕），截单单侧又回填 return_to_stock_doc_no——双向冗余由应用层同一事务维护，DB 无外键、无一致性约束（全仓约定）；对账以 id 关联为准、单号为跳转凭据（实体注释口径）。
4. **（备案）** 已知差异同前轮：跨表引用无数据库外键；Infra 追加的二级索引、唯一约束与数量 CHECK 为 Hibernate DDL 不生成项，Flyway 正式接通做 pg_dump 双向 diff 时按备案对齐。约束计数口径注记：本轮 public 模式 pg_constraint 实数 169（较 WP-08 轮的 public 实数 159 增 10 = 主键 3 + 唯一 2 + CHECK 5，与本支增量逐项复算一致）；WP-08 条目中的「271」为含 pg_catalog 的全量口径，两口径不可直接衔接，后续统一以 public 实数系列为准。

### 迁移脚本

- 文件：`database/migrations/V20261206181505__add_interception_tables.sql`（本仓库**第八支**迁移，时间戳版本号唯一，与前七支无衔接冲突）；文件头注明状态（待落定）、结构来源、Infra 追加项、评审发现与回滚方式（drop 三表，无存量表变更）。
- schema 文档同步：新增 `database/schema/interception-tables.md`（三表字段口径、枚举取值、索引用途、条件必填与单值枚举备案）；migrations / schema 两处 README 状态行已更新。
- **空库验证（zonky PG 16.4.0 实跑）**：启动前查得 QA 第 12 轮正在 wp06 worktree 跑后端测试（surefire + 内嵌 PG 占用 15443），按错峰纪律先完成案头评审与全部文件落盘，待其进程全部退出后才启动验证；验证实例用独立端口 15551 + 独立 socket 目录 /tmp/pgv9sock、以 nobody 用户运行（迁移应用与冒烟经 pgjdbc 42.7.4 直连，JVM 加 `-Djava.net.preferIPv4Stack=true`）。全新空库按序执行八支迁移全部成功 → **62 表**（59 + 3）/ **索引 166**（pg_indexes 口径，较七支时 156 增 10 = 本支主键背书 3 + 唯一背书 2 + 二级 5）/ 约束 169（public 模式 pg_constraint 口径，较 159 增 10 = 主键 3 + 唯一 2 + CHECK 5）→ 约束冒烟 **17/17 全过**：
  - 截单单：合法写入（REQUESTED 且 completion_mode 为空、COMPLETED + RETURN_TO_STOCK + 回库单号回填、REJECTED + 拒绝原因）；同租户 doc_no 重复被拒（23505）、跨租户同号放行；BOGUS stage / status / completion_mode 均被拒（23514）；
  - 队列索引：idx_out_interception_request_queue 与 idx_out_interception_request_order 均存在（pg_indexes 实查 = 1）；
  - 回库上架单：合法写入；同租户 doc_no 重复被拒（23505）、跨租户同号放行；BOGUS status（'PENDING'）被拒（23514，单值枚举口径实证）；
  - 回库明细行：两行合法写入；qty = −1 被拒（23514）。
  验证后实例已停机清理。
- 落定条件：QA 独立核验 WP-06 通过后，由总控确认、Infra 更新本文件与两处 README 状态为已落定；落定前本迁移不应用于任何共享环境（与 WP-03 / WP-04 / WP-05 / WP-07 / WP-08 同纪律）。

### 待办（下一轮及以后）

1. WP-06 落定：待 QA 核验结论与总控确认（见上落定条件）。
2. 条件必填 DB 兜底（异议 1）：待应用层口径稳定后由总控裁定是否需要，需要则 Infra 追加条件 CHECK 迁移。
3. bl_freight_band 段界 DB 唯一兜底（WP-08 轮异议 1）：不变，仍待 Backend 确认口径。
4. Flyway 接通与 CI 校验：不变（现八支迁移均已本地空库实跑通过）。
5. counted_qty 非负口径（WP-04 轮遗留）：不变，仍待 Backend 盘点流程口径确认。

## 2026-12-06 · WP-09 收口四表与费用单/异常单扩展迁移评审（Infra）

Backend 在 worktree `feat/wp-09-billing-closeout` @ c5cb338 交付 WP-09 费用单与一单到底端到端收口（新实体 Bill / BalanceFlow / AsyncTask / RechargeOrder 与服务 BillService / BalanceLedgerService / 调整与重算 / D0007 提交试算升级 / 充值全链），其 `backend/README-后端进度.md` §13.4 提出 4 新表 + 费用单/异常单加列迁移草案。本轮 Infra 以 **fleex-billing / fleex-inbound / fleex-outbound 模块实体定义为权威来源逐表比对**，落库第九支迁移。评审结论：**通过（待落定）**——Infra 已评审、空库验证通过，**已落定（2026-12-06，QA 第 13 轮有条件通过、S3 条件补断言后合入 main，总控确认落定）**（同 WP-04 ~ WP-08 落定前纪律，落定前不应用于任何共享环境；本轮不径行落定）。

### 逐表比对结果

4 张新表与实体逐字段核对一致：表名、列名、类型（varchar 长度按 @Column length：doc_no / ref_doc_no 32、currency 8、status 16/12、type 24/16、ref_type 24、serial_no / audited_by 64、voucher_ref / data_source / file_name 128、note / failure_reason 512、audit_note 255）、可空性（@Column(nullable=false) 与可空字段 warehouse_id / ref_* / serial_no / voucher_ref / audited_by / audit_note / data_source / failure_reason / file_name / file_content 逐一对齐）、金额精度（bl_bill 与 bl_recharge_order 为 numeric(19,4)；bl_balance_flow 的 amount / balance_after 按实体为 numeric(19,6)，见异议 3）、枚举取值集合（5 处枚举 CHECK 与实体枚举常量逐一对齐：Bill.Status 五值、BalanceFlow.Type 五值、AsyncTask.Type 两值 / Status 两值、RechargeOrder.Status 三值；Bill.WriteOffState 为派生值、不落列，与实体一致）。4 表均含 BaseEntity 公共列，本支无 @ElementCollection 集合表；bl_async_task.file_content 为 @Lob byte[]，落 bytea。

存量表扩展逐项核对一致：in_fee_document 增 currency（varchar(8)，可空）/ bill_id（bigint，可空）/ settlement_amount（numeric(19,4)，可空）/ adjusted（boolean 非空）四列，FeeDocument.Status 枚举由单值 UNBILLED 扩为 UNBILLED / BILLED / POSTED——既有 `ck_in_fee_document_status` 为列举式 CHECK（仅 'UNBILLED'），本支以 ALTER 换约束扩值；in_fee_document_line 增 adjustment（boolean 非空）一列；out_exception 的 Type 枚举增 BALANCE_NEGATIVE / ORDER_LIMIT_EXCEEDED——既有 `ck_out_exception_type` 为列举式两值 CHECK，本支以 ALTER 换约束扩至四值，type 列 varchar(28) 长度足够（新值最长 20），无结构变更，与 §13.4 口径一致。§13.4 指定索引全落（见下）。

### Infra 评审追加

1. **唯一约束 2 处**（Hibernate DDL 不生成）：bl_bill（tenant_id, doc_no）、bl_recharge_order（tenant_id, doc_no）——§13.4 对 bl_bill 为「建议唯一」、对充值单未提及，Infra 按全仓 doc_no 租户内唯一先例（in_fee_document / out_* 各单据表）一并采纳。
2. **二级索引 7 个**：bl_bill 客户状态（tenant_id, customer_id, status）；bl_balance_flow 流水链序（tenant_id, customer_id, currency, id）与过账幂等/来源反查（tenant_id, type, ref_doc_no）（§13.4 指定两条）；bl_async_task 类型序（tenant_id, type, id）（§13.4 指定）；bl_recharge_order 客户（tenant_id, customer_id）与状态（tenant_id, status）（§13.4 指定两条）；in_fee_document 按账单反查（tenant_id, bill_id）（§13.4 指定）。

### Infra 评审异议

1. **（备案）存量表加 NOT NULL 列的兼容默认**：in_fee_document.adjusted 与 in_fee_document_line.adjustment 必须带 DB DEFAULT false 回填存量行，与 WP-07 cost_status / side 先例同形，与「Java 默认值不落 DB DEFAULT」约定形成已知差异（仅限存量表加列场景，新表仍按原约定）；两默认值与实体 Java 默认 false 同值，Flyway 双向 diff 时勿误判为实体漂移。
2. **（不阻塞）doc_no 唯一为 Infra 按先例追加**：见评审追加 1；后续若业务确需同租户重号，须先经变更设计再由 Infra 追加迁移去除。
3. **（不阻塞）bl_balance_flow 金额精度 6 位与费用单 4 位口径不同**：按实体转写（流水逐笔复算 TC-WP09-013 保留更高精度，亦为 TC-WP09-012 未舍入入账补丁项的承接口径），不擅改；差异已在 schema 文档备案。
4. **（不阻塞，本轮定案）金额列不加非负 CHECK**：balance_flow.amount 带符号（扣费为负）、balance_after 可为负（D0007 / 批次 H02 场景余额可扣至负数，属合法落账）；其余金额列（账单总额、充值金额、费用单结算额）因手动调整 / 冲回 / 轧差语义存在带符号路径，统一不加，应用层维护。WP-04 轮「金额 CHECK 待计费语义定案」的挂账至此定案关闭。
5. **（不阻塞）跨列与条件语义未落 DB 约束**：bl_bill 的 written_off_amount ≤ total_amount、period_start ≤ period_end，bl_async_task 的 success_count + failure_count ≤ doc_count，in_fee_document.bill_id 与 bl_bill 的归属一致性，充值 amount 为正等，均由应用层在事务内维护（全仓既定约定，口径同 WP-05 / WP-06 / WP-07）。
6. **（备案）** 已知差异同前轮：跨表引用无数据库外键；Infra 追加的二级索引与唯一约束为 Hibernate DDL 不生成项；FeeDocument.currency 为自由币种代码、无 CHECK，与 md_customer_credit_limit.currency 等既有口径一致；bl_async_task.status 无中间态（同步落记录口径），WP-10 接异步执行器时若需 PENDING / RUNNING 须随枚举扩展另行 ALTER 扩 CHECK（先例同异议 2 于 WP-06 条目）。

### 迁移脚本

- 文件：`database/migrations/V20261206190036__add_billing_closeout_tables.sql`（本仓库**第九支**迁移，时间戳版本号唯一，与前八支无衔接冲突）；文件头注明状态（待落定）、结构来源、Infra 追加项、评审发现与回滚方式（drop 四表；费用单四列/行列按逆序 drop 且 status 取值集改回单值前须确认无 BILLED / POSTED 存量行；异常 type 取值集改回两值前须确认无新类型存量行）。
- schema 文档同步：新增 `database/schema/closeout-tables.md`（四表字段口径、枚举取值、索引用途、精度与默认值备案 + 存量表扩展节）；migrations / schema 两处 README 状态行已更新。
- **空库验证（zonky PG 16.4.0 实跑）**：启动前查得 QA 第 13 轮正在 wp09 worktree 跑后端测试（surefire + 内嵌 PG 占用 15445 等端口），按错峰纪律先完成案头评审与全部文件落盘，待其进程全部退出后才启动验证；验证实例用独立端口 15559 + 独立 socket 目录 /tmp/pgv10sock、以 nobody 用户运行（zonky 二进制自带 initdb / pg_ctl、无 psql，迁移应用与冒烟经 pgjdbc 42.7.4 直连，JVM 加 `-Djava.net.preferIPv4Stack=true`）。全新空库按序执行九支迁移全部成功 → **66 表**（62 + 4）/ **索引 179**（pg_indexes 口径，较八支时 166 增 13 = 本支主键背书 4 + 唯一背书 2 + 二级 7）/ 约束 180（public 模式 pg_constraint 口径，较 169 增 11 = 主键 4 + 唯一 2 + CHECK 5，两处换约束净增 0）→ 约束冒烟 **28/28 全过**：
  - 账单：合法写入（含跨仓 warehouse_id 为空、WRITTEN_OFF 终态）；同租户 doc_no 重复被拒（23505）、跨租户同号放行；BOGUS status 被拒（23514）；
  - 资金流水：合法写入（含 amount / balance_after 双负值——余额扣至 −80.400000 落账放行，D0007 口径实证）；BOGUS type 被拒（23514）；
  - 任务中心：合法写入（含 bytea 文件字节、FAILED + 失败原因）；BOGUS type 与未落值的 status（'PENDING'）均被拒（23514）；
  - 充值单：合法写入；同租户 doc_no 重复被拒（23505）、跨租户同号放行；BOGUS status 被拒（23514）；
  - 费用单扩展：UNBILLED / BILLED / POSTED 三值均可插入、BOGUS status 被拒（23514）；四新列可写（currency / bill_id / settlement_amount / adjusted=true）；未写 adjusted 时默认回填 false；
  - 费用单行扩展：未写 adjustment 时默认回填 false、显式 true 可写；
  - 出库异常扩值：BALANCE_NEGATIVE / ORDER_LIMIT_EXCEEDED 均可插入、BOGUS type 被拒（23514）。
  验证后实例已停机清理。
- 落定条件：QA 独立核验 WP-09 通过后，由总控确认、Infra 更新本文件与两处 README 状态为已落定；落定前本迁移不应用于任何共享环境（与 WP-03 ~ WP-08 同纪律）。

### 待办（下一轮及以后）

1. WP-09 落定：待 QA 核验结论与总控确认（见上落定条件）。
2. 条件必填 DB 兜底（WP-06 轮异议 1）：不变，仍待总控裁定。
3. bl_freight_band 段界 DB 唯一兜底（WP-08 轮异议 1）：不变，仍待 Backend 确认口径。
4. Flyway 接通与 CI 校验：不变（现九支迁移均已本地空库实跑通过）。
5. counted_qty 非负口径（WP-04 轮遗留）：不变，仍待 Backend 盘点流程口径确认。

## 2026-12-06 · P0005 计费重扩展五表加列迁移评审（Infra）

Backend 在分支 `feat/backend-p0005-billing-weights` @ 63697ae 交付 P0005 实现轮（计费重四步管线、体积重触发四选一、进位步长、最低计费重双承载、分区行三方式匹配；已合入 main @ 9086870），其 `backend/README-后端进度.md` §15 提出五表加列迁移草案。本轮 Infra 以 **fleex-billing freight 包实体定义（main @ 9086870）为权威来源逐列比对**，落库第十支迁移。评审结论：**通过（待落定）**——Infra 已评审、空库验证通过，**已落定（2026-12-06，QA 第 17 轮 P0005 通过，总控确认落定）**（同 WP-04 ~ WP-09 落定前纪律，落定前不应用于任何共享环境；本轮不径行落定）。

### 逐列比对结果

五表 17 列与实体逐列核对一致：列名、类型、精度、可空性、枚举值域全部对齐——

- **bl_freight / bl_freight_template**（各 6 列）：`volumetric_trigger_mode` varchar(24) 非空（实体 @Column length=24、nullable=false，Java 默认 ALWAYS；枚举 VolumetricTriggerMode 四值 ALWAYS / VOLUME_THRESHOLD / MULTIPLE_THRESHOLD / ACTUAL_WEIGHT_THRESHOLD，最长值 23 字符、长度足够）；`volumetric_volume_threshold` numeric(19,3)、`volumetric_multiple_threshold` numeric(19,6)、`volumetric_actual_threshold` numeric(12,3)、`carry_step` numeric(12,3)、`min_billing_weight` numeric(12,3)，均可空（实体 BigDecimal 无默认）。
- **bl_freight_surcharge**（1 列）：`min_billing_weight` numeric(12,3)，可空。
- **bl_zone_row / bl_freight_zone_row**（各 2 列）：`match_type` varchar(8) 非空（实体 length=8、nullable=false，Java 默认 RANGE；枚举 ZoneMatchType 三值 RANGE / PREFIX / LIST）；`match_values` text，可空（实体 columnDefinition="TEXT"，LIST 时换行分隔值集）。

草案与实体无一处出入；Hibernate ddl-auto=validate 依赖的列名与草案一致，本支按草案原样转写。

### Infra 评审追加

无。本支不新增索引与唯一约束：新列均为行内计费参数（触发阈值、步长、最低、匹配方式与值集），不构成查询键；既有二级索引（idx_bl_freight_channel、idx_bl_zone_row_scheme、idx_bl_freight_zone_row_freight、idx_bl_freight_surcharge_freight）不受加列影响。

### Infra 评审异议

1. **（备案）存量表加 NOT NULL 列的兼容默认**：`volumetric_trigger_mode` 与 `match_type` 必须带 DB DEFAULT（'ALWAYS' / 'RANGE'）回填存量行，与 WP-07 cost_status / WP-09 adjusted 先例同形，与「Java 字段默认值不落 DB DEFAULT」约定形成已知差异（仅限存量表加列场景）；两默认值与实体 Java 默认值逐值相同，存量行靠 DEFAULT 即旧语义（无条件取大 + 区间匹配），Flyway 双向 diff 时勿误判为实体漂移。可空数值列不带 DEFAULT（实体 null 默认，同 Hibernate DDL）。
2. **（本轮判断）两个新枚举列落列举式 CHECK**：判断依据三点——① 先例：同表 method / unit_system 已在 WP-08 落列举式 CHECK（`ck_bl_freight_method` 等），新 CHECK 与之同形（`ck_bl_freight_volumetric_trigger_mode`、`ck_bl_freight_template_volumetric_trigger_mode`、`ck_bl_zone_row_match_type`、`ck_bl_freight_zone_row_match_type`）；② 教训：WP-05（source_type）、WP-09（status / type）两轮已证存量列举式 CHECK 是本仓枚举落库常态，「实体枚举扩值 ≠ 存量 CHECK 无需扩值」，新枚举列若不落 CHECK 将与全仓口径分叉；③ Hibernate 6 DDL 对 @Enumerated(STRING) 字段本就生成同形 CHECK，validate 模式不校验 CHECK 细节，不影响对齐。冒烟实证 BOGUS 值四处均被拒（23514）。后续枚举扩值须随新迁移 ALTER 换约束（同既往先例）。
3. **（不阻塞）「阈值与模式配套」条件必填未落 DB 约束**：非 ALWAYS 模式未配对应阈值时，引擎按设计回落总是取大并在 calc_trace 注明（Backend §15 取舍：配置缺失不当场拦截、前端表单必填兜底、不静默按 0）；跨列 CHECK（mode=X ⇒ threshold 非空）与该回落语义直接相悖，故不落，由应用层维护（全仓既定约定，口径同 WP-06 / WP-09 跨列语义处理）。
4. **（不阻塞）新数值列不加非负 CHECK**：阈值 / 步长 / 最低计费重均为度量列，按 freight-tables.md 通用约定（金额/度量列不加非负 CHECK，同 WP-04 / WP-07 / WP-09 定案）统一不加，取值合理性由应用层校验。

### 迁移脚本

- 文件：`database/migrations/V20261206231652__add_p0005_billing_weight_fields.sql`（本仓库**第十支**迁移，时间戳版本号唯一，与前九支无衔接冲突）；文件头注明状态（待落定）、结构来源、评审发现与回滚方式（先 drop 四条新 CHECK、再按逆序 drop 全部新列；无数据迁移，但会丢失已写入的新参数值）。
- schema 文档同步：`database/schema/freight-tables.md` 五表字段行补入新列口径 + 文末新增「P0005 扩展」节（存量语义、CHECK 判断、未落 DB 语义、回滚）；migrations / schema 两处 README 状态行已更新。
- **空库验证（zonky PG 16.4.0 实跑）**：启动前查得主树有后端测试在跑（surefire + 内嵌 PG 监听 15443，系 QA 第 17 轮时段），按错峰纪律先完成案头评审与全部文件落盘，验证放最后；验证实例用独立端口 15567 + 独立 socket 目录 /tmp/pgv-p0005-sock、以 nobody 用户运行（zonky 二进制复制至独立目录后以 nobody 执行 initdb / pg_ctl，迁移应用与冒烟经 pgjdbc 42.7.4 直连，JVM 加 `-Djava.net.preferIPv4Stack=true`），与在跑测试无共享资源。全新空库按序执行十支迁移全部成功 → **66 表**（本支无新表，与九支时不变）/ **索引 179**（pg_indexes 口径，与九支时不变，本支无索引增减）/ 约束 184（public 模式 pg_constraint 口径，较 180 增 4 = 本支四条新 CHECK）→ 约束冒烟 **20/20 全过**：
  - 存量语义回填（先于第 9 支后插入五表种子行、再应用第 10 支）：bl_freight / bl_freight_template 存量行 volumetric_trigger_mode 回填 'ALWAYS'、五个数值列为 null；bl_zone_row / bl_freight_zone_row 存量行 match_type 回填 'RANGE'、match_values 为 null；bl_freight_surcharge 存量行 min_billing_weight 为 null——存量行即旧语义，无回填脚本；
  - 新列可写：bl_freight 全六参数写入读回逐值一致（MULTIPLE_THRESHOLD / 倍数 2.000001 / 步长 0.5 / 最低 40）；bl_freight_template 触发模式可写；附加费 min_billing_weight 更新可写；bl_zone_row LIST 行 match_values 千行级 text 换行值集原文往返一致；bl_freight_zone_row PREFIX 行可写；
  - 枚举 CHECK：四处 BOGUS 值（两表 trigger、两表 match_type）均被拒（23514）；两 NOT NULL 列显式 NULL 均被拒（23502）。
  验证后实例已停机清理。
- 落定条件：QA 独立核验 P0005（第 17 轮）通过后，由总控确认、Infra 更新本文件与两处 README 及迁移文件头状态为已落定；落定前本迁移不应用于任何共享环境（与 WP-03 ~ WP-09 同纪律）。

### 待办（下一轮及以后）

1. P0005 落定：待 QA 第 17 轮核验结论与总控确认（见上落定条件）。
2. 条件必填 DB 兜底（WP-06 轮异议 1）：不变，仍待总控裁定；本轮异议 3 的「阈值配套」与之同族，合并待裁。
3. bl_freight_band 段界 DB 唯一兜底（WP-08 轮异议 1）：不变，仍待 Backend 确认口径。
4. Flyway 接通与 CI 校验：不变（现十支迁移均已本地空库实跑通过）。
5. counted_qty 非负口径（WP-04 轮遗留）：不变，仍待 Backend 盘点流程口径确认。

## 2026-12-07 · WP-01/WP-02 基线 33 表迁移草案（Backend 提出，待 Infra 审核）

### 草案内容

- 文件：`database/migrations/V20261207080857__add_platform_masterdata_baseline_tables.sql`（本仓库**第十一支**迁移，时间戳版本号唯一，衔接第十支 V20261206231652 之后，无存量表变更，纯新建）。
- 范围：WP-01/WP-02 此前无迁移的 **33 表**——fleex-platform 22 表（platform_* 15 = 实体 10 + 集合 5；oms_* 7 = 实体 5 + 集合 2）+ fleex-masterdata 11 表（实体 9 + 集合 2）。联调轮后端就绪包登记的「21 表」系只数部分实体表，本轮机械核对（实体 @Table/@CollectionTable 全集 99 − 既有迁移建表 66）更正为 33，逐表清单见 `database/schema/platform-masterdata-baseline-tables.md`。
- 转写方法：Hibernate create-drop 在 PG 16.4 实建结构经 pg_catalog 转储后逐项转写（临时工具测试转储，已删除不入库），与实体逐列核对；约定与既有十支一致（BaseEntity 公共列、无 DB 外键、枚举 varchar + CHECK 清洁转写）。

### 提议方登记的转写决定与例外（请 Infra 评审确认）

1. **集合表属主外键略去**：9 张 @ElementCollection 集合表在 Hibernate 实建中各有一条属主 FK，本草案按全仓「无数据库外键」约定略去、代以连接列索引（与 bl_fee_item_channels / in_claim_order_images 既有转写一致）。
2. **platform_tenant 例外列集**：无 tenant_id、无 created_by/updated_by（实体 Tenant 如此）；`md_sequence_counter` 无审计四列（实体不继承 BaseEntity 审计列）——均照实转写、不补列。
3. **String 型状态字段无枚举 CHECK**（platform_tenant.status、md_warehouse.type、platform_warning_event.warning_type 等）：实体非枚举，Hibernate 实建即无 CHECK，不擅自补值集。
4. **tenant_id 不可改不落 DB 约束**：JPA updatable=false 的应用层口径（QA 第 1 轮 G3 定案），本草案不加触发器/约束。
5. **草案追加 14 条索引**：连接列索引 9 条（8 张 @ElementCollection 表各按属主列一条 + md_customer_balances 按 customer_id 一条，因其 PK 首列为 currency）+ 高频查询路径索引 5 条（oms_account 按客户、oms_session 按账号、oms_verification_challenge 按账号+状态、platform_audit_log 按审计对象、platform_warning_event 按列表过滤）；均为草案建议，请 Infra 评审取舍（validate 不校验索引，不影响对齐）。
6. **约束命名**：唯一/CHECK 按全仓风格命名（uq_/ck_），与 Hibernate 自动名同义不同名；validate 不校验约束名。

### 空库验证（Backend 实跑，zonky PG 16.4.0 dev 实例）

- 全链：dev-db reset 后以 dev profile 启动，Flyway 按序应用 **11 支全部 success**（flyway_schema_history 11 行 success=t），public 表 **100**（99 实体/集合表 + 历史表）。
- `ddl-auto=none` + devseed：纯迁移建库上启动成功、种子装载完成（tenant=1 / 5PAE001 / 5PAE002 / DEVWH01 / DEV-QS-001 / 入库单），`scripts/dev-smoke.sh` 输出 **SMOKE ALL PASS**（11 项，含 D0007 两错误码）——update 拐杖已拆。
- 结构比对：迁移实建 vs Hibernate create-drop 实建逐表比对（列名/类型/可空/identity、主键列集、唯一列集、CHECK 列与值集）**33 表问题 0**；差异仅上述登记项（9 FK 略去、约束命名、草案索引）。
- validate（scoped）：以 Boot 命名策略（CamelCaseToUnderscores）对 24 实体单独建 SessionFactory 并 validate 连迁移实建库，**通过**（输出 SCOPED VALIDATE PASS）。
- **validate（全应用）被既有备案差异挡住（非本草案）**：`bl_async_task.file_content` 实体 @Lob 口径为 oid、已落定迁移 V20261206190036 已在文件内备案改落 bytea，全应用 validate 在该列报 wrong column type。此项须总控/Infra 另行裁定（改实体映射或迁移口径），不在本草案范围；本条即为备案登记，请 Infra 评审时一并确认处置路径。

### 落定条件与待办

1. Infra 按 §8 审核本草案（版本号唯一性已自查、与既有迁移无衔接冲突、无回滚数据风险；回滚 = drop 本支 33 表即可，未应用于共享环境前无存量数据）；审核通过并经总控确认后，更新迁移文件头与本文件、两处 README 状态为已落定。
2. 落定后同批处理：`application-dev.yml` 头注与 backend README §16 中「21 表尚无迁移 / ddl-auto=update 补齐」的登记口径随之销项（本轮未擅改 dev profile，update 在全迁移库上为无操作、保留无害）。
3. `bl_async_task.file_content` bytea/oid 备案差异的全应用 validate 处置：待总控裁定。

## 2026-12-07 · WP-01/WP-02 基线迁移 Infra 审核与落定（Infra Owner，分支 feat/infra-baseline-review）

审核对象：`V20261207080857__add_platform_masterdata_baseline_tables.sql`（Backend 草案，上条）。**结论：审核通过，落定。** 本支自本条起为已落定迁移，后续修正只走追加新迁移（§8.3）。

### §8 基础审核

- **版本号唯一性**：`V20261207080857` 全目录仅此一支，时间戳格式合规，衔接第十支 V20261206231652 之后，无冲突。
- **与既有迁移衔接**：纯新建 33 表，与既有 10 支迁移无建表重叠（机械核对：既有迁移中 platform_/oms_/md_ 前缀建表仅 md_customer_credit_limit 一张，属 V20261206171131 既定覆盖、不在本支范围）；无存量表变更。
- **回滚影响**：回滚 = drop 本支 33 表；本支未应用于任何共享/生产环境，无存量数据风险。

### 六项转写决定逐项结论（全部认可，无修正项）

1. **集合表属主 FK 略去、代以连接列索引——认可。** 与已落定先例逐字同构：V20261206171131 的 `bl_fee_item_channels`、V20261206142422 的 `in_claim_order_images` 均为「连接列 not null + 无 FK + idx 连接列索引」，本支 9 张集合表照此办理，与全仓「无数据库外键、应用层维护引用完整性」约定一致。
2. **platform_tenant 与 md_sequence_counter 例外列集——认可。** platform_tenant 为租户本体、无 tenant_id 且无 created_by/updated_by；md_sequence_counter 不继承 BaseEntity 审计列（仅 id/tenant_id/current_value/seq_name）——均与实体列集逐项核对一致，照实转写、不补列正确。
3. **String 型状态字段无枚举 CHECK——认可。** 已回源核对实体：`Tenant.status`、`Warehouse.type`、`WarningEvent.warningType` 均为 `private String`（含默认值 "ACTIVE" / "SELF_OPERATED"），非枚举类型；擅自发明值集会与应用层写入冲突，不补 CHECK 正确。其余枚举字段的 CHECK 值集与实体逐字一致（抽核 employee/announcement/source_platform/store/account/session/challenge/zone/customer/product 均符）。
4. **tenant_id 不落 DB 约束——认可。** 与 QA 第 1 轮 G3 定案一致：不可改由 JPA `updatable=false` 应用层保证；DB 层加触发器/约束属另立口径，不在本支范围。
5. **草案 14 条索引——全数保留。** 逐条核对：连接列索引 9 条（platform_role_omp_permissions / platform_role_wms_permissions / platform_employee_omp_warehouses / platform_employee_wms_warehouses / platform_employee_visible_customers / oms_account_warehouses / oms_role_menu_permissions / md_customer_usable_warehouses 各按属主列一条 + md_customer_balances 按 customer_id 一条——其 PK 为 (currency, customer_id)、currency 起头，按属主加载确需 customer_id 起头索引，保留理由成立）；高频查询索引 5 条（platform_audit_log (tenant_id, target_type, target_id) 按对象回溯、platform_warning_event (tenant_id, handled, warning_type) 对应 OMP 预警列表过滤口径、oms_account (tenant_id, customer_id) 按客户列账号、oms_session (tenant_id, account_id) 会话互斥/失效查询、oms_verification_challenge (account_id, status) 按账号+状态取待用挑战）——均对应真实查询路径，无冗余、无删改。附注（不构成修正项）：本支索引名采用 `idx_<表>_<列>` 全名式，与既有迁移的语义短名式（如 idx_bl_fee_item_channels_item）略有出入，但无歧义、自洽，不值得为此返工，后续新迁移两种式均可。
6. **约束命名 uq_/ck_ 口径——认可。** 机械统计既有 10 支迁移：命名约束仅 uq_（45 处）与 ck_（127 处）两族，本支沿用同族命名（uq_<表>_<语义> / ck_<表>_<列>），与全仓一致；索引名 idx_ 前缀亦一致。

### Infra 独立复验（不引用 Backend 自报数字）

一次性 PG 16.4.0 实例（端口 15583、数据目录 /tmp/fleex-infra-review-pgdata、库 fleex_infra_review，与 dev 15457 及其余测试端口错开），以本 worktree 构建的 fleex-app jar 以 dev+devseed profile、`SPRING_JPA_HIBERNATE_DDL_AUTO=none`、应用端口 18083 独立实跑：

- Flyway 日志原文：`Successfully applied 11 migrations to schema "public", now at version v20261207080857`；逐支 Migrating 日志 11 支齐全（含 20261207080857）。
- DbTool 巡检原文：`flyway_schema_history WHERE success` 计数 = **11**；public 表计数 = **100**（99 实体/集合表 + 历史表）；platform_/oms_/md_ 前缀表 = **34**（本支 33 + 既有 md_customer_credit_limit），与清单逐项相符。
- 种子装载日志原文：`[devseed] 装载完成：tenant=1 customer=5PAE001(1) customer2=5PAE002(2) warehouse=1 plan=DEV-QS-001 inbound=1`；健康检查 UP（ddl-auto=none 下纯迁移建库启动成功，update 拐杖已拆）。
- `scripts/dev-smoke.sh`（BASE 指向 18083）：11 项全 PASS，尾行原文 `SMOKE ALL PASS`（含 D0007 两错误码金额明示文案）。
- 复验后已停应用、停实例、删数据目录，环境复原。

### 落定处置（本批同批完成）

- 迁移文件头→，审核行与索引注同步改述。
- `database/migrations/README.md`、`database/schema/README.md` 第十一支状态行 → 已落定；`database/schema/platform-masterdata-baseline-tables.md` 状态行与验证记录同步（补 Infra 独立复验一行）。
- `backend/fleex-app/src/main/resources/application-dev.yml` 头注：迁移全链改述为 11 支 99 表、补表口径销项（update 在全迁移库上为无操作）。
- `backend/README-后端进度.md` §16.6 第 1 条登记项加销项注（33 表口径、已落定）。

### 遗留（不变，转总控）

- `bl_async_task.file_content` bytea/oid 备案差异：全应用 `ddl-auto=validate` 转绿的唯一已知挡点，与本支 33 表无关；实体 `@Lob byte[]` 口径为 oid、已落定迁移 V20261206190036 备案为 bytea。Infra 意见：迁移侧 bytea 为文件字节的恰当落法，建议改实体映射对齐 bytea（不改已落定迁移）——处置路径待总控裁定，裁定后由 Backend 接实体修正、Infra 复核。
- 其余既有待办（条件必填 DB 兜底、bl_freight_band 段界唯一兜底、counted_qty 非负口径）不变，仍按原条目待裁/待确认。

## 2026-12-07 · 安全轮会话表迁移 Infra 审核与落定（Infra Owner，分支 feat/infra-auth-migration-review）

审核对象：`V20261207210000__add_auth_session_table.sql`（第十二支，Backend 安全轮草案）。**结论：审核通过，落定。** 本支自本条起为已落定迁移，后续修正只走追加新迁移（§8.3）。本支未应用于任何共享/生产环境，落定改头注不涉及已应用校验和问题。

### §8 基础审核

- **版本号唯一性**：`V20261207210000` 全目录仅此一支（机械核对），时间戳格式合规，衔接第十一支 V20261207080857 之后，无冲突。
- **与既有迁移衔接**：纯新建 1 表 `platform_auth_session`，全仓仅此一处建该表，与既有 11 支迁移无建表重叠、无存量表变更。
- **回滚影响**：回滚 = drop 表 platform_auth_session；新表无存量数据依赖，文件头已注明。

### 表结构逐项审核结论（全部认可，无修正项）

1. **列集与 AuthSession 实体逐项一致——认可。** 迁移 15 列 = BaseEntity 公共 6 列（id identity 主键 / tenant_id not null / created_at、updated_at timestamptz not null / created_by、updated_by varchar(64)）+ 实体 9 列（token_hash / principal_type / principal_id / account / customer_id / client_end / expires_at / active / device_id），列名、类型、可空逐项核对无差。审计列口径与全仓 BaseEntity 约定一致；tenant_id 的 `updatable=false` 为应用层口径（QA 第 1 轮 G3 定案），未落 DB 约束，与既有口径一致。
2. **令牌哈希列——认可。** `token_hash varchar(64) not null`：SHA-256 十六进制摘要恰 64 字符，长度精确匹配；只存哈希不存明文与实体注释口径一致。
3. **枚举 CHECK 值集——认可。** `ck_..._principal_type`（'EMPLOYEE','OMS_ACCOUNT'）与 `PrincipalType` 枚举逐字一致（最长值 11 字符 ≤ varchar(16)）；`ck_..._client_end`（'OMP','WMS','OMS'）与 `ClientEnd` 枚举逐字一致（varchar(8)）；复验时 pg_catalog 实建 CHECK 定义与文件逐字相符。
4. **索引取舍——认可。** ① `uq_platform_auth_session_token_hash` 唯一索引覆盖热路径 `findByTokenHash`（每请求按令牌哈希查会话），应有且已有；② 复合索引 `idx_platform_auth_session_tenant_id (tenant_id, principal_type, principal_id)` 覆盖按主体吊销/互斥查询 `findByTenantIdAndPrincipalTypeAndPrincipalIdAndActiveTrue`（active 列作索引后过滤，会话量级下无碍）；③ 按 expires_at 的过期清理目前无仓储查询路径，不预建索引，与「索引须对应真实查询路径」的既有口径一致，后续若加定时清理再随新迁移补。附注（不构成修正项）：复合索引名只反映首列 tenant_id，与基线支全名式命名一致、无歧义，不返工。
5. **约束命名——认可。** uq_ / ck_ / idx_ 三族与全仓既有 11 支迁移一致。

### Infra 独立复验（不引用 Backend 自报数字）

一次性 PG 16.4.0 实例（端口 15597、数据目录 /tmp/fleex-sec-infra-pgdata、库 fleex_sec_review，与 dev 15457 及其余测试端口错开），以本 worktree 构建的 fleex-app jar 以 dev+devseed profile、`SPRING_JPA_HIBERNATE_DDL_AUTO=validate`、应用端口 18097 独立实跑：

- Flyway 日志原文：逐支 Migrating 12 支齐全（含 `20261207210000 - add auth session table`），尾行 `Successfully applied 12 migrations to schema "public", now at version v20261207210000`。
- DbTool 巡检原文：`flyway_schema_history WHERE success` 计数 = **12**；public 表计数 = **101**（100 实体/集合表 + 历史表）；`platform_auth_session` 列巡检 15 列（名/类型/长度/可空）与迁移及实体逐项相符；pg_indexes/pg_constraint 实建核对：唯一索引 uq_..._token_hash、复合索引 idx_..._tenant_id、两条 CHECK 值集均与文件逐字一致。
- validate 启动：`Started FleexApplication`、健康检查 UP、日志无 SchemaManagementException——全应用 validate 在含新表的 12 支全链库上通过（validate 已转绿口径保持）。
- 种子装载日志原文：`[devseed] 装载完成：tenant=1 customer=5PAE001(1) customer2=5PAE002(2) warehouse=1 plan=DEV-QS-001 inbound=1`。
- `scripts/dev-smoke.sh`（BASE 指向 18097）：11 项全 PASS，尾行原文 `SMOKE ALL PASS`（含 D0007 两错误码金额明示文案）。
- 复验后已停应用、停实例、删数据目录，环境复原；未动 ~/.m2 的 zonky PG 16.4.0，未动其余 11 支迁移一字。

### 落定处置（本批同批完成）

- 迁移文件头改并注明审核结论与复验摘要（原草案头保留于其下）。
- `database/migrations/README.md` 第十二支状态行 → 已落定，并补「12 支覆盖全部 100 实体/集合表」。
- `backend/fleex-app/src/main/resources/application-dev.yml` 头注同步：迁移全链改述为 12 支 100 表（含安全轮会话表落定注）；bytea/oid 备案差异注改述为已处置（实体映射对齐 bytea、全应用 validate 已转绿，本轮 validate 复验再次通过）。

### 遗留（不变，转总控）

- 既有待办（条件必填 DB 兜底、bl_freight_band 段界唯一兜底、counted_qty 非负口径）不变。
- dev profile 的 legacy-header-mode 过渡开关关闭时机随 QA automation 令牌适配走，非迁移事项。

## 2026-12-07 · WMS 异常件两表迁移 Infra 审核与落定（Infra Owner，分支 feat/infra-exception-migration）

审核对象：`V20261207223000__add_exception_parcel_tables.sql`（第十三支，Backend WMS 异常件处理后端包草案）。**结论：审核通过，落定，无修正项打回。** 本支自本条起为已落定迁移，后续修正只走追加新迁移（§8.3）。本支未应用于任何共享/生产环境，落定改头注不涉及已应用校验和问题。

### §8 基础审核

- **版本号唯一性**：`V20261207223000` 全目录仅此一支（机械核对），时间戳格式合规，衔接第十二支 V20261207210000 之后，无冲突。
- **与既有迁移衔接**：纯新建 2 表 `in_exception_parcel` / `in_exception_parcel_action`，全仓仅此一处建该两表，与既有 12 支迁移无建表重叠、无存量表变更、无数据回填。
- **回滚影响**：回滚 = drop 两表；新表无存量数据依赖，文件头已注明。

### 逐项审核结论（全部认可，无修正项）

1. **列集与两实体逐项一致——认可。** `in_exception_parcel` 21 列 = BaseEntity 公共 6 列（id identity 主键 / tenant_id not null / created_at、updated_at timestamptz not null / created_by、updated_by varchar(64)，与 BaseEntity 定义逐项相符）+ 实体 15 列（doc_no varchar(32) not null / warehouse_id not null / customer_id / tracking_no varchar(64) / product_id / qty integer not null / type varchar(16) not null / source_doc_no varchar(32) / location_id not null / status varchar(20) not null / disposition varchar(16) / defective_location_id / converted_claim_doc_no varchar(32) / remark varchar(255) / closed_at timestamptz），列名、类型、长度、可空逐项核对无差；`in_exception_parcel_action` 12 列 = 公共 6 列 + 实体 6 列（parcel_id not null / action varchar(24) not null / from_status、to_status varchar(20) / detail varchar(512) / remark varchar(255)），同样无差。跨表引用（warehouse/customer/product/location/parcel）一律 id 列、无 DB 外键，合全仓既定约定；状态字段 Java 初始化默认值（status = PENDING）不落 DB DEFAULT，与既有迁移口径一致。
2. **枚举 CHECK 值集与实体逐字一致——认可。** type（'DAMAGED','SHORTAGE'）↔ `Type`；status（'PENDING','DESTRUCTION_PENDING','CLOSED'）↔ `Status`；disposition（'TO_DEFECTIVE','DESTRUCTION','RETURNED','RESTORED'）↔ `Disposition`；action 7 值 ↔ `Action`（REGISTER / MOVE_TO_ABNORMAL_ZONE / CONVERT_TO_CLAIM / CONFIRM_DISPOSITION / REQUEST_DESTRUCTION / APPROVE_DESTRUCTION / REJECT_DESTRUCTION）；长度上限核对：DESTRUCTION_PENDING 19 ≤ varchar(20)、MOVE_TO_ABNORMAL_ZONE 21 ≤ varchar(24)，均不溢出。复验时 pg_catalog 实建 CHECK 定义与文件逐字相符。
3. **doc_no 唯一约束落 DB——采纳提议方建议，认可。** `uq_in_exception_parcel_doc_no unique (tenant_id, doc_no)` 与全仓单据表既定口径完全一致（既有 13 处同式唯一约束：in_inbound_order / in_putaway_order / in_fee_document / in_claim_order / in_return_order / out_outbound_order / out_wave_order / out_exception / out_transshipment_order / out_interception_request / out_return_to_stock_order / bl_bill / bl_recharge_order）；doc_no 由 `InboundDocNoGenerator` 序号生成（"EX" 前缀，与其他入库域单据同一生成器），DB 唯一约束作并发兜底，与序号生成口径不冲突。动作表无单据号，不设唯一约束，正确。
4. **3 条索引逐条对应真实查询路径——全数保留。** ① `idx_in_exception_parcel_queue (tenant_id, warehouse_id, status, created_at)` ↔ 队列查询 `findByTenantIdAndWarehouseIdAndStatusIn` + 服务层按登记时间（created_at）排序汇集，与文件头所述「按仓队列 + 登记时间倒序」相符；② `idx_in_exception_parcel_tracking (tenant_id, tracking_no)` ↔ WMS 扫码作业按跟踪号反查异常件的现场路径（异常件以包裹为粒度、跟踪号为现场主键入口），保留；③ `idx_in_exception_parcel_action_parcel (tenant_id, parcel_id, id)` ↔ 留痕查询 `findByTenantIdAndParcelIdOrderByIdAsc` 逐字对应。命名 idx_ 前缀与全仓既有口径一致。
5. **qty 非负 CHECK——采纳，认可。** `ck_in_exception_parcel_qty check (qty >= 0)`：qty 为纯件数列，无合法负值路径，非 V20261206150953 先例中被排除的 diff 类可负列（diff_qty = 实盘 − 账面）；与该先例「业务量列非负落 DB 兜底」的区分口径完全一致（同先例 inv_inventory_lock.qty / inv_transfer_order.qty / inv_stocktake_line.book_qty 均为 >= 0）。服务层另行校验 qty > 0（登记必填正数），DB 取 >= 0 与既有先例同式（建单为正、约束取非负），不收紧为 > 0。
6. **关闭去向二选一（disposition / converted_claim_doc_no）落法——维持应用层，不落 DB 条件 CHECK，认可提议方口径。** 该语义是状态条件语义（仅 CLOSED 时必居其一、且与去向类型互相关联），全仓 12 支既有迁移的 CHECK 全部为值域型（枚举 in 列表 / 非负），无一例状态条件 CHECK，先例一致（提议方所引 WP-05 / WP-06 口径属实）；服务层关闭事务内维护、无无去向关闭入口（实体与服务注释均明示），DB 只落两列各自的值域/可空即可。此项与「条件必填 DB 兜底」既有待办同族，本支不抢跑，待办口径不变。
7. **约束命名——认可。** uq_ / ck_ / idx_ 三族与全仓既有 12 支迁移一致。

### Infra 独立复验（不引用 Backend 自报数字）

一次性 PG 16.4.0 实例（端口 15621、数据目录 /tmp/fleex-exc-infra-pgdata、库 fleex_exc_review，与 dev 15457 及其余测试端口错开），以本 worktree 构建的 fleex-app jar 以 dev+devseed profile、`SPRING_JPA_HIBERNATE_DDL_AUTO=validate`、应用端口 18021 独立实跑：

- Flyway 日志原文：逐支 Migrating 13 支齐全（含 `20261207223000 - add exception parcel tables`），尾行 `Successfully applied 13 migrations to schema "public", now at version v20261207223000`。
- DbTool 巡检原文：`flyway_schema_history WHERE success` 计数 = **13**；public BASE TABLE 计数 = **103**（102 实体/集合表 + 历史表；较第十二支落定时的 101 恰 +2 本支新表）；`in_exception_parcel` 21 列、`in_exception_parcel_action` 12 列（名/类型/长度/可空）与迁移及实体逐项相符；pg_constraint 实建核对：5 条 CHECK（type / status / disposition / action 值集 + qty >= 0）与 `uq_in_exception_parcel_doc_no UNIQUE (tenant_id, doc_no)` 均与文件逐字一致；pg_indexes 实建核对：3 条建议索引定义逐字相符。
- validate 启动：`Started FleexApplication`、健康检查 UP、日志无 SchemaManagementException / wrong column type——全应用 validate 在含新两表的 13 支全链库上通过（validate 已转绿口径保持）。
- 种子装载日志原文：`[devseed] 装载完成：tenant=1 customer=5PAE001(1) customer2=5PAE002(2) warehouse=1 plan=DEV-QS-001 inbound=1`。
- `scripts/dev-smoke.sh`（BASE 指向 18021）：11 项全 PASS，尾行原文 `SMOKE ALL PASS`（含 D0007 两错误码金额明示文案）。
- 复验后已停应用、停实例、删数据目录，环境复原；未动 ~/.m2 的 zonky PG 16.4.0，未动其余 12 支迁移一字。

### 落定处置（本批同批完成）

- 迁移文件头改为并注明审核结论与复验摘要（DDL 一字未动）。
- `database/migrations/README.md` 第十三支状态行 → 已落定，并补「13 支覆盖全部 102 实体/集合表」。
- `backend/fleex-app/src/main/resources/application-dev.yml` 头注同步：迁移全链改述为 13 支 102 表（含第十三支异常件两表落定注）。

### 遗留（不变，转总控）

- 既有待办（条件必填 DB 兜底、bl_freight_band 段界唯一兜底、counted_qty 非负口径）不变；本支第 6 项结论与「条件必填 DB 兜底」待办同族，维持应用层口径至该待办有裁定为止。

## 2026-12-08 · P0007 处置数据化迁移草案 Infra 审核与落定（Infra Owner，分支 feat/infra-migration-disposal）

审核对象：`V20261208101500__add_defective_disposal.sql`（第十四支，Backend「P0007 裁定落地包」草案，决策 D0010）。**结论：审核通过，落定，无修正项打回**（落定仅改文件头注与回滚段措辞补全，DDL 与草案一字未动，机械 diff 核对一致）。本支未应用于任何共享/生产环境；曾以草案形态在本机 dev 库（fleex_dev）应用过的，落定头注变更后校验和变化，须 reset 该库后重跑全链（QA run-all 自带 reset，不受影响）。

### §8 基础审核

- **版本号唯一性与顺序**：`V20261208101500` 全目录仅此一支（机械核对），时间戳格式合规，衔接第十三支 V20261207223000 之后，无冲突；全链 14 支版本单调递增。
- **与既有迁移衔接**：新建 2 表与既有 13 支无建表重叠；三处存量扩展均按既有先例以 ALTER 换约束/改列，不动已应用迁移原文（先例：V20261206161520 扩 OUTBOUND、V20261206171131 扩 RENT）。被改约束名逐项核对与基线一致：`ck_in_return_line_disposition`（V20261206142422）、`ck_in_fee_document_source_type`（同支建、第五/七支两度换值集）、`ck_bl_fee_item_calc_variable`（V20261206171131）。
- **回滚影响**：文件文末头注已写明并经本次补全——drop 两新表 + drop `bl_fee_item.disposition_action` 列；CHECK 改回原值集前须确认无新值存量行；退件行处置列回滚映射 DISPOSE → DESTROY、null → NONE（无损）、PUTAWAY_DEFECTIVE 不变；**不可逆点如实标注**：迁移后由运营自定义处置状态写入的代码无旧枚举对应值，回滚前须逐行人工裁定，且 disposition_doc_no / disposition_destination 留痕列随回滚 drop 前应先导出留档。

### 逐项审核结论（全部认可，无修正项）

1. **两新表与实体逐列一致——认可。** `in_disposition_state` 15 列 = BaseEntity 公共 6 列（id identity 主键 / tenant_id not null / created_at、updated_at timestamptz not null / created_by、updated_by varchar(64)，与 BaseEntity 定义逐项相符）+ 实体 9 列（code varchar(32) not null / name varchar(64) not null / action_type varchar(24) not null / target_part varchar(16) not null / billing_action varchar(32) / destination_required、built_in、enabled boolean not null / sort_order integer not null）；`in_defective_disposal` 21 列 = 公共 6 列 + 实体 15 列（doc_no varchar(32) not null / inventory_id、customer_id、warehouse_id、product_id、location_id bigint not null / qty integer not null / destination varchar(128) not null / remark varchar(255) / operator varchar(64) not null / approver varchar(64) / status varchar(20) not null / requested_at timestamptz not null / executed_at timestamptz / fee_doc_no varchar(32)），列名、类型、长度、可空逐项核对无差。跨表引用一律 id 列、无 DB 外键，合全仓约定；status 的 Java 初始化默认值（PENDING_APPROVAL）不落 DB DEFAULT，与既有迁移口径一致。
2. **枚举 CHECK 值集与实体逐字一致——认可。** action_type 4 值 ↔ `DispositionState.ActionType`（PUTAWAY_POSITIVE / PUTAWAY_DEFECTIVE / RETURN_TO_MERCHANT / DISPOSE；最长 RETURN_TO_MERCHANT 18 ≤ varchar(24)）；target_part 2 值 ↔ `TargetPart`；status 3 值 ↔ `DefectiveDisposal.Status`（PENDING_APPROVAL 16 ≤ varchar(20)）；`ck_in_fee_document_source_type` 新值集 = 现行 4 值（INBOUND / RETURN / OUTBOUND / RENT）+ DEFECTIVE_DISPOSAL ↔ `FeeDocument.SourceType` 5 值，且 'DEFECTIVE_DISPOSAL' 长 18 > 原列宽 16、扩至 32 与实体 `@Column length = 32` 同步；`ck_bl_fee_item_calc_variable` 新值集 = 原 9 值 + DISPOSED_QTY / DISPOSITION_QTY ↔ `FeeItem.CalcVariable` 11 值逐字一致（DISPOSITION_QTY 15 ≤ 列宽 24）；`bl_fee_item.disposition_action` varchar(32) 与实体 `@Column length = 32` 一致。
3. **doc_no 唯一约束 + 2 条索引——采纳提议方建议，认可。** `uq_in_defective_disposal_doc_no (tenant_id, doc_no)` 与全仓单据表既定口径一致；`uq_in_disposition_state_code (tenant_id, code)` 支撑状态代码租户内唯一（服务层 resolve 按租户 + code 取行，DB 兜底防并发重复）。索引 2 条逐条对应真实查询路径：`idx_in_defective_disposal_queue (tenant_id, warehouse_id, status, created_at)` ↔ 弃置队列按仓 + 状态汇集、登记时间排序；`idx_in_defective_disposal_inventory (tenant_id, inventory_id)` ↔ 同库存行待审批去重与行处置史回查。qty 非负 CHECK `ck_in_defective_disposal_qty (qty >= 0)` 与既有先例同式（纯件数列、服务层另校验 > 0），采纳。
4. **存量映射覆盖旧枚举全集——认可（本支关键项）。** 旧 `DefectiveDisposition` 枚举与基线 CHECK 均为三值（NONE / PUTAWAY_DEFECTIVE / DESTROY），草案映射逐值覆盖无遗漏：NONE → null（与新口径「未处置 = null」同义）、DESTROY → 'DISPOSE'、PUTAWAY_DEFECTIVE 保留原值（历史留痕）。与新代码 resolve 口径兼容性逐项核对：种子态代码 `DispositionStateService.CODE_DISPOSE = "DISPOSE"` 与映射目标逐字一致；销毁三段执行后回填亦经 `findEnabledByAction(DISPOSE)` 取种子态 code 写入，同为 'DISPOSE'；PUTAWAY_DEFECTIVE 遗留行均为已处置历史行（defective_processed = true），新代码仅对未处置行按入参 code 解析，不回读遗留值作状态解析，兼容。处置列去 CHECK、放宽可空、改名 defective_disposition_code 与实体 `@Column(name = "defective_disposition_code", length = 32)`（可空 String）一致；新增 disposition_doc_no varchar(32) / disposition_destination varchar(128) 与实体两列逐项一致。

### Infra 独立复验（不引用 Backend 自报数字）

一次性 PG 16.4.0 实例（端口 15631、数据目录 /tmp/fleex-infra14-pgdata、socket /tmp，与 dev 15457 及并行批次错开；zonky 二进制不含 psql，经项目 DbTool + JDBC 文件执行器操作）：

- **空库全链 + validate**：本 worktree 构建的 fleex-app jar 以 dev+devseed profile、`SPRING_JPA_HIBERNATE_DDL_AUTO=validate`、应用端口 18031 独立实跑（库 fleex_chain）。Flyway 日志原文：`Migrating schema "public" to version "20261208101500 - add defective disposal"`、尾行 `Successfully applied 14 migrations to schema "public", now at version v20261208101500`。DbTool 巡检原文：`flyway_schema_history WHERE success` 计数 = **14**；public BASE TABLE 计数 = **105**（104 实体/集合表 + 历史表；较第十三支落定时的 103 恰 +2 本支新表）。validate 启动：`Started FleexApplication`、健康检查 UP、日志无 SchemaManagementException——全应用 validate 在含新两表与三处扩展的 14 支全链库上通过。种子装载日志原文：`[devseed] 装载完成：tenant=1 customer=5PAE001(1) customer2=5PAE002(2) customer3=5PAE003(3) warehouse=1 plan=DEV-QS-001 inbound=1 defect=3`。`scripts/dev-smoke.sh`（BASE 指向 18031）：尾行原文 `SMOKE ALL PASS`。
- **存量映射实测**（库 fleex_map：以 JDBC 逐支应用前 13 支 → 插入存量行 → 应用第十四支）：映射前回读原文 `101:NONE / 102:PUTAWAY_DEFECTIVE / 103:DESTROY`，映射后回读原文 `101:<NULL> / 102:PUTAWAY_DEFECTIVE / 103:DISPOSE`，与口径逐行相符。pg_catalog 实建核对：两新表列数 15 / 21；`in_return_line` 新列 defective_disposition_code varchar(32) 可空 + disposition_doc_no varchar(32) + disposition_destination varchar(128)，旧 CHECK `ck_in_return_line_disposition` 计数 = 0（已除）；6 条 CHECK（source_type / calc_variable / action / target / status / qty）实建定义与文件逐字相符；2 条唯一约束与 2 条索引实建在册；source_type 列宽实测 32；该库 public 表计数 = 104（无 Flyway 历史表，恰 102 + 2）。
- **新值写入与负向拦截冒烟**（同库）：source_type = 'DEFECTIVE_DISPOSAL' 费用单、calc_variable = 'DISPOSITION_QTY'（带 disposition_action）/ 'DISPOSED_QTY' 费用项、自定义代码 'GRADE_B_STOCK' 退件行、种子态行、弃置单行均写入成功；负向三例均被 DB 拦截且报错点名对应约束：qty = -1 → `ck_in_defective_disposal_qty`、action_type = 'FLY_AWAY' → `ck_in_disposition_state_action`、doc_no 重复 → `uq_in_defective_disposal_doc_no`。
- 复验后已停应用、停实例、删数据目录，环境复原；未动 ~/.m2 的 zonky PG 16.4.0；未动其余 13 支迁移一字；构建与验证均与并行批次（masterdata 测试、QA run-all）错峰执行。

### 落定处置（本批同批完成）

- 迁移文件头改为落定版并注明审核结论与复验摘要、回滚段补全不可逆点（DDL 一字未动，机械 diff 核对一致）。
- `database/migrations/README.md` 补第十四支状态行：「14 支覆盖全部 104 实体/集合表」。
- `database/schema/` 同步（§8.5）：`inbound-tables.md` 更新 in_return_line 处置列口径与 in_fee_document.source_type 值集/列宽，新增 in_disposition_state / in_defective_disposal 两节；`billing-tables.md` bl_fee_item 补 calc_variable 两新值与 disposition_action 列行。
- 本包范围外提示：`backend/fleex-app/src/main/resources/application-dev.yml` 头注仍述「13 支，102 表」，属 backend/ 目录，按本包范围纪律未动，待 Backend/总控随下一后端包顺手同步为 14 支 104 表。

### 遗留（不变，转总控）

- 既有待办（条件必填 DB 兜底、bl_freight_band 段界唯一兜底、counted_qty 非负口径）不变；本支 disposition_action「DISPOSITION_QTY 时必填」属同族状态条件语义，维持应用层校验口径（FeeItemService 已校验），不抢跑落 DB 条件 CHECK。

## 2026-12-08 · 预警模块迁移草案 Infra 审核与落定（Infra Owner，分支 feat/infra-migration15-review）

审核对象：`V20261208214500__add_warning_module_tables.sql`（第十五支，Backend「预警模块实现包（后端）」草案，P0009 / 决策 D0011）。**结论：审核通过，落定，无修正项打回**（落定仅改文件头注，DDL 与草案一字未动，机械 diff 核对：非注释行变更 = 0）。本支未应用于任何共享/生产环境；本机 dev 库如曾以草案形态应用过，落定头注变更后校验和变化，须 reset 该库后重跑全链（QA run-all 自带 reset，不受影响）。

### §8 基础审核

- **版本号唯一性与顺序**：`V20261208214500` 全目录仅此一支（机械核对），时间戳格式合规，衔接第十四支 V20261208101500 之后，无冲突；全链 15 支版本单调递增。
- **与既有迁移衔接**：新建 2 表与既有 14 支无建表重叠（既有 `platform_warning_event` 为基线支的预警事件面、与本支规则/消息两表并存不互扰，已在复验库中核见）；无存量表变更、无 ALTER，既有迁移原文一字未动。
- **回滚影响**：文件正文头注已写明——两表均为本支新建、无存量数据依赖，回滚 = drop 两表（先 message 后 rule）；无不可逆点（本支不写数据、不改存量列）。

### 逐项审核结论（全部认可，无修正项）

1. **两新表与实体逐列一致——认可。** `platform_warning_rule` 12 列 = BaseEntity 公共 6 列（id identity 主键 / tenant_id not null / created_at、updated_at timestamptz not null / created_by、updated_by varchar(64)，与 BaseEntity 定义逐项相符）+ 实体 6 列（name varchar(128) not null / remind_type varchar(24) not null / remind_target varchar(512) / conditions text not null / enabled boolean not null / last_push_at timestamptz）；`platform_warning_message` 28 列 = 公共 6 列 + 实体 22 列（rule_id bigint not null / warning_type varchar(48) not null / doc_no varchar(64) not null / doc_type varchar(32) not null / warehouse_id、customer_id bigint / summary varchar(1024) not null / warned_at timestamptz not null / status varchar(12) not null / handler_id bigint / handler_name varchar(64) / handled_at timestamptz / 作业时间戳组 7 列 timestamptz / push_status varchar(12) not null / push_error varchar(512) / pushed_at timestamptz），列名、类型、长度、可空逐项核对无差。
2. **枚举值与列宽——认可。** remind_type 2 值（SYSTEM_NOTICE 13 / WECOM_WEBHOOK 13）≤ varchar(24)；status 2 值（PENDING / HANDLED）≤ varchar(12)；push_status 4 值中最长 NOT_REQUIRED 恰 12 = varchar(12)，容纳无溢出；warning_type 取 WarningCondition 枚举名，最长 31（TRANSFER_RETURN_SIGNING_TIMEOUT / DROPSHIP_RETURN_SIGNING_TIMEOUT）≤ varchar(48)。本支不设枚举 CHECK，与实体口径一致（值集由应用层枚举封闭，与第十四支处置列去 CHECK 的数据化方向同理），认可。
3. **租户列与唯一约束口径——认可。** 两表均带 tenant_id not null 且全部索引以 tenant_id 起首，合全仓租户隔离口径；本支不新增唯一约束：规则无自然唯一键（实体无 uniqueConstraints），消息去重键（规则 × 单据 × 条件）仅对 PENDING 状态成立、属应用层口径，以非唯一索引 `idx_platform_warning_message_dedupe` 支撑而非 DB 唯一约束，与后端实现（未处理不重复、已处理可再生成）逐项相符，不抢跑落 DB 兜底（与既有待办「条件必填 DB 兜底」同族，维持应用层口径）。
4. **4 条索引与真实查询路径逐条对应——认可。** `idx_platform_warning_rule_tenant (tenant_id, enabled)` ↔ 规则列表按租户 + 启停筛选与评估扫描取启用规则；`idx_platform_warning_message_queue (tenant_id, status, warned_at)` ↔ 消息队列主筛选面（状态 + 预警时间）；`idx_platform_warning_message_dedupe (tenant_id, rule_id, doc_no, warning_type, status)` ↔ 生成前去重查（规则 × 单据 × 条件 × 状态）；`idx_platform_warning_message_push (tenant_id, rule_id, push_status)` ↔ 推送聚合按规则汇集待推送消息。跨表引用一律 id 列、无 DB 外键，合全仓约定；status / push_status 的 Java 初始化默认值（PENDING / NOT_REQUIRED）不落 DB DEFAULT，与既有迁移口径一致。

### Infra 独立复验（不引用 Backend 自报数字）

一次性 PG 16.4.0 实例（端口 15460、数据目录 /tmp/fleex-mig15-pgdata、socket /tmp/.s.PGSQL.15460、库 fleex_mig15，与共享 dev 15457 及并行批次错开；zonky 二进制不含 psql，经项目 DbTool + JDBC 操作）：

- **空库全链 + validate**：本 worktree 构建的 fleex-app jar 以 dev+devseed profile、`SPRING_JPA_HIBERNATE_DDL_AUTO=validate`、应用端口 18086 独立实跑。Flyway 日志原文：`Migrating schema "public" to version "20261208214500 - add warning module tables"`、尾行 `Successfully applied 15 migrations to schema "public", now at version v20261208214500`。DbTool 巡检原文：`flyway_schema_history WHERE success` 计数 = **15**；public BASE TABLE 计数 = **107**（106 实体/集合表 + 历史表；较第十四支落定时的 105 恰 +2 本支新表）。validate 启动：`Started FleexApplication`、健康检查 UP、日志无 SchemaManagementException——全应用 validate 在含新两表的 15 支全链库上通过。种子装载日志原文：`[devseed] 装载完成：tenant=1 customer=5PAE001(1) customer2=5PAE002(2) customer3=5PAE003(3) warehouse=1 plan=DEV-QS-001 inbound=1 defect=3`。`scripts/dev-smoke.sh`（BASE 指向 18086）：尾行原文 `SMOKE ALL PASS`（含 D0007 提交拦截两例）。
- **pg_catalog 实建核对**：`platform_warning_rule` 12 列、`platform_warning_message` 28 列，列名/类型/长度/可空与迁移文件逐字相符（information_schema 回读全列）；4 条新索引实建在册（idx_platform_warning_rule_tenant / idx_platform_warning_message_queue / idx_platform_warning_message_dedupe / idx_platform_warning_message_push），两表主键在册；无多余约束。
- 复验后已停应用、停隔离实例、删数据目录，共享 dev 环境（15457）与种子坐标文件均已复原未动；未动 ~/.m2 的 zonky PG 16.4.0；未动其余 14 支迁移一字；构建与验证与并行批次错峰执行。

### 落定处置（本批同批完成）

- 迁移文件头改为落定版并注明审核结论与复验摘要（DDL 一字未动，机械 diff 核对一致）。
- `database/migrations/README.md` 第十五支状态行改为已落定：「15 支覆盖全部 106 实体/集合表」。
- 本包范围外提示：`backend/fleex-app/src/main/resources/application-dev.yml` 头注仍述「14 支，104 表」，属 backend/ 目录，按本包范围纪律未动，待 Backend/总控随下一后端包顺手同步为 15 支 106 表。

### 遗留（不变，转总控）

- 既有待办（条件必填 DB 兜底、bl_freight_band 段界唯一兜底、counted_qty 非负口径）不变；本支消息去重「仅 PENDING 去重」属同族状态条件语义，维持应用层口径（WarningEvaluationService 已实现），不抢跑落 DB 部分唯一索引。

## 2026-12-09 · 异常件处置数据驱动化迁移草案 Infra 审核与落定（Infra Owner，分支 feat/infra-migration16-review）

审核对象：`V20261209090000__exception_parcel_disposition_data_driven.sql`（第十六支，Backend「异常件处置数据驱动化包」草案，D0010 同一模型收口）。**结论：审核通过，落定，无修正项打回**（落定仅改文件头注，DDL 与草案一字未动，机械 diff 核对：非注释行变更 = 0）。本支未应用于任何共享/生产环境；本机 dev 库如曾以草案形态应用过，落定头注变更后校验和变化，须 reset 该库后重跑全链（QA run-all 自带 reset，不受影响）。

### §8 基础审核

- **版本号唯一性与顺序**：`V20261209090000` 全目录仅此一支（机械核对），时间戳格式合规，衔接第十五支 V20261208214500 之后，无冲突；全链 16 支版本单调递增。
- **与既有迁移衔接**：无新表，3 处存量扩展全部落在第十三支（in_exception_parcel）、第十四支（in_disposition_state、in_fee_document.source_type 列宽与值集）已建结构之上，约束名逐项对得上（`ck_in_disposition_state_action`、`ck_in_exception_parcel_disposition`、`ck_in_fee_document_source_type` 均为前支原名）；既有 15 支迁移原文一字未动。本支操作顺序安全：处置列先 drop CHECK 再四值映射——映射后代码（EXC_TO_DEFECTIVE 15 字符等）均 ≤ 旧列宽 varchar(16)，在改名扩宽（→ 32）前写入不溢出。
- **回滚影响**：文件正文头注已写明三处回滚路径与**不可逆点**——迁移后由运营自定义处置状态写入的 disposition_code 无旧枚举对应值，回滚前须逐行人工裁定；disposition_destination 留痕随回滚 drop 前须先导出。认可其口径（与第十四支退件行数据化的回滚口径同族）。

### 逐项审核结论（全部认可，无修正项）

1. **① in_disposition_state 扩 scope + action_type 扩 RESTORE——认可。** 实体 `DispositionState.Scope` 枚举恰两值（RETURN_LINE 11 字符 / EXCEPTION_PARCEL 16 字符）≤ 新列 varchar(16)，实体 `@Column(nullable = false, length = 16)` 与迁移「回填 → NOT NULL → CHECK 两值」逐项相符；回填以 UPDATE 实现、未用 DB DEFAULT，合全仓「新增列不落 DB DEFAULT」先例，提议方建议采纳。action_type 新 CHECK 值集 = 第十四支四值 + RESTORE，与实体 `ActionType` 枚举五值逐字一致（最长 RETURN_TO_MERCHANT 17 ≤ 列宽 24）。既有唯一约束 `uq_in_disposition_state_code (tenant_id, code)` 不受影响：两面状态代码同租户内仍全局唯一，与两面均以 code 引用状态的应用口径相符。
2. **② in_exception_parcel 处置列数据化——认可。** 旧 CHECK 把 disposition 取值封闭为四值（TO_DEFECTIVE / DESTRUCTION / RETURNED / RESTORED）或 null，故四条 UPDATE 映射覆盖存量全集、无遗漏可能；映射目标代码与 `DispositionStateService` 懒种子常量逐字一致（EXC_TO_DEFECTIVE / EXC_DISPOSE / EXC_RETURNED / EXC_RESTORED），null 保持 null（未关闭/转认领关闭）。改名 disposition_code 并扩宽 varchar(32)、去 CHECK（取值由配置集治理，第十四支先例），与实体 `dispositionCode`（length 32、可空）逐项相符；新增 disposition_destination varchar(128) 与实体逐字相符。
3. **③ in_fee_document.source_type 扩 EXCEPTION_PARCEL——认可。** 新 CHECK 值集 = 第十四支五值 + EXCEPTION_PARCEL，与实体 `FeeDocument.SourceType` 枚举六值逐字一致；列宽已于第十四支扩至 varchar(32)，本支仅换值集，无缩宽风险；旧值集 ⊆ 新值集，存量行天然兼容。
4. **索引——认可不新增。** scope 的真实查询路径为「租户 + 适用面」取配置子集，in_disposition_state 为租户级小配置表（每租户数行量级），且既有唯一约束以 tenant_id 起首可支撑前缀过滤；不为小配置表加索引，与第十四支对同表其余列的处理一致。

### Infra 独立复验（不引用 Backend 自报数字）

一次性 PG 16.4.0 实例（端口 15462、数据目录 /tmp/fleex-mig16-pgdata、socket /tmp/.s.PGSQL.15462，与共享 dev 15457 错开；经项目 DbTool + JDBC 操作），本 worktree 构建的 fleex-app jar 实跑：

- **空库全链 + validate（库 fleex_mig16）**：dev+devseed profile、`SPRING_JPA_HIBERNATE_DDL_AUTO=validate`、应用端口 18088。Flyway 日志原文：`Successfully applied 16 migrations to schema "public", now at version v20261209090000`。DbTool 巡检原文：`flyway_schema_history WHERE success` 计数 = **16**；public BASE TABLE 计数 = **107**（106 实体/集合表 + 历史表，与第十五支落定时一致——本支无新表，表数不变）。validate 启动：`Started FleexApplication`、健康检查 UP、日志无 SchemaManagementException。种子装载日志原文：`[devseed] 装载完成：tenant=1 customer=5PAE001(1) customer2=5PAE002(2) customer3=5PAE003(3) warehouse=1 plan=DEV-QS-001 inbound=1 defect=3`。`scripts/dev-smoke.sh`（BASE 指向 18088）：尾行原文 `SMOKE ALL PASS`。pg_catalog 实建核对：scope varchar(16) NOT NULL、disposition_code varchar(32) 可空、disposition_destination varchar(128) 在册、旧列名 disposition 已不存在；三条新 CHECK 定义回读与文件逐字相符（scope 两值 / action 五值含 RESTORE / source_type 六值含 EXCEPTION_PARCEL），`ck_in_exception_parcel_disposition` 已不存在。
- **存量口径复验（库 fleex_mig16_stock）**：先以 `SPRING_FLYWAY_TARGET=20261208214500` 仅应用 15 支（ddl-auto=none），经 DbTool 以旧口径播存量行——in_disposition_state 3 行（BRAND_NEW / REPAIR_RETURN / DISPOSE，旧表无 scope 列）、in_exception_parcel 5 行（disposition 分别为 TO_DEFECTIVE / DESTRUCTION / RETURNED / RESTORED / null）、in_fee_document 1 行（source_type = INBOUND）；再全链启动（validate 口径）应用第 16 支，日志原文：`Migrating schema "public" to version "20261209090000 - exception parcel disposition data driven"`、`Successfully applied 1 migration`，validate 通过、应用启动 UP。回读逐项：3 行 scope 全 = RETURN_LINE；异常件映射 MIG16-STK-01 → EXC_TO_DEFECTIVE、02 → EXC_DISPOSE、03 → EXC_RETURNED、04 → EXC_RESTORED、05 → null 保持，disposition_destination 全 null；费用单存量行 INBOUND 完好。正向探针：以 scope = EXCEPTION_PARCEL + action_type = RESTORE 写入 EXC_RESTORED 状态行成功、以 source_type = EXCEPTION_PARCEL 写入费用单成功。负向探针：scope = 'BOGUS' 被 `ck_in_disposition_state_scope` 按名拦截、source_type = 'BOGUS_TYPE' 被 `ck_in_fee_document_source_type` 按名拦截。
- 复验后已停应用、停隔离实例、删数据目录，共享 dev 环境（15457）未动、种子坐标文件已复原；未动 ~/.m2 的 zonky PG 16.4.0；构建与验证时段无并行 surefire 占用。

### 落定处置（本批同批完成）

- 迁移文件头改为落定版并注明审核结论与复验摘要（DDL 一字未动，机械 diff 核对一致）。
- `database/migrations/README.md` 第十六支状态行改为已落定：「16 支覆盖全部 106 实体/集合表（本支无新表）」。
- `database/schema/inbound-tables.md` 同步（AGENTS.md §8.5）：in_disposition_state 节补 scope 列与 action_type 的 RESTORE 值及异常件面四内置态说明；in_fee_document source_type 行补 EXCEPTION_PARCEL。
- `backend/fleex-app/src/main/resources/application-dev.yml` 头注迁移口径同步为「16 支，106 表」（本包任务书顺手项；仅头注文字，未动任何配置项）。

### 遗留（转总控）

- **schema 文档既有缺口（第十三支遗留，非本支引入）**：`in_exception_parcel` / `in_exception_parcel_action` 两表自第十三支落定起未在 `database/schema/` 建节（inbound-tables.md 无对应章节），本包仅同步本支涉及的已建节条目；两表补节建议总控另行排期。
- 既有待办（条件必填 DB 兜底、bl_freight_band 段界唯一兜底、counted_qty 非负口径）不变。

## 2026-12-09 · 脚本竞态根治 + schema 文档补节（Infra Owner，分支 feat/infra-scripts-schema）

### 事项一：dev 自举竞态根治（QA 第 34 轮登记）

- **竞态机理**：`DevSeedRunner` 是 `ApplicationRunner`，在上下文刷新、Web 容器对外服务之后才执行，种子坐标文件（`${FLEEX_SEED_ENV_FILE:/tmp/fleex-dev-seed.env}`）在其 `run()` 末尾才写出；`scripts/dev-up.sh` 旧口径只等 actuator health UP 即返回成功，health 先于种子就绪。QA run-all 在 dev-up 返回后立即跑员工自举（bootstrap-employee），冷启动下两度止于该步。
- **修复前冷启动复现（本 worktree 实测）**：`dev-db.sh reset` + 删除坐标文件后跑旧版 `dev-up.sh --seed`，高频轮询（0.2s）实测 health 首翻 UP 在启动后 108.59s、坐标文件 112.00s 才出现（差约 3.4s）；应用日志同轮实证：`Started FleexApplication` 14:17:22.767 → Runner 开始装载 14:17:23.767 → 装载完成写坐标 14:17:26.165；而 dev-up 已于 14:17:23 以 rc=0 返回（其输出无「种子坐标：」段——返回时文件尚不存在）。
- **修复口径（仅改 `scripts/dev-up.sh`）**：`--seed` 时 health UP 后追加有界「种子就绪等待」（新增 `wait_seed_ready`）：就绪条件二者居一——① 坐标文件被本轮进程写出（mtime ≥ 本轮启动时刻，排除上一轮残留文件的假就绪）；② 租户已存在、Runner 整包跳过（应用日志含「种子整包跳过」）且坐标文件存在（该文件由建租户的那轮启动写出、坐标对现库仍有效）。等待以条件成立为退出依据（1s 轮询），上限 `SEED_WAIT_TIMEOUT`（默认 120s，可覆盖）；进程死亡立即失败、超时明示失败，均打印日志尾，不静默返回。坐标文件路径改与 Runner 同口径读 `FLEEX_SEED_ENV_FILE`。非 `--seed` 路径与 dev-db.sh 时序（pg_ctl -w + createdb 同步执行）实读无竞态，未动。
- **修复后复验（本 worktree 实测）**：冷启动（reset + 删坐标文件）连跑两次——两次 dev-up 均打印「种子就绪（本轮装载写出坐标文件）」后才返回、返回瞬间坐标文件已在（18 个坐标键），随后 `scripts/dev-smoke.sh` 两次均尾行 `SMOKE ALL PASS`；另验整包跳过路径（不 reset、租户已存在重启）：dev-up 打印「种子就绪（租户已存在、Runner 整包跳过，沿用既有坐标文件）」rc=0，应用日志同轮为整包跳过行。复验毕服务已停，dev 库保留种子态。

### 事项二：schema 文档补节（迁移第 16 支落定包遗留登记）

- **补节 5 表**：`in_exception_parcel` / `in_exception_parcel_action`（第十三支）补入 `database/schema/inbound-tables.md` 文末两节，列/约束/索引与第十三支落定 DDL + 第十六支处置列数据化（disposition_code varchar(32) 无 CHECK、disposition_destination 留痕列、四值映射）逐项一致。
- **全量核对结论**：以 dev 库实建表清单（public BASE TABLE 107 = 106 实体/集合表 + flyway_schema_history）与 schema 目录已建节表名机械 diff——除上述两表外另有 3 表同样自落定起未建节：`platform_auth_session`（第十二支）、`platform_warning_rule` / `platform_warning_message`（第十五支），已一并补节于新建 `database/schema/platform-extension-tables.md`（列/约束/索引与落定迁移逐项一致，含预警两表「枚举由应用层封闭、不落 CHECK」与去重应用层口径的如实登记）。补节后 schema 目录覆盖 106/106 实体/集合表；文档侧有而实建无的表为零。`flyway_schema_history` 为 Flyway 记账表、不属实体/集合表口径，不建节。
- `database/schema/README.md` 当前状态已同步上述补节与覆盖结论；`scripts/README.md` dev-up.sh 登记行已同步种子就绪语义。

## 2026-12-10 · 换标工作记录迁移草案 Infra 审核与落定（Infra Owner，分支 feat/infra-migration-17）

### 审核结论：通过，落定（含两项 DDL 修正，逐项登记于下）

- **衔接与版本**：`V20261210120000__add_relabel_work_record_table.sql` 时间戳版本全目录唯一，衔接第十六支 `V20261209090000` 之后；新表 `in_relabel_work_record` 一张、无存量表变更，回滚口径（drop table）成立。
- **逐列对齐**：DDL 17 列与 `RelabelWorkRecord` 实体（含 `BaseEntity` 六列）逐项核对——id identity 主键、tenant_id/created_at/updated_at 非空、created_by/updated_by varchar(64)、doc_no varchar(32) 非空、五 id 列 bigint 非空、new_fnsku/new_fnsku_barcode varchar(64) 可空、planned_qty/completed_qty integer 非空、status varchar(16) 非空且 CHECK 四值（PENDING/TO_PICK/PROCESSING/COMPLETED）与枚举逐字相符；4 条索引（队列/来源回查/行守卫/客户读面）与查询面对应，保留。实体侧零改动。
- **落定修正①（补 doc_no 唯一约束）**：草案缺 `(tenant_id, doc_no)` 唯一约束。全部既有单据表均有此约束落 DB 兜底（`uq_in_inbound_order_doc_no`、`uq_in_putaway_order_doc_no`、`uq_in_fee_document_doc_no`、`uq_in_claim_order_doc_no`、`uq_in_return_order_doc_no`、`uq_out_outbound_order_doc_no`、`uq_out_wave_order_doc_no`、`uq_in_exception_parcel_doc_no`、`uq_in_defective_disposal_doc_no` 等），第十三支落定时 Infra 亦将「doc_no 唯一约束落 DB」列为采纳项；FRST 号由序列表生成、应用层不重号，但 DB 兜底不得独缺。补 `uq_in_relabel_work_record_doc_no unique (tenant_id, doc_no)`。
- **落定修正②（补件数 CHECK）**：实体口径明载守卫——plannedQty ≥ 1（建单守卫，schema 文档同载）、completedQty ∈ [0, plannedQty]（完成录入区间）——草案无 DB 兜底。按第十三支 qty 非负 CHECK 同例补两条：`ck_in_relabel_work_record_planned_qty (planned_qty >= 1)`、`ck_in_relabel_work_record_completed_qty (completed_qty >= 0 and completed_qty <= planned_qty)`。除此两项外 DDL 与草案一字未动（机械 diff 核对：非注释行仅约束区新增 4 行——唯一约束 1 行 + 件数 CHECK 3 行——及 status CHECK 行尾逗号，其余为头注/字段注修订）。

### 独立复验（一次性 PG 16.4 实例，端口 15489，与 QA39 后端回归错峰）

- **空库全链（库 fleex_mig17）**：dev+devseed profile、`SPRING_JPA_HIBERNATE_DDL_AUTO=validate`、应用端口 18089。Flyway 日志原文：`Successfully applied 17 migrations to schema "public", now at version v20261210120000`。DbTool 巡检原文：`flyway_schema_history WHERE success` 计数 = **17**；public BASE TABLE 计数 = **108**（107 实体/集合表 + 历史表）。validate 启动：`Started FleexApplication`、健康检查 UP、日志无 SchemaManagementException。种子装载日志原文：`[devseed] 装载完成：tenant=1 customer=5PAE001(1) customer2=5PAE002(2) customer3=5PAE003(3) warehouse=1 plan=DEV-QS-001 inbound=1 defect=3`。`scripts/dev-smoke.sh`（BASE 指向 18089）：尾行原文 `SMOKE ALL PASS`。
- **pg_catalog 实建核对**：`in_relabel_work_record` 17 列（名/类型/列宽/可空）与落定文件逐项相符；约束 5 条回读原文——PK、`uq_in_relabel_work_record_doc_no :: UNIQUE (tenant_id, doc_no)`、`ck_in_relabel_work_record_status`（四值）、`ck_in_relabel_work_record_planned_qty :: CHECK ((planned_qty >= 1))`、`ck_in_relabel_work_record_completed_qty :: CHECK (((completed_qty >= 0) AND (completed_qty <= planned_qty)))`；索引 6 条（4 条命名索引 + pkey + 唯一索引）全数在册。
- **约束探针（直插实测）**：正向行写入成功；同租户同 doc_no 重插被 `uq_in_relabel_work_record_doc_no` 以 23505 按名拦截；异租户同 doc_no 写入成功（租户内唯一口径正确）；status='BOGUS' 被 `ck_in_relabel_work_record_status` 按名拦截；planned_qty=0 被 `ck_in_relabel_work_record_planned_qty` 按名拦截；completed_qty(6) > planned_qty(5) 被 `ck_in_relabel_work_record_completed_qty` 按名拦截。
- **存量升级路径（库 fleex_mig17_stock）**：先以 `SPRING_FLYWAY_TARGET=20261209090000` 仅应用 16 支（ddl-auto=none）+ devseed 装载，回读基线 `16 flyway, 107 tables, 3 customers, 1 inbound`；再全链启动（validate 口径），日志原文：`Migrating schema "public" to version "20261210120000 - add relabel work record table"`、`Successfully applied 1 migration`，validate 通过、应用启动 UP、种子整包跳过；回读 `17 flyway, 108 tables, 3 customers, 1 inbound, 0 relabel rows`——存量数据完好、新表就位。
- 复验后已停应用、停隔离实例，数据目录待删；共享 dev 环境（15457）与共享种子坐标文件未动（本轮种子坐标走独立文件）；未动 ~/.m2 的 zonky PG 16.4.0。

### 落定处置（本批同批完成）

- 迁移文件头改为落定版并注明审核结论、两项落定修正与复验摘要；字段注同步补约束兜底一行、回滚注措辞同步。
- `database/migrations/README.md` 第十七支状态行改为已落定：「17 支覆盖全部 107 实体/集合表」。
- `database/schema/inbound-tables.md` 本表节去草案注、补约束行；`database/schema/README.md` 状态行同步覆盖口径 107 表。
- `backend/fleex-app/src/main/resources/application-dev.yml` 头注迁移口径同步为「17 支，107 表」（仅头注文字，未动任何配置项）。

### 遗留（转总控）

- 本机共享 dev 库（fleex_dev）如曾以草案形态应用过第十七支，落定后校验和变化，须 `scripts/dev-db.sh reset` 后重跑全链（QA run-all 自带 reset，不受影响）。
- 既有待办（条件必填 DB 兜底、bl_freight_band 段界唯一兜底、counted_qty 非负口径）不变。

## 2026-12-10 · 公告模块迁移草案 Infra 审核与落定（Infra Owner，分支 infra/migration-18-finalize）

### 审核结论：通过，落定（含一项 DDL 修正，逐项登记于下）

- **衔接与版本**：`V20261210130000__announcement_module_fields.sql` 时间戳版本全目录唯一，衔接第十七支 `V20261210120000` 之后；存量表 `platform_announcement` 补四列 + 新表两张（`platform_announcement_target` / `platform_announcement_ack`），无既有列变更，回滚口径（drop 两新表 + drop 四列与两 CHECK）成立。
- **逐列对齐（补列）**：push_system varchar(16) 非空 DEFAULT 'OMS'、audience varchar(16) 非空 DEFAULT 'ALL' + CHECK 两值（ALL / SPECIFIC 与 `Announcement.Audience` 枚举逐字相符）、permanent boolean 非空 DEFAULT false、attachments text 可空——与 `Announcement` 实体逐项一致（pushSystem length 16 非空固定 OMS、audience 枚举 STRING length 16 非空默认 ALL、permanent boolean 非空默认 false、attachmentsJson 列名 `attachments` + columnDefinition text 可空）。存量回填口径认可：push_system 恒 OMS（旧口径唯一档）、audience 恒 ALL（旧服务层无受众概念、发布即全员可见，与旧行为等价）、permanent 恒 false、attachments 恒 null（读面按空集解析）。
- **逐列对齐（target 表）**：announcement_id / customer_id 两列均 bigint 非空，主键 (announcement_id, customer_id)——与 `Announcement.targetCustomerIds` 的 `@ElementCollection` + `@CollectionTable(platform_announcement_target)` 形态一致；集合表无 tenant_id 列（同基线集合表 `platform_employee_visible_customers` 先例，租户定界经公告主表）；主键即集合语义的唯一兜底（集合内同一客户不重复落行），保留。索引 `idx_platform_announcement_target_customer`（customer_id）与 OMS 可见性反查路径对应，保留。
- **逐列对齐（ack 表）**：10 列（BaseEntity 六列 + announcement_id bigint 非空 / account varchar(64) 非空 / customer_id bigint 非空 / confirmed_at timestamptz 非空）与 `AnnouncementAck` 实体逐项一致；唯一约束 `uq_platform_announcement_ack (tenant_id, announcement_id, account)` 名称与列集同实体 `@UniqueConstraint` 逐字相符（账号维度防重复落痕的 DB 兜底，认可）；索引 `idx_platform_announcement_ack_account`（tenant_id, account）与待确认集计算路径对应，保留。实体侧零改动。
- **附件元数据列形态**：attachments 为 text 文本列存 JSON 元数据（`[{fileName, extension, sizeBytes}]`，编解码 `AnnouncementAttachmentsCodec`）；扩展名白名单 / 单个 ≤10MB / 每条 ≤10 个的规格校验在服务层（批次 Y §五实测口径），DB 层不落 CHECK（JSON 内容校验非 DB 兜底范围，与第十五支 conditions JSON 文本列同口径）；文件本体存储不在本模块范围，认可。
- **落定修正①（补 push_system 值域 CHECK）**：草案缺 push_system 的 DB 兜底。P0010 定案推送系统唯一档（OMS）、实体固定落值不可改且 `SaveCommand` 无此入参、服务层永不写他值——属业务不变量，按第十七支「实体口径明载的不变量落 DB 兜底」同例补 `ck_platform_announcement_push_system check (push_system = 'OMS')`（同表 status / audience 两 CHECK 亦为此口径）。除此一项外 DDL 与草案一字未动（机械 diff 核对：非注释行仅 ALTER 区新增 CHECK 1 行及前行行尾逗号，其余为头注修订）。

### 独立复验（一次性 PG 16.4 实例，端口 15491，与共享 dev 15457 及其他在跑工作错峰隔离）

- **空库全链（库 fleex_mig18）**：dev+devseed profile、`SPRING_JPA_HIBERNATE_DDL_AUTO=validate`、应用端口 18091。Flyway 日志原文：`Successfully applied 18 migrations to schema "public", now at version v20261210130000`。DbTool 巡检原文：`flyway_schema_history WHERE success` 计数 = **18**；public BASE TABLE 计数 = **110**（109 实体/集合表 + 历史表）。validate 启动健康检查 UP、日志无 SchemaManagementException。种子装载日志原文：`[devseed] 装载完成：tenant=1 customer=5PAE001(1) customer2=5PAE002(2) customer3=5PAE003(3) warehouse=1 plan=DEV-QS-001 inbound=1 defect=3`。`scripts/dev-smoke.sh`（BASE 指向 18091、种子坐标走独立文件）：尾行原文 `SMOKE ALL PASS`。
- **pg_catalog 实建核对**：`platform_announcement` 14 列（基线 10 + 新 4；新列类型/可空/默认值逐项回读：push_system varchar(16) 非空 DEFAULT 'OMS'、audience varchar(16) 非空 DEFAULT 'ALL'、permanent boolean 非空 DEFAULT false、attachments text 可空）；`platform_announcement_target` 2 列均非空；`platform_announcement_ack` 10 列逐项相符。约束回读原文——announcement：`ck_platform_announcement_status`（三值，基线）、`ck_platform_announcement_audience :: CHECK (((audience)::text = ANY ((ARRAY['ALL','SPECIFIC'])::text[])))`、`ck_platform_announcement_push_system :: CHECK (((push_system)::text = 'OMS'::text))`、PK；target：`platform_announcement_target_pkey :: PRIMARY KEY (announcement_id, customer_id)`；ack：PK + `uq_platform_announcement_ack :: UNIQUE (tenant_id, announcement_id, account)`。索引 6 条（announcement PK、target PK + `idx_platform_announcement_target_customer`、ack PK + 唯一索引 + `idx_platform_announcement_ack_account`）全数在册。
- **约束探针（直插实测）**：正向公告行写入成功且四列默认值回读 `OMS | ALL | f | null`；audience='BOGUS' 被 `ck_platform_announcement_audience` 按名拦截；push_system='WMS' 被 `ck_platform_announcement_push_system` 按名拦截；target 同 (announcement_id, customer_id) 重插被 `platform_announcement_target_pkey` 按名拦截；ack 同 (tenant_id, announcement_id, account) 重插被 `uq_platform_announcement_ack` 按名拦截、异账号同公告写入成功（账号维度口径正确）。
- **存量升级路径（库 fleex_mig18_stock）**：先以 `SPRING_FLYWAY_TARGET=20261210120000` 仅应用 17 支（ddl-auto=none）+ devseed 装载，回读基线 `17 flyway, 108 tables`，并以旧口径列集直插一行已发布公告（legacy-stock-ann）；再全链启动（validate 口径），日志原文：`Migrating schema "public" to version "20261210130000 - announcement module fields"`、`Successfully applied 1 migration`，validate 冷启通过、应用启动 UP、种子整包跳过；回读 `18 flyway, 110 tables, 3 customers`，存量公告行四列回填回读原文 `1 | legacy-stock-ann | PUBLISHED | OMS | ALL | f | null`——存量数据完好、回填形态正确。
- 复验后已停应用、停隔离实例并删除其数据目录；共享 dev 环境（15457）与共享种子坐标文件未动（本轮种子坐标走独立文件）；未动 ~/.m2 的 zonky PG 16.4.0。落定当日另只读实查共享 dev 库 flyway_schema_history：仅至第十七支（V20261210120000），第十八支未曾以草案形态应用，无校验和冲突、无需 reset。

### 落定处置（本批同批完成）

- 迁移文件头改为落定版并注明审核结论、一项落定修正与复验摘要；第 1 节字段注同步补值域兜底一行。
- `database/migrations/README.md` 第十八支状态行改为已落定：「18 支覆盖全部 109 实体/集合表」。
- `database/schema/platform-extension-tables.md` 公告两节去草案注、文件头对应迁移行补第十八支（标题口径同步为会话 / 预警 / 公告）；`database/schema/platform-masterdata-baseline-tables.md` 公告行注记改「第十八支（已落定）」并补两 CHECK 口径；`database/schema/README.md` 状态行同步覆盖口径 109 表。
- `backend/fleex-app/src/main/resources/application-dev.yml` 头注迁移口径同步为「18 支，109 表」（仅头注文字，未动任何配置项）。

### 遗留（转总控）

- 任一环境（非本机共享 dev 库，已实查未应用）如曾以草案形态应用过第十八支，落定后校验和变化，须 `scripts/dev-db.sh reset` 后重跑全链（QA run-all 自带 reset，不受影响）。
- 既有待办（条件必填 DB 兜底、bl_freight_band 段界唯一兜底、counted_qty 非负口径）不变。

## 2026-12-10 · DB 完整性兜底补强包：第十九支迁移草案提出与自验（Infra Owner，分支 infra/db-integrity-backstops）

### 草案状态：已提出 + 自验通过，**未落定**（落定审核按惯例另轮进行；落定前不应用于任何共享环境）

第十九支 `V20261210170000__add_db_integrity_backstops.sql`：无新表、无列变更，只加约束 6 条，DDL 前置存量断言检查段（逐项点名、违反即 RAISE EXCEPTION 明示项名与违反组数、不修正存量；断言先于全部 DDL，失败不落半成品）。版本号全目录唯一、衔接第十八支 `V20261210130000` 之后。

### 逐项实读结论表（表/列/现行约束/服务层校验点 → 结论）

| # | 项 | 现状实读 | 结论 |
|---|---|---|---|
| 1 | counted_qty 非负 | `inv_stocktake_line.counted_qty` 可空整数、无 CHECK；服务层 `InventoryService.submitStocktake` 已拦 counted < 0（第 487 行）；第四支曾明示「待 Backend 口径确认暂不抢跑」 | **落兜底**：`ck_inv_stocktake_line_counted_qty_nonneg (counted_qty >= 0)`，NULL 未盘照旧通过；diff_qty 盘亏合法为负，不纳入 |
| 2 | 方案编码唯一 | `bl_pricing_plan.code` 无 DB 唯一；**且服务层 `PricingPlanService.createPlan` 亦无查重**（编码请求方传入、控制器仅 @NotBlank）——实为双缺，比登记前提更弱 | **落兜底**：`uq_bl_pricing_plan_code (tenant_id, code)`；服务层配合点交 Backend（见下「需要谁接什么」），DB 兜底单独不闭环 |
| 3a | 仓租表唯一 | `bl_plan_rent_table` 无 (plan_id, inventory_type) 唯一；读面 Optional findBy…（假设至多一行）、写面 find-or-create，并发双写可落双行使读面抛错 | **落兜底**：`uq_bl_plan_rent_table_plan_type (tenant_id, plan_id, inventory_type)` |
| 3b | 仓租档唯一 | `bl_plan_rent_tier` 无 (rent_table_id, age_from_day) 唯一；费率命中按 ageFromDay 排序 findFirst containsAge，同起始日两档命中不确定。单元格表 tier_rate 已有 (tenant_id, tier_id, month) 唯一，不在范围 | **落兜底**：`uq_bl_plan_rent_tier_table_from (tenant_id, rent_table_id, age_from_day)` |
| 4 | 分档段界唯一 | `bl_freight_band` 段以 end_weight 为唯一键界（段=(上一段 end, 本段 end]）、无独立起止列对；第七支文件头「评审发现 1」登记仅应用层保证（导入严格递增 + 全量替换先删后插；模板→物流费拷贝先删后拷） | **落兜底**：`uq_bl_freight_band_owner_zone_end (tenant_id, owner_type, owner_id, zone_code, end_weight)`；区间排斥约束不适用（无区间列对），end_weight 唯一即段界唯一完整表达，不强行造约束 |
| 5 | 省州费率行唯一 | `bl_surcharge_province_rate` 无 (surcharge_id, province) 唯一；`FreightService.saveSurcharge` 只校验非空不去重，计费命中 stream findFirst 等值取行，同省两行命中不确定；写面先删后插 | **落兜底**：`uq_bl_surcharge_province_rate_surcharge_province (tenant_id, surcharge_id, province)`（varchar 精确等值，与 String.equals 口径一致） |

### 自验（隔离 PG 16.4 实例，端口 15493，与共享 dev 15457 错峰；JDBC 直应迁移文件，非 Flyway 运行时——断言段先于 DDL 的设计使失败形态与 Flyway 事务口径等价）

- **空库全链**：空库按文件名序直应 19 支全数成功（无一失败），public BASE TABLE = 109（JDBC 直应无 flyway_schema_history 表；经应用 Flyway 口径为 110，表数口径不变）。pg_catalog 回读六约束定义原文与草案逐字相符：`ck_inv_stocktake_line_counted_qty_nonneg :: CHECK ((counted_qty >= 0))`、`uq_bl_pricing_plan_code :: UNIQUE (tenant_id, code)`、`uq_bl_plan_rent_table_plan_type :: UNIQUE (tenant_id, plan_id, inventory_type)`、`uq_bl_plan_rent_tier_table_from :: UNIQUE (tenant_id, rent_table_id, age_from_day)`、`uq_bl_freight_band_owner_zone_end :: UNIQUE (tenant_id, owner_type, owner_id, zone_code, end_weight)`、`uq_bl_surcharge_province_rate_surcharge_province :: UNIQUE (tenant_id, surcharge_id, province)`。
- **约束探针（直插实测，逐项）**：① counted_qty=-1 被 ck 按名拦截（23514），null 与 0 放行；② 同租户同 code 被 uq 按名拦截（23505），异租户同 code 放行；③a 同 (plan, PRODUCT) 被拦截、异类型 BOX 放行；③b 同 (table, age_from_day=1) 被拦截、31 放行；④ end_weight 10.500 与已存 10.5 被拦截（numeric 相等语义成立）、异分区/异 owner_type 放行；⑤ 同 (surcharge, CA) 被拦截、异省 NY 放行。
- **存量升级路径（库 fleex_mig19_stock）**：先直应 18 支 + 直插合法存量行（方案 1、仓租表 1、仓租档 1、分档 1、省州行 1、盘点行 2 含 counted null 与 7），再应第十九支成功；回读存量计数 1/1/1/1/2 完好。
- **前置断言负向（库 fleex_mig19_dirty）**：18 支 + 同租户同 code 方案 2 行，应第十九支时 DO 块按名抛错（项 [2 方案编码唯一]、违反组数 1），应后回读新约束计数 0——断言先于 DDL、失败不落半成品。
- 验后已停隔离实例并删除数据目录；共享 dev 环境（15457）未动、第十九支未应用于任何共享环境；未动 ~/.m2 的 zonky PG 16.4.0（本轮二进制取自 tools/pg16.4.0 与 zonky jar 解压件，仅读）。

### 本批同步落盘

- 新增迁移草案文件（头注含逐项结论、存量前置口径、回滚逐条）。
- `database/migrations/README.md` 第十九支条目（草案标注）；`database/schema/` 三文件对应节草案注（inventory counted_qty 行、billing 方案编码/仓租表/仓租档、freight 分档/省州行）+ schema README 状态行同步。
- `application-dev.yml` 头注**不动**：其口径为已应用迁移（18 支 / 109 表），第十九支落定后再同步（同历轮落定处置）。

### 需要谁接什么（服务层配合点，本包未改 backend/ 代码）

- **Backend 接（配合第十九支落定）**：现行 `GlobalExceptionHandler` 无 `DataIntegrityViolationException` 翻译，六约束任一撞库将回 500。按仓内既有先例（`FreightService` 对 bl_plan_freight 唯一约束的显式守卫注「禁止撞库回 500」）逐项补服务层前置校验/翻译：① **方案编码查重缺失为实缺口**——`PricingPlanService.createPlan` 需补同租户 code 查重、撞码回 409 `DUPLICATE_CODE`（ErrorCode 已有此码且 GlobalExceptionHandler 已映射 409）；② 仓租档保存（`RentService.saveRentTable`）请求内 age_from_day 重复的前置校验回 400 原文；③ 省州费率保存（`FreightService.saveSurcharge`）请求内 province 重复的前置校验回 400 原文；④ 分档导入已有严格递增校验、拷贝为先删后拷，竞态残窗（同归属并发双写）如需闭环可评估在 FreightService 层补翻译，优先级低；⑤ counted_qty 服务层已有拦截，无需配合。
- **总控/Infra（下一轮）接**：第十九支落定审核（独立复验：空库全链 + validate 冷启 + devseed + dev-smoke、存量升级路径复测），落定后同步 yml 头注与 schema 草案注去注转正；Backend 配合项可与落定同批或先行，不互相阻塞（草案未应用期间服务层行为不变）。

## 2026-12-10 · DB 完整性兜底第十九支迁移 Infra 审核与落定（Infra Owner，分支 infra/migration-19-finalize）

### 审核结论：通过，落定（无 DDL 修正——DDL 与草案一字未动）

- **衔接与版本**：`V20261210170000__add_db_integrity_backstops.sql` 时间戳版本全目录唯一，衔接第十八支 `V20261210130000` 之后；无新表、无列变更，只加约束 6 条 + DDL 前置存量断言检查段，回滚口径（逐条 drop constraint）成立。
- **落定修正：无**。机械 diff 核对：本轮对迁移文件的全部修改仅限注释行（头注转落定 + 第 2 项服务层配合注记更新），非注释行差异为 0——DO 断言段与 6 条 ALTER 与草案逐字一致，不适用第十七/十八支「不变量补兜底」类修正（六约束本身即兜底全集，草案自验结论经本轮独立复验逐项重证）。
- **服务层配合闭环确认**：草案条目登记的 Backend 配合点已由「完整性兜底服务层配合包」（backend/README §70，后端 591）先行合入——方案编码前置查重（409 DUPLICATE_CODE）、仓租档/省州行请求内重复前置校验（400 原文）、`GlobalExceptionHandler` 的 `DataIntegrityViolationException` 翻译层承接六约束撞库残窗。本轮以真实撞库集成实证闭环（见下），草案条目「需要谁接什么」的 Backend 项与总控/Infra 落定项至此全数销项。

### 独立复验（一次性 PG 16.4 实例，端口 15495，与共享 dev 15457 及其他在跑工作错峰隔离；应用端口 18095，种子坐标走独立文件）

- **空库全链（库 fleex_mig19）**：dev+devseed profile、`SPRING_JPA_HIBERNATE_DDL_AUTO=validate`。Flyway 日志原文：`Successfully applied 19 migrations to schema "public", now at version v20261210170000`。DbTool 巡检原文：`flyway_schema_history WHERE success` 计数 = **19**；public BASE TABLE 计数 = **110**（109 实体/集合表 + 历史表，本支无新表、表数不变）。validate 启动健康检查 UP、日志无 SchemaManagementException。种子装载日志原文：`[devseed] 装载完成：tenant=1 customer=5PAE001(1) customer2=5PAE002(2) customer3=5PAE003(3) warehouse=1 plan=DEV-QS-001 inbound=1 defect=3`。`scripts/dev-smoke.sh`（BASE 指向 18095）：尾行原文 `SMOKE ALL PASS`。
- **pg_catalog 实建核对**：六约束定义回读原文与草案逐字相符——`ck_inv_stocktake_line_counted_qty_nonneg :: CHECK ((counted_qty >= 0))`、`uq_bl_pricing_plan_code :: UNIQUE (tenant_id, code)`、`uq_bl_plan_rent_table_plan_type :: UNIQUE (tenant_id, plan_id, inventory_type)`、`uq_bl_plan_rent_tier_table_from :: UNIQUE (tenant_id, rent_table_id, age_from_day)`、`uq_bl_freight_band_owner_zone_end :: UNIQUE (tenant_id, owner_type, owner_id, zone_code, end_weight)`、`uq_bl_surcharge_province_rate_surcharge_province :: UNIQUE (tenant_id, surcharge_id, province)`。
- **约束探针（直插实测，逐项复跑）**：① counted_qty=-1 被 ck 按名拦截（23514），null 与 0 放行；② 同租户同 code 被 uq 按名拦截（23505），异租户同 code 放行；③a 同 (plan, PRODUCT) 被拦截、异类型 BOX 放行；③b 同 (table, age_from_day=1) 被拦截、31 放行；④ end_weight 10.500 与已存 10.5 被拦截（numeric 相等语义成立）、异分区 Z2 / 异 owner_type FREIGHT 放行；⑤ 同 (surcharge, CA) 被拦截、异省 NY 放行。六路拦截 + 全部放行腿与草案自验结论一致。
- **存量升级路径（库 fleex_mig19_stock）**：先以 `--spring.flyway.target=20261210130000` 仅应用 18 支 + devseed 装载，再直插合法存量行（方案 1、仓租表 1、仓租档 1、分档 1、省州行 1、盘点行 2 含 counted null 与 7）；再全链启动（validate 口径），日志原文：`Migrating schema "public" to version "20261210170000 - add db integrity backstops"`、`Successfully applied 1 migration`，validate 冷启通过、应用启动 UP、种子整包跳过；回读 `19 flyway, 110 tables`，存量计数 1/1/1/1/1/2 完好。
- **前置断言负向（库 fleex_mig19_dirty）**：18 支 + 同租户同 code 方案 2 行，全链启动时 Flyway 日志原文：`Migration of schema "public" to version "20261210170000 - add db integrity backstops" failed! Changes successfully rolled back.`，异常原文含 DO 块点名信息：`第十九支前置检查失败[2 方案编码唯一]：bl_pricing_plan 存在 1 组同租户同 code 重复，请先行清理后重跑`；应后回读：flyway success 计数仍 18、六约束计数 0——断言先于 DDL、失败不落半成品。
- **真实撞库集成（落定环境闭环实证）**：空库全链应用（fleex_mig19，含第十九支与 §70 翻译层）运行中，经 REST `POST /api/omp/pricing-plans` 建方案 `MIG19-PROBE-001`（2028 时段避种子方案重叠）第一份回 HTTP 200 建成（id=3）；同码第二份回 **HTTP 409**，响应原文 `{"code":"DUPLICATE_CODE","message":"方案编码在该租户内已存在: MIG19-PROBE-001","data":null}`——业务原文而非 500。注记口径：顺序第二份由服务层前置查重拦截（§70 定案路径）；DB 约束 + 翻译层承接的是并发竞态残窗，已由 §70 单测 `DataIntegrityTranslationTest` 9 例钉住，本轮 REST 实证的是落定环境下端到端可观察契约（409 DUPLICATE_CODE）成立。
- 复验后已停应用、停隔离实例并删除其数据目录；共享 dev 环境与共享种子坐标文件未动（本轮种子坐标走独立文件）；未动 ~/.m2 的 zonky PG 16.4.0。
- **共享 dev 库处置实查（只读）**：落定当日实查本机共享 dev 库——其数据目录 `/tmp/fleex-dev-pgdata` 在本环境**不存在**（本轮开始时即不存在），共享 dev PG 未运行、无 flyway_schema_history 可查；且草案自验口径为 JDBC 直应隔离库、从未经 Flyway 应用于任何环境——结论：第十九支未曾以草案形态应用到共享 dev 库，**无校验和冲突、无需 reset**。过程注记：本轮中途一次 dev-db.sh 调用漏传 DEV_PGDATA 曾对默认路径 initdb 出一个空数据目录（服务器因端口冲突未起、无 fleex_dev 库、无任何迁移应用），发现后已即行删除、恢复本轮开始时状态，如实登记于此。

### 落定处置（本批同批完成）

- 迁移文件头改为落定版并注明审核结论、无落定修正与复验摘要；第 2 项注记同步服务层配合已闭环口径（DDL 一字未动，机械 diff 非注释行差异为 0 已核）。
- `database/migrations/README.md` 第十九支条目改为已落定：「19 支覆盖全部 109 实体/集合表（本支无新表，表数不变）」。
- `database/schema/inventory-tables.md` counted_qty 行、`database/schema/billing-tables.md` 方案编码段 / 仓租表行 / 仓租档行、`database/schema/freight-tables.md` 分档段 / 省州行段去草案注转正（其中方案编码段同步服务层配合已闭环口径，替换草案期「服务层无查重」旧注记）；`database/schema/README.md` 状态行同步第十九支落定、覆盖表数不变（109）。
- `backend/fleex-app/src/main/resources/application-dev.yml` 头注迁移口径同步为「19 支，109 表」（仅头注文字，未动任何配置项）。

### 遗留（转总控）

- 任一其他环境如曾以草案形态应用过第十九支，落定后校验和变化（本轮仅头注修订），须 `scripts/dev-db.sh reset` 后重跑全链（QA run-all 自带 reset，不受影响）；本机共享 dev 库经实查未应用（见上），无此处置。
- 既有待办不变。

## 2026-12-11 · P0011 员工责任绑定第二十支迁移 Infra 审核与落定（Infra Owner，分支 feat/infra-mig20-finalize）

### 审核结论：通过，落定（含五项 CHECK 兜底修正，逐项登记于下）

- **衔接与版本**：`V20261211100000__add_employee_responsibility_binding.sql` 时间戳版本全目录唯一，衔接第十九支 `V20261210170000` 之后；存量表补两列（`platform_employee.superior_employee_id`、`platform_tenant.responsibility_fallback_employee_id`，均 bigint 可空）+ 新表三张（`platform_employee_customer_binding` / `platform_employee_customer_binding_change` / `platform_responsibility_vacuum_todo`）+ 6 条索引（草案登记误写 5 条，实数订正：上级 1 + 绑定员工维 1 + 变更客户/批次 2 + 待办责任人/状态 2）。回滚口径（drop 三新表 + drop 两列）成立；既有 19 支迁移原文一字未动。
- **逐列对齐**：两补列与 `Employee.superiorEmployeeId`、`Tenant.responsibilityFallbackEmployeeId` 逐项一致（Long / bigint / 可空，null 分别表示未设上级、尚未指定兜底）。三新表与实体（含 BaseEntity 六列）逐项一致——binding 8 列（customer_id / employee_id 均 bigint 非空，唯一约束名与列集同实体 `@UniqueConstraint` 逐字相符）；change 12 列（customer_id 非空、from/to 可空、trigger_type varchar(32) 非空且五值与 `Trigger` 枚举逐字相符、transfer_batch_no / operator_account varchar(64) 可空）；todo 14 列（employee_id 非空、customer_id / warehouse_id 可空、dimension varchar(24) 三值、reason varchar(512) 非空、status varchar(16) 两值、resolved_by varchar(64) / resolved_at timestamptz 可空）。跨表引用一律 id 列、无 FK，合全仓约定；实体侧零改动。员工禁用状态值域已有基线 `ck_platform_employee_status (ENABLED / DISABLED)`，本支不重复落。
- **存量口径认可**：上级与兜底均空起步、绑定三表空起步，不按 createdBy / 销售客服代表等痕迹推断回填（P0011 定案）；未绑定客户为显式状态、由管理员补绑。新增列不落 DB DEFAULT，合全仓先例。
- **落定修正①（上级非本人 CHECK）**：补 `ck_platform_employee_superior_not_self (superior_employee_id is null or superior_employee_id <> id)`。服务层已拦自指，属单行不变量，按第十七/十八支同例落 DB 兜底；防环为跨行语义、指派时启用为跨表状态语义，维持服务层。
- **落定修正②（绑定变更形状 CHECK）**：补 `ck_platform_employee_customer_binding_change_shape`——MANUAL_BIND 须 from 空 / to 非空 / 无批次号，MANUAL_REBIND 须 from/to 非空且相异 / 无批次号，MANUAL_UNBIND 须 from 非空 / to 空 / 无批次号，DISABLE_TRANSFER / EMERGENCY_DISABLE_TRANSFER 须 from/to 非空且相异且批次号非空白。五种形状与服务层 `recordChange` 全部调用点逐一对应，留痕表只增不改、形状错行事后不可纠，落 DB 兜底。
- **落定修正③（真空待办目标形状 CHECK）**：补 `ck_platform_responsibility_vacuum_todo_target`——VISIBLE_CUSTOMER 须 customer_id 非空且 warehouse_id 空；WMS_WAREHOUSE / OMP_WAREHOUSE 须 warehouse_id 非空（customer_id 可空作在途客户上下文，与服务层不可达仓待办的双落点形态一致）。异常必有落点，目标缺失的待办不可出清，落 DB 兜底。
- **落定修正④（真空待办原因非空白 CHECK）**：补 `ck_platform_responsibility_vacuum_todo_reason (btrim(reason) <> '')`。P0011 紧急停用必填原因、服务层已拦空/空白，reason 列非空仅挡 null，空白串须 DB 兜底补齐。
- **落定修正⑤（真空待办出清一致性 CHECK）**：补 `ck_platform_responsibility_vacuum_todo_resolution`——PENDING 须 resolved_by / resolved_at 均空，RESOLVED 须二者非空且 resolved_by 非空白。与服务层 resolve 写入形态逐项对应。
- 除上述五项外 DDL 与草案一字未动（机械 diff 核对：非注释行仅五条 CHECK 新增行及相邻行尾逗号，其余为头注修订）。形状类 CHECK 均以「枚举域外值放行」写法与既有枚举 CHECK 正交，非法枚举值仍由枚举 CHECK 按名拦截（探针实证）。

### 独立复验（一次性 PG 16.4 实例，端口 15497，与共享 dev 15457 错峰隔离；应用端口 18097，种子坐标走独立文件）

- **空库全链（库 fleex_mig20）**：dev+devseed profile、`SPRING_JPA_HIBERNATE_DDL_AUTO=validate`。Flyway 日志原文：`Successfully applied 20 migrations to schema "public", now at version v20261211100000`。DbTool 巡检原文：`flyway_schema_history WHERE success` 计数 = **20**；public BASE TABLE 计数 = **113**（112 实体/集合表 + 历史表）。validate 启动健康检查 UP、日志无 SchemaManagementException。种子装载日志原文：`[devseed] 装载完成：tenant=1 customer=5PAE001(1) customer2=5PAE002(2) customer3=5PAE003(3) warehouse=1 plan=DEV-QS-001 inbound=1 defect=3`。`scripts/dev-smoke.sh`（BASE 指向 18097）：尾行原文 `SMOKE ALL PASS`。
- **pg_catalog 实建核对**：两补列 bigint 可空；三新表列集 8 / 12 / 14 列（名/类型/列宽/可空）与落定文件逐项相符；约束 9 条回读在册（binding 唯一 1 + change trigger/shape 2 + todo dimension/status/target/reason/resolution 5 + employee superior_not_self 1）；6 条命名索引全数在册。
- **约束探针（直插实测，19 路全符）**：放行 7——绑定首行、同客户异租户绑定、员工探针行、MANUAL_BIND 留痕、DISABLE_TRANSFER 留痕、客户维 PENDING 待办、仓库维带客户上下文 RESOLVED 待办。按名拦截 12——同租户同客户双绑被 `uq_platform_employee_customer_binding_customer` 拦截；上级自指被 `ck_platform_employee_superior_not_self` 拦截；trigger 非法值被 `ck_platform_employee_customer_binding_change_trigger` 拦截；MANUAL_BIND 带 from、紧急转交批次号空白被 `ck_platform_employee_customer_binding_change_shape` 拦截；dimension / status 非法值分别被对应枚举 CHECK 拦截；客户维缺 customer、仓库维缺 warehouse 被 `ck_platform_responsibility_vacuum_todo_target` 拦截；reason 空白被 `ck_platform_responsibility_vacuum_todo_reason` 拦截；PENDING 带出清字段、RESOLVED 缺出清字段被 `ck_platform_responsibility_vacuum_todo_resolution` 拦截。
- **存量升级路径（库 fleex_mig20_stock）**：先以 `--spring.flyway.target=20261210170000` 仅应用 19 支（ddl-auto=none；当前代码 devseed 因 Tenant 实体含新列无法在旧 schema 装载，改以旧口径直插存量：租户 FLEEXDEV 1 行、员工 2 行、客户 1 行），回读基线 `19 flyway, 110 tables, 1 tenant, 2 employees, 1 customer`；再全链启动（validate 口径），日志原文：`Migrating schema "public" to version "20261211100000 - add employee responsibility binding"`、`Successfully applied 1 migration`，validate 冷启通过、应用启动 UP、种子整包跳过；回读 `20 flyway, 113 tables, fallback_null=1, superior_null_employees=2, customers=1, bindings=0, changes=0, todos=0`——存量完好、上级/兜底/绑定均空起步、无回填推断。
- 复验后已停应用、停隔离实例并删除其数据目录；共享 dev 环境与共享种子坐标文件未动（本轮种子坐标走独立文件）；未动 ~/.m2 的 zonky PG 16.4.0。
- **共享 dev 库处置实查（只读）**：落定当日实查本机共享 dev 库——数据目录 `/tmp/fleex-dev-pgdata` 与 socket `/tmp/.s.PGSQL.15457` 均不存在，共享 dev PG 未运行、无 flyway_schema_history 可查；结论：第二十支未曾以草案形态应用到共享 dev 库，**无校验和冲突、无需 reset**，下次 dev 启动将以落定版全链应用。

### 落定处置（本批同批完成）

- 迁移文件头改为落定版并注明审核结论、五项落定修正与复验摘要；变更清单注记同步 CHECK 口径。
- `database/migrations/README.md` 第二十支条目改为已落定：「20 支覆盖全部 112 实体/集合表」，索引数订正为 6 条。
- `database/schema/platform-extension-tables.md` 责任绑定节去草案注、补五条 CHECK 口径，文件头对应迁移行同步；`database/schema/README.md` 状态行同步第二十支落定、覆盖 112 表。
- `backend/fleex-app/src/main/resources/application-dev.yml` 头注迁移口径同步为「20 支，112 表」（仅头注文字，未动任何配置项）。

### 遗留（转总控）

- 任一其他环境如曾以草案形态应用过第二十支，落定后校验和变化（头注 + 五条 CHECK），须 `scripts/dev-db.sh reset` 后重跑全链（QA run-all 自带 reset，不受影响）；本机共享 dev 库经实查未应用（见上），无此处置。
- 既有待办不变。

## 2026-12-12 · D0003 通用费用记录第二十一支迁移 Infra 审核与落定（Infra Owner，分支 feat/infra-mig21-finalize）

### 审核结论：通过，落定（含一项 CHECK 兜底修正，登记于下）

- **衔接与版本**：`V20261212133000__add_generic_fee_record.sql` 时间戳版本全目录唯一，衔接第二十支 `V20261211100000` 之后；新表 `bl_generic_fee_record` + 2 条索引（客户状态维、账单维）+ 存量表 `bl_balance_flow` 的 type CHECK 扩 `GENERIC_FEE_CHARGE` / `GENERIC_FEE_REVERSAL`（drop 旧约束后以同名重建七值，旧五值与原约束逐字相符、无存量行受影响）。回滚口径（恢复五值 CHECK + drop 新表）成立；既有 20 支迁移原文一字未动。
- **逐列对齐**：新表 19 列与 `GenericFeeRecord` 实体（含 BaseEntity 六列）逐项一致——doc_no varchar(32) 非空且 `(tenant_id, doc_no)` 唯一约束名与列集同实体 `@UniqueConstraint` 逐字相符；customer_id bigint 非空；amount numeric(19,4) 非空（D0008 行级 4 位）；currency varchar(8) 非空；remark varchar(512) 可空；related_doc_type varchar(24) 可空、五值与 `RelatedDocType` 枚举逐字相符；related_doc_no varchar(64) 可空；business_date date 非空；status varchar(16) 非空、三值与 `Status` 枚举逐字相符；bill_id bigint 可空；voided_by varchar(64) / voided_at timestamptz / void_reason varchar(512) 可空。流水类型七值与 `BalanceFlow.Type` 枚举逐字相符，type 列 varchar(24) 容纳最长新值 `GENERIC_FEE_REVERSAL`（20 字符）。跨表引用一律 id 列、无 FK，合全仓约定；实体侧零改动。
- **CHECK 口径审查**：金额非零（服务层四舍五入后判零，DB 兜底同口径）；状态三值、关联类型五值枚举域；关联类型/单号同有同无且单号非空白（服务层 trim 后同判）；状态形状（UNBILLED 须 bill_id 与作废三字段均空、BILLED 须 bill_id 非空且作废字段均空、VOIDED 须 bill_id 空且 voided_by 非空白 + voided_at 非空）与服务层创建/汇集/回滚/作废全部写入形态逐一对应。作废原因服务层可空（`voidRecord` 空白归一 null），不强制必填。币种三位字母格式、关联单据存在性与客户归属为跨表/格式语义，维持服务层。
- **存量口径认可**：新表空起步、无回填；既有费用单手动调整行不迁移、不互相替代（D0003/P0012 项三 c 定案）。新增列不落 DB DEFAULT，合全仓先例。
- **落定修正（状态形状补 void_reason 一致性）**：草案状态形状 CHECK 只约束 voided_by / voided_at，void_reason 在 UNBILLED/BILLED 下可非空——与作废留痕三列同属作废形态，补 `void_reason is null` 至 UNBILLED/BILLED 两分支（VOIDED 分支不约束，原因可空口径不变）。除此一项外 DDL 与草案一字未动（机械 diff 核对：非注释行仅两分支各加 `and void_reason is null`，其余为头注修订）。形状 CHECK 以「枚举域外值放行」写法与状态枚举 CHECK 正交，非法状态仍由枚举 CHECK 按名拦截（探针实证）。

### 独立复验（一次性 PG 16.4 实例，端口 15498，与共享 dev 15457 错峰隔离；应用端口 18098，种子坐标走独立文件）

- **空库全链（库 fleex_mig21）**：dev+devseed profile、`SPRING_JPA_HIBERNATE_DDL_AUTO=validate`。Flyway 日志原文：`Successfully applied 21 migrations to schema "public", now at version v20261212133000`。巡检原文：flyway success 计数 = **21**；public BASE TABLE 计数 = **114**（113 实体/集合表 + 历史表）。validate 启动健康检查 UP、日志无 SchemaManagementException。种子装载日志原文：`[devseed] 装载完成：tenant=1 customer=5PAE001(1) customer2=5PAE002(2) customer3=5PAE003(3) warehouse=1 plan=DEV-QS-001 inbound=1 defect=3`。`scripts/dev-smoke.sh`（BASE 指向 18098）：尾行原文 `SMOKE ALL PASS`。
- **pg_catalog 实建核对**：新表 19 列（名/类型/列宽/可空）与落定文件逐项相符；约束 7 条回读在册（主键、doc_no 唯一、金额非零/状态/关联类型/关联形状/状态形状五 CHECK）；2 条命名索引全数在册；`ck_bl_balance_flow_type` 定义回读为七值。
- **约束探针（直插实测，20 路全符）**：放行 8——未出账普通行、负金额、关联成对、已出账带账单、已作废全字段、已作废无原因、流水 `GENERIC_FEE_CHARGE`、流水 `GENERIC_FEE_REVERSAL`。按名拦截 12——零金额被 `ck_bl_generic_fee_record_amount_nonzero` 拦截；非法状态被 `ck_bl_generic_fee_record_status` 拦截；关联只填类型/只填单号/单号空白被 `ck_bl_generic_fee_record_related_doc_shape` 拦截；非法关联类型被 `ck_bl_generic_fee_record_related_doc_type` 拦截；未出账带 bill_id、已出账缺 bill_id、已作废缺 voided_by、未出账带 void_reason（落定修正腿）被 `ck_bl_generic_fee_record_state_shape` 拦截；同租户同 doc_no 双插被 `uq_bl_generic_fee_record_doc_no` 拦截；非法流水类型被 `ck_bl_balance_flow_type` 拦截。探针全程事务回滚、零残留。
- **存量升级路径（库 fleex_mig21_stock）**：先以 `--spring.flyway.target=20261211100000` 仅应用 20 支（ddl-auto=none），直插旧口径资金流水 2 行（ADJUSTMENT_CHARGE / RECHARGE_CREDIT）；再全链启动（validate 口径），日志原文：`Migrating schema "public" to version "20261212133000 - add generic fee record"`、`Successfully applied 1 migration`，validate 冷启通过、应用启动 UP；回读 `flyway=21 tables=114 flows=2 generic=0`——存量流水完好、新表空起步、无回填。
- 复验后已停应用、停隔离实例并删除其数据目录；共享 dev 环境与共享种子坐标文件未动（本轮种子坐标走独立文件）；未动 ~/.m2 的 zonky PG 16.4.0。
- **共享 dev 库处置实查（只读）**：落定当日实查本机共享 dev 库（15457 / fleex_dev，运行中）——flyway success 计数 = **20**，最新版本 `20261211100000`，public BASE TABLE = **113**；结论：第二十一支未曾以草案形态应用到共享 dev 库，**无校验和冲突、无需 reset**，下次 dev 启动将以落定版应用第 21 支。

### 落定处置（本批同批完成）

- 迁移文件头改为落定版并注明审核结论、一项落定修正与复验摘要。
- `database/migrations/README.md` 第二十一支条目改为已落定：「21 支覆盖全部 113 实体/集合表」。
- `database/schema/closeout-tables.md` 通用费用节去草案注、补 void_reason 一致性与流水类型扩值口径；`database/schema/README.md` 状态行同步第二十一支落定、覆盖 113 表。
- `backend/fleex-app/src/main/resources/application-dev.yml` 头注迁移口径同步为「21 支，113 表」（仅头注文字，未动任何配置项）。

### 遗留（转总控）

- 任一其他环境如曾以草案形态应用过第二十一支，落定后校验和变化（头注 + 状态形状 CHECK 一处），须 `scripts/dev-db.sh reset` 后重跑全链（QA run-all 自带 reset，不受影响）；本机共享 dev 库经实查未应用（见上），无此处置。
- 既有待办不变。

## 2026-12-13 · 公告附件文件体第二十二支迁移 Infra 审核与落定 + 附件持久卷落位（Infra Owner，分支 feat/infra-mig22-finalize）

### 审核结论：通过，落定（含两项 CHECK 兜底修正，登记于下）

- **衔接与版本**：`V20261213150000__add_announcement_attachment.sql` 时间戳版本全目录唯一，衔接第二十一支 `V20261212133000` 之后；新表 `platform_announcement_attachment`（公告附件子资源独立实体，D0014）+ 1 条索引 + 存量 `platform_announcement.attachments` JSON 元数据回填 `LEGACY_UNAVAILABLE` 行（JSON 列保留只读遗留、不删列）。回滚口径（drop 新表；JSON 列未动、回填行随表消失）成立；既有 21 支迁移原文一字未动。
- **逐列对齐**：新表 21 列与 `AnnouncementAttachment` 实体（含 BaseEntity 六列）逐项一致——announcement_id bigint 非空；sort_order integer 非空；file_name varchar(256) 非空；extension varchar(16) 非空；content_type varchar(128) 可空；size_bytes bigint 非空；sha256 varchar(64) 可空；storage_provider varchar(32) 可空；storage_key varchar(128) 可空且唯一约束名 `uq_platform_announcement_attachment_storage_key` 与实体 `@UniqueConstraint` 逐字相符；status varchar(24) 非空、四值 READY/QUARANTINED/REMOVED/LEGACY_UNAVAILABLE 与 `Status` 枚举逐字相符；scan_status varchar(16) 非空、三值 PASSED/INFECTED/NOT_SCANNED 与 `ScanStatus` 枚举逐字相符；scan_detail varchar(256) 可空；uploaded_by varchar(64) 可空；removed_at timestamptz / removed_by varchar(64) 可空。跨表引用一律 id 列、无 FK，合全仓约定；实体侧零改动。
- **CHECK 口径审查**：状态/扫描枚举域；size_bytes 非负（服务层流式计数、≤10MB 上限在服务层）；状态形状与服务层全部写入形态逐一对应（上传 READY/QUARANTINED 带存储三列、移除 REMOVED 成对留痕且存储字段保留移除前形态、存量回填 LEGACY 四列全空）。扩展名白名单、内容探测、大小上限、附件数上限为服务层语义，维持服务层。存量 JSON 回填：声明文件名/扩展名/大小原样保留，缺字段 coalesce 空串/0，空数组/null/空白不产生行；JSON 由服务层校验写入（数组形态、大小非负），回填 cast 口径与之对应。
- **存量口径认可**：存量元数据回填为 LEGACY_UNAVAILABLE（无文件体、不可下载、不伪造下载入口，D0014 定案）；新写入只走附件表。新增列不落 DB DEFAULT，合全仓先例。
- **落定修正两项**：① 状态形状 CHECK 收紧——草案只约束「READY/QUARANTINED 有落点、LEGACY 无 storage_key、REMOVED 有移除时刻」，补齐服务层形态：READY 扫描须 PASSED/NOT_SCANNED、QUARANTINED 须 INFECTED、LEGACY 存储/校验/内容类型四列全空且扫描 NOT_SCANNED、上三者移除留痕均空、REMOVED 移除时刻/移除人成对非空白；枚举域外值放行形状 CHECK、与枚举 CHECK 正交（非法值由枚举 CHECK 按名拦截，同第二十一支先例——首轮探针实证不正交时非法状态被形状 CHECK 抢先拦截，修正后复跑全符）。② 补 `sort_order` 非负 CHECK（服务层上传序与回填 ordinality 均非负）。除此两项外 DDL 与草案一字未动。

### 独立复验（一次性 PG 16.4 实例，端口 15499，与共享 dev 15457 错峰隔离；应用端口 18099，种子坐标走独立文件）

- **空库全链（库 fleex_mig22）**：dev+devseed profile、`SPRING_JPA_HIBERNATE_DDL_AUTO=validate`。Flyway 日志原文：`Successfully applied 22 migrations to schema "public", now at version v20261213150000`。巡检原文：flyway success 计数 = **22**；public BASE TABLE 计数 = **115**（114 实体/集合表 + 历史表）。validate 启动健康检查 UP、日志无 SchemaManagementException。种子装载日志原文：`[devseed] 装载完成：tenant=1 customer=5PAE001(1) customer2=5PAE002(2) customer3=5PAE003(3) warehouse=1 plan=DEV-QS-001 inbound=1 defect=3`。`scripts/dev-smoke.sh`（BASE 指向 18099）：尾行原文 `SMOKE ALL PASS`。
- **pg_catalog 实建核对**：新表 21 列（名/类型/列宽/可空）与落定文件逐项相符；约束 7 条回读在册（主键、storage_key 唯一、状态/扫描/大小非负/排序非负/状态形状五 CHECK）；命名索引 `idx_platform_announcement_attachment_announcement` 在册。
- **约束探针（直插实测，20 路全符）**：放行 6——READY+NOT_SCANNED、READY+PASSED、QUARANTINED+INFECTED、LEGACY 全空、REMOVED 带存储字段成对留痕、REMOVED 存量行移除（无存储字段）。按名拦截 14——非法状态被 `ck_platform_announcement_attachment_status` 拦截；非法扫描态被 `ck_platform_announcement_attachment_scan_status` 拦截；负大小/负排序被两非负 CHECK 拦截；READY 缺 storage_key、READY+INFECTED、QUARANTINED+PASSED、READY 带移除留痕、LEGACY 带 storage_key、LEGACY 带 sha256、LEGACY+PASSED、REMOVED 缺 removed_by、REMOVED removed_by 空白被 `ck_platform_announcement_attachment_shape` 拦截；storage_key 双插被 `uq_platform_announcement_attachment_storage_key` 拦截。探针全程事务回滚、零残留。
- **存量升级路径（库 fleex_mig22_stock）**：先以 `--spring.flyway.target=20261212133000` 仅应用 21 支（ddl-auto=none），直插存量公告 5 条（附件 JSON 两条/空数组/null/空白/缺字段一条）；回读基线 `flyway=21 tables=114 announcements=5`。再全链启动（validate 口径），日志原文：`Migrating schema "public" to version "20261213150000 - add announcement attachment"`、`Successfully applied 1 migration`，validate 冷启通过、应用启动 UP；回读 `flyway=22 tables=115 announcements=5 attachments=3 legacy_ok=3`——回填恰 3 行（两条声明值原样 sort 0/1、缺字段一条 file_name 空串/size 0），空数组/null/空白公告不产生行，存量公告完好。
- 复验后已停应用；隔离实例数据目录 `/tmp/fleex-mig22-pgdata` 随运行时重启已回收，共享 dev 环境与共享种子坐标文件未动；未动 ~/.m2 的 zonky PG 16.4.0。
- **共享 dev 库处置实查（只读）**：落定当日实查本机共享 dev（15457）未运行、数据目录 `/tmp/fleex-dev-pgdata` 不存在——第二十二支未曾以草案形态应用到共享 dev，**无校验和冲突、无需 reset**，下次 dev 启动将以落定版全链应用。
- **后端全量回归**：后端根 `mvn -B -ntp -DforkCount=1 test`（跑前查并行 surefire 错峰；首轮全量因运行时重启中断于 fleex-app 295/359、零失败，待并行包窗口清后整轮重跑）→ inventory 28 / inbound 58 / outbound 53 / billing 133 / fleex-app 359 = **631 全绿**（基线 631 只增不减），`BUILD SUCCESS`，`Total time: 30:15 min`。

### 附件持久卷落位（D0014 本地持久卷首发）

- **dev 目录落位**：持久卷根目录定为 `$HOME/workspace/fleexspace-data/announcement-attachments`（workspace 内持久目录、不入 git、不在代码目录/临时层），已建目录；`scripts/dev-up.sh` 启动时默认注入 `FLEEX_ANNOUNCEMENT_ATTACHMENT_ROOT` 指向该目录并确保存在（环境变量可覆盖），启动日志明示路径。`application.yml` 兜底 `./data/announcement-attachments` 保留，`.gitignore` 补 `/data/` 防误入库。
- **备份与 DB 协调口径**：持久卷必须与数据库同备份窗口协调备份——先停写或先快照卷再备份库，恢复时库与卷同点回滚；只备库不备卷将产生 READY 行指向缺失文件体的孤儿引用，只备卷不备库将产生无行文件。生产部署的备份工具与频率随部署口径定，本条为协调原则登记。
- **磁盘水位监控登记**：新增 `scripts/dev-attachment-volume-check.sh` 只读巡检（文件数/占用字节/文件系统使用率，默认阈值 80% 非零退出，`ATTACHMENT_VOLUME_WARN_PERCENT` 可覆盖），已实跑验证正常与告警两路退出码；无自动扩容、无自动清理（废弃附件随记录保留，D0014），告警后 Infra 人工处置（扩卷或迁对象存储，触发条件见 D0014）。定时巡检挂载随部署口径定，当前为人工/脚本调用形态，如实登记不伪造监控平台。

### 落定处置（本批同批完成）

- 迁移文件头改为落定版并注明审核结论、两项落定修正与复验摘要。
- `database/migrations/README.md` 第二十二支条目改为已落定：「22 支覆盖全部 114 实体/集合表」。
- `database/schema/platform-extension-tables.md` 公告附件节去草案注、补形状 CHECK 收紧与持久卷口径，文件头迁移清单补第二十二支；`database/schema/README.md` 状态行同步第二十二支落定、覆盖 114 表。
- `backend/fleex-app/src/main/resources/application-dev.yml` 头注迁移口径同步为「22 支，114 表」（仅头注文字，未动任何配置项）。
- `scripts/dev-up.sh` 注入附件持久卷根目录；新增 `scripts/dev-attachment-volume-check.sh` 并在 `scripts/README.md` 登记；`.gitignore` 补 `/data/`。

### 遗留（转总控）

- 任一其他环境如曾以草案形态应用过第二十二支，落定后校验和变化（头注 + 状态形状 CHECK 收紧 + sort_order 非负 CHECK），须 reset 后重跑全链；本机共享 dev 经实查未应用（见上），无此处置。
- 病毒扫描服务（ClamAV）部署、租户总容量阈值数值、生产备份工具与水位定时巡检挂载随部署口径定（D0014 默认定案，Infra 实现形态待部署批）。
- 既有待办不变。

## 2026-12-13 · 外部对接一期第二十三支迁移 Infra 审核与落定 + 凭证/出口部署面登记（Infra Owner，分支 feat/infra-mig23-finalize）

### 审核结论：通过，落定（含四项 CHECK 兜底修正，登记于下）

- **衔接与版本**：`V20261213180000__add_integration_pipeline_tables.sql` 时间戳版本全目录唯一，衔接第二十二支 `V20261213150000` 之后；新表 7 张（连接注册表/连接仓库范围/配对中心/订单池/池明细/inbox-outbox/接口异常队列）+ 6 条命名索引 + 存量 `out_outbound_order` 双标记五列（回填 OMS_MANUAL/SELF_OPERATED_WAREHOUSE/PLATFORM_SETTLED 后三列置 NOT NULL + 值域 CHECK）。回滚口径（drop 七新表 + 出库单五列；存量单据本体不动）成立；既有 22 支迁移原文一字未动。
- **逐列对齐**：七表与实体（含 BaseEntity 六列）逐项一致——`int_connection` 23 列（customer_id/source_system_code/adapter_id 非空，role/auth_type/environment/status/settlement_mode 枚举值域与 `IntegrationCanonical` 及 `Status` 逐字相符，app_key/secret_cipher/callback_url/callback_secret_cipher varchar(64/512/512/512) 可空，direct_release boolean 非空，capability_json varchar(2048)，approved_by/approved_at/remark；唯一约束名 `uq_int_connection_app_key`/`uq_int_connection_customer_source` 与实体 `@UniqueConstraint` 逐字相符，app_key 唯一对 NULL 不冲突、待审核多行并存成立）；`int_connection_warehouse` 8 列（connection_id/warehouse_id 非空，`uq_int_conn_warehouse`）；`int_pairing` 15 列（pairing_type/mapping_type/status 三枚举值域相符，external_code varchar(128) 非空，internal_ref_id/internal_code 可空，生效期 timestamptz 可空，`uq_int_pairing_external`）；`int_order_pool` 39 列（doc_no/connection_id/customer_id/external_order_no/business_identity_key 非空，status 七值/source_type 四值/execution_type 两值/settlement_mode 两值相符，金额三元组 numeric(19,4)+币种 varchar(8)+fx_rate_ref，payload_fingerprint varchar(64) 非空、payload_json varchar(8192)，三唯一 `uq_int_pool_doc_no`/`uq_int_pool_connection_external`/`uq_int_pool_business_identity`）；`int_order_pool_line` 18 列（pool_entry_id/external_sku/qty/sku_status 非空，申报尺寸 numeric(10,2)/重量 numeric(10,3)/单价 numeric(19,4)）；`int_message` 21 列（direction/status 枚举相符，dedup_key varchar(256) 非空唯一 `uq_int_message_dedup`，attempts integer 非空）；`int_exception` 16 列（type 八值/status 两值相符，reason varchar(1024) 非空）。出库单五列与 `OutboundOrder` 字段（source_type varchar(24) 非空默认 OMS_MANUAL、source_connection_id bigint、external_order_no varchar(128)、execution_type varchar(32) 非空、settlement_mode varchar(24) 非空）逐项相符。跨表引用一律 id 列、无 FK，合全仓约定；实体侧零改动。
- **CHECK 口径审查**：各枚举域；池明细 qty > 0、消息 attempts ≥ 0；连接/订单池/异常状态形状与服务层全部写入形态逐一对应（连接待审核→开通发凭证→暂停/停用；池单待放行→放行转出库→出库确认，放行受阻/取消保留已建出库关联；异常出清成对留痕）。签名校验、限流、重试退避、配对解析为服务层语义，维持服务层。申报金额/尺寸无非负 CHECK——ERP 申报值如实留痕、校验在摄入面结构化拒绝，不以 DB 约束改写申报轨（双轨口径，架构设计 §3.7）。
- **存量口径认可**：存量出库单回填 OMS_MANUAL/SELF_OPERATED_WAREHOUSE/PLATFORM_SETTLED（存量单据确为 OMS 手工单、自营仓执行、平台结算口径，不伪造来源）；新表空起步、无回填。新增列不落 DB DEFAULT（回填后置 NOT NULL），合全仓先例。
- **落定修正四项**：① 连接状态形状 CHECK 收紧——草案停用态无约束，补审核人/时刻成对（待审核均空、开通/暂停均非空）与停用双形态（待审核直接停用=无凭证无审核留痕；开通后停用=凭证与审核留痕保留），半成品形态拦截。② 订单池形状 CHECK 收紧——已放行/已出库补 released_at 非空、未出库各态 shipped_at 均空（RELEASE_HELD/CANCELLED 已建出库关联形态保留放行，服务层实证）。③ 消息新增方向/状态形状 CHECK——入站仅 RECEIVED/PROCESSED、出站仅回传五态、sent_at 与 SENT 同有同无。④ 配对补生效期 CHECK（effective_from ≤ effective_to）。四项均与枚举 CHECK 正交（域外值放行形状、由枚举 CHECK 按名拦截，同第二十一/二十二支先例）。除此四项外 DDL 与草案一字未动。

### 独立复验（一次性 PG 16.4 实例，端口 15500，与共享 dev 15457 错峰隔离；应用端口 18100，种子坐标走独立文件）

- **空库全链（库 fleex_mig23）**：dev+devseed profile、`SPRING_JPA_HIBERNATE_DDL_AUTO=validate`。Flyway 日志原文：`Successfully applied 23 migrations to schema "public", now at version v20261213180000`。巡检原文：flyway success 计数 = **23**；public BASE TABLE 计数 = **122**（121 实体/集合表 + 历史表）。validate 启动健康检查 UP、日志无 SchemaManagementException。种子装载日志原文：`[devseed] 装载完成：tenant=1 customer=5PAE001(1) customer2=5PAE002(2) customer3=5PAE003(3) warehouse=1 plan=DEV-QS-001 inbound=1 defect=3`。`scripts/dev-smoke.sh`（BASE 指向 18100）：尾行原文 `SMOKE ALL PASS`。
- **pg_catalog 实建核对**：七表列数 connection 23 / connection_warehouse 8 / pairing 15 / order_pool 39 / order_pool_line 18 / message 21 / exception 16 与落定文件逐项相符；约束回读在册（主键 7、唯一 8、CHECK 22）；6 条命名索引（连接租户客户、池状态、池连接、池明细条目、消息调度、异常队列）全数在册；出库单五列类型/列宽/可空回读相符。
- **约束探针（直插实测，42 路全符）**：放行 15——连接待审核/开通/停用双形态、池单待放行/已放行/已出库/放行受阻带出库关联、池明细、入站已处理、出站已发送/待端点、配对生效期、异常开放/出清。按名拦截 27——连接形状三形（开通缺 secret、待审核带 key、停用半成品）被 `ck_int_connection_shape` 拦截；非法连接状态被 `ck_int_connection_status` 拦截；同客户同来源同环境双插被 `uq_int_connection_customer_source`、同 app_key 双插被 `uq_int_connection_app_key` 拦截；池单已放行缺 released_at、已出库缺 shipped_at、待放行带 shipped_at 被 `ck_int_pool_shape` 拦截；非法池状态被 `ck_int_pool_status` 拦截；同连接同外部单号双插被 `uq_int_pool_connection_external`、同客户同业务身份键双插被 `uq_int_pool_business_identity`、同 doc_no 双插被 `uq_int_pool_doc_no` 拦截（双键幂等最终防线实证）；池明细 qty=0/非法 sku_status 被两 CHECK 拦截；入站 SENT、出站 SENT 缺 sent_at、出站 RECEIVED 被 `ck_int_message_shape` 拦截；非法消息状态/负 attempts 被两 CHECK 拦截；同 dedup_key 双插被 `uq_int_message_dedup` 拦截；配对生效期倒置被 `ck_int_pairing_effective_period`、同外部编码双插被 `uq_int_pairing_external` 拦截；异常出清缺出清人被 `ck_int_exception_shape`、非法类型被 `ck_int_exception_type` 拦截；存量出库单改非法 source_type/settlement_mode 被两值域 CHECK 拦截。探针全程事务回滚、零残留。
- **存量升级路径（库 fleex_mig23_stock）**：先以 `--spring.flyway.target=20261213150000` 仅应用 22 支（ddl-auto=none），直插旧口径出库单 2 行（待提交/已出库各一）；回读基线 `flyway=22 tables=115`。再全链启动（validate 口径），日志原文：`Migrating schema "public" to version "20261213180000 - add integration pipeline tables"`、`Successfully applied 1 migration`，validate 冷启通过、应用启动 UP；回读 `flyway=23 tables=122 outbound=2 backfilled=2 int_rows=0`——存量出库单双标记回填正确、七新表空起步。
- 复验后已停应用、停隔离实例并删除其数据目录；共享 dev 环境与共享种子坐标文件未动（本轮种子坐标走独立文件）；未动 ~/.m2 的 zonky PG 16.4.0。
- **共享 dev 库处置实查（只读）**：落定当日实查本机共享 dev（15457）未运行、数据目录 `/tmp/fleex-dev-pgdata` 不存在——第二十三支未曾以草案形态应用到共享 dev，**无校验和冲突、无需 reset**，下次 dev 启动将以落定版全链应用。
- **后端全量回归**：后端根 `mvn -B -ntp -DforkCount=1 test`（跑前查无并行 surefire）→ inventory 28 / inbound 58 / outbound 53 / billing 134 / integration 4 / integration-adapters 2 / fleex-app 362 = **641 全绿**（基线 641 只增不减，Failures 0 / Errors 0 / Skipped 0），`BUILD SUCCESS`，`Total time: 25:27 min`。

### 凭证密钥生产注入与固定出口 IP 部署面登记（架构设计 §2.9）

- **凭证加密密钥**：连接 secret/callback_secret 以 AES-256-GCM 密文落 `int_connection`，加密密钥来自配置 `fleex.integration.credential-key`，生产必须经环境变量 `FLEEX_INTEGRATION_CREDENTIAL_KEY` 注入（base64 编码 32 字节），注入通道走部署平台的密钥管理（环境变量/密钥文件挂载），**不入 git、不入镜像、不写配置文件明文**。当前形态如实登记：未配置时代码使用开发占位密钥并告警（`CredentialCipher`），仅供本地联调；**生产上线前必须注入真实密钥**，且占位密钥加密过的存量凭证在换钥后无法解密、须逐连接轮换凭证（开通/轮换面已具备）。密钥轮换口径：换钥与凭证轮换同批进行，旧钥保留至全部连接轮换完成；未来接外部保险库只替换 `CredentialCipher` 组件，表结构不变。
- **固定出口 IP**：架构设计 §2.9 定对接层出站流量走固定出口 IP 池（厂商 IP 白名单要求，如领星 ERP/店小秘）。当前形态如实登记：**尚未部署**——一期无具体厂商适配器、无出站厂商调用（回传走对方回调端点/状态回查），出口 IP 池随首个真实厂商适配器（二期/真实对象出现时）同批落位：部署面预留独立出口（NAT 网关固定 EIP 或代理池）、IP 变更走受控运维动作（提前通知各厂商加白、双 IP 并行过渡）、入站回调面与三端业务面隔离（独立域名/路径+独立限流）。本条为部署前置登记，不伪造已具备。
- **回调端点与签名**：对方 callback_url 未配置时回传停 WAITING_ENDPOINT 不丢弃（已实现）；生产回调须 HTTPS，签名密钥同凭证口径加密落库。

### 落定处置（本批同批完成）

- 迁移文件头改为落定版并注明审核结论、四项落定修正与复验摘要。
- `database/migrations/README.md` 第二十三支条目改为已落定：「23 支覆盖全部 121 实体/集合表」。
- `database/schema/integration-tables.md` 去草案注、补落定修正与凭证注入注记；`database/schema/README.md` 状态行同步第二十三支落定、覆盖 121 表。
- `backend/fleex-app/src/main/resources/application-dev.yml` 头注迁移口径同步为「23 支，121 表」（仅头注文字，未动任何配置项）。

### 遗留（转总控）

- 任一其他环境如曾以草案形态应用过第二十三支，落定后校验和变化（头注 + 四项 CHECK 修正），须 reset 后重跑全链；本机共享 dev 经实查未应用（见上），无此处置。
- 生产凭证密钥注入（`FLEEX_INTEGRATION_CREDENTIAL_KEY`）与固定出口 IP 池随部署口径/首个厂商适配器落位（见上登记）；占位密钥形态不得带入生产。
- 既有待办不变。

## 2026-12-13 · 账单生成日期第二十四支迁移 Infra 审核与落定（Infra Owner，分支 feat/infra-mig24-finalize）

### 审核结论：通过，落定（无落定修正）

- **衔接与版本**：`V20261213210000__add_bill_generate_date.sql` 时间戳版本全目录唯一，衔接第二十三支 `V20261213180000` 之后；存量表 `bl_bill` 新增 `generate_date` 一列并回填存量行，无新表、无索引、无约束变更。回滚口径（drop `generate_date` 列，存量账单本体不动）成立；既有 23 支迁移原文一字未动。
- **实体对齐**：`generate_date` 为 `date`、可空、无 DB DEFAULT，与 `Bill.generateDate`（`LocalDate`，`@Column` 未声明 `nullable=false`、无默认值）逐项相符；新生成账单由 `BillService` 恒落运营选定日期或服务端当日，列可空仅为存量兼容。实体侧零改动。
- **口径审查**：运营选定日期允许选今日、未来日由服务层拒绝，DB 层不新增未来日 CHECK（与草案及契约 OMP v1.0.29 口径一致）；存量回填 `cast(created_at as date)`，是生成时点业务日期的最接近存量口径，不追溯修正运营当时可能选定的其他日期。`created_at` 为 `timestamptz`，日期截取按数据库会话时区解释；本轮复验库 `TimeZone=Etc/UTC`，回填结果按 UTC 日期核对。
- **落定修正：无**。机械 diff 核对：迁移文件全部修改仅限注释头注，非注释行差异为 0，`alter table` 加列与存量回填 `update` 与草案逐字一致。

### 独立复验（一次性 PG 16.4 实例，端口 15501，与共享 dev 15457 错峰隔离；应用端口 18101，种子坐标走独立文件）

- **空库全链（库 fleex_mig24）**：dev+devseed profile、`SPRING_JPA_HIBERNATE_DDL_AUTO=validate`。Flyway 日志原文：`Successfully applied 24 migrations to schema "public", now at version v20261213210000`。巡检原文：`flyway=24 max=20261213210000 tables=122 timezone=Etc/UTC`（121 实体/集合表 + 历史表，本支无新表）。validate 启动健康检查 UP、日志无 SchemaManagementException。种子装载日志原文：`[devseed] 装载完成：tenant=1 customer=5PAE001(1) customer2=5PAE002(2) customer3=5PAE003(3) warehouse=1 plan=DEV-QS-001 inbound=1 defect=3`。`scripts/dev-smoke.sh`（BASE 指向 18101）：尾行原文 `SMOKE ALL PASS`。
- **pg_catalog 实建核对**：`generate_date | date | YES | <null>`（类型 date、可空、无默认值）与落定文件及实体逐项相符；`bl_bill` 约束回读仅主键 `bl_bill_pkey`、状态 CHECK `ck_bl_bill_status`、唯一约束 `uq_bl_bill_doc_no`，无 generate_date CHECK，与「未来日服务层拦截」口径相符。
- **约束/类型探针（直插实测，6 路全符）**：放行 3——过去日、null、未来日直插均可落库（未来日拦截在服务层，DB 层不设 CHECK）；拦截 3——非法日历日 `2026-02-30` 被 date 类型拒绝（SQLSTATE 22008）、同租户同 doc_no 双插被 `uq_bl_bill_doc_no` 拦截（23505）、非法状态被 `ck_bl_bill_status` 拦截（23514）。探针全程事务回滚，`probe_residue=0`。
- **存量升级路径（库 fleex_mig24_stock）**：先以 `--spring.flyway.target=20261213180000` 仅应用 23 支（ddl-auto=none），直插旧口径账单 3 行（created_at 分别为 2026-12-01 12:34:56+00、2026-12-12 23:30:00+00、2026-12-13 00:30:00+00）；回读基线 `flyway=23 tables=122 bills=3 generate_date_exists=false timezone=Etc/UTC`。再全链启动（validate 口径），日志原文：`Migrating schema "public" to version "20261213210000 - add bill generate date"`、`Successfully applied 1 migration`，validate 冷启通过、应用启动 UP；逐行回读 generate_date 为 2026-12-01 / 2026-12-12 / 2026-12-13，汇总 `flyway=24 tables=122 bills=3 backfilled=3 nulls=0 mismatches=0`——存量回填全数落值且与 `cast(created_at as date)` 逐行一致。
- 复验后已停应用、停隔离实例并删除其数据目录；共享 dev 环境与共享种子坐标文件未动（本轮种子坐标走独立文件）；未动 ~/.m2 的 zonky PG 16.4.0。
- **共享 dev 库处置实查（只读）**：落定当日实查本机共享 dev（15457，库 fleex_dev）Flyway success 计数 23、最大版本 `20261213180000`，且 `bl_bill.generate_date` 列不存在——第二十四支未曾以草案形态应用到共享 dev，**无校验和冲突、无需 reset**，下次 dev 启动将以落定版全链应用。
- **后端全量回归**：后端根 `mvn -B -ntp -DforkCount=1 test`（与 QA 并行真服务/Cucumber 错峰，跑前查无并行 surefire）→ inventory 28 / inbound 58 / outbound 53 / billing 135 / integration 4 / integration-adapters 2 / fleex-app 363 = **643 全绿**（基线 643 只增不减，Failures 0 / Errors 0 / Skipped 0；surefire 报告逐模块求和复核一致），`BUILD SUCCESS`，`Total time: 29:38 min`。

### 落定处置（本批同批完成）

- 迁移文件头改为落定版并注明审核结论、无落定修正与复验摘要。
- `database/migrations/README.md` 第二十四支条目改为已落定：「24 支覆盖全部 121 实体/集合表（本支无新表，表数不变）」。
- `database/schema/closeout-tables.md` 文件头补第二十四支迁移引用，bl_bill 节 generate_date 行去草案注并补回填时区与无 DB CHECK/DEFAULT 口径；`database/schema/README.md` 状态行同步第二十四支落定、覆盖表数不变。
- `backend/fleex-app/src/main/resources/application-dev.yml` 头注迁移口径同步为「24 支，121 表」（仅头注文字，未动任何配置项）。

### 遗留（转总控）

- 任一其他环境如曾以草案形态应用过第二十四支，落定后校验和变化（仅头注），须 reset 后重跑全链；本机共享 dev 经实查未应用（见上），无此处置。
- 存量账单 generate_date 为 `created_at` 日期回填值，与运营当时选定日期可能有差（Backend §80 已登记），不追溯修正。
- 既有待办不变。

## 2026-12-14 · 预报池第二十五支迁移 Infra 审核与落定（Infra Owner，分支 feat/infra-migration25）

### 审核结论：通过，落定（含两项 CHECK 兜底修正，登记于下）

- **衔接与版本**：`V20261214180000__add_integration_forecast_pool.sql` 时间戳版本全目录唯一，衔接第二十四支 `V20261213210000` 之后；新表 2 张（`int_forecast_pool` 预报池 / `int_forecast_pool_line` 申报轨明细）+ 3 条索引 + 存量 `int_message`/`int_exception` 各增 `forecast_pool_entry_id` 落点列（存量为空、不回填，与订单池 `pool_entry_id` 分开不混义）。回滚口径（drop 两新表 + 两落点列；存量消息/异常本体不动）成立；既有 24 支迁移原文一字未动。
- **逐列对齐**：两表与实体（含 BaseEntity 六列）逐项一致——`int_forecast_pool` 30 列（doc_no/forecast_type/connection_id/customer_id/external_forecast_no/business_identity_key/status/source_type/execution_type/settlement_mode/payload_fingerprint 非空，枚举值域 forecast_type 两值、status 六值、source_type 四值、execution_type 两值、settlement_mode 两值与 `ForecastPoolEntry` 及 `IntegrationCanonical` 逐字相符，arrival_type/loading_type/return_type 值域与核心枚举摄入校验口径相符，fba boolean 非空，document_id/document_doc_no/hold_reason/payload_json/released_at 可空；三唯一约束名 `uq_int_fpool_doc_no`/`uq_int_fpool_connection_external`/`uq_int_fpool_business_identity` 与实体 `@UniqueConstraint` 逐字相符，双键按预报类型分命名空间）；`int_forecast_pool_line` 18 列（forecast_pool_entry_id/external_sku/qty/sku_status 非空，sku_status 三值相符，申报尺寸 numeric(10,2)/重量 numeric(10,3)/单价 numeric(19,4)，与订单池明细同形）。两落点列 bigint 可空与 `IntegrationMessage`/`IntegrationExceptionRecord` 字段相符。跨表引用一律 id 列、无 FK，合全仓约定；实体侧零改动。
- **CHECK 口径审查**：各枚举域；明细 qty > 0；类型专属字段互斥（入库无退件字段、退件无到仓/装柜且 return_type 必填只收 BUYER/PLATFORM，服务商退件无推单入口）；状态形状与服务层全部写入形态逐一对应（进池待放行/挂起/拦截、放行落 document+released_at、放行受阻/运营拒绝保留已建单关联、池内取消与已放行后取消两形态）。仓库配对、SKU 解析、直通规则为服务层语义，维持服务层。申报尺寸/重量无非负 CHECK——ERP 申报值如实留痕、校验在摄入面，同第二十三支双轨口径。
- **存量口径认可**：存量消息/异常落点列空起步（存量行确与预报池无关，不伪造落点）；新表空起步。新增列不落 DB DEFAULT，合全仓先例。
- **落定修正两项**：① 状态形状 CHECK 修正——草案要求 CANCELLED 的 released_at 恒空，但服务层已放行入库预报到仓前取消（backend §86、集成测试同腿）落 CANCELLED 时保留 document 关联与 released_at，草案形态下真服务该路径必撞 CHECK；修正为 CANCELLED 容纳「未放行取消（released_at 空）/已放行后取消（document 关联 + released_at 保留）」两形态，并补 document_id/document_doc_no 恒成对。② 类型互斥 CHECK 补入库预报 `fba = false`（FBA 标记为退件专属，服务层入库恒落 false）。两项均与枚举 CHECK 正交（域外值放行形状、由枚举 CHECK 按名拦截，同第二十一至二十三支先例）。除此两项外 DDL 与草案一字未动。

### 独立复验（隔离实例 PG 端口 15502 / 应用 18102，与共享 dev 15457 错峰隔离；种子坐标走独立文件）

- **空库全链 + 真服务（库 fleex_mig25）**：`scripts/dev-up.sh --seed`（环境覆盖隔离端口/数据目录/库名，`SPRING_JPA_HIBERNATE_DDL_AUTO=validate`）。Flyway 日志原文：`Successfully applied 25 migrations to schema "public", now at version v20261214180000`。巡检原文：flyway success 计数 = **25**、最大版本 `20261214180000`；public BASE TABLE 计数 = **124**（123 实体/集合表 + 历史表）。validate 启动健康检查 UP、日志无 SchemaManagementException。种子装载日志原文：`[devseed] 装载完成：tenant=1 customer=5PAE001(1) customer2=5PAE002(2) customer3=5PAE003(3) warehouse=1 plan=DEV-QS-001 inbound=1 defect=3`。`scripts/dev-smoke.sh`（BASE 指向 18102）：尾行原文 `SMOKE ALL PASS`。
- **预报推单/放行冒烟（真服务 REST）**：OMP 建连接（PENDING_REVIEW）→ 审核开通（ACTIVE）→ 签名推入库预报 `IB-MIG25-1` 回 `ACCEPTED / PENDING_RELEASE / FPOOL00000001`（接单≠已建单）→ OMP 预报池列表/放行回 `RELEASED / IB00000002` → 状态回查 `RELEASED / SUBMITTED` → 已放行取消回 `CANCELLED`、回查池与入库单双 `CANCELLED`（落定修正①形态真服务实证，草案 CHECK 下此路必失败）；DB 回读该行 `CANCELLED | IB00000002 | released_at 非空`。凭证仅进程内使用、未落盘未回显。
- **pg_catalog 实建核对**：列数 forecast_pool 30 / forecast_pool_line 18 / message 22 / exception 17 与落定文件逐项相符；约束回读在册（池 14：主键+三唯一+十 CHECK；明细 3：主键+两 CHECK）；3 条命名索引（池状态/池连接/明细条目）全数在册；两落点列 bigint 可空回读相符。
- **约束探针（直插实测，18 路全符）**：放行 5——待放行入库、已放行、已放行后取消（document+released_at 保留）、退件 fba=true、池明细。按名拦截 13——已放行缺 document、待放行带 released_at、取消带 released_at 缺 document、document 不成对被 `ck_int_fpool_shape` 拦截；入库 fba=true、入库带 return_type、退件缺 return_type 被 `ck_int_fpool_type_fields` 拦截；非法状态被 `ck_int_fpool_status` 拦截；同连接同类型同外部预报号/同客户同类型同业务身份键/同 doc_no 双插被三唯一约束拦截（双键幂等最终防线实证）；明细 qty=0/非法 sku_status 被两 CHECK 拦截。探针全程事务回滚、零残留（residue=0）。
- **存量升级路径（库 fleex_mig25_stock）**：先以 `--spring.flyway.target=20261213210000` 仅应用 24 支（ddl-auto=none），直插旧口径 int_message/int_exception 各 1 行；回读基线 `flyway=24 tables=122 messages=1 exceptions=1`。再全链启动（validate 口径），日志原文：`Migrating schema "public" to version "20261214180000 - add integration forecast pool"`、`Successfully applied 1 migration`，validate 冷启通过、应用启动 UP；回读 `flyway=25 tables=124 messages=1 exceptions=1`、`msg_landing_null=1 exc_landing_null=1 fpool=0 fpool_line=0`——旧行完好且落点列为空、两新表空起步。
- 复验后已停应用、停隔离实例；共享 dev 环境与共享种子坐标文件未动（本轮种子坐标走独立文件）；未动 ~/.m2 的 zonky PG 16.4.0。
- **共享 dev 库处置实查（只读）**：落定当日实查本机共享 dev 数据目录 `/tmp/fleex-dev-pgdata` 不存在——第二十五支未曾以草案形态应用到共享 dev，**无校验和冲突、无需 reset**，下次 dev 启动将以落定版全链应用。
- **后端全量回归**：后端根 `mvn -B -ntp -DforkCount=1 test`（跑前查无并行 surefire；首轮全量因运行时重启中断、日志回收，整轮重跑）→ inventory 28 / inbound 58 / outbound 53 / billing 135 / integration 7 / integration-adapters 2 / fleex-app 371 = **654 全绿**（基线 654 只增不减，Failures 0 / Errors 0 / Skipped 0；surefire 报告逐模块求和复核一致），`BUILD SUCCESS`，`Total time: 16:27 min`。

### 落定处置（本批同批完成）

- 迁移文件头改为落定版并注明审核结论、两项落定修正与复验摘要。
- `database/migrations/README.md` 第二十五支条目改为已落定：「25 支覆盖全部 123 实体/集合表」。
- `database/schema/integration-tables.md` 去草案注、补落定修正口径；`database/schema/README.md` 状态行同步第二十五支落定、覆盖 123 表。
- `backend/fleex-app/src/main/resources/application-dev.yml` 头注迁移口径同步为「25 支，123 表」（仅头注文字，未动任何配置项）。

### 遗留（转总控）

- 任一其他环境如曾以草案形态应用过第二十五支，落定后校验和变化（头注 + 两项 CHECK 修正），须 reset 后重跑全链；本机共享 dev 经实查未应用（见上），无此处置。
- 既有待办不变（Frontend OMP 预报池管理面、QA 对接卷预报腿，backend §86 接续）。

## 2026-12-14 · B4 公告附件病毒扫描自建 ClamAV 装配（Infra Owner，分支 feat/infra-clamav）

- **背景与定案**：D0014 §6 默认自建 ClamAV、fail-closed；QA55 登记「选型待 Justin 定夺」与默认口径不一致，D0017 B4（Justin 2026-12-14 点选「B1、B3、B4 也全按推荐默认」）确认自建 ClamAV 直接派 Infra 包、不另选厂商，登记销项。落档证据：D0017 第 4 条 + D0014 §6 + 本节 + `application.yml` 附件扫描注记 + `scripts/clamav-local.sh` 头注，互引 backend/README §76（附件后端包扫描接口口径）。
- **扫描 bean 装配**：新增 `ClamAvAttachmentVirusScanner`（fleex-platform attachment 包）——clamd INSTREAM 协议流式送文件体（zINSTREAM + 4 字节大端分块 + 0 收尾，不落共享路径、不依赖 clamd 读应用文件系统；附件上限 10MB < clamd StreamMaxLength 25M）。条件装配：`fleex.announcement.attachment.scan.provider=clamav`（环境变量 `FLEEX_ANNOUNCEMENT_ATTACHMENT_SCAN_PROVIDER`）时本 bean 生效，NoOp 改为 provider=noop/缺省时装配（如实 NOT_SCANNED 口径不变）。clamd 地址/超时配置 `scan.clamav.host/port/timeout-ms`（`FLEEX_CLAMAV_HOST/PORT/TIMEOUT_MS`，默认 127.0.0.1:3310/30000）。
- **fail-closed 与隔离口径**：回包 `stream: OK` → PASSED/READY；`stream: <签名> FOUND` → INFECTED → 附件落 QUARANTINED（不可发布/下载，发布复检明示拦截，状态机不变）；clamd 不可达/超时/协议异常/回 ERROR → 抛错拒收，服务层转明示业务错误「病毒扫描未完成，附件拒收（fail-closed）」、已存对象清理、不留行，绝不降级 NOT_SCANNED 放行。**require-scan 强制生效**：provider=clamav 时 `AnnouncementAttachmentService` 有效 requireScan 恒 true（不依赖运维另记 `FLEEX_ANNOUNCEMENT_ATTACHMENT_REQUIRE_SCAN`），未扫描附件不可发布；provider=noop 开发口径不变。
- **本地装配（本沙箱无系统包/无 Docker）**：`scripts/clamav-local.sh setup|start|stop|status|update|verify`——Ubuntu noble 官方包（clamav-daemon/freshclam 1.5.5+dfsg-0ubuntu0.24.04.1）经 azure 镜像下载解包至 `~/workspace/tools/clamav`（不改系统包状态），病毒库/配置/日志同目录，`/etc/clamav/certs` 软链供 CVD 验签子进程。freshclam 首拉病毒库：main 63 / daily 28211 / bytecode 339（database.clamav.net，CVD 验签通过）。clamd 配置：TCP 127.0.0.1:3310、StreamMaxLength/MaxFileSize 25M、MaxScanSize 100M。**当前 clamd 已在本机启动运行**（127.0.0.1:3310），供 QA require-scan/QUARANTINED 黑盒腿与联调使用；停/起走脚本 stop/start，病毒库更新走 update（freshclam）。
- **真 clamd 协议验证**（`scripts/clamav-local.sh verify` 原文）：`EICAR: stream: Eicar-Test-Signature FOUND`、`ZIP(EICAR): stream: Eicar-Test-Signature FOUND`（压缩包内嵌亦命中）、`CLEAN: stream: OK`、`VERSION: ClamAV 1.5.5/28211/Mon Dec 14 06:24:55 2026`。
- **真服务全链验证**（隔离栈：独立 PG 15511/库 fleex_clamav + 应用 18111，`FLEEX_ANNOUNCEMENT_ATTACHMENT_SCAN_PROVIDER=clamav`，种子装载后 REST 实跑）：建公告角色/员工登录 → 草稿公告 → 上传正常 PDF 回 `status=READY, scanStatus=PASSED, downloadable=true`；上传内嵌 EICAR 的 zip 回 `status=QUARANTINED, scanStatus=INFECTED, downloadable=false`；发布被复检拦截 400「附件扫描未通过，不可发布: eicar.zip」。停 clamd 后再上传正常 PDF 被拒收（fail-closed，不留行、附件清单无新增、已存对象已清理；该轮回 500 通用错，服务层已改明示业务错误并由单测/后续 QA 腿钉住）。验证后已停应用与隔离 PG、清理隔离数据；共享 dev 环境未动。
- **单测**：新增 `ClamAvAttachmentVirusScannerTest` 4 例（假 Socket 注入钉 INSTREAM 帧格式逐字节、FOUND 签名回传、ERROR 与不可达 fail-closed 抛错；surefire 沙箱重置 loopback TCP，真实往返以真 clamd 验证如上，断言未放宽）。
- **生产部署口径登记**：生产机装系统包 clamav-daemon + clamav-freshclam，clamd 仅监听本机/内网 3310（不暴露公网），freshclam 定时更新（Checks 24 或系统 timer）+ clamd 自检重载；应用环境变量设 `FLEEX_ANNOUNCEMENT_ATTACHMENT_SCAN_PROVIDER=clamav`（require-scan 随之强制生效），clamd 非常规地址时另设 `FLEEX_CLAMAV_HOST/PORT`。监控至少覆盖 clamd 存活、病毒库版本滞后、扫描失败/拒收计数（承 D0014 §7 监控面）。附件不再以 NOT_SCANNED 形态上线（D0017 B4）。
- **后端全量回归**：后端根 `mvn -B -ntp -o -DforkCount=1 test` → `BUILD SUCCESS`、`Total time: 23:20 min`，分模块 inventory 33 / inbound 59 / outbound 53 / billing 135 / integration 7 / integration-adapters 2 / fleex-app 380 = **669 全绿**（基线 665 只增不减，+4 为本包新例，Failures 0 / Errors 0 / Skipped 0）。
- **接续**：QA 补 require-scan/QUARANTINED 黑盒腿（本机 clamd 已运行，EICAR zip 造景口径见上；停 clamd 验 fail-closed 明示错误）；Frontend 无变更（scanStatus 呈现既有）；总控集成后计数后端 669。

## 2026-12-15 · 第二十六支迁移落定（看板勾选配置）+ 平台排期落档（Infra Owner，分支 feat/infra-migration26）

- **背景**：B5 看板字段目录后端包（backend/README §91，决策 D0017 B5 / 补丁 P0017 / 规格 §9.2）提出迁移草案 `V20261215010000__add_dashboard_config.sql`：新表 `bl_dashboard_config`（看板勾选配置，end_code OMP/OMS/WMS + owner_key 归属键 + items_json 勾选项数组，`(tenant_id, end_code, owner_key)` 唯一）。本包审核落定，并同批更新平台排期落档（见末条）。
- **审核结论**：逐列与 `DashboardConfig` 实体对齐（BaseEntity 六列 + end_code varchar(8)/owner_key varchar(128)/items_json text，唯一约束名 `uq_bl_dashboard_config_owner` 与实体 `@UniqueConstraint` 逐字一致）；end_code 三值、owner_key 非空白两 CHECK 与服务层口径一致；items_json 目录成员校验维持服务层（DB 不兜底目录，schema 节已明示）；索引 `idx_bl_dashboard_config_owner` 覆盖配置读面（与唯一约束同列序，为读面命名索引保留）。**落定修正：无**（DDL 与草案一字未动，仅头注转落定）。
- **空库全链（隔离实例 PG 15526/应用 18126，`scripts/dev-up.sh --seed`）**：日志原文 `Migrating schema "public" to version "20261215010000 - add dashboard config"`、`Successfully applied 26 migrations to schema "public", now at version v20261215010000`；种子装载完成，`dev-smoke.sh` 尾行 `SMOKE ALL PASS`。JDBC 探针回读 `flyway=26`、`tables=125`（124 实体/集合表 + flyway_schema_history）、`cols=9`，约束 4 条（pkey/唯一/两 CHECK）与索引 2 条在册。
- **真服务看板配置腿**：`GET /api/omp/dashboard/config` 默认回读 `customized=false`（目录默认勾选）；`PUT` 保存两项勾选（顺序/显隐）回 `customized=true`，再 `GET` 回读一致；DB 行落 `OMP|TENANT|[{outbound_order_count…},{inbound_order_count,visible:false…}]`。`GET /api/omp/dashboard/fields` 目录下发正常。
- **约束探针（直插实测，5 路全符）**：放行 1——OMS 账号归属行。按名拦截 4——重复归属被 `uq_bl_dashboard_config_owner`、非法端被 `ck_bl_dashboard_config_end_code`、空白 owner_key 被 `ck_bl_dashboard_config_owner_key`、items_json null 被 not-null 拦截。事务回滚零残留（residue=0）。
- **存量升级路径（库 fleex_m26_stock）**：先以 `--spring.flyway.target=20261214180000` 应用 25 支（`Successfully applied 25 migrations … v20261214180000`，ddl-auto=none），再全链启动（validate 口径）：`Successfully applied 1 migration … now at version v20261215010000`，`Started FleexApplication` validate 冷启通过——第 26 支恰应用 1 支、新表空起步。
- **后端全量回归**：后端根 `mvn -B -ntp -o -DforkCount=1 test`（跑前查无并行 surefire）→ `BUILD SUCCESS`、`Total time: 17:07 min`，分模块 inventory 33 / inbound 59 / outbound 53 / billing 135 / integration 7 / integration-adapters 2 / fleex-app 381 = **670 全绿**（Failures 0 / Errors 0 / Skipped 0；surefire 报告逐模块求和复核一致）。
- 复验后已停应用与隔离 PG；共享 dev 数据目录实查不存在（`/tmp/fleex-dev-pgdata` 无），第二十六支未曾以草案形态应用共享环境，**无校验和冲突、无需 reset**；其他环境若曾以草案应用，须 reset 后重跑全链。
- **平台排期落档（Justin 2026-12-15 定）**：原文「排期，我建议按照，shopify, tiktok, ebay,amazon, walmart, temu, shopline的逻辑来」+「每一个申请需要如何实现，到时候你告诉我」——已更新 D0017 第 2 条与影响范围：实现顺序 **Shopify → TikTok → eBay → Amazon → Walmart → Temu → Shopline**（骨架包先行、首个适配器 Shopify），每平台开发者申请前由总控给 Justin 操作清单（申请入口/所需资料/审核周期/需他本人操作的步骤），审核等待与开发并行。落档证据：D0017 第 2 条排期/申请口径段 + 影响范围实现条 + 本节，互引 B2 双路调研报告（`~/workspace/research_notes/platform-api-verification-20261214/report.md`）。

### 落定处置（本批同批完成）

- 迁移文件头改为落定版并注明审核结论与复验摘要（落定修正：无）。
- `database/migrations/README.md` 第二十六支条目改为已落定：「26 支覆盖全部 124 实体/集合表」。
- `database/schema/closeout-tables.md` bl_dashboard_config 节去草案注；`database/schema/README.md` 状态行同步第二十六支落定、覆盖 124 表。
- `backend/fleex-app/src/main/resources/application-dev.yml` 头注迁移口径同步为「26 支，124 表」（仅头注文字）。
- D0017 平台排期与申请口径落档（见上）。

### 遗留（转总控）

- 任一其他环境如曾以草案形态应用过第二十六支，落定后校验和变化（头注），须 reset 后重跑全链；本机共享 dev 经实查未应用，无此处置。
- 平台骨架包按排期 Shopify 首发另派；每平台申请前总控给 Justin 操作清单（D0017 申请口径）。

## 2026-12-15 · 第二十七支迁移落定（平台层骨架）（Infra Owner，分支 feat/infra-migration27）

- **背景**：平台层骨架包（backend/README §92，决策 D0017 B2 / 规格 §11.1，排期 Shopify 首发）提出迁移草案 `V20261215030000__add_platform_skeleton_tables.sql`：新表 4 张——`int_platform_connection`（平台×店铺授权状态机六值、OAuth 令牌 AES-GCM 密文、state 哈希、水位、库存同步公式配置、backing 对接连接关联）/ `int_platform_sku_mapping` / `int_platform_location_mapping` / `int_platform_sync_run` + 3 条索引。存量口径：新表空起步、无回填，订单池/配对/inbox/outbox/异常队列复用对接一期表。
- **审核结论**：逐列与四实体对齐（BaseEntity 六列 + 各业务列类型/长度/可空逐项一致；三唯一约束名 `uq_int_platform_conn_shop`/`uq_int_platform_sku`/`uq_int_platform_location` 与实体 `@UniqueConstraint` 逐字一致；状态/模式/临界动作枚举 CHECK 与实体枚举同集；解绑形状 CHECK（DISABLED 无令牌）与服务层 disconnect 清令牌形态一致；比例 0–1000、数量非负、同步运行六计数非负域与服务层口径一致；跨表无 FK 合全仓约定）。**落定修正：无**（DDL 与草案一字未动，仅头注转落定）。
- **空库全链（隔离实例 PG 15527/应用 18127，ddl-auto=validate，devseed）**：日志原文 `Migrating schema "public" to version "20261215030000 - add platform skeleton tables"`、`Successfully applied 27 migrations to schema "public", now at version v20261215030000`；健康检查 UP、种子装载完成（tenant=1 customer=5PAE001 warehouse=1），`dev-smoke.sh` 尾行 `SMOKE ALL PASS`。JDBC 回读 flyway=27、public 表=129（128 实体/集合表 + flyway_schema_history）。
- **真服务平台腿**：OMP 登记 Shopify 店铺连接回 `PENDING_AUTHORIZATION`（backing integrationConnectionId 已建）；SKU 映射/位置映射 PUT upsert 落库（DB 回读 conns=2/sku_maps=1/loc_maps=1）；解绑回 `DISABLED` 且无令牌。**观察登记（转 Backend）**：应用凭证未配置时 `begin-authorization` 回 HTTP 500 通用错——`ShopifyApiException`「Shopify 应用凭证未配置…骨架期不冒充已联通」未映射为明示业务错误，与 backend §92「未配置明示拒绝」口径有别，属后端异常映射小缺陷，非迁移问题，本包不改后端代码。
- **pg_catalog 实建核对**：列数 connection 32 / sku_mapping 14 / location_mapping 11 / sync_run 20；约束 18 条（connection 8：主键+唯一+六 CHECK；sku/location 各 3；sync_run 4）；命名索引 3 条（`idx_int_platform_conn_tenant_status`/`idx_int_platform_conn_shop`/`idx_int_platform_sync_run_conn`）全数在册，与落定文件逐项相符。
- **约束探针（直插实测，17 路全符）**：放行 4——待授权、已授权、解绑无令牌、同步运行 PARTIAL 六计数。按名拦截 13——非法状态/库存模式被两枚举 CHECK、DISABLED 带令牌被 `ck_int_platform_conn_disabled_no_token`、比例 1001/负固定量被两域 CHECK、三唯一（店铺/SKU/位置）双插、SKU/位置非法状态、同步运行非法类型/状态/负计数被三 CHECK 拦截。事务回滚零残留（residue=0）。
- **存量升级路径（库 fleex_m27_stock）**：先以 `--spring.flyway.target=20261215010000` 应用 26 支（`Successfully applied 26 migrations … v20261215010000`，ddl-auto=none），再全链启动（validate 口径）：`Successfully applied 1 migration … now at version v20261215030000`，`Started FleexApplication` validate 冷启通过、健康 UP——第 27 支恰应用 1 支、四新表空起步。
- **后端全量回归**：后端根 `mvn -B -ntp -o -DforkCount=1 test`（跑前查无并行 surefire）→ `BUILD SUCCESS`、`Total time: 22:44 min`，分模块 inventory 33 / inbound 59 / outbound 53 / billing 135 / integration 7 / integration-adapters 7 / fleex-app 382 = **676 全绿**（基线 676 只增不减，Failures 0 / Errors 0 / Skipped 0；模块汇总行求和复核一致）。
- 复验后已停应用与隔离 PG；共享 dev 实查 flyway=26（max 20261215010000），第二十七支未曾以草案形态应用共享环境，**无校验和冲突、无需 reset**；其他环境若曾以草案应用，须 reset 后重跑全链。

### 落定处置（本批同批完成）

- 迁移文件头改为落定版并注明审核结论与复验摘要（落定修正：无）。
- `database/migrations/README.md` 第二十七支条目改为已落定：「27 支覆盖全部 128 实体/集合表」。
- `database/schema/integration-tables.md` 平台层节去草案注；`database/schema/README.md` 状态行同步第二十七支落定、覆盖 128 表。
- `backend/fleex-app/src/main/resources/application-dev.yml` 头注迁移口径同步为「27 支，128 表」（仅头注文字）。

### 遗留（转总控）

- 任一其他环境如曾以草案形态应用过第二十七支，落定后校验和变化（头注），须 reset 后重跑全链；本机共享 dev 经实查未应用，无此处置。
- Backend 接：`begin-authorization` 未配置凭证异常映射为明示业务错误（见真服务平台腿观察登记）；Frontend 平台管理面、QA 平台卷按 backend §92 接续。

## 2026-12-15 · 第二十八支迁移落定（预计到达日期）（Infra Owner，分支 feat/infra-migration28）

- **背景**：A25 前置后端包（backend/README §95，盘点 A25/B11，QA 第 65 轮未覆盖登记）提出迁移草案 `V20261215090000__add_inbound_expected_arrival_date.sql`：无新表，两存量表各增一列——`in_inbound_order.expected_arrival_date`（入库预计到达日期，date 可空、无 DB DEFAULT，省略 = 未申报 null、不回填）与 `int_forecast_pool.expected_arrival_date`（ERP 入库预报申报值，放行转核心入库单同源落库；退件预报恒空）。
- **审核结论**：两列与实体逐项对齐（`InboundOrder.expectedArrivalDate` / `ForecastPoolEntry.expectedArrivalDate` 均 LocalDate 可空、列名逐字一致；服务层 pushReturn 传 null、pushInbound 申报值落池、放行同源转核心单）。**落定修正一项**（草案 DDL 有别）：类型互斥 CHECK `ck_int_fpool_type_fields` 补退件预报 `expected_arrival_date is null`——预计到达为入库预报专属字段，与第二十五支落定修正② fba=false 同口径，不变量落 DB 兜底；除此一项外 DDL 与草案一字未动，既有 27 支原文未动。存量行新列全 null，约束重建不触存量。
- **空库全链（隔离实例 PG 15528/应用 18128，ddl-auto=validate，devseed）**：日志原文 `Migrating schema "public" to version "20261215090000 - add inbound expected arrival date"`、`Successfully applied 28 migrations to schema "public", now at version v20261215090000`；健康检查 UP、种子装载完成（tenant=1 customer=5PAE001 warehouse=1），`dev-smoke.sh`（BASE=18128）尾行 `SMOKE ALL PASS`。JDBC 回读 flyway=28、public 表=129（128 实体/集合表 + flyway_schema_history，本支无新表表数不变）。
- **真服务预计到达腿**：OMS 建单带 `expectedArrivalDate=2026-12-28` 回 IB00000002 同值，OMP 列表与 WMS 详情同源回读 `2026-12-28`，种子单 IB00000001 eta=null 不伪造；OMP 认领读面 `GET /api/omp/claims` 回空分页正常。DB 回读 inbound IB00000001 eta=null / IB00000002 eta=2026-12-28。
- **pg_catalog 实建核对**：两列均为 `date` / 可空 / 无默认值；`ck_int_fpool_type_fields` 定义含 RETURN 分支 `expected_arrival_date IS NULL`，与落定文件逐项相符。
- **约束探针（直插实测，5 路全符）**：放行 2——入库预报带 ETA、退件预报 ETA null。按名拦截 3——退件预报带 ETA 被 `ck_int_fpool_type_fields` 拦截、入库预报带 return_type 被既有互斥拦截（不破）、入库单非法日历日 `2026-02-30` 被 date 类型拦截。事务回滚零残留（residue=0）。
- **存量升级路径（库 fleex_m28_stock）**：先以 `--spring.flyway.target=20261215030000` 应用 27 支（`Successfully applied 27 migrations … v20261215030000`，ddl-auto=none），植入旧口径存量行（入库单 1 行、预报池入库/退件各 1 行），再全链启动（validate 口径）：`Successfully applied 1 migration … now at version v20261215090000`，`Started FleexApplication` validate 冷启通过、健康 UP——第 28 支恰应用 1 支、存量行新列全为空（flyway=28 inboundEtaNull=1 poolEtaNull=2 poolRows=2）。
- **后端全量回归**：后端根 `mvn -B -ntp -o -DforkCount=1 test`（跑前查无并行 surefire）→ `BUILD SUCCESS`、`Total time: 29:19 min`，分模块 inventory 33 / inbound 59 / outbound 53 / billing 135 / integration 7 / integration-adapters 7 / fleex-app 385 = **679 全绿**（基线 679 只增不减，Failures 0 / Errors 0 / Skipped 0；模块汇总行求和复核一致）。
- 复验后已停应用与隔离 PG；共享 dev 实查 flyway=27（max 20261215030000），第二十八支未曾以草案形态应用共享环境，**无校验和冲突、无需 reset**；其他环境若曾以草案应用，须 reset 后重跑全链。

### 落定处置（本批同批完成）

- 迁移文件头改为落定版并注明审核结论、落定修正一项与复验摘要。
- `database/migrations/README.md` 第二十八支条目改为已落定：「28 支覆盖全部 128 实体/集合表（本支无新表，表数不变）」。
- `database/schema/inbound-tables.md` in_inbound_order 节补 expected_arrival_date 字段行；`database/schema/integration-tables.md` 预报池行补预计到达口径；`database/schema/README.md` 状态行同步第二十八支落定。
- `backend/fleex-app/src/main/resources/application-dev.yml` 头注迁移口径同步为「28 支，128 表」（仅头注文字）。

### 遗留（转总控）

- 任一其他环境如曾以草案形态应用过第二十八支，落定后校验和变化（头注 + CHECK 修正），须 reset 后重跑全链；本机共享 dev 经实查未应用，无此处置。
- Frontend 接：OMP 认领监管页、OMS 预报表单/列表与 WMS 入库列表预计到达呈现；QA 接：TC-WP10-001 残腿补转（backend §95 接续）。

## 2026-12-15 · 迁移第二十九/三十支落定（custom token + 多仓选仓）（Infra Owner，分支 feat/infra-migration29-30）

- **背景**：Shopify custom app token 接入包（backend/README §96，Justin 定案「不是 public app，只取客户 Shopify 发货信息」/ D0017 B2 补注记）提出第二十九支草案 `V20261215110000__add_platform_custom_token.sql`（`int_platform_connection` 增 auth_method 默认 OAUTH 回填 + webhook_secret_cipher，解绑无令牌 CHECK 扩展覆盖 secret，无新表）；多仓选仓第一阶段后端包（backend/README §97，决策 D0018 / 补丁 P0018 / 规格 §5.9，只做美国）提出第三十支草案 `V20261215113000__add_warehouse_routing.sql`（新表 out_warehouse_routing_config / out_carrier_zone_rule + 出库单留痕三列 + out_exception.type 扩 ROUTING_FAILED）。
- **审核结论**：两支 DDL 与实体逐项对齐——auth_method varchar(16) 非空、webhook_secret_cipher varchar(2048) 可空与 PlatformConnection 一致；config 10 列 / zone_rule 11 列与 WarehouseRoutingConfig/CarrierZoneRule 一致（两唯一约束名与草案一致）；routing_carrier(32)/routing_zone/routing_trace(2048) 与 OutboundOrder 一致；ROUTING_FAILED 与 OutboundException 枚举一致。**落定修正：无**（两支 DDL 与草案一字未动，仅头注转落定；既有 28 支原文未动）。
- **空库全链（隔离库 fleex_m2930，共享实例 15457 隔离库/应用 18130，ddl-auto=validate，devseed）**：日志原文 `Migrating schema "public" to version "20261215110000 - add platform custom token"`、`Migrating schema "public" to version "20261215113000 - add warehouse routing"`、`Successfully applied 30 migrations to schema "public", now at version v20261215113000`；健康 UP、种子装载完成，`dev-smoke.sh`（BASE=18130）尾行 `SMOKE ALL PASS`。JDBC 回读 flyway=30、public 表=131（130 实体/集合表 + flyway_schema_history）。
- **真服务腿**：选仓配置 PUT/回读（customerId=1 enabled USPS priority [1]）、zone 单行维护与查询（仓 1 USPS 90000–96199 zone 2）；平台连接登记回 `status=PENDING_AUTHORIZATION`、`authMethod=OAUTH`、`hasWebhookSecret=false`（令牌不回显）。
- **pg_catalog 实建核对**：int_platform_connection 34 列、out_warehouse_routing_config 10 列、out_carrier_zone_rule 11 列、out_outbound_order 38 列；`ck_int_platform_conn_auth_method` 两值、`ck_int_platform_conn_disabled_no_token` 含 webhook_secret_cipher、两唯一（uk_out_routing_config_customer / uk_out_carrier_zone_rule_segment）、zone/邮编段两 CHECK、ck_out_exception_type 含 ROUTING_FAILED，与落定文件逐项相符。
- **约束探针（直插实测，12 路全符）**：放行 5——选仓配置、zone 规则、CUSTOM_TOKEN 连接、解绑清密连接、ROUTING_FAILED 异常。按名拦截 7——配置客户唯一、zone 段唯一、zone=0、邮编段倒置、非法 auth_method、解绑带 secret、非法异常类型。事务回滚零残留（residue=0）。
- **存量升级路径（库 fleex_m2930_stock）**：先以 `--spring.flyway.target=20261215090000` 应用 28 支（`Successfully applied 28 migrations … v20261215090000`），植入旧口径连接行（stock-shop.myshopify.com AUTHORIZED），再全链 validate 启动：`Successfully applied 2 migrations … now at version v20261215113000`，`Started FleexApplication` validate 冷启通过、健康 UP——存量行 auth_method 回填 OAUTH、webhook_secret_cipher 为空，选仓两新表空起步（flyway=30）。
- **后端全量回归**：后端根 `mvn -B -ntp -o -DforkCount=1 test`（跑前查无并行 surefire）→ `BUILD SUCCESS`、`Total time: 26:54 min`，分模块 inventory 33 / inbound 59 / outbound 60 / billing 135 / integration 7 / integration-adapters 8 / fleex-app 386 = **688 全绿**（基线 688 只增不减，Failures 0 / Errors 0 / Skipped 0；模块汇总行求和复核一致）。
- 复验后已停隔离应用；共享 dev 实查 flyway=27（max 20261215030000），第二十八至三十支均未曾以草案形态应用共享环境，**无校验和冲突、无需 reset**；其他环境若曾以草案应用，须 reset 后重跑全链。

### 落定处置（本批同批完成）

- 两支迁移文件头改为落定版并注明审核结论与复验摘要（落定修正：无）。
- `database/migrations/README.md` 第二十九/三十支条目改为已落定：「30 支覆盖全部 130 实体/集合表」。
- `database/schema/integration-tables.md` 平台层节去草案注；`database/schema/outbound-tables.md` 补选仓两节；`database/schema/README.md` 状态行同步第二十九/三十支落定、覆盖 130 表。
- `backend/fleex-app/src/main/resources/application-dev.yml` 头注迁移口径同步为「30 支，130 表」（仅头注文字）。

### 遗留（转总控）

- 任一其他环境如曾以草案形态应用过第二十九/三十支，落定后校验和变化（头注），须 reset 后重跑全链；本机共享 dev 经实查未应用，无此处置。
- QA 接：平台卷 custom token 腿、选仓卷（backend §96/§97 接续）；真实客户 token 联通与 zone 表数据来源待运营/客户侧。

## 2026-12-15 · 迁移第三十一支落定（双标记 DB 默认值）（Infra Owner，分支 feat/infra-migration31）

- **背景**：A 类剩余收口包（backend/README §104，盘点 A9 / QA56 观察项）提出第三十一支草案 `V20261215190000__outbound_dual_marker_defaults.sql`——迁移 23 双标记三列（source_type/execution_type/settlement_mode）补 DB 默认值，直写 SQL 不再须自带三列；无新表、无列变更。
- **审核结论**：三列默认值 OMS_MANUAL / SELF_OPERATED_WAREHOUSE / PLATFORM_SETTLED 与迁移 23 存量回填及 OutboundOrder 实体字段默认值逐项一致，均在各自 CHECK 取值集内。**落定修正：无**（DDL 与草案一字未动，仅头注转落定；既有 30 支原文未动）。
- **空库全链（隔离库 fleex_m31，共享实例 15457 隔离库/应用 18131，ddl-auto=validate，devseed）**：日志原文 `Successfully applied 31 migrations to schema "public", now at version v20261215190000`；健康 UP、种子装载完成，`dev-smoke.sh`（BASE=18131）尾行 `SMOKE ALL PASS`。JDBC 回读 flyway=31、public 表=131（130 实体/集合表 + flyway_schema_history）。
- **真服务/直写探针**：information_schema 三列 column_default 逐项为 `'OMS_MANUAL'` / `'SELF_OPERATED_WAREHOUSE'` / `'PLATFORM_SETTLED'`（均 NOT NULL）；直写 INSERT 省略三列 returning 回 OMS_MANUAL | SELF_OPERATED_WAREHOUSE | PLATFORM_SETTLED，探针行已删零残留。
- **存量升级路径（库 fleex_m31_stock）**：先以 `--spring.flyway.target=20261215113000` 应用 30 支（`Successfully applied 30 migrations … v20261215113000`），再全链 validate 启动：`Successfully applied 1 migration … now at version v20261215190000`，`Started FleexApplication` validate 冷启通过、健康 UP（flyway=31）。
- **后端全量回归**：后端根 `mvn -B -ntp -DforkCount=1 test`（跑前查无并行 surefire）→ `BUILD SUCCESS`、`Total time: 18:04 min`，分模块 inventory 33 / inbound 59 / outbound 60 / billing 135 / integration 7 / integration-adapters 43 / fleex-app 387 = **724 全绿**（基线 724 只增不减，Failures 0 / Errors 0 / Skipped 0；模块汇总求和复核一致）。
- 复验后已停隔离应用；共享 dev 重启前实查 flyway=30（max 20261215113000），第三十一支未曾以草案形态应用共享环境，**无校验和冲突、无需 reset**；其他环境若曾以草案应用，须 reset 后重跑全链。注：复验中途运行时重启清 /tmp（共享 dev PG 数据目录随之重置、种子待重装），隔离两腿已在重起实例上重跑取证。

### 落定处置（本批同批完成）

- 迁移文件头改为落定版并注明审核结论与复验摘要（落定修正：无）。
- `database/migrations/README.md` 第三十一支条目改为已落定：「31 支覆盖全部 130 实体/集合表」。
- `database/schema/README.md` 状态行同步第三十一支落定、覆盖 130 表不变。
- `backend/fleex-app/src/main/resources/application-dev.yml` 头注迁移口径同步为「31 支，130 表」（仅头注文字）。

### 遗留（转总控）

- 任一其他环境如曾以草案形态应用过第三十一支，落定后校验和变化（头注），须 reset 后重跑全链；本机共享 dev 经实查未应用，无此处置。

## 2026-12-16 · 生产部署就绪清单（Infra Owner，分支 feat/infra-deploy-readiness）

- 汇总生产部署待定项成清单：`开发文档/生产部署就绪清单-20261216.md`——九项（调度主开关 C12、ddl-auto C13、部署环境、Jenkins、凭证密钥注入 C14、固定出口 IP C15、附件卷备份监控、ClamAV 生产部署、租户容量阈值 C16），逐项现状出处（盘点 C12–C16、application.yml、第二十二/二十三支登记、D0014/D0017 B4）+ 推荐默认 + 需 Justin 拍板标记，并给首客上线前必须齐/可随首个对象补的就绪判定建议。
- 本包只写文档，未改代码/配置/迁移；拍板后逐项另派实现/部署包（prod profile、Jenkins job、备份巡检等）。

## 2026-12-17 · 迁移第三十二支落定（审计 category）（Infra Owner，分支 feat/infra-migration32）

- **背景**：操作审计日志查询面（backend/README §112，承接 TC-WP01-015）提出第三十二支草案 `V20261217110000__add_audit_log_category.sql`——`platform_audit_log` 增 `category` 查询分类列（BATCH/CONFIGURATION/CONNECTION/OPERATION，存量按动作口径回填）+ 分类/操作者/动作三条查询索引；detail 脱敏在应用层写入与回读双重执行，本支不改写存量 detail。无新表。
- **审核结论**：category varchar(24) 非空默认 'OPERATION' 与 `AuditLog.category`（nullable=false, length=24, 默认 OPERATION）逐项一致；回填 CASE 与 `AuditService.classify` 同序同口径（批量优先、其次连接管理、再次配置变更、其余一般操作，含 PLATFORM_ 前缀归 CONNECTION 先于 SYNC_SETTINGS 配置判定的顺序）；三条索引（tenant+category+id desc / tenant+actor_type+actor_account+id desc / tenant+action+id desc）与查询面筛选/排序口径对齐，既有 (tenant_id,target_type,target_id) 索引保留不冲突。**落定修正：无**（DDL 与草案一字未动，仅头注转落定；既有 31 支原文未动）。
- **空库全链（隔离库 fleex_m32，共享实例 15457 隔离库/应用 18132，ddl-auto=validate，devseed）**：日志原文 `Migrating schema "public" to version "20261217110000 - add audit log category"`、`Successfully applied 32 migrations to schema "public", now at version v20261217110000`；健康 UP、种子装载完成，`dev-smoke.sh`（BASE=18132）尾行 `SMOKE ALL PASS`。JDBC 回读 flyway=32、public 表=131（130 实体/集合表 + flyway_schema_history，本支无新表表数不变）。
- **真服务审计腿**：`GET /api/omp/audit-logs?category=OPERATION` 回读种子审计行 category=OPERATION、detail 原样；种子审计 20 行分类回读全 OPERATION。
- **pg_catalog 实建核对**：category 列 varchar(24)/非空/默认 'OPERATION'；`ck_platform_audit_log_category` 四值 CHECK；三条新索引定义与落定文件逐项相符。
- **约束探针（直插实测，3 路全符）**：放行 2——category=BATCH 直插、省略 category 回默认 OPERATION。按名拦截 1——category=BOGUS 被 `ck_platform_audit_log_category` 拦截（SQLState 23514）。事务回滚零残留（tenant 999 行数=0）。
- **存量升级路径（库 fleex_m32_stock）**：先以 `--spring.flyway.target=20261215190000` 应用 31 支（`Successfully applied 31 migrations … v20261215190000`，ddl-auto=none），植入旧口径审计行 9 行（BATCH_RELEASE / ORDER_POOL_BATCH_RELEASE / PLATFORM_CUSTOM_TOKEN_CONNECTED / INTEGRATION_CONNECTION_APPROVED / WAREHOUSE_ROUTING_CONFIG_UPDATED / EXCHANGE_RATE_UPDATED / DASHBOARD_CONFIG_SAVED / CUSTOMER_CREATED / LOGIN），再全链 validate 启动：`Successfully applied 1 migration … now at version v20261217110000`，`Started FleexApplication` validate 冷启通过、健康 UP——回填 BATCH×2/CONNECTION×2/CONFIGURATION×3/OPERATION×2 逐项正确（flyway=32）。
- **后端全量回归**：后端根 `mvn -B -ntp -o -DforkCount=1 test`（跑前查无并行 surefire；首跑中途运行时重启清 /tmp 致中断，已整轮重跑）→ `BUILD SUCCESS`、`Total time: 18:19 min`，分模块 inventory 33 / inbound 59 / outbound 60 / billing 135 / integration 7 / integration-adapters 43 / fleex-app 402 = **739 全绿**（基线 739 只增不减，Failures 0 / Errors 0 / Skipped 0；模块汇总求和复核一致）。
- 复验后已停隔离应用；共享 dev 实查 flyway=31（max 20261215190000），第三十二支未曾以草案形态应用共享环境，**无校验和冲突、无需 reset**；其他环境若曾以草案应用，须 reset 后重跑全链。

### 落定处置（本批同批完成）

- 迁移文件头改为落定版并注明审核结论与复验摘要（落定修正：无）。
- `database/migrations/README.md` 第三十二支条目改为已落定：「32 支覆盖全部 130 实体/集合表（本支无新表，表数不变）」。
- `database/schema/platform-masterdata-baseline-tables.md` 审计行去草案注转正；`database/schema/README.md` 状态行同步第三十二支落定。
- `backend/fleex-app/src/main/resources/application-dev.yml` 头注迁移口径同步为「32 支，130 表」（仅头注文字）。

### 遗留（转总控）

- 任一其他环境如曾以草案形态应用过第三十二支，落定后校验和变化（头注），须 reset 后重跑全链；本机共享 dev 经实查未应用，无此处置。
- Frontend 接：审计日志分类/关键词查询面；QA 接：审计分类/脱敏/三类覆盖腿（backend §112 接续）。

## 2026-12-17 · 迁移第三十三支落定（条件必填 CHECK）+ B17 Jenkins 夜间回归配置（Infra Owner，分支 feat/infra-migration33-jenkins）

- **背景**：B16 后端小项（backend/README §113，决策 D0019 B16⑧）提出第三十三支草案 `V20261217130000__add_conditional_required_checks.sql`——无新表、无列变更，只加状态条件 CHECK 7 条：截单 COMPLETED⇒completion_mode 非空、REJECTED⇒reject_reason 非空白、RETURN_TO_STOCK⇒return_to_stock_doc_no 非空白；异常件 CLOSED⇒disposition_code/converted_claim_doc_no 必居其一非空白；费用项 DISPOSITION_QTY⇒disposition_action 非空白；产品 REJECTED⇒review_reason 非空白；出库 UPLOAD_LABEL⇒label_file_ref 非空白。范围只收应用层已无条件维护且无回落语义的条件必填；物流费「阈值与模式配套」因回落语义相悖不收（freight-tables 备案维持）。不回填、不修正存量。
- **审核结论**：7 条 CHECK 与应用层维护口径逐项对齐——截单确认/拒绝事务内同批写状态与完成方式/回库单号/拒绝原因（InterceptionService，拒绝原因空白先行拦截）；异常件关闭必有去向（ExceptionParcelService，无去向关闭无入口）；费用项保存校验 DISPOSITION_QTY 必须指定 dispositionAction（FeeItemService）；产品驳回原因必填（TC-WP02-004）；出库建单/改渠道 UPLOAD_LABEL 校验 label_file_ref（TC-WP05-011）。空白判定统一 `btrim(...) <> ''`，与应用层 isBlank 口径一致（纯空白不算已填）。**落定修正：无**（DDL 与草案一字未动，仅头注转落定；既有 32 支原文未动）。
- **空库全链（隔离库 fleex_m33，PG 15533/应用 18133，ddl-auto=validate，devseed）**：日志原文 `Migrating schema "public" to version "20261217130000 - add conditional required checks"`、`Successfully applied 33 migrations to schema "public", now at version v20261217130000`；健康 UP、种子装载完成，`dev-smoke.sh`（BASE=18133）尾行 `SMOKE ALL PASS`。JDBC 回读 flyway=33、public 表=131（130 实体/集合表 + flyway_schema_history，本支无新表表数不变）。
- **pg_catalog 实建核对**：7 条约束（`ck_out_interception_completed_mode`/`ck_out_interception_rejected_reason`/`ck_out_interception_return_doc_no`/`ck_in_exception_parcel_closed_destination`/`ck_bl_fee_item_disposition_action`/`ck_md_product_rejected_reason`/`ck_out_outbound_upload_label_file`）定义与落定文件逐项相符。
- **约束探针（直插实测，20 路全符）**：放行 13——截单 COMPLETED+DIRECT_CANCEL / COMPLETED+RETURN_TO_STOCK+回库单号 / REJECTED+原因 / REQUESTED 全空；异常件 CLOSED+disposition_code / CLOSED+仅 converted_claim_doc_no / PENDING 全空；费用项 DISPOSITION_QTY+动作 / QTY 空动作；产品 REJECTED+原因 / APPROVED 空原因；出库 UPLOAD_LABEL+文件引用 / WAREHOUSE_LABEL 空引用。按名拦截 7——COMPLETED 空 completion_mode、REJECTED 纯空白原因、RETURN_TO_STOCK 纯空白回库单号、CLOSED 无去向、DISPOSITION_QTY 纯空白动作、产品 REJECTED 纯空白原因、UPLOAD_LABEL 纯空白文件引用，均被对应约束拦截（SQLState 23514）。事务回滚零残留（tenant 999999 五表行数=0）。
- **存量升级路径（库 fleex_m33_stock）**：先以 `--spring.flyway.target=20261217110000` 应用 32 支（`Successfully applied 32 migrations … v20261217110000`，ddl-auto=none），植入五表合规存量行 5 行（截单回库完成/异常件转认领关闭/DISPOSITION_QTY 费用项/产品驳回带原因/UPLOAD_LABEL 带文件引用），再全链 validate 启动：`Successfully applied 1 migration … now at version v20261217130000`，`Started FleexApplication` validate 冷启通过、健康 UP——第 33 支恰应用 1 支，合规存量零改动。
- **违反存量明示失败（库 fleex_m33_bad）**：32 支 + 违反行 1 行（截单 COMPLETED 无 completion_mode）全链启动，日志原文 `Migration of schema "public" to version "20261217130000 - add conditional required checks" failed! Changes successfully rolled back.`，根因原文 `ERROR: check constraint "ck_out_interception_completed_mode" of relation "out_interception_request" is violated by some row`——存量违反加约束即明示失败并整体回滚，不静默改数据，与草案存量口径一致；真实环境若有违反行，须先按业务口径处置该行再重跑迁移。
- **B17 Jenkins 夜间回归配置（D0019 B17，落位待 Justin 定）**：job 配置已备 `qa/config/jenkins/Jenkinsfile.nightly`（Pipeline：每日 02:00 Asia/Shanghai 定时 + 手动里程碑触发、禁并发、90 分钟超时、环境前置核查含 clamd PING 探活、唯一命令 `WITH_E2E=1 ./qa/automation/run-all.sh`、三份 HTML 报告归档保留 30 天、失败明示行供晨报归因）+ `qa/config/jenkins/README-夜间回归job配置.md`（job 定义/节点前置清单/落位待拍板三项/首跑验证口径）；`qa/config/Jenkins分工提案.md` 与 `qa/config/README.md` 状态行同步。白天 run-all 默认关 E2E 不变。**未挂载、未实跑**：Jenkins 本体落位（生产部署就绪清单第 4 项）待 Justin 拍板，落位后手动首跑全量含 E2E 全绿 + 停 clamd 前置段明示红两项证据齐才算 B17 落地，不冒充已自动跑。
- **后端全量回归**：后端根 `mvn -B -ntp -o -DforkCount=1 test`（跑前查无并行 surefire）→ `BUILD SUCCESS`、`Total time: 18:41 min`，分模块 inventory 33 / inbound 59 / outbound 60 / billing 135 / integration 7 / integration-adapters 43 / fleex-app 405 = **742 全绿**（基线 742 只增不减，Failures 0 / Errors 0 / Skipped 0；surefire 求和复核一致）。
- 复验后已停隔离应用与隔离 PG（15533，fleex_m33/fleex_m33_stock/fleex_m33_bad 三库数据目录 /tmp/fleex-m33-pgdata）。共享 dev 实例（15457）核查时未运行，未能实查其 flyway 版本；本机共享 dev 数据目录在存量库准备时被误以默认路径重新 initdb（原目录若有旧种子数据已重置，种子可经 dev-db reset + dev-up --seed 重装，无业务数据），下一轮 QA 全量前按既有口径 reset 重装即可。

### 落定处置（本批同批完成）

- 迁移文件头改为落定版并注明审核结论与复验摘要（落定修正：无）。
- `database/migrations/README.md` 第三十三支条目改为已落定：「33 支覆盖全部 130 实体/集合表（本支无新表，表数不变）」。
- `database/schema/` 五表注记同步转正（interception/inbound/billing/outbound/platform-masterdata-baseline 对应行 + `database/schema/README.md` 状态行）。
- `backend/fleex-app/src/main/resources/application-dev.yml` 头注迁移口径同步为「33 支，130 表」（仅头注文字）。
- B17 配置三件：`qa/config/jenkins/Jenkinsfile.nightly`、`qa/config/jenkins/README-夜间回归job配置.md`，分工提案与 qa/config README 状态行同步。

### 遗留（转总控）

- 任一环境如曾以草案形态应用过第三十三支，落定后校验和变化（头注），须 reset 后重跑全链；真实环境存量若有违反行，迁移明示失败，须先处置违反行再重跑（口径见上）。
- Justin 拍板：Jenkins 落位/通知通道/节点常开（生产部署就绪清单第 4 项）；拍板后 Infra 建 job 首跑验证。
- QA 接：B16 币种下发/首页权限门腿（backend §113 接续）；夜间回归挂载后首跑结果进 QA 归因口径。

## 2026-12-17 · prod profile 预备（Infra Owner，分支 feat/infra-prod-profile）

- **背景**：生产部署就绪清单（`开发文档/生产部署就绪清单-20261216.md`）第 2 项推荐默认「新建 application-prod.yml：validate + Flyway 开 + legacy 关，update 不带入生产；实现包由 Infra 出 prod profile + 启动校验（占位密钥/legacy 开启时拒绝启动）」。本包按推荐默认预备配置与启动校验，**不改业务逻辑、不构成部署执行**；部署拍板项仍待 Justin（见遗留）。
- **application-prod.yml**（`backend/fleex-app/src/main/resources/`，头注逐项标注待拍板）：ddl-auto=validate、Flyway 开（validate-on-migrate 开、baseline-on-migrate 关、locations env 可注入）；legacy-header-mode 硬关不 env 化；调度主开关 env 化 `${FLEEX_SCHEDULING_ENABLED:false}` 默认关（开启时点待拍板，子任务开关沿用 application.yml 不擅自改）；公告附件 scan.provider 硬写 clamav + require-scan 明示开（清单第 8 项 / D0017 B4，clamd host/port env 默认本机 3310）；数据源/凭证密钥/附件根三项必填 env 无默认值（DB_URL/DB_USERNAME/DB_PASSWORD、FLEEX_INTEGRATION_CREDENTIAL_KEY、FLEEX_ANNOUNCEMENT_ATTACHMENT_ROOT，缺失即启动失败，不回落开发口径）；健康检查 details 不外露维持。
- **启动校验** `ProdProfileStartupValidator`（fleex-app config，`@Profile("prod")` 专属装配，非 prod 环境零影响）：违规聚合明示后拒绝启动——prod 与 dev/devseed 同开、legacy 开态（含覆盖开态）、ddl-auto 非 validate、Flyway 关、凭证密钥空白/开发占位/非 base64 32 字节、数据源开发默认口令/开发库名 fleex_dev/账号口令空白、扫描 provider 非 clamav、require-scan 关、附件根非绝对路径。违规信息只写配置项名与口径，永不回显密钥/口令原文。调度开关不强制开启（拍板项），仅日志记录当前状态。`CredentialCipher.DEV_PLACEHOLDER_KEY_B64` 转公开常量供校验比对（占位值源码公开非秘密，加密逻辑未动）。
- **测试**：新增 `ProdProfileStartupValidatorTest` 6 例（合规通过、占位/空白/畸形密钥拒绝、legacy/devseed/ddl+flyway 聚合拒绝、扫描/附件根/数据源拒绝且不回显口令、prod yml 口径钉住、校验器仅 prod 装配）。定向跑 `Tests run: 6, Failures: 0, Errors: 0, Skipped: 0`；后端全量回归（backend 根 `mvn -B -ntp -o -DforkCount=1 test`，首跑中途运行时重启中断已整轮重跑）`BUILD SUCCESS`、`Total time: 24:20 min`，分模块 inventory 33 / inbound 59 / outbound 60 / billing 135 / integration 7 / integration-adapters 43 / fleex-app 411 = **748 全绿**（基线 742 只增不减，+6 本包新例，Failures 0 / Errors 0 / Skipped 0）。未做 prod 真服务冷启实证（无生产库/真密钥/clamd 生产落位，属部署拍板后事项，不冒充）。
- 无迁移、无契约、无规格变更；application.yml/application-dev.yml 未动，开发口径不变。

### 遗留（转总控）

- Justin 拍板（生产部署就绪清单）：部署环境选型/地域/预算/域名（第 3 项）、调度主开关开启时点（第 1 项，开启前逐子任务核对 cron 时区）、凭证密钥生成与保管人（第 5 项）、附件卷备份保留期/异地落点（第 7 项）、租户容量阈值数值（第 9 项）、Jenkins 落位（第 4 项）、固定出口 IP 随首个白名单厂商（第 6 项）。
- 拍板后部署包：生产机装 PG16/Redis/ClamAV（freshclam）、注入真密钥与 env、附件持久卷 + 备份巡检、prod 冷启全链实证（空库迁移 + validate + 健康 + 冒烟）、调度子任务逐个核对后开启。
- QA 接：prod 启动校验黑盒腿（违规配置拒绝启动）可在部署环境就绪后补转；本包单测已钉口径。

## 2026-12-18 · 迁移第三十四支落定（platformFulfillmentRef 持久化，Infra Owner，分支 feat/infra-migration34）

- **背景**：剩余登记项清扫（backend/README §115，承 §92/§105 登记）提出第三十四支草案 `V20261218120000__add_platform_fulfillment_ref.sql`——无新表，`int_order_pool` 增 `platform_fulfillment_ref`（varchar(256) 可空、无 DB DEFAULT）：拉单/webhook 摄入时持久化 PlatformOrderRecord 的 platformFulfillmentRef，自动发货确认回传原样携带（Shopify FulfillmentOrder gid 等，此前恒传 null、Shopify fulfillmentCreate 缺引用必失败）；存量行与 ERP 单为空、不回填、不伪造。
- **审核结论**：列定义与实体 `OrderPoolEntry.platformFulfillmentRef`（`@Column(name="platform_fulfillment_ref", length=256)`、可空）逐项一致；可空无默认与「存量/ERP 单为空」口径一致，不伪造引用。**落定修正：无**（DDL 与草案一字未动，仅头注转落定；既有 33 支原文未动）。
- **空库全链（隔离库 fleex_m34，PG 15534/应用 18134，ddl-auto=validate，devseed）**：日志原文 `Migrating schema "public" to version "20261218120000 - add platform fulfillment ref"`、`Successfully applied 34 migrations to schema "public", now at version v20261218120000`；健康 UP、种子装载完成，`dev-smoke.sh`（BASE=18134）尾行 `SMOKE ALL PASS`。JDBC 回读 flyway=34、public 表=131（130 实体/集合表 + flyway_schema_history，本支无新表表数不变）。
- **information_schema 实建核对**：`platform_fulfillment_ref | character varying | 256 | YES | null`，与落定文件逐项相符。
- **存量升级路径（库 fleex_m34_stock）**：先以 `--spring.flyway.target=20261217130000` 应用 33 支（`Successfully applied 33 migrations … v20261217130000`，ddl-auto=none），植入存量池单 1 行（id=999001，ERP 口径），再全链 validate 启动：`Successfully applied 1 migration … now at version v20261218120000`，`Started FleexApplication` validate 冷启通过、健康 UP——第 34 支恰应用 1 支，存量行 `platform_fulfillment_ref` 为空、零改动。
- **列探针（直写实测，2 路全符）**：写入 `gid://shopify/FulfillmentOrder/1` 放行并回读一致；写入 257 字符超长明示拒绝，错误原文 `ERROR: value too long for type character varying(256)`。
- **后端全量回归**：后端根 `mvn -B -ntp -o -DforkCount=1 test`（跑前查无并行 surefire）→ `BUILD SUCCESS`、`Total time: 52:52 min`，分模块 inventory 33 / inbound 59 / outbound 60 / billing 135 / integration 7 / integration-adapters 43 / fleex-app 415 = **752 全绿**（基线 752 只增不减，Failures 0 / Errors 0 / Skipped 0；surefire 求和复核一致）。
- 复验后已停隔离应用；隔离 PG（15534，fleex_m34/fleex_m34_stock 两库数据目录 /tmp/fleex-m34-pgdata）随本批收尾停服。共享 dev 未触碰；任一环境如曾以草案形态应用过第三十四支，落定后校验和变化（头注），须 reset 后重跑全链。

### 落定处置（本批同批完成）

- 迁移文件头改为落定版并注明审核结论与复验摘要（落定修正：无）。
- `database/migrations/README.md` 第三十四支条目改为已落定：「34 支覆盖全部 130 实体/集合表（本支无新表，表数不变）」。
- `database/schema/integration-tables.md` int_order_pool 行补 platform_fulfillment_ref 说明；`database/schema/README.md` 状态行同步第三十四支落定。
- `backend/fleex-app/src/main/resources/application-dev.yml` 头注迁移口径同步为「34 支，130 表」（仅头注文字）。

### 遗留（转总控）

- 任一环境如曾以草案形态应用过第三十四支，落定后校验和变化（头注），须 reset 后重跑全链。
- QA 接：platformFulfillmentRef 持久化/回传携带腿（backend §115 接续）；承运商代码映射仍随各平台真实联通另包（无真实映射数据不臆造）。

## 2026-12-19 · 迁移第三十五支落定（平台订单规则引擎，Infra Owner，分支 feat/infra-migration35）

- **背景**：平台订单规则引擎（backend/README §116，TC-WP10-012 / 规格 §11.1.5）提出第三十五支草案 `V20261219090000__add_platform_order_rule.sql`——新表 `int_platform_order_rule`（客户级订单规则：条件组 JSON、动作三件套发货仓库+物流渠道三类面单+自动审核、延时 0–24h、列表序优先级首命中）+ 1 条索引 `idx_int_platform_order_rule_customer`；存量 `int_order_pool` 增规则命中留痕五列（matched_rule_id/rule_due_at/rule_applied_at/label_type 可空、rule_auto_audit 非空默认 false）。存量口径：新表空起步、无回填，存量池单不伪造命中。表数 130 → 131 实体/集合表。
- **审核结论**：新表 18 列与 `PlatformOrderRule` 实体（BaseEntity 六列 + 业务十二列：customer_id/name(128)/enabled/priority/delay_hours/apply_scope(16)/conditions_json(16384)/delivery_mode(24)/warehouse_id/channel_code(64)/label_type(24)/auto_audit，非空口径）逐项一致；池单五列与 `OrderPoolEntry` 注解（label_type length=24、rule_auto_audit nullable=false，其余可空）一致；延时 0–24、apply_scope 两值、delivery_mode 仅 DROP_SHIPPING、label_type 三值四条 CHECK 与实体枚举及服务层口径一致。**落定修正：无**（DDL 与草案一字未动，仅头注转落定；既有 34 支原文未动）。
- **空库全链（隔离库 fleex_m35，PG 15535/应用 18135，ddl-auto=validate，devseed）**：日志原文 `Migrating schema "public" to version "20261219090000 - add platform order rule"`、`Successfully applied 35 migrations to schema "public", now at version v20261219090000`；健康 UP、种子装载完成，`dev-smoke.sh`（BASE=18135）尾行 `SMOKE ALL PASS`。JDBC 回读 flyway=35、public 表=132（131 实体/集合表 + flyway_schema_history）。
- **pg_catalog/information_schema 实建核对**：`int_platform_order_rule` 18 列类型/长度/可空与落定文件逐项相符；池单五列为 matched_rule_id bigint 可空、rule_due_at/rule_applied_at timestamptz 可空、label_type varchar(24) 可空、rule_auto_audit boolean 非空默认 false；约束 `ck_int_platform_order_rule_delay/scope/delivery/label` 四 CHECK + 主键、索引 `idx_int_platform_order_rule_customer` 在册，定义与落定文件逐项相符。
- **约束探针（直写实测，7 路全符，事务回滚零残留）**：delay_hours=0 与 =24 放行；25 与 -1 被 `ck_int_platform_order_rule_delay` 按名拦截；非法 apply_scope/delivery_mode/label_type 分别被对应 CHECK 按名拦截。
- **存量升级路径（库 fleex_m35_stock）**：先以 `--spring.flyway.target=20261218120000` 应用 34 支（`Successfully applied 34 migrations … v20261218120000`，ddl-auto=none），植入存量池单 1 行（id=999001，ERP_CONNECTION 口径），再全链 validate 启动：`Successfully applied 1 migration … now at version v20261219090000`，`Started FleexApplication` validate 冷启通过、健康 UP——第 35 支恰应用 1 支，存量行命中五列为空/false、零改动，新表 rules=0 空起步。
- **后端全量回归**：后端根 `mvn -B -ntp -o -DforkCount=1 test`（跑前查无并行 surefire）→ `BUILD SUCCESS`、`Total time: 29:17 min`，分模块 inventory 33 / inbound 59 / outbound 60 / billing 135 / integration 7 / integration-adapters 43 / fleex-app 419 = **756 全绿**（基线 756 只增不减，Failures 0 / Errors 0 / Skipped 0；surefire 求和复核一致）。
- 复验后已停隔离应用与隔离 PG（15535，fleex_m35/fleex_m35_stock 两库数据目录 /tmp/fleex-m35-pgdata）。共享 dev 未触碰；任一环境如曾以草案形态应用过第三十五支，落定后校验和变化（头注），须 reset 后重跑全链。

### 落定处置（本批同批完成）

- 迁移文件头改为落定版并注明审核结论与复验摘要（落定修正：无）。
- `database/migrations/README.md` 第三十五支条目改为已落定：「35 支覆盖全部 131 实体/集合表」。
- `database/schema/integration-tables.md` int_platform_order_rule 行去草案注；`database/schema/README.md` 状态行同步第三十五支落定、覆盖 131 表。
- `backend/fleex-app/src/main/resources/application-dev.yml` 头注迁移口径同步为「35 支，131 表」（仅头注文字）。

### 遗留（转总控）

- 任一环境如曾以草案形态应用过第三十五支，落定后校验和变化（头注），须 reset 后重跑全链。
- QA 接：平台订单规则引擎黑盒腿（backend §116 接续，TC-WP10-012）。

## 2026-12-20 · 迁移第三十六支落定（充值幂等键，Infra Owner，分支 feat/infra-migration36）

- **背景**：深挖三轮·后端（backend/README §122，契约 OMS v1.0.36）提出第三十六支草案 `V20261220090000__add_recharge_idempotency_key.sql`——无新表，存量 `bl_recharge_order` 增 `idempotency_key`（varchar(128) 可空、无 DB DEFAULT；OMS 经 Idempotency-Key 头携带，未携带为空维持原口径）+ 部分唯一索引 `uq_bl_recharge_order_idempotency_key`（tenant_id + customer_id + idempotency_key，WHERE idempotency_key IS NOT NULL）。存量口径：存量行新列为空、不回填（历史提交无幂等键事实，不伪造）。表数不变，仍为 131 实体/集合表。
- **审核结论**：新列与 `RechargeOrder.idempotencyKey` 注解（`@Column(length = 128)`、可空）逐项一致；索引三列（tenant_id/customer_id 既有非空列 + 新列）与服务层口径一致——`RechargeService.submit` 空白键归 null、trim 后超 128 拒绝、同键同载荷回原单、同键异载荷 409，客户行悲观锁串行化、DB 部分唯一索引兜底。空串键在 DB 层按非空键唯一（探针 P7/P8），服务层空白归 null 使该形态经 API 不可达，不构成口径冲突。**落定修正：无**（DDL 与草案一字未动，仅头注转落定；既有 35 支原文未动）。
- **空库全链（隔离库 fleex_m36，PG 15536/应用 18136，ddl-auto=validate，devseed）**：日志原文 `Migrating schema "public" to version "20261220090000 - add recharge idempotency key"`、`Successfully applied 36 migrations to schema "public", now at version v20261220090000`；健康 UP、种子装载完成，`dev-smoke.sh`（BASE=18136）尾行 `SMOKE ALL PASS`。JDBC 回读 flyway=36、public 表=132（131 实体/集合表 + flyway_schema_history，本支无新表表数不变）。
- **pg_catalog/information_schema 实建核对**：`idempotency_key | character varying | 128 | YES | null`，与落定文件逐项相符；`bl_recharge_order` 共 16 列；索引定义原文 `CREATE UNIQUE INDEX uq_bl_recharge_order_idempotency_key ON public.bl_recharge_order USING btree (tenant_id, customer_id, idempotency_key) WHERE (idempotency_key IS NOT NULL)`，与落定文件逐项相符。
- **约束探针（直写实测，10 路全符，事务回滚零残留）**：首键放行；同租户同客户同键被 `uq_bl_recharge_order_idempotency_key` 按名拦截（23505）；同键异客户、异租户放行；null 键同租户同客户两行放行（部分索引不约束空键）；空串键首行放行、第二行按名拦截；128 字符键放行、129 字符明示拒绝（`value too long for type character varying(128)`）。回滚后探针租户残留 0 行。
- **存量升级路径（库 fleex_m36_stock）**：先以 `--spring.flyway.target=20261219090000` 应用 35 支（`Successfully applied 35 migrations … v20261219090000`，ddl-auto=none），植入存量充值单 1 行（id=999001，M36STOCK001，植入前确认 idempotency_key 列不存在），再全链 validate 启动：`Successfully applied 1 migration … now at version v20261220090000`，`Started FleexApplication` validate 冷启通过、健康 UP——第 36 支恰应用 1 支，存量行回读 `M36STOCK001|USD|10.0000|PENDING|<null>` 新列为空、零改动。
- **后端全量回归**：后端根 `mvn -B -ntp -o -DforkCount=1 test`（跑前查无并行 surefire）→ `BUILD SUCCESS`、`Total time: 58:01 min`，分模块 inventory 33 / inbound 62 / outbound 60 / billing 136 / integration 7 / integration-adapters 51 / fleex-app 423 = **772 全绿**（基线 772 只增不减，Failures 0 / Errors 0 / Skipped 0；surefire 求和复核一致）。
- 复验后已停隔离应用与隔离 PG（15536，fleex_m36/fleex_m36_stock 两库数据目录 /tmp/fleex-m36-pgdata）。共享 dev 未触碰；任一环境如曾以草案形态应用过第三十六支，落定后校验和变化（头注），须 reset 后重跑全链。

### 落定处置（本批同批完成）

- 迁移文件头改为落定版并注明审核结论与复验摘要（落定修正：无）。
- `database/migrations/README.md` 第三十六支条目改为已落定：「36 支覆盖全部 131 实体/集合表（本支无新表，表数不变）」。
- `database/schema/closeout-tables.md` bl_recharge_order 节 idempotency_key 行与索引行去草案注；`database/schema/README.md` 状态行同步第三十六支落定、覆盖 131 表。
- `backend/fleex-app/src/main/resources/application-dev.yml` 头注迁移口径同步为「36 支，131 表」（仅头注文字）。

### 遗留（转总控）

- 任一环境如曾以草案形态应用过第三十六支，落定后校验和变化（头注），须 reset 后重跑全链。
- Frontend 接：入库状态查询补 account、充值提交生成/复用幂等键（backend §122 接续）；QA 接：跨客户 id 404 + 充值幂等黑盒腿。

## 2026-12-20 · 迁移第三十七支落定（费用单生成幂等键，Infra Owner，分支 feat/infra-migration37）

- **背景**：深挖四轮·后端（backend/README §123）提出第三十七支草案 `V20261220180000__add_fee_document_source_unique.sql`——无新表，存量 `in_fee_document` 增部分唯一索引 `uq_in_fee_document_source_key`（tenant_id + source_type + source_id + source_ref，WHERE source_ref IS NOT NULL）。生成全系先查后插（入库/补收/退件/次品弃置/异常件/出库/仓租日结），并发下可双单双扣；同租户同来源至多一单与服务层去重键逐字一致，source_ref 为空行不入索引（无引用事实不伪造唯一性）。表数不变，仍为 131 实体/集合表。
- **审核结论**：索引四列与 `FeeDocument` 实体 `@UniqueConstraint(name = "uq_in_fee_document_source_key", columnNames = {tenant_id, source_type, source_id, source_ref})` 逐项一致；部分索引谓词使空引用行不受约束，与服务层口径一致。存量若已有重复来源单，建索引明示失败、运营处置，不静默删单（负向腿实证）。**落定修正：无**（DDL 与草案一字未动，仅头注转落定；既有 36 支原文未动）。
- **空库全链（隔离库 fleex_m37，PG 15537/应用 18137，ddl-auto=validate，devseed）**：日志原文 `Successfully applied 37 migrations to schema "public", now at version v20261220180000`；健康 UP、种子装载完成，`dev-smoke.sh` 尾行 `SMOKE ALL PASS`。JDBC 回读 flyway=37、public 表=132（131 实体/集合表 + flyway_schema_history，本支无新表表数不变）。
- **pg_indexes 实建核对**：索引定义原文 `CREATE UNIQUE INDEX uq_in_fee_document_source_key ON public.in_fee_document USING btree (tenant_id, source_type, source_id, source_ref) WHERE (source_ref IS NOT NULL)`，与落定文件逐项相符。
- **约束探针（直写实测，8 路全符）**：首单放行；同租户同类型同来源单同引用被 `uq_in_fee_document_source_key` 按名拦截（duplicate key，Detail 含四列键值）；异租户、异 source_type、异 source_id、异 source_ref 各放行；source_ref 为 null 两行放行（部分索引不约束空引用）。探针行清理后残留 0 行。
- **存量升级路径（库 fleex_m37_stock）**：先以 `--spring.flyway.target=20261220090000` 应用 36 支（ddl-auto=none），植入存量费用单 1 行（id=999001，M37STOCK001），再全链 validate 启动：`Successfully applied 1 migration … now at version v20261220180000`，`Started FleexApplication` validate 冷启通过、健康 UP——第 37 支恰应用 1 支，存量行回读 `M37STOCK001|INBOUND|42|PUTAWAY-42|10.0000` 零改动。
- **重复存量负向腿（库 fleex_m37_bad）**：36 支 + 同源重复费用单 2 行，升级日志原文 `Migration of schema "public" to version "20261220180000 - add fee document source unique" failed! Changes successfully rolled back.`——明示失败并回滚，存量 2 行完好、索引未建，不静默删单。
- **后端全量回归**：后端根 `mvn -B -ntp -o -DforkCount=1 test`（跑前查无并行 surefire）→ `BUILD SUCCESS`、`Total time: 01:00 h`，分模块 inventory 33 / inbound 62 / outbound 60 / billing 136 / integration 7 / integration-adapters 51 / fleex-app 425 = **774 全绿**（基线 774 只增不减，Failures 0 / Errors 0 / Skipped 0；surefire 求和复核一致）。
- 复验后已停隔离应用与隔离 PG（15537，fleex_m37/fleex_m37_stock/fleex_m37_bad 三库数据目录 /tmp/fleex-m37-pgdata）。共享 dev 未触碰；任一环境如曾以草案形态应用过第三十七支，落定后校验和变化（头注），须 reset 后重跑全链。

### 落定处置（本批同批完成）

- 迁移文件头改为落定版并注明审核结论与复验摘要（落定修正：无）。
- `database/migrations/README.md` 第三十七支条目改为已落定：「37 支覆盖全部 131 实体/集合表（本支无新表，表数不变）」。
- `database/schema/billing-tables.md` in_fee_document 节补部分唯一索引说明；`database/schema/README.md` 状态行同步第三十七支落定、覆盖 131 表。
- `backend/fleex-app/src/main/resources/application-dev.yml` 头注迁移口径同步为「37 支，131 表」（仅头注文字）。

### 遗留（转总控）

- 任一环境如曾以草案形态应用过第三十七支，落定后校验和变化（头注），须 reset 后重跑全链；生产/共享环境应用前先排查存量重复来源单（重复即明示失败，运营处置）。
- QA 接：费用单生成并发幂等黑盒腿（backend §123 接续）。

## 2026-12-20 · 迁移第三十八支落定（充值凭证附件，Infra Owner，分支 feat/infra-migration38）

- **背景**：深挖五轮·后端（backend/README §125，契约 OMS v1.0.37/OMP v1.0.51）提出第三十八支草案 `V20261221090000__add_recharge_voucher_attachment.sql`——新表 `bl_recharge_voucher_attachment`（充值单凭证文件体子资源：文件体落公告附件同一存储抽象/本地持久卷，本表存元数据、状态两值 READY·QUARANTINED、扫描三值 PASSED·INFECTED·NOT_SCANNED、校验和与不透明 storage_key 唯一）+ 索引 `idx_bl_recharge_voucher_order`（tenant_id + recharge_order_id）。存量口径：新表空起步、无回填，既有 voucher_ref 字符串维持原口径不迁移。表数 131 → **132 实体/集合表**。
- **审核结论**：新表 19 列与 `RechargeVoucherAttachment` 实体（BaseEntity 六列 + 业务十三列，含长度/可空）逐项一致；唯一约束 `uq_bl_recharge_voucher_storage_key` 与实体 `@UniqueConstraint` 一致；状态/扫描值域、size 非负、状态形状（READY 须有 storage_key 且扫描非 INFECTED；QUARANTINED 须有 storage_key 且扫描 INFECTED）四条 CHECK 与实体枚举/服务层写入形态一致。**落定修正：无**（DDL 与草案一字未动，仅头注转落定；既有 37 支原文未动）。
- **空库全链（隔离库 fleex_m38，PG 15538/应用 18138，ddl-auto=validate，devseed）**：日志原文 `Successfully applied 38 migrations to schema "public", now at version v20261221090000`；健康 UP、种子装载完成，`dev-smoke.sh` 尾行 `SMOKE ALL PASS`。回读 flyway=38、public 表=133（132 实体/集合表 + flyway_schema_history）、新表 19 列。
- **pg_catalog 实建核对**：主键 + 唯一约束 + 四条 CHECK 定义与落定文件逐项相符；索引 `idx_bl_recharge_voucher_order` 定义原文 `CREATE INDEX idx_bl_recharge_voucher_order ON public.bl_recharge_voucher_attachment USING btree (tenant_id, recharge_order_id)`。
- **约束探针（直写实测，9 路全符）**：READY+PASSED、QUARANTINED+INFECTED 合法形态放行；同 storage_key 被 `uq_bl_recharge_voucher_storage_key` 按名拦截；READY+INFECTED、QUARANTINED+PASSED、READY 无 storage_key 被 `ck_bl_recharge_voucher_status_shape` 按名拦截；负 size、非法 status、非法 scan_status 分别按名拦截。探针行清理零残留。
- **存量升级路径（库 fleex_m38_stock）**：先以 `--spring.flyway.target=20261220180000` 应用 37 支（新表不存在），再全链 validate 启动：`Successfully applied 1 migration … now at version v20261221090000`，`Started FleexApplication` validate 冷启通过、健康 UP——第 38 支恰应用 1 支，新表空起步（0 行）。
- **后端全量回归**：其余模块整轮全绿（inventory 33 / inbound 62 / outbound 60 / billing 136 / integration 7 / integration-adapters 51）；fleex-app 整轮跑至 255 例零失败时 fork 被 OOM 杀（并行线内存竞争/陈旧 embedded-PG 孤儿进程占端口已清理），按类名三段限堆补跑 144 + 127 + 156 全绿。分段合计 **776 全绿，Failures 0 / Errors 0 / Skipped 0**（fleex-app 427；过程登记：中途并行线 embedded-PG 端口碰撞致整段连接关闭错误，错峰重跑转绿，非产品缺陷）。
- 复验后已停隔离应用与隔离 PG（15538）。共享 dev 未触碰；任一环境如曾以草案形态应用过第三十八支，落定后校验和变化（头注），须 reset 后重跑全链。

### 落定处置（本批同批完成）

- 迁移文件头改为落定版并注明审核结论与复验摘要（落定修正：无）。
- `database/migrations/README.md` 第三十八支条目改为已落定：「38 支覆盖全部 132 实体/集合表」。
- `database/schema/closeout-tables.md` bl_recharge_voucher_attachment 节去草案注；`database/schema/README.md` 状态行同步第三十八支落定、覆盖 132 表。
- `backend/fleex-app/src/main/resources/application-dev.yml` 头注迁移口径同步为「38 支，132 表」（仅头注文字）。

### 遗留（转总控）

- 任一环境如曾以草案形态应用过第三十八支，落定后校验和变化（头注），须 reset 后重跑全链。
- QA 接：充值凭证上传/下载/隔离黑盒腿（backend §125 接续）。
## 2026-12-20 · Jenkins 夜间回归本机落地（B17/D0019、D0020，Infra Owner，分支 feat/infra-jenkins）

- **背景**：Justin 2026-12-20 指令「先干活，一刻不停的干。包括 jenkins 那边」。B17/D0020 口径：夜间全量回归含 E2E 挂 Jenkins 独立小机、不与生产同机；独立小机环境/预算仍待 Justin 另说。本批先在本机把同一套配置真正装起来跑通，配置可移植，迁小机零改动（步骤见 `qa/config/jenkins/README-夜间回归job配置.md` 迁移节）。
- **装配**：`qa/config/jenkins/jenkins-local.sh setup|start|stop|status|trigger` 一条命令装配——Jenkins LTS 2.580.3 war 落 `~/workspace/tools/jenkins/jenkins.war`，JENKINS_HOME `~/workspace/jenkins-home`，监听 127.0.0.1:18090 仅本机；插件 workflow-aggregator/git/timestamper + 依赖 58 个经 update-center.actual.json 解析 curl 拉取（plugin-manager Java 直连在本机代理下 SSL 不通）；job `fleexspace-nightly-regression` 由 `job-config.xml.tmpl` 生成（Pipeline script from SCM，Script Path `qa/config/jenkins/Jenkinsfile.nightly`，cron 每日 02:00 Asia/Shanghai，禁并发，90 分钟超时，报告归档 30 天）；内置节点标签 `fleexspace-nightly` 单执行器由 `init-label.groovy` 打标。SCM 默认本机仓库 main 分支，`FLEEX_REPO_URL`/`FLEEX_REPO_BRANCH` 可覆盖。
- **本机三坑处置**：① /tmp 512M tmpfs 低于 Jenkins 磁盘阈值 1GiB 把节点置离线 → java.io.tmpdir 指 JENKINS_HOME/tmp；② 本地目录 SCM 被 git 插件拦截 → ALLOW_LOCAL_CHECKOUT（小机走 https 可移除）；③ Jenkins sh 走 dash 无 /dev/tcp → Jenkinsfile clamd 探活改 python3 socket、mvn 回退改 command -v 分支（QA R79-04 断言锚 `127.0.0.1/3310` 保留）。触发走 HTTP POST（jenkins-cli websocket 本机代理下握手失败）。
- **实跑证据（job builds #1–#10，控制台与 artifacts 在 JENKINS_HOME）**：#4 全链跑通 61.8 分钟——API `21 passed`、Cucumber `444 scenarios (3 failed, 441 passed)`（1 为探活改写丢断言锚、已修；2 为 5 秒步超时）、E2E `80 passed / 2 failed`，失败明示 `NIGHTLY REGRESSION FAILED` + 三份报告归档；#5/#9 clamd 未运行前置段明示红（失败路径口径实证）；#8 全链 50.9 分钟——API `21 passed`、Cucumber `444 scenarios (10 failed, 434 passed)` 失败全为 5 秒步超时/等待超时、E2E `82 passed (9.3m)` `E2E ALL PASS`，artifacts 4 件（API/Cucumber/E2E HTML + cucumber.json）；#6 后端健康检查超时、#7 运行时重启中断后 ABORTED、#10 后端中途退出 fetch failed 48 场景后人工 ABORTED。**未取得整轮全绿**：红灯全部为本机多 Agent 并行高负载（load 峰值 26）下的超时/进程被杀，无断言型产品缺陷；这正是 D0020 独立小机的理由——夜间独占机器跑才有干净信号。QA 第 91 轮同套件在错峰下零缺陷（Cucumber 444 / E2E 82）为对照。
- **失败通知口径**：post failure 明示日志行 + 报告归档，不自动回滚/开单，QA 次日归因，汇总进开发日报；即时通知通道待 Justin 定（接法已写 README）。
- **现状**：Jenkins 在本机运行中（127.0.0.1:18090），job 已切回 main 分支，02:00 定时已备；运行时重启会杀 Jenkins/clamd，重启后 `scripts/clamav-local.sh start` + `qa/config/jenkins/jenkins-local.sh start` 拉起（build 历史不丢）。无账号体系仅限本机回环监听，小机落位须启用安全域。

### 遗留（转总控/Justin）

- 独立小机环境/预算待 Justin 另说（D0020）；到位后按 README 迁移五步搬 JENKINS_HOME + 改 SCM 远端 + 凭据库 + 安全域，首跑全绿 + 停 clamd 前置红两项证据齐后启用定时。
- 本机整轮全绿待夜间独占时段自然产生（02:00 定时），晨报核对 build 结果归因。

## 2026-12-21 · 迁移第三十九支落定（PDA 扫码面三表，Infra Owner，分支 feat/infra-pda-migration）

- **背景**：PDA 扫码面后端一期（Justin 已批准开始 PDA 开发，设计 `开发文档/PDA联动设计-20261220.md` §5.2，契约 WMS v1.0.27）提出草案 `V20261220220000__add_pda_scan_tables.sql`——新表 `wms_pda_device`（设备注册表：绑定仓库、凭证只存 SHA-256 哈希、停用开关、心跳留痕，`(tenant_id, device_serial)` 唯一）/ `wms_pda_bind_token`（一次性绑定令牌只存哈希、24h 过期、消费留痕）/ `wms_pda_scan_action`（扫码动作留痕+幂等键，`(tenant_id, device_id, client_action_id)` 唯一，重发回原回执）。存量口径：三表空起步、无回填。表数 132 → **135 实体/集合表**。
- **顺序核对（本批关键修正）**：草案时间戳 `20261220220000` 早于已落定第三十八支 `V20261221090000`（充值凭证附件，2026-12-20 落定、132 表）；Flyway 配置未开 out-of-order（application.yml/dev/prod 均无此项，默认 false），已应用 38 支的环境再引入低版本未应用迁移会校验报错。草案未落定、未进共享环境，按并行撞号惯例**顺延改名** `V20261221120000__add_pda_scan_tables.sql`，为第三十九支；DDL 一字未动，既有 38 支原文未动。任一环境如曾以草案原号应用过本支（本机隔离库外未见），须 reset 后重跑全链。
- **审核结论**：三表列与实体逐项一致——`wms_pda_device` 16 列（BaseEntity 六列 + 业务十列，含长度/可空，enabled 默认 true）、`wms_pda_bind_token` 11 列（六 + 五）、`wms_pda_scan_action` 16 列（六 + 十）；唯一约束 `uq_wms_pda_device_serial` / `uq_wms_pda_scan_action_idem` 与实体 `@UniqueConstraint` 一致。**落定修正：仅版本号顺延改名**（见上），DDL 与草案一字未动。
- **空库全链（隔离库 fleex_m39，PG 15539/应用 18139，ddl-auto=validate，devseed）**：日志原文 `Successfully applied 39 migrations to schema "public", now at version v20261221120000`；健康 UP、种子装载完成，`dev-smoke.sh` 尾行 `SMOKE ALL PASS`。回读 flyway=39、public 表=136（135 实体/集合表 + flyway_schema_history）、三表列数 16/11/16。
- **pg_catalog 实建核对**：三表主键 + 两条唯一约束定义与落定文件逐项相符（`uq_wms_pda_device_serial UNIQUE (tenant_id, device_serial)`、`uq_wms_pda_scan_action_idem UNIQUE (tenant_id, device_id, client_action_id)`）。
- **约束探针（直写实测，8 路全符）**：设备首行放行且 enabled 默认 true；同租户同序列号被 `uq_wms_pda_device_serial` 按名拦截；异租户同序列号放行；绑定令牌行放行；扫码动作首行放行；同租户同设备同 client_action_id 被 `uq_wms_pda_scan_action_idem` 按名拦截；异设备同 client_action_id 放行；warehouse_id 空被 not-null 拦截。探针行清理零残留（三表回读 0 行）。
- **存量升级路径（库 fleex_m39_stock，PG 15540/应用 18140）**：先以 `--spring.flyway.target=20261221090000` 应用 38 支（PDA 三表不存在，实测 pda_tables=0），再全链 validate 启动：`Successfully applied 1 migration … now at version v20261221120000`，`Started FleexApplication` validate 冷启通过、健康 UP——第 39 支恰应用 1 支，三表空起步（0 行）。这同时实证顺延改名后已应用 38 支的环境可平滑升级、无 out-of-order 报错。
- **后端回归**：定向 `PdaScanEndpointsTest` 2 例全绿（`Tests run: 2, Failures: 0, Errors: 0`，BUILD SUCCESS）。后端全量整轮曾启动，首模块 fleex-inventory 因并行包 embedded-PG 同端口（15441）碰撞致 `relation "inv_inventory" does not exist` 4 例 Errors 中断（非产品缺陷、与本批改名/文档变更无关）；并行线持续占用 surefire，本批未整轮重跑全量，合并前由总控/QA 错峰整轮复跑为准，如实登记不冒充全绿。
- 复验后已停隔离应用与隔离 PG（15539/15540）。共享 dev 未触碰。

### 落定处置（本批同批完成）

- 迁移文件顺延改名 `V20261221120000`，头注改为落定版并注明改名理由与审核结论。
- `database/migrations/README.md` 草案条目改为第三十九支已落定：「39 支覆盖全部 135 实体/集合表」（原条目误记第三十八支/134 表，与已落定 38 支撞号，一并订正）。
- `database/schema/platform-extension-tables.md` PDA 节标题去草案注转第三十九支；`database/schema/README.md` 状态行同步第三十九支落定、覆盖 135 表。
- `backend/fleex-app/src/main/resources/application-dev.yml` 头注迁移口径同步为「39 支，135 表」（仅头注文字）；backend/README PDA 扫码面节迁移行同步订正（第三十九支/新版本号/132→135/已落定）。

### 遗留（转总控）

- QA 接：PDA 扫码面黑盒腿（设备注册/绑定令牌一次性/凭证守卫/动作幂等/离线补传，backend PDA 节接续）。
- Flutter 扫描端与 OMP 设备管理页为各自包范围，不在本批。

## 2026-12-22 · 测试环境部署（本机单机，Infra Owner，分支 feat/infra-test-deploy）

- **背景**：Justin 2026-12-22 批准「现在部署测试环境」，用本机服务器单机部署测试（正式生产环境/预算/域名仍按 D0020 待他另说）。口径承 D0020 单机起步 + 生产部署就绪清单（2026-12-16）。
- **装配**：`scripts/test-env.sh deploy|start|stop|restart|status|verify`。运行目录 `~/workspace/fleexspace-testenv/`（不入 git）：PG 16.4 数据目录 + Unix socket（15460、socket only、scram 口令）、Redis 16379（应用当前无 Redis 依赖，预留装配）、ClamAV 3310 既有装配、应用 jar + 迁移副本、附件持久卷、三端静态产物、日志/pid。密钥本机生成存 `secrets.env`（chmod 600、不入 git、不回显）；`scripts/DbTool.java` 增 `DEV_PG_PASSWORD` 环境口令支持。应用限堆 `-Xmx512m`（本机与 QA/开发并行，内存紧）。
- **两阶段种子**：prod 与 devseed 互斥（ProdProfileStartupValidator），首次部署先 `dev,devseed` 装演示种子（Flyway 39 支全链同跑，日志 `Successfully applied 39 migrations … v20261221120000`）并在 legacy 开态自举 OMP/WMS 演示员工（qa/bootstrap-employee.mjs，种子只建 OMS 客户账号），停服后切 **prod 真服务冷启**：启动校验通过（validate + Flyway 开 + legacy 关 + ClamAV 强制扫描，调度主开关保持关，D0020 随首客开启）、健康 UP。调度/备份异地/固定出口 IP 均未挂，属正式环境事项。
- **访问（回环）**：应用 http://127.0.0.1:18080（健康 `/actuator/health`）、OMP http://127.0.0.1:18081、OMS http://127.0.0.1:18082、WMS http://127.0.0.1:18083（前端 real 模式构建，API 基址 18080）。演示账号口径见 `database/seed/dev-demo-dataset.md`（OMS devcust；OMP/WMS qaauto），仅测试环境。**访问边界**：仅本机回环，无公网域名/证书/固定出口 IP，平台回调与客户正式访问不可用；运行时重启会杀全部进程，重启后 `scripts/test-env.sh start` 拉起（数据在 pgdata 持久目录，不丢）。
- **验证实证（2026-12-22）**：deploy 全程走通（后端 jar + 前端三端 real 构建）；`verify` 健康 UP、三端首页 HTTP 200、OMS 演示账号登录 stage=SUCCESS；OMP/WMS 演示员工 prod 登录 HTTP 200 签发令牌；ClamAV verify EICAR/ZIP(EICAR) 命中、CLEAN 放行；`restart` 全停全起后 verify 再绿（数据保留）。
- **遗留**：正式生产仍待 Justin 另说（云厂商/地域/预算/域名/密钥保管人/备份保留与异地落点/固定出口 IP）；测试环境无备份与监控告警，不承载真实业务数据；QA 独立核验待派。

## 2026-12-22 · 测试环境公网入口准备（test.fleexspace.com）

- Justin 批准绑 `test.fleexspace.com`（Cloudflare Tunnel，www 官网不动）。
- 方案择一：**单域名单入口**（非三子域名）——`/` 落地页、`/omp/` `/oms/` `/wms/` 三端、`/api/` 应用；后台只配一条 Public Hostname。本地单入口代理 `scripts/test-tunnel-proxy.py`（回环 18090，SPA 深链回退、路径穿越防护），cloudflared 出站隧道转发、HTTPS 边缘终止、无入站端口。
- 关键修正：现 `www/` 构建 `VITE_API_BASE=http://127.0.0.1:18080` 写死，公网打开会调访客本机；`scripts/test-tunnel.sh prepare` 以 `base=/omp/` 等 + `VITE_API_BASE=''` 相对 API 重建三端至 `www-tunnel/`（实跑三端 index 在位、资产路径 `/omp/assets/…`、构建产物无 127.0.0.1:18080 残留）。
- cloudflared 2026.12.2 已装 `~/workspace/tools/cloudflared/`。令牌文件 `$FLEEX_TESTENV_HOME/tunnel-token`（chmod 600、不入 git、不回显、经 `TUNNEL_TOKEN` 环境变量传参不进命令行）；`test-tunnel.sh start|stop|status|verify` 一键启停，令牌缺失明示退出（实测 exit 1）。
- 代理实测：`/`、三端、SPA 深链均 200；`/api/*` 当时应用未运行回 502 明示（代理口径正确，应用拉起后自动通）。
- 待 Justin：Cloudflare Zero Trust 建 Tunnel + Public Hostname `test.fleexspace.com → http://localhost:18090`，令牌经安全填写存入；建议 Cloudflare Access 邮箱白名单。令牌到位后 `scripts/test-tunnel.sh start` 即公网可达。运行时重启杀进程，重启后 test-env + test-tunnel 依次 start。

## 2026-12-23 · D-112-01 迁移修复（第四十支，Infra Owner，分支 fix/infra-d-112-01）

- **背景**：QA 第 112 轮（`qa/reports/QA核验报告-第112轮-深挖十六轮黑盒.md`）实锤缺陷 D-112-01——深挖十六轮（backend/README §142）新增 `InterceptionRequest.Status.CANCELLED`，异常处置 `RELEASE_AND_CANCEL` 同事务把 REQUESTED 截单单收口为 CANCELLED 并以 `reject_reason` 留痕，但无 Flyway 迁移更新截单表迁移 `V20261206181505` 的 `ck_out_interception_request_status`（仍只允许 REQUESTED/COMPLETED/REJECTED），真 PG/Flyway 栈落库被拒（后端单测 H2 ddl-auto 未暴露），R112-05 以 `@d112-01` 隔离。
- **修复（迁移只追加，AGENTS.md §8.3）**：新增第四十支 `V20261223190000__widen_interception_status_cancelled.sql`——drop 旧 status 值域 CHECK、按 REQUESTED/COMPLETED/REJECTED/CANCELLED 四值同名重建。无新表、无列变更、不回填、不修正存量（存量行均在旧三值内，放宽恒成立）。表数维持 135 实体/集合表。
- **rejected_reason 约束复核**：第三十三支 `ck_out_interception_rejected_reason`（REJECTED ⇒ reject_reason 非空白）只对 REJECTED 设必填、不限制其他状态携带 reject_reason；CANCELLED 路径服务层写入非空白收口原因，天然合规，无需改动。同理 `ck_out_interception_completed_mode` / `ck_out_interception_return_doc_no` 在 CANCELLED 行（completion_mode、return_to_stock_doc_no 均为空）下均成立，三条条件约束本支不动。探针实证见下（CANCELLED 带/不带 reject_reason 均放行，REJECTED 空/空白仍按名拦截）。
- **空链验证（隔离库 fleex_m40，PG 15540/应用 18140，ddl-auto=validate，devseed）**：日志原文 `Successfully applied 40 migrations to schema "public", now at version v20261223190000`，健康 UP，flyway=40、public 表=136（135 实体/集合表 + flyway_schema_history），dev-smoke 尾行 `SMOKE ALL PASS`。pg_catalog 实建 `ck_out_interception_request_status` 四值与落定文件相符，其余五条截单 CHECK 定义未变。
- **约束探针（直写实测，10 路全符，探针行清理零残留）**：CANCELLED 带收口原因放行、CANCELLED reject_reason 为空放行、REJECTED 空/空白被 `ck_out_interception_rejected_reason` 按名拦截、REJECTED 带原因放行、COMPLETED 无 completion_mode 被 `ck_out_interception_completed_mode` 拦截、COMPLETED/DIRECT_CANCEL 放行、REQUESTED 放行、非法状态被 `ck_out_interception_request_status` 拦截、RETURN_TO_STOCK 无回库单号被 `ck_out_interception_return_doc_no` 拦截。
- **存量升级（库 fleex_m40_stock，PG 15541/应用 18141）**：先以 `--spring.flyway.target=20261221120000` 应用 39 支，CANCELLED 直写被 `ck_out_interception_request_status` 按名拦截（D-112-01 红探针复现）、REQUESTED 存量行落库；再全链 validate 启动 `Successfully applied 1 migration … now at version v20261223190000`，恰应用 1 支、存量行完好（M40S2:REQUESTED）、CANCELLED 转绿放行，探针行清理零残留。
- **后端定向回归**：`DeepSweep16OutboundTest` 2 例 + `InterceptionChainTest` 11 例全绿（`Tests run: 13, Failures: 0, Errors: 0`，BUILD SUCCESS）。本批无代码逻辑变更（仅迁移 + 文档 + application-dev.yml 头注口径同步 40 支），后端全量未整轮重跑，合并前由总控/QA 错峰复跑为准，如实登记。
- 复验后已停隔离应用与隔离 PG（15540/15541）并清理数据目录。共享 dev 与测试环境未触碰；测试环境下次 `test-env.sh` 重启/部署时 Flyway 自动应用第 40 支（放宽约束对存量恒成立，无需停机处置）。

### 遗留（转总控）

- QA 接：去 `@d112-01` 隔离复跑 R112-05 销项（截单收口黑盒腿）。
- Frontend 接：截单 CANCELLED 状态呈现（QA112 登记，契约 WMS v1.0.29）。

## 2026-12-24 · 迁移41评审落定（第四十一支，Infra Owner，分支 feat/infra-migration41）

- **对象**：`V20261224090000__widen_transfer_status_cancelled.sql`（深挖十七轮 backend/README §143 提出）——`inv_transfer_order` 状态 CHECK `ck_inv_transfer_status` 由 IN_TRANSIT/COMPLETED 两值放宽含 CANCELLED（移库取消终态），同名重建。无新表、无列变更、不回填、不修正存量；迁移只追加（AGENTS.md §8.3），DDL 与草案一字未动，落定修正：无。
- **空链验证（隔离 PG 15541，库 fleex_m41）**：41 支迁移按序全链应用成功，public BASE TABLE 135（直写 SQL 应用、无 flyway_schema_history；Flyway 栈为 136 含历史表），pg_catalog 实建约束三值与落定文件相符。
- **约束探针（4 路全符）**：IN_TRANSIT/COMPLETED/CANCELLED 直写放行，非法值 BOGUS 被 `ck_inv_transfer_status` 按名拦截。
- **存量升级（库 fleex_m41_stock）**：先应用 40 支，存量 IN_TRANSIT/COMPLETED 行落库、CANCELLED 直写被旧两值约束按名拦截（红探针）；再应用第 41 支恰 1 支，存量行完好、CANCELLED 转绿放行、BOGUS 仍按名拦截。
- 复验后停隔离 PG 并清理。至此 41 支迁移覆盖全部 135 实体/集合表（本支无新表，表数不变）；测试环境下次重启 Flyway 自动应用（放宽对存量恒成立）。

## 2026-12-25 · test.fleexspace.com 公网入口（Worker 中继）通

- 背景：本机出站只放行 HTTP 代理，cloudflared 直连 Cloudflare 边缘（argotunnel DNS/7844）被拦，隧道方案不通；Justin 批准自建中继绕开。
- 构成：Cloudflare Worker `fleexspace-test-relay`（长轮询 + Durable Object SQLite 队列，请求体上限 8MB，等待 25s 超时 504，`/__relay/*` 共享密钥校验）+ 本机 agent（8 线程长轮询经 HTTPS_PROXY，转发单入口 proxy 127.0.0.1:18090，respond 重试 4 次）。代码入仓 `scripts/relay/`，启停 `scripts/test-relay.sh start|stop|status|verify`；密钥仅存 `~/workspace/fleexspace-testenv/relay-key`（chmod 600）与 Worker secret_text，不入 git。
- 域名：workers/domains 自定义域 test.fleexspace.com（原 tunnel CNAME 已删，内容 d8246df4-d9c7-4bee-be8b-ca4af9008be8.cfargotunnel.com 留档可回滚）+ zone route `test.fleexspace.com/*` 覆盖通配 `*.fleexspace.com/*`（summer-disk-c126，官网 Webflow 代理，未动）。
- 验证（2026-12-25 13:1x 公网 curl）：`/`、`/omp/`、`/oms/`、`/wms/` 均 200 且标题为飞思博物流管理体系对应端；OMS 登录 API 公网 POST 200、stage=SUCCESS、令牌返回。偶发单请求 504（代理连接重置，刷新即好），测试用途可接受，正式环境不用。
- 重启恢复顺序：`scripts/test-env.sh start` → `scripts/test-tunnel.sh start`（只起 18090 proxy，cloudflared 失败无妨）→ `scripts/test-relay.sh start` → `scripts/test-relay.sh verify`。

## 2026-12-25 · test.fleexspace.com 登录 AUTH_FAILED 修复

- 现象：Justin 浏览器登 OMS 演示账号回 AUTH_FAILED。两因：①测试环境租户为 seed.env `TENANT_ID=2`，tunnel 三端构建未设 `VITE_TENANT_ID`（默认 1），登录打错租户；②OMS 浏览器随机 deviceId 未信任，正确租户下回 VERIFICATION_REQUIRED，SMS 发往种子假号，浏览器登不进去。
- 修复：shared `getDeviceId` 支持构建期 `VITE_DEVICE_ID` 固定覆盖（经 `resolveApiConfig().deviceId`，默认空、行为不变、不落存储，单测覆盖；正式构建禁止注入）；`scripts/test-tunnel.sh prepare` 从 `$ENV_HOME/seed.env` 读 `TENANT_ID`/`OMS_DEVICE_ID` 注入 `VITE_TENANT_ID`/`VITE_DEVICE_ID`（不写死进仓，缺失明示退出）。
- 验证（2026-12-25 13:2x）：shared api.test 64 例绿；三端重建（产物含 `VITE_TENANT_ID:"2"` + 种子已信任 deviceId），重启 18090 proxy 后 relay verify `/`、`/omp/`、`/oms/`、`/wms/` 均 200；公网模拟浏览器登录（X-Tenant-Id: 2 + 固定 deviceId）http 200、code 0、stage=SUCCESS、令牌返回；公网 /oms/ 入口 asset 与本地新构建同哈希。偶发 504 仍在（中继代理重置，刷新即好）。

## 2026-12-25 · 迁移42评审落定 + Jenkins 触发器模板集成（Infra Owner，分支 feat/infra-migration42-jenkins）

- **迁移42对象**：`V20261225123000__add_verification_challenge_attempt_count.sql`（深挖二十九轮 backend/README §150 提出）——`oms_verification_challenge` 增 `attempt_count` integer NOT NULL DEFAULT 0 + 非负 CHECK `ck_oms_verification_challenge_attempt_count`。无新表；存量行回填 0。DDL 与草案一字未动，落定修正：无。
- **空链验证（隔离 PG 15542，库 fleex_m42，JDBC 直写 SQL 全链）**：42 支迁移按序应用成功，public BASE TABLE 135（Flyway 栈含历史表 136）；information_schema 实建列 integer/NO/默认 0，pg_catalog CHECK 定义 `CHECK ((attempt_count >= 0))` 相符。
- **约束探针（6 路全符）**：省略列插入回默认 0、attempt_count=5 放行、-1 插入与 -2 更新被 `ck_oms_verification_challenge_attempt_count` 按名拦截、null 被 NOT NULL 拦截、探针行清理零残留。
- **存量升级（库 fleex_m42_stock）**：先应用 41 支（attempt_count 列不存在）+ PENDING/USED/EXPIRED 存量行 3 行；再应用第 42 支恰 1 支，存量行 attempt_count 全 0、状态完好，负数更新仍按名拦截，表数 135 不变。合计探针 15/15 PASS。复验后停隔离 PG 并清理。至此 42 支迁移覆盖全部 135 实体/集合表；测试环境下次重启 Flyway 自动应用（存量回填 0，无需停机处置）。
- **Jenkins 触发器模板集成**：infra worktree（fleexspace-infra-jenkins）未提交版 `qa/config/jenkins/job-config.xml.tmpl` 与主仓对照——主仓 `<properties/>` 为空，jenkins-local.sh 冷启 setup 以模板覆盖 config.xml 时抹掉 Jenkinsfile triggers 注册的 PipelineTriggersJobProperty，冷启当晚 02:00 不触发（2026-12-24 01:35 守夜实测）。集成版模板内写死 PipelineTriggersJobProperty/TimerTrigger，spec `TZ=Asia/Shanghai` + `H 2 * * *` 与 Jenkinsfile.nightly cron 同口径，build 后 Pipeline 以同值重注册、无双触发；XML 解析合法、spec 回读相符。冷启不再抹触发器。

## 2026-12-25 · 迁移43/44评审落定（第四十三、四十四支，Infra Owner，分支 feat/infra-migration43-44）

- **迁移43对象**：`V20261225154500__add_rule_match_context_snapshot.sql`（深挖三十一轮 backend/README §151 提出）——`int_order_pool` 增 `rule_match_context_json` varchar(8192) 可空、无 DB DEFAULT，摄入 MatchContext 快照落列供延时规则到期复检现行条件。存量行新列为空、不回填（维持 §150 无快照不复检口径）。DDL 与草案一字未动，落定修正：无；实体 `OrderPoolEntry` length=8192 对齐。
- **迁移44对象**：`V20261225155000__platform_connection_shop_global_unique.sql`（同 §151）——`uq_int_platform_conn_shop` 去 customer_id 收紧为 `(tenant_id, platform_code, shop_code)`，跨客户同店 DB 唯一兜底（webhook/OAuth 全局路由防串店）；前置 DO 块预检重复组，存量重复明示失败整支回滚、不静默合并。DDL 与草案一字未动，落定修正：无；实体 `PlatformConnection` uniqueConstraints 三列对齐。
- **空链验证（隔离 PG 15544，库 fleex_m44，JDBC 直写 SQL 全链）**：44 支迁移按序应用成功，public BASE TABLE 135（Flyway 栈含历史表 136）；information_schema 实建快照列 varchar(8192)/可空/无默认，pg_catalog 约束 `UNIQUE (tenant_id, platform_code, shop_code)` 相符。
- **约束探针（9 路全符）**：快照 JSON、8192 字符、null 放行，8193 字符超长明示拒绝；跨客户同店被 `uq_int_platform_conn_shop` 按名拦截，异平台/异租户同店、同客户异店放行；探针行清理零残留。
- **存量升级（库 fleex_m44_stock）**：先应用 42 支（无快照列、约束四列）+ 存量池单 1 行 + 两客户各一连接；再应用第 43/44 支恰 2 支，存量池单快照为空零回填、连接行完好，升级后跨客户同店按名拦截，表数 135 不变。
- **迁移44重复存量负向腿（库 fleex_m44_bad）**：42 支 + 两客户同店重复 2 行（旧四列约束放行）；第 43 支应用成功，第 44 支明示失败、错误原文含「跨客户同店重复 1 组」，回滚后约束仍四列、重复行完好不静默合并；删重复行（运营处置模拟）后重跑第 44 支成功、约束收紧三列。合计探针 32/32 PASS。复验后停隔离 PG 并清理；共享 dev 与测试环境未触碰。至此 44 支迁移覆盖全部 135 实体/集合表；测试环境下次重启 Flyway 自动应用（43 存量空列、44 须存量无跨客户同店重复——种子/测试数据单客户店铺，预期直通；若失败按错误原文处置重复连接再重启）。

## 2026-12-25 · 迁移45/46/47评审落定（第四十五、四十六、四十七支，Infra Owner，分支 feat/infra-migration45-47）

- **迁移45对象**：`V20261225183000__add_rule_action_snapshot.sql`（深挖三十二轮 backend/README §152 提出）——`int_order_pool` 增 `rule_action_snapshot_json` varchar(1024) 可空、无 DB DEFAULT，摄入规则动作快照定版落列、延时到期按快照落动作。存量行新列为空、不回填。DDL 与草案一字未动，落定修正：无；实体 `OrderPoolEntry` length=1024 对齐。
- **迁移46对象**：`V20261225183500__add_message_sending_claim_fields.sql`（同 §152）——`int_message` 增认领三列 claimed_by varchar(64)/claimed_at/lease_until（可空），status/shape 两 CHECK 同名重建扩 SENDING（出站、sent_at 空、lease_until 非空）；存量 outcome='LEASE_CLAIMED' 且 next_retry_at 非空的 PENDING 行回填 SENDING（lease_until=next_retry_at、claimed_by=updated_by、claimed_at=updated_at、outcome 清空）。实体 `IntegrationMessage` 对齐。
- **迁移47对象**：`V20261225184000__add_voucher_removed_retention.sql`（同 §152）——`bl_recharge_voucher_attachment` 增 removed_at/removed_by varchar(64)（可空），status CHECK 扩 REMOVED、shape CHECK 同名重建（REMOVED 须 removed_at 非空、storage_key 保留举证）。存量行零改动。DDL 与草案一字未动，落定修正：无；实体 `RechargeVoucherAttachment` 对齐。
- **落定修正（迁移46一处，顺序）**：存量回填腿首跑复现草案缺陷——回填 UPDATE 在旧两 CHECK 未拆时写 status='SENDING'，撞旧 `ck_int_message_status` 整支失败（错误原文：new row for relation "int_message" violates check constraint "ck_int_message_status"）。修正：两 CHECK 的 drop 前移至回填 UPDATE 之前、新 CHECK 仍在回填后重建，DDL 其余一字未动；修正后全腿转绿。空链此前未暴露此缺陷（无存量 LEASE_CLAIMED 行），回填腿为定版必备证据。
- **空链验证（隔离 PG 16.4 端口 15547，库 fleex_m47，JDBC 直写 SQL 全链）**：47 支迁移按序应用成功，public BASE TABLE 135（Flyway 栈含历史表 136）；information_schema 实建六列（rule_action_snapshot_json varchar(1024)、claimed_by/removed_by varchar(64)、claimed_at/lease_until/removed_at timestamptz，均可空无默认）与实体相符。
- **约束探针（15 路全符）**：45 快照 JSON/1024 字符/null 放行、1025 超长明示拒绝；46 SENDING+租约与 PENDING 放行，无租约/带 sent_at/入站 SENDING 被 ck_int_message_shape 按名拦截、非法状态被 ck_int_message_status 按名拦截；47 READY/QUARANTINED/REMOVED+removed_at（保留 storage_key）放行，REMOVED 无 removed_at 被 shape CHECK 按名拦截、非法状态被 status CHECK 按名拦截。
- **存量升级（库 fleex_m47_stock）**：先应用 44 支（无认领列）+ 存量池单 1 行 + 消息 5 行（LEASE_CLAIMED 带 next_retry_at、无 next_retry_at、PENDING 正常、SENT、入站 RECEIVED）+ 凭证 READY/QUARANTINED 2 行；再应用第 45/46/47 支恰 3 支——带租约 LEASE_CLAIMED 行回填 SENDING+claimed_by=updated_by+claimed_at=updated_at+lease_until=next_retry_at+outcome 清空，无租约行维持 PENDING+LEASE_CLAIMED 不误回填，其余消息行完好，池单快照为空零回填，凭证 removed 两列全空；升级后 SENDING 插入与 READY→REMOVED 更新放行，表数 135 不变。合计探针 38/38 PASS。复验后停隔离 PG 并清理；共享 dev 与测试环境未触碰。至此 47 支迁移覆盖全部 135 实体/集合表；测试环境下次重启 Flyway 自动应用（45 存量空列、46 存量 LEASE_CLAIMED 行按上口径回填、47 存量零改动，无需停机处置）。

## 2026-12-26 · 迁移48评审落定（第四十八支，Infra Owner，分支 infra/migration48-finalize）

- **迁移48对象**：`V20261226090000__add_logistics_carrier_channel.sql`（深挖三十四轮 backend/README §154 提出）——新表 `md_logistics_carrier`（物流商账号：`(tenant_id, code)` 唯一 `uq_md_logistics_carrier_code`、kind CUSTOM/SYSTEM CHECK `ck_md_logistics_carrier_kind`、enabled 默认 true）/ `md_logistics_channel`（物流渠道：`(tenant_id, code)` 唯一 `uq_md_logistics_channel_code`、carrier_code varchar(64) 可空、kind CARRIER/UPLOAD_LABEL/NO_LOGISTICS CHECK `ck_md_logistics_channel_kind`、freight_id bigint 可空、enabled 默认 true）/ 集合表 `md_logistics_channel_warehouse`（channel_id FK `fk_md_logistics_channel_warehouse_channel` + warehouse_code varchar(64) 非空）。存量口径：三表空起步、无回填，既有 channelCode 字符串引用不变；打单凭证不落明文（随规格 §11.2 连接器走保险库引用，登记不变）。DDL 与草案一字未动（仅头注释改落定口径）；实体 `LogisticsCarrier`/`LogisticsChannel`（含 `@ElementCollection` 集合表）列长/非空/唯一约束逐项对齐。评审注记（认可不改）：carrier_code/freight_id 为字符串/数值引用不设 FK，与既有 channelCode 引用口径一致，完整性由应用层维护；集合表无主键/唯一（Hibernate ElementCollection List 惯例），重复绑仓由应用层去重。
- **空链验证（隔离 PG 16.4 端口 15548，库 fleex_m48，JDBC 直写 SQL 全链）**：48 支迁移按序应用成功，public BASE TABLE 138（Flyway 栈含历史表 139）；三新表实建且为空，information_schema 列型抽查（carrier.code varchar(64) 非空、channel.freight_id bigint 可空、warehouse.warehouse_code varchar(64) 非空）与实体相符。
- **约束探针（与存量合计 33/33 PASS）**：carrier SYSTEM/CUSTOM 插入 + enabled 默认 true、跨租户同码放行、同租户重码被 `uq_md_logistics_carrier_code` 按名拦截、非法 kind 被 `ck_md_logistics_carrier_kind` 按名拦截、code/name 空与 code 65 字符明示拒绝；channel 三 kind 插入（carrier_code/freight_id 可空）、跨租户同码放行、重码/非法 kind 按名拦截；集合表双仓绑定放行、孤儿 channel_id 与删带绑定渠道被 FK 按名拦截、warehouse_code 空拒绝。
- **存量升级（库 fleex_m48_stock）**：先应用 47 支（public BASE TABLE 135），再应用第 48 支恰 1 支——表数 135→138、三新表全空零回填、既有表行数未动（platform_tenant 抽查）；升级后三表写入放行；回滚按头注释 drop 三表（集合表先行）成功。复验后停隔离 PG 并清理；共享 dev 与测试环境未触碰。至此 48 支迁移覆盖全部 138 实体/集合表；测试环境下次重启 Flyway 自动应用（三表空起步，无需停机处置）。

## 2026-12-26 · 迁移49评审落定（第四十九支，Infra Owner，分支 infra/migration49-finalize）

- **迁移49对象**：`V20261226120000__add_work_ticket.sql`（深挖三十六轮 backend/README §156 提出）——新表 `md_work_ticket`（工单：`(tenant_id, doc_no)` 唯一 `uq_md_work_ticket_doc_no`、customer_id 必绑非空、warehouse_id/related_doc_no 可空、category 六值/priority 四值/status 六值/source OMS·OMP 四 CHECK、title varchar(200) 非空、description/resolution varchar(4000)、assignee varchar(64)、resolved_at/closed_at）/ `md_work_ticket_reply`（回复线程：ticket_id 非空、author_end OMS/OMP/WMS CHECK `ck_md_work_ticket_reply_end`、author_account varchar(64) 非空、content varchar(4000) 非空）+ 4 条索引。存量口径：两表空起步、无回填。DDL 与草案一字未动（仅头注释改落定口径）；实体 `WorkTicket`/`WorkTicketReply` 列长/非空/唯一约束逐项对齐。评审注记（认可不改）：customer_id/warehouse_id/ticket_id 为数值引用不设 FK，与既有引用口径一致，完整性由应用层维护；source 只 OMS/OMP（WMS 只回复不建单）与实体枚举一致。
- **空链验证（隔离 PG 16.4 端口 15549，库 fleex_m49，JDBC 直写 SQL 全链）**：49 支迁移按序应用成功，public BASE TABLE 140（Flyway 栈含历史表 141）；两新表实建且为空，information_schema 列数（ticket 20 / reply 10）、4 条命名索引、列长/非空抽查与实体相符。
- **约束探针（与存量合计 33/33 PASS）**：六 category/四 priority/六 status/两 source 合法插入、跨租户同单号放行、同租户重号被 `uq_md_work_ticket_doc_no` 按名拦截、非法 category/priority/status/source(WMS) 被对应 CHECK 按名拦截、customer_id/title 空与 doc_no 33 字符明示拒绝；reply 三 author_end 放行、非法 end 被 `ck_md_work_ticket_reply_end` 按名拦截、content/ticket_id 空与 content 4001 字符拒绝。
- **存量升级（库 fleex_m49_stock）**：先应用 48 支（public BASE TABLE 138），再应用第 49 支恰 1 支——表数 138→140、两表全空零回填、既有表行数未动（platform_tenant 抽查）；升级后工单写入放行；回滚按头注释 drop 两表（回复先行）成功、表数回 138。复验后停隔离 PG 并清理；共享 dev 与测试环境未触碰。至此 49 支迁移覆盖全部 140 实体/集合表；测试环境下次重启 Flyway 自动应用（两表空起步，无需停机处置）。

## 2026-12-27 · 迁移50评审落定（第五十支，Infra Owner，分支 infra/migration50-finalize）

- **迁移50对象**：`V20261226150000__add_work_ticket_attachment_rating.sql`（深挖三十七轮 backend/README §157 提出）——新表 `md_work_ticket_attachment`（工单附件子资源：ticket_id 非空数值引用、file_name varchar(256)/extension varchar(16) 非空、content_type/sha256/storage_provider/storage_key 可空且 storage_key 唯一 `uq_md_work_ticket_attachment_storage_key`、status READY/QUARANTINED、scan_status NOT_SCANNED/PASSED/INFECTED、size_bytes 非负、uploaded_end OMS/OMP/WMS 可空、shape CHECK 钉死 READY 必有 storage_key 且非 INFECTED / QUARANTINED 必 INFECTED）+ 索引 `idx_md_work_ticket_attachment_ticket(tenant_id,ticket_id,id)` + `md_work_ticket` 增满意度评价四列（satisfaction_score integer 1~5 CHECK、satisfaction_comment varchar(1000)、rated_at、rated_by varchar(64)，均可空，评分与 rated_at 同有同无 shape CHECK）。存量口径：新表空起步、评价列空起步、无回填。DDL 与草案一字未动（仅头注释改落定口径）；实体 `WorkTicketAttachment`/`WorkTicket` 评分列列长/非空/唯一约束逐项对齐。评审注记（认可不改）：ticket_id 数值引用不设 FK，与既有引用口径一致；非法 status 值由 shape CHECK 先行拦截（status CHECK 同样拒绝、仅报错约束名不同），行为无差。工单 SLA 超时预警无 DDL。
- **空链验证（隔离 PG 16.4 端口 15550，库 fleex_m50，JDBC 直写 SQL 全链）**：50 支迁移按序应用成功，public BASE TABLE 141（Flyway 栈含历史表 142）；附件表实建且为空、列数 19、工单列数 24、评价四列可空/类型/列长与索引抽查与实体相符。
- **约束探针（与存量合计 48/48 PASS）**：READY+PASSED/NOT_SCANNED、QUARANTINED+INFECTED、三端别与 uploaded_end 空合法插入；storage_key 重复被唯一约束按名拦截；非法 status/scan/size 负数/端别被 CHECK 拦截；READY 无 key、READY+INFECTED、QUARANTINED 非 INFECTED 被 shape CHECK 按名拦截；file_name/ticket_id 空与 file_name 257 字符明示拒绝；评分 5/1 边界放行、0/6 被评分 CHECK 按名拦截、评分与 rated_at 单边存在被 shape CHECK 按名拦截、comment 1001 字符拒绝；重复应用第 50 支被拒（DDL 非幂等，Flyway 历史表防重）且既有数据完好。
- **存量升级（库 fleex_m50_stock）**：先应用 49 支（public BASE TABLE 140）并写入存量工单行，再应用第 50 支恰 1 支——表数 140→141、附件表全空零回填、存量工单评价列空起步且行未动、既有表行数未动（platform_tenant 抽查）；升级后评分与附件写入放行；回滚按头注释 drop 附件表 + drop 评价四列与两 CHECK 成功、表数回 140、工单数据保留，回滚后可再应用第 50 支。复验后停隔离 PG 并清理；共享 dev 与测试环境未触碰。至此 50 支迁移覆盖全部 141 实体/集合表；测试环境下次重启 Flyway 自动应用（新表与评价列空起步，无需停机处置）。

## 2026-12-27 · 迁移51评审落定（第五十一支，Infra Owner，分支 infra/migration51-finalize）

- **迁移51对象**：`V20261227090000__add_pda_bind_token_revoke.sql`（深挖三十八轮 backend/README §158 提出）——无新表，`wms_pda_bind_token` 增 `revoked_at`（timestamptz）/`revoked_by`（varchar(64)），均可空无默认 + 形状 CHECK `ck_wms_pda_bind_token_revoke_shape`（撤销与消费互斥、revoked_by 随 revoked_at 同有同无）——OMP bind-token 撤销面留痕，撤销即失效由服务层 register 复查。存量口径：存量行两列为空、无回填。实体 `PdaBindToken` revokedAt/revokedBy（length=64）对齐。
- **落定修正一处**：形状 CHECK 第二分支补 `revoked_by is not null`——草案仅钉 revoked_at 非空 + consumed_at 为空，revoked_at 非空而 revoked_by 为空仍可放行，与头注/README「同有同无」口径不符；服务层撤销恒双写（PdaDeviceService setRevokedAt+setRevokedBy），收紧不破现行写入。DDL 其余与草案一字未动。
- **空链验证（隔离 PG 16.4 端口 15551，库 fleex_m51，JDBC 直写 SQL 全链）**：51 支迁移按序应用成功，public BASE TABLE 141（Flyway 栈含历史表 142）；information_schema 实建 revoked_at timestamptz / revoked_by varchar(64)，均可空无默认，pg_catalog CHECK 定义含 revoked_by IS NOT NULL 与 consumed_at IS NULL，与落定文件相符。
- **约束探针（与存量合计 28/28 PASS）**：active/revoked（双写）/consumed 合法插入；撤销+消费、revoked_at 单边、revoked_by 单边被 `ck_wms_pda_bind_token_revoke_shape` 按名拦截；revoked_by 64 字符放行、65 字符明示拒绝；active 行撤销更新放行、已消费行撤销更新被 shape CHECK 按名拦截；重复应用第 51 支被拒（DDL 非幂等，Flyway 历史表防重）且既有数据完好。
- **存量升级（库 fleex_m51_stock）**：先应用 50 支（public BASE TABLE 141、无 revoked 列）并写入 active/consumed bind-token 各 1 行，再应用第 51 支恰 1 支——存量行 revoked 两列全空零回填、既有表行数未动（platform_tenant 抽查）；升级后 active 行撤销更新放行；回滚按头注释 drop 约束+两列成功、数据保留，回滚后可再应用第 51 支。复验后停隔离 PG 并清理；共享 dev 与测试环境未触碰。至此 51 支迁移覆盖全部 141 实体/集合表；测试环境下次重启 Flyway 自动应用（存量空列，无需停机处置）。

## 2026-12-29 · 迁移52评审落定（第五十二支，Infra Owner，分支 infra/migration52）

- **迁移52对象**：`V20261229180000__add_warning_push_claim.sql`（深挖五十八轮 backend/README §178 提出）——无新表，`platform_warning_message` 增 `push_claimed_at`（timestamptz 可空无默认）——预警推送 SENDING claim 认领时刻（租约锚点，多实例条件更新认领防同一聚合双发，认领过期冲刷回收）；`push_status` 值域扩 SENDING（原列 varchar(12) 非空、无值域 CHECK，长度合规不改列，与本表 status/push_status 应用层枚举封闭口径一致）。存量行新列为空、无回填。实体 `WarningMessage.pushClaimedAt` 对齐。**落定修正：无**（DDL 与草案一字未动，仅头注转落定）。
- **空链验证（隔离 PG 16.4 端口 15552，Python 线协议直写 SQL 全链；Java TCP 被沙箱拦为已知口径）**：52 支迁移按序应用成功，public BASE TABLE 141（Flyway 栈含历史表 142，实体表数不变）；information_schema 实建 push_claimed_at timestamptz/可空/无默认、push_status varchar(12)/非空，pg_catalog 本表 CHECK 0 条与落定文件相符。
- **探针（与存量合计 20/20 PASS）**：SENDING+认领时刻、PENDING 空认领插入放行；条件认领更新恰一赢家（第二次同条件更新 0 行）；陈旧 SENDING（认领早于租约窗）可回收；重复应用第 52 支被拒（DDL 非幂等，Flyway 历史表防重）且既有数据完好；drop 列回滚后可再应用、行保留。
- **存量升级（库 fleex_m52_stock）**：先应用 51 支（public BASE TABLE 141）并写入 PENDING/SENT/FAILED 预警行 3 行，再应用第 52 支恰 1 支——存量行 push_claimed_at 全空零回填、push_status 三值完好、表数不变 141；升级后 PENDING 行条件认领更新放行。复验后停隔离 PG 并清理；共享 dev 与测试环境未触碰。至此 52 支迁移覆盖全部 141 实体/集合表；测试环境下次重启 Flyway 自动应用（存量空列，无需停机处置）。
