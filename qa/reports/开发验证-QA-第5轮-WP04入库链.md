# 开发验证 · QA 第 5 轮 — WP-04 入库→上架链独立核验

- 日期：2026-12-06
- 核验对象：worktree `~/workspace/fleexspace-wp04`、分支 `feat/wp-04-inbound` @ `7f31d27`（新模块 `fleex-inbound`）
- 核验人：QA / Independent Reviewer（Agent 4，未参与本包实现）
- 依据：仓库 AGENTS.md §1.2/§1.4/§5/§13、用例库 TC-WP04-001~018、规格第 5 章 / §6.1、后端 README §7 自报

## 结论：有条件通过

自报数字与覆盖声明经独立复跑、逐条对照全部属实，无虚报、无假绿；抽查的六条关键测试均为行为级断言（验状态、验落点、验金额、验留痕，不是只验「不报错」）。条件为两条 S3 级修正（见「发现的问题」），均不改变 TC-WP04 覆盖结论，要求在 WP-10 把在途数字端上页面之前由 Backend 修正并补回归测试。

## 一、独立复跑（QA 自行执行，不引用自报）

命令（worktree `backend/` 下，标准参数）：
`JAVA_HOME=~/workspace/tools/jdk21 MAVEN_OPTS=-Djava.net.preferIPv4Stack=true mvn -B -s /home/hatch/.m2/settings.xml -Dmaven.repo.local=/home/hatch/.m2/repository test`

结果（surefire 报告逐套件核对）：

| 模块 | 测试数 | Failures | Errors | Skipped |
|---|---|---|---|---|
| fleex-inventory | 18（4+1+2+4+5+2） | 0 | 0 | 0 |
| fleex-inbound | 19（Claim 2 + Receiving 5 + Putaway 4 + Return 6 + Transshipment 2） | 0 | 0 | 0 |
| fleex-app | 29（4+9+5+3+6+2） | 0 | 0 | 0 |
| **合计** | **66** | **0** | **0** | **0** |

Reactor 10 模块全 SUCCESS，BUILD SUCCESS（总耗时 5:13）。与自报「模块 19 / 全量 66（18+19+29）」**逐数一致**。测试环境为真实 PostgreSQL 16.4（zonky 内嵌 + Unix socket，与第 3 轮同一标准，非 H2）。日志尾部的 HHH000478 drop-table 报错为 create-drop 在内嵌库关闭后的收尾噪声，不影响结果（前几轮同一现象）。

## 二、断言质量抽查（读测试源码，六条）

| 用例 | 抽查结论 |
|---|---|
| TC-WP04-001 少收闭环 | ✅ 行为级：差异记录逐字段断言（SHORTAGE / 预报 5 / 实收 3 / 差 2 / PENDING_CONFIRM），补收队列与客户可见差异同源各断言 1 条，确认流转 CONFIRMED，上架完成整单 COMPLETED，补收后差异转 TOPUP_RECEIVED 且队列出清为 0 |
| TC-WP04-003 部分上架/在途 | ✅ 行为级：先上架 2 件断言库存入账 =2、单据 PUTAWAY_IN_PROGRESS、未上架件落点 = 收货暂存库位、待上架队列剩余 =2、在途 =2、费用单 =0 张；补满后断言费用单恰 1 张且总额 2.0000、在途归 0 |
| TC-WP04-007 新品维护门 | ✅ 阻塞后单据仍 SUBMITTED 且 blockedReason 含「新品维护」、维护队列可见该产品；维护后放行收货至 RECEIVED——留痕不随事务回滚丢失由实现侧 `BlockedReasonRecorder`（REQUIRES_NEW 独立事务）支撑，QA 已读源码确认 |
| TC-WP04-011 销毁留痕 | ✅ 无确认抛 DESTRUCTION_APPROVAL_REQUIRED；有确认未审批时审计单 PENDING_APPROVAL 且次品库存不动；审批后审计逐字段断言（数量 2 / 落点 / 操作人 / 审批人 / 执行时间非空），次品净额归 0，且 DEFECTIVE_IN 与 DEFECTIVE_DESTROY 两条流水并存，退件单转 PROCESSED |
| TC-WP04-015 认领到期 | ✅ 四单对照设计扎实：仅「待认领 + 已过期」一单转 EXPIRED（返回值断言 =1），落点 = 系统虚拟库位、expiredAt 非空、客户列表可见；已转单 = CONVERTED、已认领 = CLAIMED、未到期 = PENDING_CLAIM 均不动；失效日单字段存储断言无 ±1 天漂移。TC-014 另断言失效日 = 仓库时区（LA）建单日 +30 天、图片 11 张被 VALIDATION_FAILED 拦截 |
| TC-WP04-018 退件不补记 | ✅ 双向断言：方案无计费项 → 费用单 1 张、总额 0.0000、费用行 0 条；方案有项 → 严格按项生成。占位注册表默认空的口径属实 |

