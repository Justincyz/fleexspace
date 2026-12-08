# 开发验证 · QA 第 8 轮 — WP-05 一件代发出库链独立核验

- 日期：2026-12-06
- 核验方：QA / Independent Reviewer（Agent 4），独立复跑 + 源码断言抽查，不引用自报数字下结论
- 对象：worktree ~/workspace/fleexspace-wp05，分支 feat/wp-05-outbound @ 412e708（新模块 fleex-outbound）
- 依据：规格 §5.2/§5.3/§5.5/§6.2/§10.1；用例库 TC-WP05-001~015、TC-WP01-006；决策日志 D0007（出库提交校验口径）
- 自报对照源：backend/README-后端进度.md §9（实现要点 §9.1、口径异议 §9.2、覆盖矩阵 §9.3、测试数字 §9.4）

## 结论：通过（附 1 项 S3 文档更正，不阻塞合并）

自报数字经独立复跑逐项属实、无假绿；断言抽查均为行为级；费用单接缝干净（占位实现确为空行 0 元、无硬编码金额）。提交门槛按 D0007 定性为过渡态评级（见第 5 节），不算缺陷、不算全覆盖。唯一问题为覆盖矩阵一处评级符号偏高（S3-1），请随集成更正。

## 1. 独立复跑结果

QA 独立执行（运行前已确认无其他 surefire/内嵌 PG 进程，本轮独占时段）：

```
cd backend && JAVA_HOME=~/workspace/tools/jdk21 MAVEN_OPTS="-Djava.net.preferIPv4Stack=true" \
  mvn -B -s /home/hatch/.m2/settings.xml -Dmaven.repo.local=/home/hatch/.m2/repository test
```

结果（surefire 报告逐模块汇总，与控制台 Reactor 输出互证）：

| 模块 | 用例 | 失败 | 错误 | 跳过 |
|---|---|---|---|---|
| fleex-inventory | 18 | 0 | 0 | 0 |
| fleex-inbound | 22 | 0 | 0 | 0 |
| fleex-outbound | 25 | 0 | 0 | 0 |
| fleex-app | 66 | 0 | 0 | 0 |
| **合计** | **131** | **0** | **0** | **0** |

Reactor 11 模块全 SUCCESS，BUILD SUCCESS（总耗时 04:21）。逐模块分布与自报 §9.4 完全一致；fleex-outbound 25 例的类分布（OutboundChain 6 / ReviewWeighPack 5 / Transshipment 4 / ValidationException 3 / Wave 3 / Truncation 2 / ReturnVisibility 1 / SubAccountOrder 1）与 §9.3 矩阵引用的测试方法逐一对应存在。日志尾部的 HHH000478 drop-table ERROR 为内嵌 PG create-drop 收尾噪声（历轮皆有），不影响结果。

## 2. 断言质量抽查（逐条读源码，均为行为级断言）

- **提交四步**：代码顺序经源码核对与自报一致——`OutboundService.submit` 依次为 ①可下单门槛（OrderableAmountService，≤0 抛 ORDERABLE_INSUFFICIENT）→ ②截断确认协议 → ③分区/称重校验（validate 在前）→ ④`lockForOrder` 锁定；`deductForOutbound` 仅出现在完成路径（doComplete），费用单生成在其后。
  - 门槛：余额 −5 → 拦截、错误码与提示原文「可下单金额不足」均断言，且断言未锁定（可用 5/锁定 0）。
  - 截断协议（TC-WP05-001）：申请 999/可用 15 双值在返回体与单据 truncationNotice 中均断言；未确认时不成单、不锁定、重复提交仍回确认要求；确认后成单量 15、锁定 15。
  - 校验落点：未分区（60601）→ 结果 VALIDATION_FAILED_ABNORMAL、订单 ABNORMAL/NOT_SYNCED、库存 4/0 未锁、无费用单、OMS 异常队列含类型 ZONE_WEIGH_VALIDATION 与原因原文「分区称重校验…邮编超出物流渠道的分区范围」；超段（BIG 体积重 200kg > 70kg 段）→ 同落点且断言 F1「校验失败永不锁定」（2/2/0）。
  - 锁定/扣减时点：主链断言提交后总量不变（10）、可用 10→8、锁定 2；出库完成后总量 10→8、锁定清零——扣减时点 = 出库完成，属实。
