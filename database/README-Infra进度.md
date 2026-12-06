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

### 待办（下一轮及以后）
1. **黄金数据集 appendix-a 数据迁入**：Infra + QA 按 §6.2 批准路径执行（差异说明 → 总控审核 → 用户/总控批准 → Infra 落库 → QA 逐条复验）；附录 A 预期结果变更须经用户本人批准。
2. **Flyway 接通**：首个迁移（WP-03 库存内核预计首批）落地时，Infra 审核时间戳版本号与衔接，并在 CI 中把占位步骤换成真实 validate + 空库 migrate 验证（§7.4）。
3. **PG 版本复验**：现开发/测试用内嵌 PostgreSQL 14.10 顶替定案 16，正式环境须补 PG 16 复验（与 Backend 协同）。
4. **Redis 落地**：二进制现位于 /tmp（VM 重启会清），正式使用前由 Infra 固化到 `~/workspace/tools/` 并验证 Java 客户端连通方式（TCP 受限时走既定备选方案）。
5. CI 骨架尚未在 GitHub 上实际运行验证（本地仓库未推送）；推送后首个 CI 结果由 Infra 跟踪确认。