## 三、覆盖矩阵确认（对照用例库原文逐条）

TC-WP04-001~018 共 18 例，README §7.2 矩阵与测试方法一一对应，QA 对照用例库原文核对映射无错位，**18/18 确认**。两处矩阵自注经核实属实、属预先声明的范围切分，不算缺口：

- TC-WP04-008 的「16 箱/90 件 = 26.40」多计费项组合金额属 WP-07（TC-WP07-011），本包只验生成时点与单据结构——与用例库原文的分工一致。
- TC-WP04-015 的到期行为在领星侧从未观测到（用例库已诚实标注），实现按规格 §5.6 成例；领星侧结论待 2026-12-31 定时核查回填，不属本包责任。

## 四、占位费率与 WP-07 替换点核查

- `PlaceholderInboundFeeCalculator` 类名与类注释明示「占位费率、不是计费引擎」，写清来源锚点（QS26112100 入库操作费 $0.5/件）与 WP-07 替换路径；经 `InboundFeeCalculator` 接口隔离，FeeDocument 类注释亦标注金额口径出处。**误读为真实计费的风险低，标注属实。**
- `ReturnFeeItemRegistry` 同为占位接缝（默认空 = 退件 0 元空单），注释写明 WP-07 改为方案查询。
- 提醒（非问题）：占位计算器留有 `setRate` 按租户覆盖入口（测试/联调用），WP-07 替换实现时须确保生产装配不再走此入口，由 WP-07 核验轮次复查。

## 五、发现的问题

### S1 / S2：无

### S3-1：在途公式在「超收行已全量上架、整单未完」组合下可出现负贡献

`InboundQueryService.inTransitQty` 逐行计算 `(预报 − 实收) + (实收 − 已上架)`，代数上恒等于 `预报 − 已上架`。当某行超收（如预报 2、实收 4）且已全量上架 4、而整单因其他行未完仍处 PUTAWAY_IN_PROGRESS 时，该行贡献 −2，低估在途总数。按规格 §6.1 语义，「已预报未收货」应为 `max(0, 预报 − 实收)`，超收行该项应为 0。现有用例未覆盖此组合（TC-002 不查在途、TC-003 不超收），不影响 18/18 覆盖结论，但属真实口径偏差。
**条件**：Backend 在 WP-10 将在途数字端上页面之前修正（首项钳制 ≥0）并补一条回归测试（超收 + 多行 + 部分进度组合）；或随 WP-05 轮次一并处理，须在对应进度文件留痕。

### S3-2：「批次号 = 仓库时区上架日」为代码属实、测试未断言

`PutawayService.completeLine` 确以 `warehouseToday()`（仓库时区当日）作为 batchDate 调 WP-03 `InventoryService.putaway`，QA 读源码确认无误；但 WP-04 测试只断言了入账数量，未断言入账行的批次日期取值。建议随 S3-1 的回归补测一并补上（断言库存行 batchDate = 上架完成日、仓库时区）。

### 备注（不入级）

- ClaimChainTest 单套件耗时约 82 秒（模块总 122 秒），主因每例新建内嵌 PG 上下文；不影响正确性，后续轮次如需提速可考虑共享上下文，非本轮条件。

## 六、既定待办（非本包问题，确认在册）

- §7.4 的 14 张新表 Flyway 迁移草案待 Infra 审核落库（与 WP-03 同一模式，迁移落定前不算集成完成，由总控跟踪）。
- 认领到期调度接线（`expireClaims` 服务方法已备）归 Infra/总控排期。
- REST 接口与三端页面属 WP-10，本包只落服务层，与启动包分工一致。

## 七、需要谁接什么

- **Backend** 接 S3-1 / S3-2：修正在途钳制 + 补两条回归测试，在 WP-10 前完成并留痕于后端进度文件；完成即销本报告条件。
- **Infra** 接 14 表迁移评审落库（README §7.4 草案）。
- **总控** 接：本报告条件销项跟踪；WP-05 派单时把 S3-1 组合场景列入提醒。
- **QA** 接：WP-07 核验轮复查占位计算器替换与 TC-WP07-011 的 26.40 组合金额。