- **★TC-WP05-007 未复核双路径硬拦截**：待复核单打包后走 completeOutbound 与另一单走 quickOutbound，两路均断言抛 PARCEL_NOT_REVIEWED；复核后正路放行至 SHIPPED。属实。
- **转运未收齐禁关单 + 零费用单（TC-WP05-013/014）**：收 1/2 箱出库 → ILLEGAL_STATE_TRANSITION + 提示原文，单据保持 PARTIALLY_RECEIVED 不关单，SHIP_BLOCKED 留痕以独立事务落库（断言拦截后 trace 仍在），未收箱补收后可出库关单——批次 D「多箱少收关单丢件」陷阱的修正成立。tc014 断言全程 `feeDocumentRepository.count() == 0`（测试类 @DirtiesContext 独立上下文，该断言为强断言），逐行部分转运→已转运状态推进齐全。
- **TC-WP01-006 子账号建单三路**：无「小包出库单」节点的子账号建单 → FORBIDDEN（服务端真实拒绝，非前端隐藏）；授予该节点（含权限目录真实路径查得）→ 放行；客户管理员 → 直通。F13-A/D0004 口径属实，本包关闭成立（服务端一路；菜单/直链两路已在 WP-01/前端波次落地，与自报标注一致）。
- **波次抽查（TC-WP05-003/005）**：规则波次不足量失败提示断言含真实单量「3」、上限「100」与「不足量」字样（不报假原因）；标记异常 → 移出波次、波次 DISSOLVED、锁定保留 2、确认原因必填且 OMS 队列可见。

## 3. 覆盖矩阵诚实度

- **TC-WP05-012 评「部分」名副其实**：用例原文的金额构成（拣货费分档 1.5+2.5、散箱 4、贴换标按实际件数）明确交叉引用 TC-WP07-012；本包落的是 WP-05 侧边界——逐箱重量基数（1.814/27.216）与实际换标件数（=4）写入 feeTraceNote 且 relabelQty 独立字段断言、转运全程零费用单。边界划分与用例库自身的分工一致。
- **TC-WP05-009 评级符号偏高（S3-1）**：用例原文含「跨档时费用随档变化」一款，该款确未实现（待 WP-08），矩阵却标 ✅（仅在括号内注记）。行为款（称重值成为计费重、范围 0.001–9999.999、拆后禁称）均已实测覆盖，但按本项目三档评级惯例（与同表 012 的「部分」口径一致），009 应改评「部分」。属文档评级问题，非实现缺陷。
- 其余 13 例评级与测试实物逐条对应，无注水。

## 4. 费用单接缝核查（grep + 源码）

- `PlaceholderOutboundFeeCalculator.calculate()` 仅 `return List.of()`——空行、总额 0；类注释明示禁止硬编码金额冒充完成。
- fleex-outbound 主代码全局 grep `new BigDecimal("…")`：计费相关无任何金额字面量（仅称重范围常量类命中已排除核对）；`OutboundFeeCalculator` 接口仅定义 FeeLineDraft 结构。
- 主链测试断言出库完成生成恰 1 张费用单、状态 UNBILLED、sourceDocNo 对应——生成时点与结构属实，金额确未冒充。

## 5. D0007 过渡态评级

按 D0007 裁定执行：WP-05 提交门槛实现为 H02 口径（仅校验可下单金额 > 0、不核本单费用；自报测试 `gate_orderablePositive_submitsWithoutCheckingOrderAmount_h02Caliber` 以余额 31.6 照常提交且提交不扣费断言之，与实测证据一致）。本轮评级：

- 该实现与领星实测证据一致、与规格修正口径不一致——按裁定记为**过渡态**：不算缺陷，不算按规格口径的全覆盖；
- **TC-WP06-003 / TC-WP06-004 挂起至 WP-09**（试算能力随 WP-07/WP-08 落地后升级 submit 并一并关闭），不计入 WP-06 未覆盖；
- WP-09 验收须含 D0007 指定的 H02 反例（余额 31.6、试算 112 → 拦截或异常落点必居其一）。

## 6. 问题清单

| 编号 | 级别 | 问题 | 处置 |
|---|---|---|---|
| S3-1 | S3 | README §9.3 矩阵 TC-WP05-009 标 ✅，其「费用随档变化」款未实现（待 WP-08），应改评「部分」（与 012 同口径） | Backend 随集成更正矩阵一行；不阻塞合并 |
| 备注-1 | 备注 | tc007 复核后仅复验正路放行，快捷路径复核后放行未再断言（拦截双路已断言，★要点已覆盖） | 可在 WP-10/回归轮顺手补，不单独立项 |
| 备注-2 | 备注 | 费用单总额 = 0 无显式断言（由占位实现返回空行 + 生成代码求和构造保证，grep 已核无硬编码） | WP-07 替换计算器时以真实金额断言取代 |

S1/S2：无。

## 7. 销项与接续

- WP-05 按 AGENTS.md §13 的 QA 条件：**核验结论 = 通过**（S3-1 为文档更正项，随集成处理）。
- Backend 接：§9.3 矩阵 TC-WP05-009 改评「部分」。
- Infra 接（既定）：§9.5 的 12 张 out_* 表迁移评审（注意 in_fee_document.source_type CHECK 须含 OUTBOUND）。
- WP-09 接（D0007）：submit 升级为试算校验 + 扣负异常落点，关闭 TC-WP06-003/004，验收含 H02 反例。
- WP-07 接（既定）：OutboundFeeCalculator 方案驱动实现（替换占位）+ TC-WP05-012 金额构成（TC-WP07-012）；WP-08 接：ChannelCoverage 数据源替换 + TC-WP05-009 费用随档款。
