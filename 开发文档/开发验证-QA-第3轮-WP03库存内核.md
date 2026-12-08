# 开发验证 · QA 第 3 轮 —— WP-03 库存内核独立核验

- 日期：2026-12-06
- 核验方：QA / Independent Reviewer（Agent 4）
- 被核验交付：worktree `~/workspace/fleexspace-wp03`，分支 `feat/wp-03-inventory-core`，本地提交 `6aaf8db`
- 实现方记录：该 worktree `backend/README-后端进度.md` §6（覆盖矩阵 §6.3、接续点 §6.4）
- 核验方式：全部从零复跑 + 源码抽查 + 环境实物验证，不引用实现方自报数字下结论

## 结论：有条件通过

实现方自报的全部数字与事实经独立复核**逐项属实，无注水、无假绿**。WP-03 内核交付本身通过 QA 关；合并前尚有三项实现方已预先声明的外部接续项（两处口径待总控复核、inv_* 六表 Flyway 迁移待 Infra 落库），见文末条件清单。

## 1. 复跑结果（QA 亲自执行）

环境：JAVA_HOME=`~/workspace/tools/jdk21`，MAVEN_OPTS=`-Djava.net.preferIPv4Stack=true`，Maven 参数 `-s /home/hatch/.m2/settings.xml -Dmaven.repo.local=/home/hatch/.m2/repository`，工作目录 `~/workspace/fleexspace-wp03/backend`。

| 命令 | 结果（原文） | 与自报 |
|---|---|---|
| `mvn -pl fleex-inventory -am test` | `Tests run: 18, Failures: 0, Errors: 0, Skipped: 0` / `BUILD SUCCESS` | 一致 |
| `mvn test`（全量） | fleex-inventory 18 + fleex-app 29，合计 **47/47**，`BUILD SUCCESS` | 一致 |

fleex-inventory 分类构成（surefire 报告实测）：InventoryLedgerTest 5、FifoLockTest 4、AdjustAndStocktakeTest 4、F1LockOrderingTest 2、TransferTest 2、DefectiveFlowTest 1 = 18。
既有 29 例构成：ApiSmoke 4、MasterData 9、OmsAuthCornerCase 5、PlatformFoundation 6、OmsProfileF5 3、TenantIdImmutability 2 = 29，与第 2 轮复核口径一致，PG 16.4 上全过——「既有 29 在 PG 16.4 上复跑通过」属实。

## 2. 测试质量抽查（防假绿，逐条读断言）

| 抽查点 | 判定 | 证据 |
|---|---|---|
| TC-WP03-004 ★ FIFO 跳过无可用批次 | ✅ 行为级 | 先把最早批次 A 全量锁走（可用→0），再下单 ×1，断言锁定明细落在批次 B 且 B 的可用/锁定量正确；另两子例分别验「失效日期压过批次号」「库位名 tiebreak」，均断言实际锁定行 ID |
| TC-WP03-010 ★ 盘点关系正置 | ✅ 行为级 | (a) 有锁定库存时盘点照常开始（状态 IN_PROGRESS、冻结标记落行、既有锁定量不动）；(b) 盘点中锁定被拒（INSUFFICIENT_STOCK——冻结行不进候选，可用视为不足），行数量分毫未动 |
| F1 前半：校验失败永不锁定 | ✅ 行为级且严格 | validator 抛 VALIDATION_FAILED 后，断言四路：可用/锁定量不变、按单号查锁定流水为空、锁定明细为空、异常码正确 |
| F1 后半：异常自动释放留痕 | ✅ 行为级 | 先真实锁定 3 件（可用→0），再 releaseForAbnormal，断言总量/可用恢复、锁定清零，且 RELEASE 流水的 remark 含异常原因原文 |

四处抽查均为「真实服务调用 + 真实库状态断言」，无 mock 自证、无空断言。

## 3. 实现与规格一致性抽查

| 检查点 | 判定 | 证据 |
|---|---|---|
| 恒等式 DB CHECK 真实存在 | ✅ | 实体 `@Check(constraints = "qty_total = qty_available + qty_locked AND qty_available >= 0 AND qty_locked >= 0 AND qty_in_transit >= 0")`；TC-001 破坏性测试以原生 JDBC 直插 5≠3+1 的行，被 DB 以 DataIntegrityViolationException 拒绝——是库层约束在挡，不是应用层判断 |
| 扣减仅出库完成时点 | ✅ | TC-003：锁定阶段总量恒 5（仅可用→锁定迁移），调用 deductForOutbound 后总量才降至 3，DEDUCT_OUT 流水 delta（总 −2 / 锁定 −2）与锁定明细状态 DEDUCTED 均断言 |
| 次品不可锁定 | ✅ | FIFO 候选查询限定 quality=POSITIVE 且 qtyAvailable>0；TC-012 以次品行尝试锁定 → INSUFFICIENT_STOCK，次品行数量未动 |
| 锁定走 PG 悲观行锁 | ✅ | InventoryRepository 两入口（按 id 取行、FIFO 候选）均 `@Lock(PESSIMISTIC_WRITE)`，与 §6.1 决策记录一致 |

## 4. 环境结论复核

| 项 | 判定 | QA 实测 |
|---|---|---|
| PG 16.4 基座 | ✅ 属实 | 根 pom 属性 `zonky-postgres-binaries.version=16.4.0`；解开本地仓该 artifact 实物，`postgres --version` 输出原文 `postgres (PostgreSQL) 16.4`；全量 47 例即在此基座上复跑通过 |
| Redis 持久化 | ✅ 属实 | `~/workspace/tools/redis/redis-server --version` → `Redis server v=7.4.0`，全套工具齐备 |
| Redis JVM 连通性结论 | ✅ 可复现 | QA 以 tools 里的 redis-server 起 16379 端口自测：redis-cli ping → PONG；最小 Java Socket 探针**不带** preferIPv4Stack 标志时读到的是沙箱注入的拒绝文本（假响应，与实现方描述的陷阱一致）；**带**标志时读到真实 `+PONG`。测后已关停该实例 |

## 5. 覆盖矩阵核对（对 §6.3）

TC-WP03-001 ~ 012 逐条有对应测试方法且全过，12/12 成立；F1 两条（规格 §5.2/§6.2/§10.1，非用例库编号）单独成类覆盖。方法数 18 与用例的对应关系与矩阵表逐行对得上（含 TC-001、TC-004、TC-010 的多方法拆分）。

## 条件与接续（不属本批缺陷，均为实现方预先声明）

1. **总控复核两处口径**（§6.4 已挂）：① FIFO 第三排序键「可用数量」的方向——规格只给键序未给方向，实现按字面升序（少者优先），待总控裁定；② 盘亏超过可用量（被锁定占用）时盘点提交被拒——规格未明示的内核约束，待总控复核。两处实现均按规格现行文字/保守口径落地并在代码与进度文件中标注，不构成静默偏离。
2. **Infra 落 Flyway**：inv_* 六表迁移脚本（时间戳版本）尚未落 `database/migrations/`，现阶段与其他一期表一致走 Hibernate DDL；按仓库 AGENTS.md §9 第 4 项，合并批次前须由 Infra 审核落库。
3. TC-010(b) 的拒绝错误码为 INSUFFICIENT_STOCK（冻结行不进候选的自然结果），行为与用例预期（锁定被挡）一致；如后续前端需要区分「冻结」与「不足」两种提示，再由总控决定是否细分错误码。

## QA 意见

WP-03 是三轮以来第一批「自报数字与独立复跑完全一致、抽查断言全部行为级」的工作包。建议总控在裁定上述两处口径、Infra 补齐迁移后予以集成。
