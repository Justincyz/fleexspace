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

### 待办（下一轮及以后）
1. **黄金数据集 appendix-a 数据迁入**：Infra + QA 按 §6.2 批准路径执行（差异说明 → 总控审核 → 用户/总控批准 → Infra 落库 → QA 逐条复验）；附录 A 预期结果变更须经用户本人批准。
2. **Flyway 接通**：首个迁移（WP-03 库存内核预计首批）落地时，Infra 审核时间戳版本号与衔接，并在 CI 中把占位步骤换成真实 validate + 空库 migrate 验证（§7.4）。
3. **PG 版本复验**：现开发/测试用内嵌 PostgreSQL 14.10 顶替定案 16，正式环境须补 PG 16 复验（与 Backend 协同）。
4. **Redis 落地**：二进制现位于 /tmp（VM 重启会清），正式使用前由 Infra 固化到 `~/workspace/tools/` 并验证 Java 客户端连通方式（TCP 受限时走既定备选方案）。
5. CI 骨架尚未在 GitHub 上实际运行验证（本地仓库未推送）；推送后首个 CI 结果由 Infra 跟踪确认。
