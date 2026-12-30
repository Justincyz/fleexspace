# 用例库 → Gherkin feature 映射规划（FEATURE-MAP）

> 基准：QA《领星证据全量测试用例库》169 例 + 机制用例 13 例（TC-WP08-029~041）= **182 条**
> （存「开发文档」目录）。本表是**规划映射**，不是完成清单：只有标注「已落地」的
> feature 真实存在且可跑；其余为后续批次的转化顺序，禁止把规划当覆盖上报
> （AGENTS.md §1.4 覆盖口径）。

## 转化原则

1. 一份 feature 对应一个工作包主题域（与用例库分卷一致），文件放 `regression/features/`，命名 `wp<NN>-<主题>.feature`。
2. 每条场景在 feature 头部或场景注释里标注对应用例编号（TC-WPxx-NNN），逐条可追溯。
3. step 定义按域拆分（`step-definitions/wp<NN>-*.steps.ts`），HTTP 调用只走 `lib/api-client.ts` 共享层；造数口径优先复用演示种子与各域服务夹具，不在 step 里拼裸 SQL。
4. 优先级：★重点 corner case（38 例）先行；计费类场景的预期金额一律读黄金数据集（机制版黄金数据集批准后接入，AGENTS.md §7.2 第 3 条——批准前计费 feature 只写结构、不钉预期值）。

## 已落地

| feature 文件 | 对应用例 | 状态 |
|---|---|---|
| `features/d0007-submit-gate.feature` | TC-WP06-003（可下单校验）、TC-WP06-004（限制下单金额） | ✅ 已落地并实跑通过（2026-12-07，3 场景）；蓝本 = QA 第 18 轮真服务实跑口径 |
| `features/wp06-abnormal-intercept.feature` | TC-WP06-001（未分区异常落点，2 场景：落异常 / 改址重提）、002（超段三次一致）、005（无方案客户门槛，2 场景：第 20 轮补转）、006（波次前截单）、007（截单回库，2 场景：波次内 / 已拣货）、008（硬排除四路）、009（取消矩阵）、010（停用在途标记）、011（异常跨停用周期）、012（超段取消回基线） | ✅ B1 批次落地并实跑通过（2026-12-07，13 场景）；`./run-all.sh` 从零严格模式全套绿（API 21 例 + Cucumber 16 场景 / 155 步）；WP-06 卷 12 条至此全转 |
| `features/wp05-outbound-chain.feature` | TC-WP05-001（截断确认协议）、002（仅次品不可选品，第 22 轮补转）、003（不足量规则波次真实原因）、004（规则波次同 SKU 合并 + 手动波次，2 场景）、005（波次异常三段处置）、006（复核双路径同口径，2 场景）、007（★未复核硬拦截）、008（复核双通道首次扫码）、009（称重口径）、010（拆包与 OMS 包裹维度）、011（改上传面单渠道面单必填）、012（转运计费留痕基数，第 22 轮补转）、013（★转运未收齐守卫，第 22 轮补转）、014（转运部分转运，第 22 轮补转）、015（服务商退件无人工入口） | ✅ B2 批次先行落地 11 条（13 场景）；余 4 条（002/012/013/014）于 **QA 第 22 轮收官补转，WP-05 卷 15/15 全转**（17 场景）；`./run-all.sh` 从零严格模式全套绿（口径见 QA 第 22 轮报告） |

| `features/wp04-inbound-chain.feature` | TC-WP04-001（★少收差异+补收闭环）、002（超收双闸双腿）、003（部分上架落点+整单计费时点）、004（取消状态矩阵，4 场景含终态腿）、005（分箱每箱一单+OMS 状态同源）、006（到仓扫描三码同单）、007（★新品维护门）、008（上架完成生成入库费用单）、009（退件清点封顶+暂存态）、010（退件处置双路 + D-23-01 守卫断言 + 分质量复核）、011（★销毁二次确认+审批+留痕）、012（退件类型矩阵+退货出库仅 FBA）、013（到仓状态 F3 全程）、014（认领单字段+转单+不收费）、015（★认领到期缩比+流转腿）、016（★按箱上架箱形态+查询/转换腿）、017（转运 FBA 附件前置+选箱引导三态）、018（退件费用不补记） | ✅ B3 批次落地（第 23 轮，20 场景）；**第 24 轮收官补转：WP-04 卷 18/18 全转**（24 场景，缺口腿全部销项，见 B3 收官补转注记）；`./run-all.sh` 从零严格模式全套绿（API 21 例 + Cucumber 57 场景 / 609 步） |

| `features/wp03-inventory.feature` | TC-WP03-001（恒等式 + 账本/流水/批次多维自洽）、002（锁定时点 + 锁定流水）、003（扣减时点）、004（★FIFO 跳过无可用行）、005（截单释放 + RELEASE 流水）、006（移库跨区转质量）、007（★移库在途隔离）、008（库存调整即时生效 + 留痕回查 + 三守卫 + 跨租户，第 25 轮补转）、009（盘点盘亏即时落账 + 盘点行留痕）、010（★盘点与锁定正置）、011（次品一等流水，全转：处置出仓腿经次品弃置单生产链补转销项，见 WP-03 卷收官补转注记）、012（次品不可锁定，与 TC-WP05-002 互为两端） | ✅ B4 批次落地（2026-12-08，11 场景）；**第 25 轮收官补转 008；WP-03 卷收官补转 011 末腿，WP-03 卷 12 条 = 全转 12 + 部分转 0，共 12 场景，WP-03 卷收官**；账本行/流水/盘点行回读已全切换 REST（见第 25 轮收官注记）；`./run-all.sh` 从零严格模式全套绿（API 21 例 + Cucumber 69 场景 / 754 步；收官补转轮数字见收官补转注记） |
| `features/wp03-disposition.feature` | 处置新面（非用例库既有条目，P0007 裁定落地 / D0010 动态处置状态集的 QA 转化）：处置状态配置面（内置三态绑定 + 自定义状态增/重/非法拦截 + 停用 resolve 拦截 + 未知状态拦截）、自定义状态处置执行 + 按状态计费金额命中（后端样板已钉口径）、返修商家路径（去向必填拦截 + RPR 单号/去向留痕 + 不入账反证）、弃置链一（未入账：DISPOSE 直执拦截 → 销毁三段 → 行处置态回填）、弃置链二（已入账：弃置单正品行守卫 + 驳回不动账 + 重复审批 409 + 再申请执行） | ✅ WP-03 卷收官补转包落地（2026-12-08，5 场景）；`./run-all.sh` 从零严格模式全套绿（数字见 WP-03 卷收官补转注记） |

| `features/wp07-billing-base.feature` | TC-WP07-001（方案唯一：重叠新建/改期重叠拦截）、002（废弃二次确认+无删除停用 405/404；无生效方案下拉+已审核挂项更新路径，2 场景）、003（调整三型+按方案存储+非法类型拒绝）、004（数量调整双行结构，金额待黄金批准）、005（★百分比倍率明示+未确认拦截）、006（票重六档落档，金额待批）、007（最重 SKU 超限附加有/无行）、008（自有面单渠道类型附加）、009（★体积重落重档+实重对照，2 场景）、011（★死规则拦截+到仓方式触发+装柜方式触发，第 26 轮补转末腿）、013（★无换标凭证零计费；有凭证腿已于第 40 轮随换标作业面落地补转全转，见 `features/relabel-work.feature`）、014（费用项级渠道绑定改绑）、015（卸货费构成同/异方式对照）、016（★方案到期 EXPIRED+预警+显式未计费）、017（缩短有效期二次确认）、018（仓租矩阵+缺月报警+缺月零元标注，第 26 轮补转）、019（缩比仓租逐日递进结构+幂等，第 26 轮补转）、020（免仓期零元单，第 26 轮补转）、021（仓租单明细四要素自洽，第 26 轮补转）、022（★包材费无入口：枚举拒绝+试算/实扣无包材行）、023（余额预警落记录/去重/再触发/未配置不触发+REST 设值腿，第 26 轮补转设值腿）、024（授信 REST 读写+到期清零触发，第 26 轮补转）、025（计费设置读写+前置计费行为三腿，第 26 轮补转） | ✅ B5 批次落地（2026-12-08，20 场景）；**第 26 轮补转收官：WP-07 卷 25 条 = 全转 14 + 结构转 8（金额批准门）+ 部分转 1（013 有凭证腿）+ 跨卷/已覆盖登记 2**（逐条勾稽见第 26 轮补转收官注记）；**第 40 轮补转后：013 转全转，WP-07 卷 25 条 = 全转 15 + 结构转 8 + 部分转 0 + 跨卷/已覆盖登记 2**；共 28 场景；`./run-all.sh` 从零严格模式全套绿（API 21 例 + Cucumber 97 场景 / 1102 步） |
| `features/wp08-freight-engine.feature` | TC-WP08-002（续重构成试算+实扣双腿，结构转）、003（体积重落段腿，部分转）、004（拆包裹按包裹构成，结构转）、005（分包两箱落段构成，结构转）、007（★空邮编行保存报警腿，部分转）、008（哨兵段占位行保存腿，部分转）、009（★模板快照/同步状态/一键同步，全转）、010（段表导入整文件原子回滚+覆盖二次确认，全转）、011（段界归一化不连续拦截，全转）、013（进位配置回读腿，部分转）、016（英制模板建置+段价回读腿，部分转）、017（首段落段明示，全转）、019（四件建置顺序腿，部分转）、021（FedEx 两线段表建置腿，部分转）、025（calcFuel 前置校验，全转）、027（OMP 试算+实扣两方腿，部分转）、028（快速导入+错误行定位腿，部分转）、034/035（日期窗保存腿，部分转）、038（费率表追加/重叠拦截配置腿，部分转）+ 跨卷 TC-WP07-010（体积重探针，结构转） | ✅ B6 批次落地（2026-12-08，21 场景）+ **第 27 轮补转收官（+31 场景，共 52 场景）**；**WP-08 卷 41 条 = 全转 24 + 结构转 16 + 部分转 1（028）+ 未转 0** + 跨卷 TC-WP07-010 结构转（逐条勾稽见 B6 批次落地注记与第 27 轮补转收官注记）；`./run-all.sh` 从零严格模式全套绿（API 21 例 + Cucumber 149 场景 / 1659 步） |
| `features/wp09-billing-closeout.feature` | TC-WP09-001（★一单到底同链+试算=实扣恒等，结构转）、002（续重锚试算=实扣）、003（账单全生命周期+废弃回滚+重复确认拦截）、004（★核销状态同步 OMS 两段对账）、005（按勾选生成账单：账期/合计勾稽，部分转：日期选择器腿留 B10）+ R57-01（账单生成日期：未来日拒绝/过去日与今日落库双读面回读/省略默认当日，第 57 轮）、006（账单导出任务双分支）、007（充值全链：币种必填/更正/入账/驳回，部分转：OCR 腿无 REST 面）、008（手动调整：落单/明示/出账才过账 + 操作日志腿，B8/B9 补转后全转）、009（应付成本双面单结构勾稽）、010（★无应付显性未计成本）、011（无方案费用单显性 UNBILLED）、012（D0008 舍入三值恒等）、013（余额流水链逐笔复算+双端逐项一致）、014（仓租费用单节奏与可出账集合）、015（任务中心双类型+重新计费双分支） | ✅ B7 批次落地（2026-12-08，15 场景）；**B8/B9 补转后 WP-09 卷 15 条 = 全转 12 + 结构转 1 + 部分转 2 + 未转 0**（008 操作日志腿随审计查询端点落地补转，见 B8/B9 补转落地注记）；`./run-all.sh` 从零严格模式全套绿（API 21 例 + Cucumber 164 场景 / 1896 步，补转后累计见补转注记） |
| `features/wp01-platform.feature` | TC-WP01-001（权限树枚举：OMP/WMS 级联展开 + OMS 树端点直断 348=17/50/281，补转后全转）、002（员工三维独立 + OMS 角色/账号双腿，补转）、003（ROLE_REQUIRED 原文 + 密码独立，补转）、004（★子账号仓库范围收窄：设置腿 REST + 效果 /me 断言 + 聚合腿第 52 轮补转，转全转）、005（★菜单隐藏≠权限服务端拦截）、006（子账号下单守卫，服务端腿全转；UI 三腿第 48 轮 B10 G1 转化、直链腿 D-48-01 第 50 轮去 fixme 复跑销项，转全转）、007（★子账号个人中心本人回显）、008（双路径重置 + 改密规则 + 设备信任直进，补转）、009（SSO 发起 + /me 装配 + 停用 403，补转）、010（★客户停用拦截+会话失效）、011（子账号/员工停用腿补转；接管落点腿第 47 轮随 P0011 客户绑定转交全转，见 p0011-responsibility 卷）、012（客户代码系统生成唯一 + 软删腿，补转后全转）、013（多币种 EUR 原生三腿）、015（操作日志审计查询端点组合筛选/分页/时间窗，补转后全转；预警腿已由 TC-WP07-023 覆盖） | ✅ B8 批次落地（2026-12-08，14 场景）+ **B8/B9 补转 +14 场景（共 28 场景）；其后 014 汇率腿第 38 轮全转、公告腿第 41 轮全转（品牌腿 D0011 关闭），WP-01 卷 16 条现口径 = 全转 15 + 014 收官（004/016 第 52 轮收口后，见第 52 轮落地注记）**（逐条勾稽见 B8 批次落地注记、B8/B9 补转落地注记与第 38/41 轮落地注记）；`./run-all.sh` 从零严格模式全套绿（API 21 例 + Cucumber 200 场景 / 2112 步，补转收尾门） |
| `features/wp02-masterdata.feature` | TC-WP02-001（仓库编码唯一+停用，补转后全转：业务可选双面 + 停用仓四面服务端守卫 WAREHOUSE_DISABLED）、002（API Key 查询面 REST 直断 + ceshi 不生成，补转后全转）、003（改码撞码/删除被引用拦截/废弃三腿，补转后全转）、004（审核动作面 approve/reject + 入库可选面，补转后全转）、005（组合建/展开，补转全转）、006（尺寸重量必填逐项点名，导入腿口径转化）、007（★入库单号三端同源）、008（箱型全动作 + 被引用删除拦截，补转后全转：SPI 落地后末腿补转）、009（虚拟位删除保护 + 业务可选双面，补转后部分转：虚拟区删除保护腿卡点）、010（店铺全动作 + 来源平台，补转全转） | ✅ B9 批次落地 + WP-02 收官补转 + 008 末腿补转（2026-12-08，16 场景）；**WP-02 卷 10 条 = 全转 8（001/002/003/004/005/007/008/010）+ 口径转化 1（006）+ 部分转 1（009 虚拟区腿，卡点证据见收官补转注记）**（B9 勾稽见 B9 批次落地注记，补转勾稽见 WP-02 收官补转注记与 008 末腿补转注记）；`./run-all.sh` 从零严格模式整轮全绿：API 21 例全过 + Cucumber 214 场景 / 2336 步全过（008 末腿补转轮实测） |

| `features/warning-module.feature` | 预警模块自建核验卷（P0009 新模块，用例库无专属 TC；依据 = 规格 §10.3 + D0011 + 契约 OMP v1.0.17 + backend README §47/§49/§50/§51）：规则校验九例原文 / webhook 掩码与省略保留三态 / 启停与删除留消息 / 系统提示测试推送入队 + 消息处理闭环（筛选、幂等、回退清痕）/ webhook errcode 判定三例（0 成功、93000 与 45009 原文落响应）/ 异常事件钩子四例（入库差异、破损有客户、破损无客户不生成、订单异常确认 ORDER_EXCEPTION_DROPSHIP）/ 入库上架超时扫描 + 去重 + 处理后再生成 / 波次拣货超时（v1.0.17 生成链）/ 出库三态超时 / 待复核超时（O-30-01：PENDING_REVIEW 并入拣货超时状态集）/ 规则名中文文案（O-30-02 复核）/ 拦截超时 / 中转出库超时 / webhook 聚合一条 / 60 秒间隔门 / 失败终态不重试 / 聚合内容 4096 字节截断 | ✅ 第 30 轮落地（2026-12-09，16 场景）+ **第 31 轮补转 +3 场景（共 19 场景）**；`./run-all.sh` 从零严格模式全套绿（API 21 例 + Cucumber 257 场景 / 2752 步）；轮次核验与观察登记见 `qa/reports/QA核验报告-第30轮-预警模块转化.md`、`qa/reports/QA核验报告-第31轮-预警补转.md` 与第 30/31 轮落地注记 |

| `features/feeitem-scalars.feature` | 费用项五标量自建核验卷（前端 §46 编辑面补齐包登记的转化候选，用例库无专属 TC；依据 = frontend README §46 + backend README §53 + FeeItemController/FeeItemService/FeeCalculationService/BillingFactsFactory 源码实读）：R42-01 五标量 REST 往返等价（五值创建响应 + GET 回读逐项保真 / PUT 改值五值回读 / 四可空字段清空回读 null、freeQty 保留 / PUT 省略 freeQty 回 0 / 新建显式 null freeQty 回 0 且四可空为 null）/ R42-02 试算四判别（单价 2、freeQty 2、min 5、max 30：qty=10 → 16.0000 扣减免量、qty=4 → 5.0000 下限 clamp、qty=20 → 30.0000 封顶 clamp、qty=2 与 qty=1 减免覆盖不出线）/ R42-03 dimDivisor 两判别（体积 90000cm³、取大口径 FLAT 分档 (0,16]=1/(16,10000]=10：除数 6000 → 体积重 15kg 落一档 1.0000；除数缺省 → 引擎 5000 → 18kg 落二档 10.0000）/ R42-04 合格箱数实扣链（ELIGIBLE_BOX_QTY 无上限保存 400 原文「按合格箱数计费须设置单箱重量上限（lb）」拦截；三箱入库上架实扣：1.125kg×1 箱 kgToLb = 2.480200 lb 恰等于上限 2.4802 计入、0.5kg 箱 1.102311 lb 计入、2kg 箱 4.409245 lb 不计 → 费用单行金额 6.0000、计费量 2）。逐箱重量事实口径如实登记：箱重由 BillingFactsFactory 按产品单重（实测优先）× 箱内件数推导后 kg→lb 换算，系统无逐箱称重录入面（InboundBox 无重量字段），本卷按真实链路造景、未以夹具写箱重 | ✅ 第 42 轮落地（2026-12-10，4 场景）；`./run-all.sh` 从零严格模式全套绿（API 21 例 + Cucumber 304 场景 / 3321 步）；核验结论见 `qa/reports/QA核验报告-第42轮-费用项标量与箱重实扣链.md` 与第 42 轮落地注记；**§46 登记的 boxWeightLimitLb 金额消费未走通项至此销项（实扣链已通）** |
| `features/feeitem-billing-hit.feature` | 费用项计费命中自建核验卷（前端主数据簇包/费用项对齐包两度登记的重点项，用例库无专属 TC；依据 = 契约 OMP v1.0.18 + frontend README §27/§28 + backend README §53 + FeeCalculationService 求值语义实读）：R32-01 渠道代码条件 CHANNEL_CODE EQ/NE（USPS 双命中、GOFO 双不命中、无条件项两单照计 + 金额）/ R32-02 到仓方式 ARRIVAL_TYPE 条件 × QTY 分档组合（整柜两档金额 7.5/24、散货不命中、无条件项照计）/ R32-03 条件整体替换 PUT + v1.0.18 回读逐字段断言（旧条件不再命中、新条件命中）/ R32-04 数值条件 MAX_SKU_WEIGHT_KG 四算子边界（恰 2kg 时 GTE/LTE 命中、GT/LT 不命中，1kg/3kg 两侧对照） | ✅ 第 32 轮落地（2026-12-09，4 场景）；`./run-all.sh` 从零严格模式全套绿（API 21 例 + Cucumber 261 场景 / 2845 步）；核验结论与跨卷干扰处置（余额中性化夹具）见 `qa/reports/QA核验报告-第32轮-费用项计费命中.md` 与第 32 轮落地注记 |
| `features/oms-inbound-real.feature` | OMS 入库 real 全链自建核验卷（后端 §55 接续登记的转化候选，用例库无专属 TC；依据 = 契约 OMS v1.0.14 + backend README §55 + frontend README §30）：全链逐节点 OMS 回读（建单→提交→审核→少收收货→差异回读→客户确认→上架→COMPLETED，行三量 10/0/0→10/7/0→10/7/7 跟随 + 状态端点与 WMS 同源）/ 列表筛选服务端行为（关键字单号·跟踪号·大小写不敏感、状态、仓库、创建时间窗、size=1 服务端分页）/ 越权面（他客户列表不可见、自报 customerId 不扩围、详情与确认 404 NOT_FOUND、不泄露存在性）/ 重复确认 409 ILLEGAL_STATE_TRANSITION + 服务层原文 | ✅ 第 34 轮落地（2026-12-09，4 场景）；`./run-all.sh` 从零严格模式全套绿（API 21 例 + Cucumber 265 场景 / 2885 步）；核验结论与基础设施修正（@r32balance 钩子超时口径）见 `qa/reports/QA核验报告-第34轮-OMS入库全链转化.md` 与第 34 轮落地注记 |
| `features/exception-disposition.feature` | 异常件处置数据驱动化自建核验卷（后端 §56/§57 接续登记的转化候选，用例库无专属 TC；依据 = D0010 + backend README §56/§57 + 契约 WMS v1.0.17）：异常件面内置四态绑定（动作/适用部分/计费标识为空逐项断言 + EXC_RETURNED 去向非必填等价口径）/ 等价落点（RESTORED 关闭、RETURNED 带去向留痕、转次品入账场景产品次品总量 +2、销毁直执 400 → 三段链回填 EXC_DISPOSE）与内置态零计费反向钉（逐件按 EXCEPTION_PARCEL 来源查无费用单）/ 自定义状态端到端（去向必填拦截原文 → 带去向关闭 → 费用单 EXCEPTION_PARCEL 来源 2 件 × 1.5 = 3.0000）/ 守卫面（停用不可选、未知状态、两面交叉拒绝双向原文）/ 队列 wire（待处理行 dispositionCode=null、已关闭行 = 关闭代码、旧字段名 disposition 不出现） | ✅ 第 35 轮落地（2026-12-09，5 场景）；`./run-all.sh` 从零严格模式全套绿（API 21 例 + Cucumber 270 场景 / 2939 步）；核验结论与跨卷干扰处置（转次品改绑场景产品）见 `qa/reports/QA核验报告-第35轮-异常件处置数据驱动转化.md` 与第 35 轮落地注记 |
| `features/stocktake-list.feature` | 盘点单列表只读面自建核验卷（后端 §59 + 前端 §35 接续登记的转化候选，用例库无专属 TC；依据 = 契约 WMS v1.0.19 + backend README §59 + frontend README §35）：列表全量回读为单头集（无 lines）且 id 降序 + 状态/范围/客户筛选逐项命中（窗内身份集钉）/ 服务端分页（size=2 两页合集恰为本场景三单、total 恒等）/ 创建时间窗双闭边界（窄窗命中、未来窗与 2020 窗落空、单边窗）/ 仓库隔离（隔离仓自建：种子仓窗内 0、隔离仓恰 1 单、取消后状态筛选）/ 空集与守卫（缺 warehouseId 400、不存在仓 total=0、size=0 与 page=-1 → 400 VALIDATION_FAILED「分页参数非法」原文） | ✅ 第 37 轮落地（2026-12-09，5 场景）；`./run-all.sh` 从零严格模式全套绿（API 21 例 + Cucumber 278 场景 / 3018 步）；核验结论与时间窗隔离口径教训见 `qa/reports/QA核验报告-第37轮-盘点列表与OMS异常件转化.md` 与第 37 轮落地注记 |
| `features/oms-exception-parcels.feature` | OMS 异常件只读面自建核验卷（后端 §60 + 前端 §36 接续登记的转化候选，用例库无专属 TC；依据 = 规格 §10.1 + 契约 OMS v1.0.16 + backend README §60 + frontend README §36）：客户定界列表全形（种子两客户 + 无主件五件造景，列表恰本客户三件 id 降序、行全形逐字段、落点 locationId/locationCode 非空、移异常区件落点 = 系统虚拟库位）+ 状态/类型/仓库筛选与服务端分页、未来窗落空、倒置窗 400、size=0 400 / 详情留痕与越权拒绝（移区件 actions 两段、关闭件 CLOSED + EXC_RESTORED + closedAt、他客户/无主件与不存在 id 四路 404 NOT_FOUND「异常件不存在」原文）/ 只读面写方法全 405（列表 POST、详情 POST/PUT/DELETE）。ACCOUNT_NOT_FOUND 腿黑盒不可达（严格模式令牌↔账号绑定先行回 403，独立抽核实证）不在本卷，由后端单测覆盖并在 feature 头登记 | ✅ 第 37 轮落地（2026-12-09，3 场景）；`./run-all.sh` 从零严格模式全套绿（API 21 例 + Cucumber 278 场景 / 3018 步）；独立 REST 抽核 16/16 见 `qa/reports/QA核验报告-第37轮-盘点列表与OMS异常件转化.md` 与第 37 轮落地注记 |
| `features/exchange-rates.feature` | TC-WP01-014 汇率腿（用例库原文三腿 = 汇率维护 / 品牌 / 公告：品牌腿随 D0011 定案关闭、公告腿已于第 41 轮随 P0010 批准落地全转（见 `features/announcements.feature`）；本卷仅转汇率腿。依据 = 批次 E 实测 + 权限树 OMP-7.11 + 契约 OMP v1.0.20 + backend README §62 + frontend README §38）：维护两币对回读一致（rate 精确比对 + createdAt/updatedAt 留痕）+ keyword 不分大小写包含搜索逐腿 / 同币对再维护原地更新（id 不变、列表恒 1 条）+ 操作日志 EXCHANGE_RATE_UPDATED 恰 2 条且操作人 omp-operator / 校验原文六腿（币种空源/目标、汇率空、0、负、同币对 → 400 VALIDATION_FAILED 中文原文）/ 删除落审计 EXCHANGE_RATE_DELETED 恰 1 条 + 重复删与不存在 id 404「汇率不存在」 | ✅ 第 38 轮落地（2026-12-10，4 场景）；`./run-all.sh` 从零严格模式全套绿（API 21 例 + Cucumber 286 场景 / 3098 步）；独立 REST 抽核 21 项（含报表卷）见 `qa/reports/QA核验报告-第38轮-汇率与报表F4转化.md` 与第 38 轮落地注记 |
| `features/report-f4.feature` | TC-WP10-005 ★ 报表 F4（依据 = 开发文档 §34-10/11 + 复核 F4 + 契约 OMP v1.0.21 / OMS v1.0.18 + backend README §63 + frontend README §39）：期间统计次品单独列行（场景新品入库 10 + 退件正品 2/次品 3 分行断言）+ 合计逐列 = 明细之和（回读数据逐列复算）+ 期末与 stockOf 分质量勾稽 + OMS/OMP 同口径逐行逐值一致 / 库龄分析批次分段（0~30 段全量、平均库龄以账本批次日期独立复算）+ 合计勾稽 + 与库存汇总总量勾稽 / 负值脏账（DbTool 无源出库夹具，feature 头登记）：期末 −5 照实呈现 + anomaly 标记 + 原因原文 + anomalies 清单恰 1 行 + 异常行计入合计 + OMS 同见 + 与账本总量分歧并存不修正 / 窗口倒置双端 400 原文 + OMS 客户定界（客户二不见、OMP 按客户二筛选不见） | ✅ 第 38 轮落地（2026-12-10，4 场景）；`./run-all.sh` 从零严格模式全套绿（API 21 例 + Cucumber 286 场景 / 3098 步）；独立 REST 抽核 21 项（含汇率卷）见 `qa/reports/QA核验报告-第38轮-汇率与报表F4转化.md` 与第 38 轮落地注记 |
| `features/relabel-work.feature` | TC-WP07-013 换标工作记录链（依据 = backend README §66 + frontend README §44 + 契约 WMS v1.0.20 / OMS v1.0.21）：作业全链（FRST 单号、PENDING→TO_PICK→PROCESSING→COMPLETED 状态机、跳步完成 409 原文、队列 status 页签、按退件单回查）/ 建单守卫四腿（未清点 409、计划 0 件 400、超清点正品数 400、同行未完成重复建单 409，文案逐字）/ 上架挡板（未完成作业挡 process-good 409 原文、完成放行）/ OMS 只读面（本人列表·详情、他人列表不可见 + 详情 404、写方法 405）/ 计费金额腿（隔离仓：处理费 6.0000·量 6、二次换标费 3.0000·量 6、贴换标费 2.0000·量 4、合计 11.0000，同时补 TC-WP07-012 换标金额口径）/ 0 件核销（两换标费行缺席、处理费 3.0000、合计 3.0000、上架不挡）。余额中性化夹具 @r40balance 登记（feature 头） | ✅ 第 40 轮落地（2026-12-10，6 场景）；`./run-all.sh` 从零严格模式全套绿（API 21 例 + Cucumber 295 场景 / 3194 步）；独立 REST 抽核 27 项（含处置读面卷）见 `qa/reports/QA核验报告-第40轮-换标与处置读面转化.md` 与第 40 轮落地注记；**TC-WP07-013 自此全转（有凭证腿销项），WP-07 卷口径更新见 WP-07 行与第 40 轮落地注记** |
| `features/oms-disposition-states.feature` | OMS 处置状态配置只读面自建核验卷（第 37 轮起挂账的接续转化候选，用例库无专属 TC；依据 = backend README §61 + 契约 OMS v1.0.17 + frontend README §37）：同源一致（两端全表代码序一致 + OMS 每行恰六字段 code/name/scope/actionType/enabled/sortOrder 且与 WMS 同 code 行逐项相等）/ 最小披露（运营侧五字段 billingAction/destinationRequired/builtIn/targetPart/tenantId 不出 OMS 面，WMS 对照态 billingAction 非空）/ scope 筛选两端同口径（EXCEPTION_PARCEL / RETURN_LINE）/ 停用态不断链（WMS 停用后 OMS 仍回读 enabled=false 且名称与新建时一致）/ 只读面（集合 POST/PUT/DELETE 405、单条 GET/PUT/DELETE 404 无映射）/ 无令牌 401。断言相对口径（他卷自定义态同租户共存，不钉绝对条数） | ✅ 第 40 轮落地（2026-12-10，3 场景）；`./run-all.sh` 从零严格模式全套绿（API 21 例 + Cucumber 295 场景 / 3194 步）；独立 REST 抽核 27 项（含换标卷）见 `qa/reports/QA核验报告-第40轮-换标与处置读面转化.md` 与第 40 轮落地注记 |
| `features/announcements.feature` | TC-WP01-014 公告腿（P0010 定案并入规格 §10.4 + D0012；依据 = 契约 OMP v1.0.22 / OMS v1.0.22 + backend README §67 + frontend README §45）：状态机全腿（草稿回读字段集/草稿编辑/发布落 publishedAt/已发布编辑 409 原文/重复发布 409/已发布废弃/废弃终态编辑与重复废弃双拦原文/草稿直废/DELETE 集合与单条均 405 无删除面/废弃后 OMP 可回读）/ 发布面校验（名称·正文 BV 中文、SPECIFIC 空集 400、目标客户不存在 404「客户不存在」；附件元数据四拦腿第 55 轮随 D0014 双写退役改写为「保存携带元数据不落附件」腿，文件体腿见 announcement-attachments 卷）/ OMP 列表筛选（状态 + 关键字圈定、创建时间倒序、倒置窗 400 原文）/ 受众定界（ALL 全见、SPECIFIC 目标外不可见、草稿与废弃不可见、子账号同见、OMS 回读恰六展示字段最小披露）/ 弹窗确认（待确认集进出、主/子账号互不代偿、他客户不代偿、幂等 confirmedAt 毫秒级不变、不可见 ack 404「公告不存在」不泄露、不存在 404、account 错配 403、无令牌 401；未知账号 ACCOUNT_NOT_FOUND 严格模式黑盒不可达、由后端单测覆盖，feature 头登记——同第 37 轮先例） | ✅ 第 41 轮落地（2026-12-10，5 场景）；`./run-all.sh` 从零严格模式全套绿（API 21 例 + Cucumber 300 场景 / 3271 步）；菜单三方同步独立复核 + 迁移 18 基线复核见 `qa/reports/QA核验报告-第41轮-公告模块转化.md` 与第 41 轮落地注记；**TC-WP01-014 三腿至此收官（汇率/公告全转、品牌按 D0011 关闭），WP-01 卷口径更新见 WP-01 行与第 41 轮落地注记** |
| `features/announcement-attachments.feature` | 公告附件文件体全链自建核验卷（D0014 本地持久卷首发 + 规格 §10.4 第 7 条；依据 = 契约 OMP/OMS v1.0.26 + backend README §76 + frontend README §60）：全链（草稿上传 READY/NOT_SCANNED 如实/探测类型/实际字节/无 storageKey、草稿 OMS 下载 404、发布后受众内下载逐字节一致 + nosniff/探测 Content-Type/attachment/no-store 安全头、受众外 404、已发布上传 409 原文/移除 409、废弃 OMS 失权 404 + OMP 追溯下载仍可）/ 安全腿（改名伪装/双扩展名/白名单外/空文件/非 OOXML xlsx/加密 zip/实际超 10MB 原文 + 真 xlsx 放行）/ 数量上限 10 原文 + 草稿移除 REMOVED 留痕清单 9 + 腾名额再传 / 存量 LEGACY_UNAVAILABLE 呈现 downloadable=false + 下载 404 + 不阻塞发布（DbTool 夹具直插存量行、After 删除，feature 头登记）/ 权限门（无权限上传 403 FORBIDDEN、编辑 OMP-7.2.3 可上传不可追溯 403、详情 OMP-7.2.1 可下载不可移除 403；上传主体为 REST 建具公告权限员工，qaauto 无 OMP-7） | ✅ 第 55 轮落地（2026-12-13，5 场景）；E2E 页面腿 omp/oms-announcement-attachments 各 1 例；数字与核验见 `qa/reports/QA核验报告-第55轮-公告附件全链核验与转化.md` |
| `features/integration-phase1.feature` | 外部对接一期 ERP 推单通用管道全链自建核验卷（D0015 五项定案 + P0015 + 架构设计 §1.5/§2；依据 = 契约 integration v1.0.0 / OMP v1.0.28 + backend README §78/§79 + frontend README §62/§63）：全链（登记待审核不发凭证/审核开通 secret 仅回执一次列表不回显/签名错 401/推单进池/摄入幂等 DUPLICATE/内容冲突不覆盖/业务身份键跨连接去重/缺身份键结构化拒绝/放行建单双标记/状态回查/库存查询正品口径/已提交取消拒绝/回调替身接单+放行事件签名可验）/ 直通自动放行 + 未知 SKU 建档待审核挂起（异常落点绑责任人/放行 400/审核+新品维护+上架解除/异常出清留痕重复 409）/ 运营拒绝三态（空原因 400/运营拒绝前缀/重复拒绝与拒绝后放行双 409/挂起拒绝异常随单出清/已放行拒绝 409/ORDER_REJECTED 回传含原因）/ 降级死信（无端点 WAITING_ENDPOINT 不伪造/回查拉取可用/对方 400 死信+异常落点/重放送达）/ 凭证生命周期（暂停 403/恢复/轮换旧 secret 401/停用 403 存量可查）/ 配对中心（外部仓码+SKU 配对命中/未配对仓码结构化拒绝）；对接管理主体为 REST 建具 OMP-11.7 权限员工（qaauto 无此节点），回调替身为本机 HTTP 接收器 | ✅ 第 56 轮落地（2026-12-13，6 场景）；E2E 页面腿 omp-integration 2 例（四页签关键路径）；数字与核验见 `qa/reports/QA核验报告-第56轮-外部对接一期全链核验与转化.md` |
| `features/integration-exec.feature` | 外部对接执行层补齐核验卷（盘点 A1/A2/A3；依据 = 契约 integration v1.2.0 / OMP v1.0.32 + backend README §85/§86 + frontend README §67）：A1 限流（默认声明 600/分钟突发打满令牌桶 429 RATE_LIMITED+重试指引/他连接隔离/未鉴权不耗配额）/ A3 费用回传（未计费拉取为空不伪造/出库全链计费后拉取面应收明细行合计=结算额且成本行不对外/FEE_DETAIL_REPORTED 回调签名可验同单/重复 dispatch dedup 不重复入队）/ A2 入库预报全链（进池 FPOOL/重复返回原单/冲突不覆盖/身份键跨连接去重/缺身份键结构化拒绝/未配对仓码进池拦截异常绑预报池落点/OMP 双筛选/放行 IB 至 SUBMITTED/连带取消入库单/重复取消 duplicate/FORECAST 三事件回调）/ A2 退件与挂起拒绝（直通 RI FORECAST 未到仓/已建退件取消明示拒绝/服务商退件结构化拒绝/未知 SKU 挂起异常落点/挂起放行与空原因双 400/运营拒绝异常随单出清/终态 409/池内取消/FORECAST_HELD·REJECTED·CANCELLED 回传/消息双落点分开不混义）；复用第 56 轮连接与回调替身造景 | ✅ 第 60 轮落地（2026-12-14，4 场景）；E2E omp-integration 增预报池页签例（双筛选/详情/放行回填/终态禁用/运营拒绝/异常双落点呈现，36→37 例）；数字与核验见 `qa/reports/QA核验报告-第60轮-对接执行层补齐核验.md` |
| `features/backlog-a7a12.feature` | 盘点 A7/A8 + A11/A12 核验卷（依据 = 盘点 A7/A8/A11/A12 + 契约 OMP v1.0.34 / OMS v1.0.29 + backend README §87/§88 + frontend README §68/§69）：A7 绑定清单分页形状（按员工筛选两页不重不漏/升序/越界空页/未绑定显式 null/默认 page0·size50/非法分页与互斥 400）/ A8 候选全量（DbTool 夹具 205 名全量下发不截断/尾行/id 升序/无 passwordHash/status·keyword 收窄/清理零残留）/ A11·A12 试算五标量判别（freeQty/min/max/全额减免/dimDivisor 6000 vs 缺省）+ 逐箱合格箱（[10,50,80]lb 上限 50 含等于得 4、OMP/OMS 同值、省略空集不出线、负值双端 400）/ 门槛单位判别（29.993kg=66.13lb 落 5 档、操作构成 94.5，运费段 20 为 mock 不冒充真链总计）；页面腿在 qa/e2e omp-trial-box-weights spec | ✅ 第 61 轮落地（2026-12-14，4 场景）；E2E 增试算页逐箱例（默认锚点/合法逐箱/负值拦截，37→38 例）；数字与核验见 `qa/reports/QA核验报告-第61轮-A7A8与A11A12核验.md` |
| `features/backlog-a5a21.feature` | 盘点 A5 + A19/A20/A21 后端读面核验卷（依据 = 盘点 A5/A19/A20/A21 + 契约 OMP v1.0.35 / OMS v1.0.30 + backend README §89/§90 + frontend README §70/§71）：A5 跨仓库位四入口（上架入账/移库目标/按库位盘点/按箱上架跨仓均 400 VALIDATION_FAILED「库位不属于该仓库」、拦截后账本/源行/箱行分毫不动、本仓普通与虚拟落点放行）/ A19 箱·退货读面（退货只回次品行且合计与 defectiveTotal 同源、新产品两读面空集）/ A20 角色候选（只回 id+name、升序）/ A21 OMS 通用费用明细（账号定界、已作废隐藏、未知账号严格令牌 403 先行登记）；页面腿在 qa/e2e omp/oms-backlog-a14a21 spec（A14 确认框 testid/A15 缩短确认/A17 分区行增删/A18 详情异常表/A19 箱退货页/A20 新建当场选/A21 明细页） | ✅ 第 62 轮落地（2026-12-14，2 场景）；E2E 增 omp/oms-backlog-a14a21 6 例（38→44 例）；数字与核验见 `qa/reports/QA核验报告-第62轮-A5与A14至A21核验.md` |
| `features/round63-b1b5.feature` | 第 63 轮 B4 病毒扫描 + B5 看板字段目录核验卷（D0017 B4/B5；依据 = 契约 OMP v1.0.36 / OMS v1.0.31 / WMS v1.0.24 + backend README §91 + frontend README §74 + database/README ClamAV 节）：ClamAV（正常附件 PASSED、EICAR zip QUARANTINED/INFECTED 不可下载且发布复检 400 拦截；停 clamd 上传 fail-closed 拒收不留行、重启恢复 PASSED；两栈后端强制 provider=clamav、旧附件卷 NOT_SCANNED 断言改 PASSED）/ 看板目录三端（OMP 47 字段同源、OMS 无主数据人效、WMS 无在途余额、公式明示、agedDays 参数、人效 NOT_COLLECTED）/ 勾选保存（顺序显隐参数持久、归属隔离、非法重复不适用三路 400、场景末恢复默认）/ 取值（ALL_TENANT/CUSTOMER/WAREHOUSE 范围、周转三公式逐值勾稽、逐币种单列、人效 null）；页面腿在 qa/e2e omp/oms/wms-round63-b1b5 spec（B1 锁藏/B3 单位/B5 勾选/A16 xlsx 两式） | ✅ 第 63 轮落地（2026-12-15，5 场景）；E2E 增三端 round63-b1b5 7 例（44→51 例）；数字与核验见 `qa/reports/QA核验报告-第63轮-B1至B5与A16核验.md` |
| `features/round64-platform.feature` | 第 64 轮平台层骨架核验卷（D0017 B2；依据 = 契约 OMP v1.0.37 / integration v1.3.0 + backend README §92/§93 + frontend README §75）：登记授权状态机（待授权/店铺归一/backing/令牌不回显、重复 409、未实现平台带排期拒绝、无仓范围 400、未配置凭证 400 PLATFORM_NOT_CONFIGURED 不残留 AUTHORIZING、回调坏 state 401、解绑后不可再授权 409）/ webhook 验签进池（坏签名 401、好签名 CHANNEL_STORE 进池+业务身份键、重复事件 DUPLICATE、已履约 EXCLUDED、未知主题 IGNORED_TOPIC、卸载 DEAUTHORIZED、webhook 运行计数）/ 映射与同步设置（SKU 待审核→同键激活、位置映射、比例越界双路 400 不落值、合法设置回读）/ 手动三触发（未授权拉单/发货确认 FAILED、库存未启用 SKIPPED 启用后 FAILED、同步记录六计数、解绑清令牌）；QA 两栈只注入测试用 webhook secret、应用凭证未配置口径；页面腿在 qa/e2e omp-platform spec（七平台选项/未配置明示/设置钳制/映射/记录/解绑） | ✅ 第 64 轮落地（2026-12-15，4 场景 + D-64-01 缺陷隔离腿 1）；E2E 增 omp-platform 2 例（51→53 例）；缺陷 D-64-01（坏签名异常登记被事务回滚）隔离待 Backend 修复；数字与核验见 `qa/reports/QA核验报告-第64轮-平台层骨架核验.md` |
| `features/wp10-round65-residual.feature` | 第 65 轮残腿转化卷（盘点 A24/A27/A28 数据面；依据 = backend README §94 + 盘点 A24–A30）：A24 费用单号连续性（wp09 隔离链两出库费用单 TR 流水恰相邻、全表单号唯一、审计日志面可查）/ A27 通用费用核销全链（隔离客户出账→审核前 OMS 不可见→审核 RECONCILING→OMS 确认 RECONCILED→部分核销双端一致→超额 400→全额 WRITTEN_OFF、关联他人单据 404）/ A28 公告附件白名单九类（zip/rar/xlsx/docx/pdf/png/jpeg/jpg/mp4 真文件头逐个 READY+PASSED+探测类型、mp4/rar 伪装 400）；文件名 wp10- 前缀排 wp09 后避演示余额级联；页面腿在 qa/e2e wms-round65-residual spec（A26 停用库位排除/A29 首页错误区与切仓重拉） | ✅ 第 65 轮落地（2026-12-15，3 场景 + R64-05 去隔离转绿）；E2E 增 wms-round65-residual 2 例（53→55 例）；A25/A27 租户隔离/A28 中间态/A30 残余黑盒不可达登记；数字与核验见 `qa/reports/QA核验报告-第65轮-D64-01转绿与A24至A30残腿转化.md` |
| `features/wp10-round66-routing-token.feature` | 第 66 轮 Shopify custom token + 多仓选仓核验卷（依据 = backend README §96/§97 + frontend README §77 + 契约 OMP v1.0.39/v1.0.40）：custom token 拒绝两态（空 token 400、坏 token 401 校验失败不回显/状态不动/异常落点、解绑后 409；成功路需真实客户 token 黑盒不可达登记）/ 选仓配置与 zone 守卫（未配置 404、优先级重复与不存在仓拒绝、zone 校验不落值、整表导入原子替换）/ 选仓成功（隔离客户双仓：zone 更小胜优先级、同 zone 优先级定序、留痕落单、锁定在选中仓）/ 异常落点与非美国跳过（无有货仓与无 zone 落 ROUTING_FAILED、DE 单维持指定仓无留痕）；页面腿在 qa/e2e omp-round66-routing-token spec（物流优选配置回读+zone 落表、token 弹窗坏录明示） | ✅ 第 66 轮落地（2026-12-15，4 场景）；E2E 增 omp-round66-routing-token 2 例（55→57 例）；数字与核验见 `qa/reports/QA核验报告-第66轮-Shopify-custom-token与多仓选仓核验.md` |
| `features/wp10-round67-platform-adapters.feature` | 第 67 轮六平台适配器核验卷（依据 = backend README §98–§103 + 契约 integration v1.3.2–v1.3.7；Shopify 已于第 64/66 轮核验，七平台全覆盖）：登记口径与未配置明示拒绝（六平台 shopCode 口径归一小写/待授权/密文不回显、发起授权 400 PLATFORM_NOT_CONFIGURED 逐平台文案、Walmart OAuth 未启动指引卖家凭证、坏 state 回调 401、未知平台未实现拒绝）/ custom token 支持矩阵（TikTok/eBay/Amazon 不支持明示、Walmart 凭证格式、Temu 未配置探活、Shopline 回读失败，三支持平台异常落点）/ 信封 webhook 坏签名（六平台信封形态逐个 401 fail-closed、异常队列逐平台登记平台/主题、未知店铺 404）/ 未授权手动触发（拉单 FAILED、库存 SKIPPED、六计数、解绑清令牌）；R64-01 未实现腿改取 unknown_platform（套件口径，断言强度不变）；真实联通成功路待凭证交付登记 | ✅ 第 67 轮落地（2026-12-15，4 场景）；数字与核验见 `qa/reports/QA核验报告-第67轮-七平台适配器核验.md` |
| `features/wp10-round68-autoconfirm.feature` | 第 68 轮自动发货确认 + A27/A30 核验卷（依据 = backend README §105/§104）：平台单 webhook 进池→放行→出库完成自动确认触发/失败重试队列/异常落点/不阻断/不重复 ORDER_SHIPPED 与防重复 dedup 两场景（D-68-01 第 69 轮去隔离转绿）+ R69-01 到期重试腿（D-69-01 第 70 轮去隔离转绿）/ ERP 单不走平台确认 ORDER_SHIPPED 照发 / A27 通用费用租户隔离黑盒（伪造租户头被忽略以令牌租户为准、他客户建单 404/列表空）；A30 三页页面联合以 E2E 真栈既有覆盖映射销项 | ✅ 第 68 轮落地、第 69/70 轮转绿（5 场景，零隔离）；见第 68/69/70 轮报告 |
| `features/wp10-round71-forecast-fee.feature` | 第 71 轮预报费用回调 + 库存自动回写核验卷（依据 = backend README §108 + 契约 integration v1.3.8 / OMP v1.0.42）：入库预报费用（计费前拉取空、放行收货上架计费后 dispatch 回传落点绑预报池、拉取应收明细成本不对外、dedup 不重复——缺陷 D-71-01 无应收行费用单对外空明细隔离）/ 退件预报费用拉取面（未计费空、未知 404）/ 库存同步未启用不入队 / 库存自动回写防抖合并与失败重试（授权 DbTool 夹具登记、窗口合并一条、到期失败停队列异常落点；成功回写待真实 token 登记） | ✅ 第 71 轮落地（4 场景），D-71-01 第 72 轮去隔离转绿（401 全绿零隔离，造景补应收）；数字见 `qa/reports/QA核验报告-第72轮-D71-01去隔离转绿.md` |
| `features/wp10-round76-platform-health.feature` | 第 76 轮平台连接健康巡检核验卷（依据 = backend README §110 + frontend README §82 + 契约 OMP v1.0.43）：健康派生四态（健康/refresh 临期/custom 无到期/待授权，剩余秒数与处置指引、令牌不回显）/ 手动巡检落点去重（临期与过期各落一条绑责任人带出清、过期置 AUTH_EXPIRED、二次巡检不刷屏）/ custom 不误报（到期事实亦恒无到期）与 access 过期无 refresh 置授权过期 / 待授权巡检不误报；授权与到期事实 DbTool 夹具登记（无真实 token），页面腿在 qa/e2e omp-round76 spec（健康三列+手动巡检摘要） | ✅ 第 76 轮落地（2026-12-16，4 场景，零缺陷零隔离）；E2E 增 omp-round76 1 例（59→60）；数字见 `qa/reports/QA核验报告-第76轮-平台连接健康巡检核验.md` |
| `features/wp10-round77-batch-ops.feature` | 第 77 轮批量操作核验卷（依据 = backend README §111 + frontend README §83 + 契约 OMP v1.0.44）：批量放行部分失败（未知 SKU 挂起与不存在逐条明示、成功不回滚、重复 id 去重保序）/ 批量出清与重放部分失败（已出清 ILLEGAL_STATE_TRANSITION、已发送逐条错误码、成功落定）/ 整批校验（空/超 200/非正数/说明超 512 整批 400、上限内逐条 NOT_FOUND）；异常/消息行 DbTool 夹具登记，页面腿在 qa/e2e omp-round77 spec（勾选计数+逐单结果弹窗）；批量拒绝待 B12 登记 | ✅ 第 77 轮落地（2026-12-17，3 场景，零缺陷零隔离）；E2E 增 omp-round77 1 例（60→61）；数字见 `qa/reports/QA核验报告-第77轮-批量操作核验.md` |
| `features/wp10-round78-audit-log.feature` | 第 78 轮审计日志核验卷（依据 = backend README §112 + frontend README §84 + 契约 OMP v1.0.45）：三类覆盖分类筛选（批量汇总不记 resolution/选仓配置/连接创建与设置回调只记是否配置）/ 存量敏感 detail 回读脱敏（token/password/apiKey/Bearer 原文不回显，DbTool 夹具登记）/ 筛选组合校验（category 小写归一、keyword 不分大小写、actorType 收窄、非法分类/分页/时间窗 400）/ OPERATION 分类与 id 降序分页；页面腿在 qa/e2e omp-round78 spec（三筛选+分类呈现+重置） | ✅ 第 78 轮落地（2026-12-17，4 场景，零缺陷零隔离）；E2E 增 omp-round78 1 例（61→62）；数字见 `qa/reports/QA核验报告-第78轮-审计日志核验.md` |
| `features/wp10-round79-b13-b17.feature` | 第 79 轮 B13–B17 核验卷（依据 = D0019/P0019 + frontend README §85 + backend README §113 + 契约 OMP v1.0.46/OMS v1.0.33/WMS v1.0.26）：/me 币种三端同源（隔离 EUR 仓逐仓对位不串仓、OMS 每仓币种非空）/ 首页权限门（无节点三面 403、单端授权不串端）/ OMS 整页门装配与转运建单接口拦截（设备信任 DbTool 夹具登记）/ B17 Jenkins 夜间配置面（cron/WITH_E2E/clamd 预检/归档，白天默认关不变）；页面腿在 qa/e2e omp/oms-round79 两 spec（B13 消毒渲染注入不执行三处、B14 仓租费锁藏、B16③ 三页整页门）；B15 不做与 Jenkins 实跑登记见报告 §3 | ✅ 第 79 轮落地（2026-12-17，4 场景，零缺陷零隔离）；E2E 增 round79 4 例（62→66）；数字见 `qa/reports/QA核验报告-第79轮-B13至B17核验.md` |
| `features/wp10-round80-attachment-capacity.feature` | 第 80 轮附件容量核验卷（backend §114 + frontend §86 + 契约 OMP v1.0.47）：水位 WARN/巡检 24h 去重/超限 400 拒收已用不变/水位面形状（QA 栈阈值注入 4MiB）；页面腿在 qa/e2e omp-round80（水位面板+手动巡检摘要） | ✅ 第 80 轮落地（2026-12-18，3 场景，零缺陷零隔离）；E2E 增 round80 1 例（66→67）；数字见 `qa/reports/QA核验报告-第80轮-附件容量核验.md` |
| `features/wp10-round81-sweep.feature` | 第 81 轮清扫腿核验卷（backend §115 + frontend §87/§88 + 契约 OMP v1.0.48）：入库试算只计入库费运费恒零/池单履约引用呈现（ERP null、夹具置值原样）/存量能力声明刷新；页面腿在 qa/e2e omp/wms-round81（入库试算面、首页无权限呈现、按钮门） | ✅ 第 81 轮落地（2026-12-18，3 场景，零缺陷零隔离）；E2E 增 round81 5 例（67→72）；数字见 `qa/reports/QA核验报告-第81轮-清扫腿核验.md` |
| `features/wp10-round82-deep-conversion.feature` | 第 82 轮 WP10 深转化卷（182 条 ID 提及差集最后 5 条逐条核可达面；规格 §11.1.3/§11.1.4.1/§11.1.6.1 + D0017 B1）：TC-WP10-011 七平台登记默认口径（待授权/同步默认关/比例 100）与平台特有字段 ext_attrs 承载往返+新增键可扩展 / TC-WP10-013 库存同步未启用 SKIPPED 与比例向下取整·临界三选·固定值公式边界判别（授权 DbTool 夹具登记） / TC-WP10-014 首次水位授权−5 天呈现与拉单失败不推进·状态映射呈现 / TC-WP10-016 打印模板权限节点 OMP-7.9 保留可授予·菜单目录节点在册；页面腿在 qa/e2e omp-round82（016 锁藏不展示/直达明示、013/014 行状态水位与同步设置字段面）；**TC-WP10-012 订单规则引擎无实现面（后端无实体/端点、OMS 两节点占位页）登记未实现缺口不冒充转化** | ✅ 第 82 轮落地（2026-12-19，4 场景，零缺陷零隔离）；E2E 增 round82 2 例（72→74）；182 条提及 182/182、012 唯一未转化登记；数字见 `qa/reports/QA核验报告-第82轮-WP10深转化.md` |
| `features/wp10-round83-rules.feature` | 第 83 轮 TC-WP10-012 规则引擎转化卷（规格 §11.1.5 + backend §116 + frontend §90 + 契约 OMS v1.0.34/OMP v1.0.49）：规则 CRUD/跨客户 404/延时与邮编行数校验/重排/批量启停删除、首命中分仓分物流+兜底+池单留痕、延时未到不运行→到期 apply-due 应用（到期时刻 DbTool 夹具拨至过去登记）、无规则无仓 REJECTED 明示；页面腿在 qa/e2e oms-round83（新建落表/上移重排/批量禁用删除/到期应用入口） | ✅ 第 83 轮落地（2026-12-19，4 场景，零缺陷零隔离）；E2E 增 oms-round83 1 例（74→75）；TC-WP10-012 转化收官，182 条全部转化；数字见 `qa/reports/QA核验报告-第83轮-规则引擎转化.md` |
| `features/wp10-round84-deep.feature` | 第 84 轮深挖腿核验卷（backend §117 模拟节/§118 深挖节）：R84-01 二十笔充值并发审核入账余额增量与流水 balanceAfter 链完整；R84-02/03 keyword %/_ 四查询面字面匹配（入库/认领/退件/员工，含通配符夹具+同位对照件）；模拟器全链为后端单测资产 REST 不可达，独立复跑 PlatformSimulationTest 8 例核验登记 | ✅ 第 84 轮落地、第 85 轮去隔离转绿（2026-12-19，3 场景，Cucumber 433 全绿零隔离）：D-84-01（入库/认领/退件三面 keyword 含 %/_ 字面搜索返回空，JPQL LIKE 无 ESCAPE）经 backend §119 修复后 R84-02/03 转绿、断言未放宽；E2E 75 不变；数字见 `qa/reports/QA核验报告-第85轮-D84-01去隔离.md` |
| `features/wp10-round86-fund-pagination.feature` | 第 86 轮流水分页卷（backend §120 + frontend §91 + 契约 OMP v1.0.50/OMS v1.0.35）：R86-01 默认 page=0/size=50 与钳制（size 999→200、0/负数→1、page 负数→0，OMS 面同钳制）；R86-02 size=2 切片拼接等于全量（id 升序/无重复/total 恒定/末页余数/越界页空）+ USD 币种筛选；R86-03 OMS/OMP 逐页逐项一致（TC-WP09-013）；既有卷全量流水读法由 api-client 逐页拉齐拼接适配；页面腿在 qa/e2e oms-round86（分页控件/total/真实夹具流水回显，冒烟资产页锚同步改真实流水） | ✅ 第 86 轮落地（2026-12-19，3 场景，Cucumber 436 全绿零缺陷零隔离）；E2E 增 oms-round86 1 例（75→76）；数字见 `qa/reports/QA核验报告-第86轮-流水分页.md` |
| `features/wp10-round87-scope.feature` | 第 87 轮 OMS 跨客户 customerId 守卫卷（backend §121）：R87-01 query 双向他客户读流水 403 FORBIDDEN、本客户 200；R87-02 body 数值型他客户建入库单 403 不落单、本客户建单 200 后取消清理；R87-03 body 数字串他客户 403、浮点 `<id>.0` 变形被拒不落单不得绕过；既有 oms-inbound-real 自报口径与 round83 跨客户读规则同步改守卫先行 403（更早拦截未放宽） | ✅ 第 87 轮落地（2026-12-19，3 场景，Cucumber 439 全绿零缺陷零隔离）；E2E 76 不变；数字见 `qa/reports/QA核验报告-第87轮-跨客户守卫.md` |
| `features/wp10-round89-deep3.feature` | 第 89 轮跨客户 id 与幂等卷（backend §122）：R89-01 他客户 id 操作入库状态/提交/取消、出库提交/取消/改邮编六面 404 单据不变；R89-02 充值同键重试回原单/异载荷 409/未带键各落一单；R89-03 并发同键五路只落一单；api-client 状态面补 account 新契约 | ⚠️ 第 89 轮落地（2026-12-20，3 场景，Cucumber 442 全绿）；E2E oms-round89 充值双击 1 例绿、omp-round89 上传去重 D-89-01 第 90 轮去 fixme 原断言复跑绿销项（frontend §94 按 id 去重）；数字见 `qa/reports/QA核验报告-第89轮-跨客户id与幂等.md` 与第 90 轮报告 |
| `features/wp10-round91-deep4.feature` | 第 91 轮深挖四轮卷（backend §123 + frontend §95）：R91-01 账单审核/确认/核销/废弃四动作审计留痕（actorType/detail）+ 他客户确认 404 状态不变无留痕、本客户确认正常；R91-02 充值凭证引用落单回读、同键同凭证回原单/异凭证 409；页面腿在 qa/e2e omp/oms-round91（OMP 流水页入口/种子客户流水分页、凭证 trim 回显、脏离开取消留页/提交后不提示） | ✅ 第 91 轮落地（2026-12-20，2 场景，Cucumber 444 全绿零缺陷零隔离）；E2E 增 round91 2 例（80→82）；数字见 `qa/reports/QA核验报告-第91轮-深挖四轮腿.md` |
| `features/wp10-round92-voucher.feature` | 第 92 轮凭证文件体卷（backend §125 + frontend §96/§97）：R92-01 OMS 待审单上传 PDF READY/PASSED、OMS/OMP 清单一致、双面下载字节逐字一致+nosniff/no-store、storage_key 不回前端；R92-02 他客户上传/清单/下载 404、传满 5 份第 6 份拒收、审核通过后上传 409；R92-03 EICAR 落 QUARANTINED 清单明示、双面下载 404；页面腿在 qa/e2e oms-round92（弹窗上传回显可下载） | ✅ 第 92 轮落地（2026-12-21，3 场景，Cucumber 447 全绿零缺陷零隔离）；E2E 增 oms-round92 1 例（82→83）；数字见 `qa/reports/QA核验报告-第92轮-凭证黑盒.md` |
| `features/wp10-round93-pda.feature` | 第 93 轮 PDA 设备与扫码面卷（backend §127/§128 + frontend 设备管理页）：R93-01 未知仓签发 404、签发→注册→心跳、令牌复用 400、列表不回凭证哈希/明文；R93-02 无/错凭证与绑仓不一致 403、未知码 UNKNOWN、到仓 NEEDS_CONFIRM 幂等 duplicate、离线补传同序、任务队列；R93-03 停用后心跳/解析 403、启用恢复、不存在设备启停 404；页面腿在 qa/e2e omp-round93（签发弹窗二维码+明文+过期明示） | ✅ 第 93 轮落地（2026-12-21，3 场景，Cucumber 450 全绿零缺陷零隔离）；E2E 增 omp-round93 1 例（83→84）；数字见 `qa/reports/QA核验报告-第93轮-PDA黑盒.md` |
| `features/wp10-round94-deep6.feature` | 第 94 轮 深挖六轮卷（backend §129）：R94-01 并发双审核充值恰一成功、余额恰入账一次、流水恰一条；R94-02 并发双废弃账单恰一成功、冲回恰一次余额归基线、终态 DISCARDED；R94-03 结构校验失败推单同因重复 OPEN 恰一行、异因独立落行、出清后同因再落新行 | ✅ 第 94 轮落地（2026-12-21，3 场景，Cucumber 453 全绿零缺陷零隔离）；E2E 维持 84（无页面面）；数字见 `qa/reports/QA核验报告-第94轮-深挖六轮黑盒.md` |
| `features/wp10-round96-deep8.feature` | 第 96 轮 深挖八轮卷（backend §130）：R96-01 充值审核 RECHARGE_APPROVED 审计恰一条归 OPERATION、detail 含单号金额币种客户、不落银行流水号；R96-02 方案 PRICING_PLAN_CREATED/DISCARDED 各恰一条、废弃 detail 含编码与终态；R96-03 预警 WARNING_RULE_CREATED/DELETED 归 CONFIGURATION、detail 只记 remindTargetPresent、不落 webhook 原文；R96-04 未知路径 404 NOT_FOUND/方法不支持 405/媒体类型不支持 415 统一信封无 Spring 默认错误体 | ✅ 第 96 轮落地（2026-12-21，4 场景，Cucumber 457 全绿零缺陷零隔离）；E2E 维持 87（无页面面）；数字见 `qa/reports/QA核验报告-第96轮-深挖八轮黑盒.md` |
| `features/wp10-round99-deep10.feature` | 第 99 轮 深挖十轮卷（backend §131）：R99-01 并发双提交出库恰一 SUBMITTED/另一 4xx/锁定恰一次（D-99-01 第 99 轮隔离、Backend §132 修复后第 100 轮去隔离转绿）；R99-02 并发双上架完成 doneQty/库存恰入账一次（后到幂等 200 或 4xx）；R99-03 已发货单 BALANCE_NEGATIVE 异常处置只关异常不复活单据；R99-04 异常重复确认 4xx 拒绝、removeAbnormal 不绕过、处置出清回 PENDING | ✅ 第 99 轮落地（2026-12-21，4 场景）+ 第 100 轮 D-99-01 去隔离，Cucumber 461 全绿零缺陷零隔离；E2E 维持 92（无页面面）；数字见 `qa/reports/QA核验报告-第100轮-D-99-01去隔离.md` |
| `features/wp10-round101-pooltx.feature` | 第 101 轮 池放行并发卷（backend §133）：R101-01 订单池并发双放行双回同一出库单/锁定恰一次；R101-02/03 预报池入库/退件并发双放行双回同一核心单；R101-04/05 两池放行 vs 拒绝并发恰一方推进/另一 4xx/终态与胜方一致 | ✅ 第 101 轮落地（2026-12-22，5 场景），Cucumber 466 全绿零缺陷零隔离；E2E 维持 92（无页面面）；数字见 `qa/reports/QA核验报告-第101轮-池放行并发黑盒.md` |
| `features/wp10-round105-gaps.feature` | 第 105 轮 契约缺口卷（backend §135）：R105-01 角色详情回读级联/改权全量替换/null 维不改/重名 409/空名 400/不存在 404/审计不落原文；R105-02 分区方案/模板/燃油三列表含新建行 id 升序字段对位；R105-03 逐产品行 total 恒等/预报审核在途 +7/仓收窄与不存在仓回空 | ✅ 第 105 轮落地（2026-12-22，3 场景），Cucumber 469 全绿零缺陷零隔离；E2E omp/oms-round105 2 例 100 passed；数字见 `qa/reports/QA核验报告-第105轮-契约缺口黑盒.md` |
| `features/wp10-round106-gaps2.feature` | 第 106 轮 剩余契约面卷（backend §136）：R106-01 模板段表空聚合/乱序导入后分区键与区内 endWeight 升序/价格归属对位/不存在 id 400；R106-02 燃油段空列表/乱序追加后 periodFrom 升序/费率对位/不存在表 400；R106-03 附加费按 id 回读与列表一致/原地编辑同 id 子行全量替换/freightId 迁移拒/calcFuel 拒（TC-WP08-025）子行不清空/不存在 id 双 400 | ✅ 第 106 轮落地（2026-12-22，3 场景），Cucumber 472 全绿零缺陷零隔离；E2E omp-round106 1 例 101 passed；数字见 `qa/reports/QA核验报告-第106轮-剩余契约面黑盒.md` |
| `features/wp10-round107-deep12.feature` | 第 107 轮 深挖十二轮卷（backend §137）：R107-01 三表同配正品/整箱/次品各 10 件日结恰 3 单各 0.0100 只收自身；R107-02 两批次各 0.01 CBM 最小体积 0.1 当日合计抬升收 0.1000；R107-03 仓租表六类+费用项六类非法保存期 400 且回读不落库；R107-04 未授权拉单 FAILED 绑异常队列 OPEN 恰一条 CALLBACK_FAILED、同因重复去重 | ✅ 第 107 轮落地（2026-12-22，4 场景），Cucumber 476 全绿零缺陷零隔离；E2E 维持 101（无页面面）；数字见 `qa/reports/QA核验报告-第107轮-深挖十二轮黑盒.md` |
| `features/wp10-round109-wms.feature` | 第 109 轮 WMS 工作站页接线卷（backend §139/frontend §109）：R109-01 波次真列表 OPEN orderCount=1、摘空消散空波次仍可见 orderCount=0、他仓不入列；R109-02 认领双仓本仓定界/关键字大小写不敏感/EXPIRED 筛选回 0；R109-03 按仓上架全数入列行回填 inboundDocNo/customerId、他仓不入列；R109-04 目录尺寸重量逐值回读、无尺寸建产品 400 拦截不落目录（null 行 backend 单测已钉） | ✅ 第 109 轮落地（2026-12-22，4 场景），Cucumber 480 全绿零缺陷零隔离；E2E wms-round109 3 例 + round108 旧腿接线口径适配 107 passed；数字见 `qa/reports/QA核验报告-第109轮-WMS工作站页接线黑盒.md` |
| `features/wp10-round110-deep14.feature` | 第 110 轮深挖十四轮卷（backend §140/frontend §110）：R110-01 浮点 customerId 他客户精确 403 不落单/本客户放行/query 前导零不误拦非法 403；R110-02 互斥组同组异模式 400 不落库/同模式与异组放行；R110-03 认领隔离仓 12 单分页 10+2 total=12 无重叠、size=5 第三页 2 条 | ✅ 第 110 轮落地（2026-12-23，3 场景），Cucumber 483 全绿零缺陷零隔离；E2E wms/omp-round110 2 例 109 passed；数字见 `qa/reports/QA核验报告-第110轮-深挖十四轮黑盒.md` |
| `features/wp10-round111-deep15.feature` | 第 111 轮深挖十五轮卷（backend §141）：R111-01 收货重复行累计超收 400 不落账/空收货 400 不推进；R111-02 散件 5+分箱 5 混收上架计划恰 10；R111-03 待审批销毁次品处置 409 互斥/审批后净额 0；R111-04 截断确认后可用 15→5 重提再确认/再确认成单 5；R111-05 OMS 库存/库龄分析子账号仅仓 A 合计 7/指定仓 B 空集；R111-06 看板无币种未计费不崩/OMS 未审核账单不入未核销、OMP 增额恰账单总额 | ✅ 第 111 轮落地（2026-12-23，6 场景），Cucumber 489 全绿零缺陷零隔离；E2E 无新增 109 passed；数字见 `qa/reports/QA核验报告-第111轮-深挖十五轮黑盒.md` |
| `features/wp10-round112-deep16.feature` | 第 112 轮深挖十六轮卷（backend §142）：R112-01 补收先于主单上架费用单恰 2 张合计 2.5 不双收；R112-02 箱唛同参重发同箱行实收恒 10/异参 400；R112-03 认领失效窗校验/同仓同跟踪号查重/已过失效不可认领；R112-04 换标累计超清点正品 400；R112-05 截单收口（异常 OPEN 拦截 confirm/RELEASE_AND_CANCEL 关截单申请）；R112-06 移库列表本仓定界/状态过滤；R112-07 盘点 PRODUCT/LOCATION 范围冻结挡新行上架；R112-08 币种归一合并单行/看板参数校验/已结算含手工调整增额恰 15 | ✅ 第 112 轮落地（2026-12-23，8 场景），Cucumber 496 passed + 1 隔离（D-112-01）；**第 113 轮去隔离销项**（Infra 第四十支迁移放宽截单状态 check 约束，R112-05 原断言复跑绿），Cucumber **497 passed 零隔离** / E2E 109 passed；数字见 `qa/reports/QA核验报告-第113轮-D-112-01去隔离.md` |
| `features/wp10-round116-deep18.feature` | 第 116 轮深挖十八轮卷（backend §144）：R116-01 账单重复 id 400 不双过账+BILL_GENERATED 审计；R116-02 核销微额拒绝/舍入全额/零额账单确认关闭；R116-03 webhook 非授权忽略+异常落点解绑放行；R116-04 RECHARGE_SUBMITTED 审计不落流水号；套件适配第 64/68 轮授权夹具、仓租回拨/改日 | ✅ 第 116 轮落地（2026-12-24，4 场景，零缺陷零隔离）；Cucumber **504 passed** / E2E **112 passed**；数字见 `qa/reports/QA核验报告-第116轮-深挖十八轮黑盒.md` |
| `features/wp10-round117-deep19-20.feature` | 第 117 轮深挖十九/二十轮卷（frontend §114/§115、backend §145）：R117-01 客户编辑语义+审计只落字段名；R117-02 OMS 截单重复 409/他客户 404；R117-03 keyword detail 子串零命中；R117-04 PDA 注册审计不落凭证；套件适配第 78/96 轮 keyword 查询、第 89 轮充值清表单；E2E omp/oms/wms-round117 3 例 | ✅ 第 117 轮落地（2026-12-24，4 场景+3 E2E，零缺陷零隔离）；Cucumber **508 passed** / E2E **115 passed**；数字见 `qa/reports/QA核验报告-第117轮-深挖十九二十轮黑盒.md` |
| `features/wp10-round118-deep21.feature` | 第 118 轮深挖二十一轮卷（backend §146）：R118-01 方案并发重叠恰一成败者 PLAN_OVERLAP+幽灵客户 404+有效期倒置 400；R118-02 仓租毒丸户隔离正常户照常出单 0.01+RENT_DAILY_FAILED 预警恰一条重跑去重；R118-03 凭证存量 4 份双并发恰一成封顶 5；R118-04 orders/cancelled 取消传播池单 CANCELLED+无存量 EXCLUDED；R118-05 位置未配对 REJECTED 补配对重推同 docNo 原地重评+运营拒绝终态不复活 | ✅ 第 118 轮落地（2026-12-24，5 场景，零缺陷零隔离）；Cucumber **513 passed** / E2E **115 passed**；数字见 `qa/reports/QA核验报告-第118轮-深挖二十一轮黑盒.md` |
| `features/wp10-round120-deep23-24.feature` | 第 120 轮深挖二十三/二十四轮卷（backend §147、frontend §117）：R120-01 公告附件双并发封顶 10+发布后追加/移除拒绝；R120-02 计费校验矩阵保存拦截+合法 0 放行；R120-03 保险基数启用拒停用放行+燃油/方案负值；R120-04 建角色/员工审计 actor=创建者；TC-WP08-040 保险基数停用保存适配；E2E omp/oms/wms-round120 4 例（脏弹窗关闭路/仓租归属/转运切仓/盘点切单） | ✅ 第 120 轮落地（2026-12-25，4 场景+4 E2E，零缺陷零隔离）；Cucumber **517 passed** / E2E **126 passed**；数字见 `qa/reports/QA核验报告-第120轮-深挖二十三二十四轮黑盒.md` |
| `features/wp10-round121-deep25-26.feature` | 第 121 轮深挖二十五/二十六轮卷（backend §148、frontend §118）：R121-01 operator 带令牌落痕 qaauto（汇率审计/公告 createdBy，旧两处 omp-operator 断言同步）；R121-02 容量共池凭证计入水位+公告超限拒收中性文案；R121-03 并发 dispatch 自动确认恰尝试一次（DbTool 到期消息夹具）；E2E omp/oms-round121 3 例（汇率脏弹窗关闭路/容量共池呈现/凭证拒收提示）+ 第 102/66 轮旧腿 §118 脏关闭适配 | ✅ 第 121 轮落地（2026-12-25，3 场景+3 E2E，零缺陷零隔离）；Cucumber **520 passed** / E2E **129 passed**；数字见 `qa/reports/QA核验报告-第121轮-深挖二十五二十六轮黑盒.md` |
| `features/wp10-round122-deep27.feature` | 第 122 轮深挖二十七轮卷（backend §149）：R122-01 shop 全局唯一跨客户登记 409 防串店+软删客户登录 ACCOUNT_DISABLED/旧令牌失效；R122-02 claim 同仓同跟踪号五路并发恰一活跃单；R122-03 zip 1030 条目附件拒收+FUEL/TAX+ADDRESS_TYPE 死配置/段表空导入幽灵 owner/费用项三类坏条件保存拒绝；R122-04 pool 运营拒绝后外部 cancel CANCEL_REJECTED 终态恒 REJECTED 无 ORDER_CANCELLED+同身份键重推 ORDER_REJECTED 去重不刷屏；R122-05 100 字符费用项名入库上架费用行截断 64/calcTrace 2048 落单不报错 | ✅ 第 122 轮落地（2026-12-25，5 场景，零缺陷零隔离）；Cucumber **525 passed** / E2E **129 passed**；数字见 `qa/reports/QA核验报告-第122轮-深挖二十七轮黑盒.md` |
| `features/wp10-round124-deep30-31.feature` | 第 124 轮深挖三十/三十一轮卷（frontend §121、backend §151、迁移 43/44）：R124-01 outbox/库存四路并发 dispatch 认领恰一次（attempts 恰 +1、WAITING_ENDPOINT 复活不伪造）；R124-02 订单/预报双通道并发 DUPLICATE 非 500 池单恰一+内容冲突 DUPLICATE_CONFLICT 落点；R124-03 规则条件漂移到期跳过清痕+OPEN 落点、对照单照常应用；R124-04 跨客户同店 409 DUPLICATE_CODE+并发抢登恰一成；E2E omp/oms-round124 4 例（定价锁藏/停用预览脏关闭/切客户不出错账/凭证不串单） | ✅ 第 124 轮复跑收官（2026-12-25/26，D-124-01 已修合入，整轮单跑 EXIT=0：API 21 / Cucumber 534/534 / E2E 136/136，webhook 两场景绿，基线确认 534/136）；数字见 `qa/reports/QA核验报告-第124轮-深挖三十三十一轮黑盒.md` |
| `features/wp10-round125-deep32-33.feature` | 第 125 轮深挖三十二/三十三轮卷（backend §152/§153、迁移 45/46/47、契约 OMP v1.0.58、frontend §124/§125）：R125-01 四路并发同推入队幂等（池单/入池放行消息各恰一、并发放行同出库单）；R125-02 规则动作漂移按摄入快照（改渠道/面单/自动审核到期仍按快照）；R125-03 SENDING 认领三字段下发+租约过期接管恰一次+未过期不接管；R125-04 凭证保留期手动清理 dry-run 默认/非法 400/真清 REMOVED/他租户与待审不连坐；E2E omp-round125 3 例（认领列真呈现/清理面门控/费用单 real 四面） | ✅ 第 125 轮整轮单跑 EXIT=0（2026-12-26，API 21 / Cucumber 538/538 / E2E 139/139，基线更新 538/139；首跑并行 Jenkins 重置共享 dev 库致 364 红+运行时重启，复跑销项）；数字见 `qa/reports/QA核验报告-第125轮-深挖三十二三十三轮黑盒.md` |
| `features/wp10-round126-deep34.feature` | 第 126 轮深挖三十四轮卷（backend §154、迁移 48、契约 OMP v1.0.59/OMS v1.0.41/WMS v1.0.31、frontend §126）：R126-01 物流商/渠道建改启停绑仓三校验+OMS 目录收回+clearFreight；R126-02 方案挂载差量/更新 clearFuelPct/审核保持/废弃拒绝；R126-03 管线更新阈值 clearThresholds/模板变更 OUT_OF_SYNC 一键同步；R126-04 分区保存替换行集/段表导入负价拒绝/燃油追加重叠拒绝；R126-05 OMS 改渠道他客户 404/本客户回读；R126-06 WMS 退件登记清点上架 COUNTED 回读；E2E omp/oms/wms-round126 4 例+三处旧锁藏腿适配 §126 接通口径 | ✅ 第 126 轮整轮单跑 EXIT=0（2026-12-26，API 21 / Cucumber 544/544 / E2E 143/143，基线更新 544/143；过程含 QA 卷三修+webhook 聚合 flake 一次+运行时重启两次，复跑销项）；数字见 `qa/reports/QA核验报告-第126轮-深挖三十四轮黑盒.md` |
| `features/wp10-round127-deep35-36.feature` | 第 127 轮深挖三十五/三十六轮卷（backend §155/§156、迁移 49、frontend §127/§128）：R127-01 全局订单四类筛选详情跨租户；R127-02 工单筛选与全局工单页签；R127-03 工单三端归属状态机回复流转；R127-04 工单取消终态与重开；R127-05/06 退件正/次品候选与批量原子；夜间 #18 三例归因修复（RENT-002 日期依赖回拨、WP04 文案过期、R125-03 竞态）；E2E omp/oms/wms-round127 6 例含 UI 换肤冒烟，D-127-01 隔离 1 | ✅ 第 127 轮（2026-12-27，API 21 / Cucumber 550/550 零隔离 / E2E 148 passed + 1 skipped D-127-01，基线更新 550/148+1隔离）；数字见 `qa/reports/QA核验报告-第127轮-深挖三十五三十六轮黑盒.md` |
| `features/wp10-round128-deep37.feature` | 第 128 轮深挖三十七轮卷（backend §157、迁移 50、frontend §129/§130）：R128-01 三端工单附件上传/清单/下载/扫描隔离；R128-02 越界统一 404 与终态禁传；R128-03 满意度一次定版；R128-04 SLA 预警建规则扫描去重；R128-05 SLA 条件阈值校验；E2E omp/oms/wms-round128 4 例 + D-127-01 去隔离复跑 | ✅ 第 128 轮（2026-12-27，API 21 / Cucumber 555/555 零隔离 / E2E 153 passed 零隔离，基线更新 555/153）；数字见 `qa/reports/QA核验报告-第128轮-深挖三十七轮黑盒.md` |
| `features/wp10-round129-deep38-39.feature` | 第 129 轮深挖三十八/三十九轮卷（backend §158/§159、迁移 51、frontend §131/§132）：R129-01 bind-token 四状态回查与元数据不回显；R129-02 撤销即失效/幂等/已消费已过期拒绝/他租户 404；R129-03 OMP-7.12 菜单授权/未授权/父级覆盖可见性；R129-04 工单附件 summary 三端定界与剩余递减；R129-05 公告附件 summary 双端定界与剩余递减；TC-WP01-001 权限计数同步 418→425；E2E omp/oms-round129 4 例 | ✅ 第 129 轮（2026-12-27，API 21 / Cucumber 560/560 零隔离 / E2E 157 passed 零隔离，基线更新 560/157）；数字见 `qa/reports/QA核验报告-第129轮-深挖三十八三十九轮黑盒.md` |
| `features/wp10-round130-deep40.feature` | 第 130 轮深挖四十轮卷（backend §160、frontend §133）：R130-01 充值凭证 summary 双端定界（他客户/未知单 404）与剩余递减 5→4→3、maxCount=5；R130-02 容量 breakdownBytes 三分项和=usedBytes、凭证上传只增 voucher 分项；omp-round121 标题断言同步三类共池；E2E omp/oms-round130 2 例 | ✅ 第 130 轮（2026-12-27，API 21 / Cucumber 562/562 零隔离 / E2E 159 分段全绿零隔离，基线更新 562/159）；数字见 `qa/reports/QA核验报告-第130轮-深挖四十轮黑盒.md` |
| `features/wp10-round131-deep41.feature` | 第 131 轮深挖四十一轮卷（backend §161、frontend §134）：R131-01 预报池未配对仓码 REJECTED 补配对重推原地重评同 docNo 转待放行+OPEN 异常出清+重评审计；R131-02 运营拒绝重推 DUPLICATE 不复活；R131-03 bind-token 清理天数边界 -1/36501 拒绝、36500 候选 0、默认 dry-run 只报不删、真清只删终态活跃不删；E2E omp-round131 1 例 | ✅ 第 131 轮（2026-12-27，单跑 EXIT=0，API 21 / Cucumber 565/565 零隔离 / E2E 160/160 零隔离，基线更新 565/160）；数字见 `qa/reports/QA核验报告-第131轮-深挖四十一轮黑盒.md` |
| `features/wp10-round132-deep42.feature` | 第 132 轮深挖四十二轮卷（backend §162）：R132-01 账单导出通用费用明细段含冲减负行、明细和=总额、docCount 含通用费用行；R132-02 bind-token 清理调度 dry-run 默认（QA 栈快速 cron+retention 0 不注入 dry-run，scheduler 审计 dryRun=true/deleted=0、过期仍在列活跃不删） | ✅ 第 132 轮（2026-12-28，单跑 EXIT=0，API 21 / Cucumber 567/567 零隔离 / E2E 160/160 零隔离，基线更新 567/160）；数字见 `qa/reports/QA核验报告-第132轮-深挖四十二轮黑盒.md` |
| `features/wp10-round135-deep45.feature` | 第 135 轮深挖四十五轮卷（backend §165）：R135-01 8 并发公告确认全成功 ack 只落一条+重复确认幂等+popup 出清；R135-02 幽灵/跨租户 roleId 建员工 404 NOT_FOUND 不落库、本租户角色放行对照 | ✅ 第 135 轮（2026-12-28，分段组合，API 21 / Cucumber 576/576 零隔离 / E2E 160/160 零隔离，基线更新 576/160）；数字见 `qa/reports/QA核验报告-第135轮-深挖四十五轮黑盒.md` |
| `features/wp10-round136-deep46.feature` | 第 136 轮深挖四十六轮卷（backend §166）：R136-01 退件行/异常件挂他客户产品 400 明示不落库、幽灵产品 404、无客户现场件与本客户产品放行对照；R136-02 空行/零清点退件结束清点直达 PROCESSED 并生成 RETURN 费用单；oms-exception 旧卷客户二件夹具适配新归属口径 | ✅ 第 136 轮（2026-12-28，分段组合，API 21 / Cucumber 578/578 零隔离 / E2E 160/160 零隔离，基线更新 578/160）；数字见 `qa/reports/QA核验报告-第136轮-深挖四十六轮黑盒.md` |
| `features/wp10-round137-deep47.feature` | 第 137 轮深挖四十七轮卷（backend §167）：R137-01 8 并发次品弃置申请全回同一单、待审批恰一、驳回收尾；R137-02 长名规则 12 波次夹具聚合溢出留 PENDING 不假 SENT、冲刷后全量真实送达；warning-module 旧截断场景适配新溢出口径 | ✅ 第 137 轮（2026-12-28，分段组合，API 21 / Cucumber 580/580 零隔离 / E2E 160/160 零隔离，基线更新 580/160）；数字见 `qa/reports/QA核验报告-第137轮-深挖四十七轮黑盒.md` |
| `features/wp10-round138-deep48.feature` | 第 138 轮深挖四十八轮卷（backend §168）：R138-01 超长单号/地址推单与超长跟踪号预报 REJECTED 点名不 500、毒单后正常单 ACCEPTED；R138-02 分区方案保存/段表导入/分区行替换/模板同步四审计落点齐全且不落价格原文 | ✅ 第 138 轮（2026-12-29，分段组合，API 21 / Cucumber 582/582 零隔离 / E2E 160/160 零隔离，基线更新 582/160）；数字见 `qa/reports/QA核验报告-第138轮-深挖四十八轮黑盒.md` |
| `features/wp10-round139-deep49.feature` | 第 139 轮深挖四十九轮卷（backend §169）：R139-01 快照清空后 8 并发首访处置状态全 200 恰 7 内置态无重复、复访不重复种子、快照还原；R139-02 子账号并发停用+重置密码均 200、回读停用不复活且强制改密标记不回滚 | ✅ 第 139 轮（2026-12-29，分段组合，API 21 / Cucumber 584/584 零隔离 / E2E 160/160 零隔离，基线更新 584/160）；数字见 `qa/reports/QA核验报告-第139轮-深挖四十九轮黑盒.md` |
| `features/wp10-round140-deep50.feature` | 第 140 轮深挖五十轮卷（backend §170）：R140-01 8 并发确认同一出库单异常只落一条 PENDING 预警消息无 500；R140-02 阈值拉满 8 并发充值审核过账只落一条未处理 BALANCE 预警、收尾恢复阈值 | ✅ 第 140 轮（2026-12-29，分段组合，API 21 / Cucumber 586/586 零隔离 / E2E 160/160 零隔离，基线更新 586/160）；数字见 `qa/reports/QA核验报告-第140轮-深挖五十轮黑盒.md` |
| `features/wp10-round141-deep51.feature` | 第 141 轮深挖五十一轮卷（backend §171）：R141-01 无映射库存回写 SKIPPED 明示缺映射带条数不刷 lastInventorySyncAt、映射补齐后才 FAILED 未授权；R141-02 Walmart 写面 200 体内 error 信封库存回写 PARTIAL/发货确认 FAILED 均落接口异常队列（假端点 /v3 路由） | ✅ 第 141 轮（2026-12-29，分段组合，API 21 / Cucumber 588/588 零隔离 / E2E 160/160 零隔离，基线更新 588/160；存量缺陷 D-141-01 授权成功路 backing shape 约束登记待 Backend 修）；数字见 `qa/reports/QA核验报告-第141轮-深挖五十一轮黑盒.md` |
| `features/wp10-round142-deep52.feature` | 第 142 轮深挖五十二轮卷（backend §172，D-141-01 修复）：R142-01 custom token 真实录入成功 backing ACTIVE 形状补齐/重录不轮换/解绑 DISABLED；R142-02 backing 经 ERP 面 approve/rotate-secret/suspend/disable 409 守卫拒绝；R141-02 造景改回真实录入路 | ✅ 第 142 轮（2026-12-29，分段组合，API 21 / Cucumber 590/590 零隔离 / E2E 160/160 零隔离，基线更新 590/160；D-141-01 黑盒复验关闭）；数字见 `qa/reports/QA核验报告-第142轮-深挖五十二轮黑盒.md` |
| `features/wp10-round143-deep53.feature` | 第 143 轮深挖五十三轮卷（backend §173）：R143-01 推单后停用仓放行建单受阻落 RELEASE_HELD「建单受阻」+OPEN RELEASE_BLOCKED 异常绑池单/仓库、恢复后重放行越过建单步；R143-02 PDA 8 并发同 clientActionId 恰一条 duplicate=false 其余 duplicate=true | ✅ 第 143 轮（2026-12-29，分段组合，API 21 / Cucumber 592/592 零隔离 / E2E 160/160 零隔离，基线更新 592/160）；数字见 `qa/reports/QA核验报告-第143轮-深挖五十三轮黑盒.md` |
| `features/wp10-round144-deep54.feature` | 第 144 轮深挖五十四轮卷（backend §174）：R144-01 24 并发充值 RC 单号恒异+6 位序列格式；R144-02 24 并发通用费用 GF/账单 BL 单号恒异 | ✅ 第 144 轮（2026-12-29，分段组合，API 21 / Cucumber 594/594 零隔离 / E2E 160/160 零隔离，基线更新 594/160；E2E 两例 UI 文案/poll 口径适配后复跑绿）；数字见 `qa/reports/QA核验报告-第144轮-深挖五十四轮黑盒.md` |
| `features/wp10-round145-deep55.feature` | 第 145 轮深挖五十五轮卷（backend §175）：R145-01 计费设置快照清空后 8 并发首存全 200 恰一行、还原快照；R145-02 新客户授信/新员工看板全新键 8 并发首存全 200 | ✅ 第 145 轮（2026-12-29，分段组合，API 21 / Cucumber 596/596 零隔离 / E2E 160/160 零隔离，基线更新 596/160）；数字见 `qa/reports/QA核验报告-第145轮-深挖五十五轮黑盒.md` |
| `features/wp10-round146-deep56.feature` | 第 146 轮深挖五十六轮卷（backend §176）：R146-01 慢 webhook 发送窗口内已处理/改名/停用不被陈旧回写覆盖；R146-02 PDA 老拣货波次不被收货积压饿死 | ✅ 第 146 轮（2026-12-29，分段组合，API 21 / Cucumber 598/598 零隔离 / E2E 175/175 零隔离，基线更新 598/175）；数字见 `qa/reports/QA核验报告-第146轮-深挖五十六轮黑盒.md` |
| `features/wp10-round147-deep57.feature` | 第 147 轮深挖五十七轮卷（backend §177）：R147-01 8 并发同编码建仓恰一成功其余 409 DUPLICATE_CODE 明示不泄露约束名；R147-02 8 并发同 SKU 建品+同账号建员工同口径 | ✅ 第 147 轮（2026-12-29，分段组合，API 21 / Cucumber 600/600 零隔离 / E2E 175/175 零隔离，基线更新 600/175）；数字见 `qa/reports/QA核验报告-第147轮-深挖五十七轮黑盒.md` |
| `features/wp10-round148-deep58.feature` | 第 148 轮深挖五十八轮卷（backend §178+迁移52+frontend SENDING）：R148-01 慢窗口 SENDING 认领+并发冲刷只发一次；R148-02 新鲜认领不被抢/陈旧认领回收重发；R148-03 PDA 12 单积压最老优先；E2E omp-round148 发送中标签+筛选；R146 SENDING 口径适配 | ✅ 第 148 轮（2026-12-29，分段组合，API 21 / Cucumber 603/603 零隔离 / E2E 176/176 零隔离，基线更新 603/176）；数字见 `qa/reports/QA核验报告-第148轮-深挖五十八轮黑盒.md` |
| `features/wp10-round133-deep43.feature` | 第 133 轮深挖四十三轮卷（backend §163）：R133-01 callbackUrl 九私网样本创建/更新保存拒绝+公网放行；R133-02 webhook 同口径；R133-03 发送期私网拒绝（rebinding 造景不真发不回显 key）；R133-04 重算意外异常 FAILED 落任务中心+原单未变更+NOT_FOUND 404；D-133-01 守卫运营者白名单（默认空）+QA 栈注入 stub 主机 | ✅ 第 133 轮（2026-12-28，复跑 EXIT=0，API 21 / Cucumber 571/571 零隔离 / E2E 160/160 零隔离，基线更新 571/160）；数字见 `qa/reports/QA核验报告-第133轮-深挖四十三轮黑盒.md` |
| `features/wp10-round123-deep28-29.feature` | 第 123 轮深挖二十八/二十九轮卷（frontend §119、backend §150、迁移 42）：R123-01 计费并发整表替换终态恰 A 或 B 非并集（费用项 20 规则/仓租表首建）+燃油重叠追加恰一成；R123-02 延时规则到期前禁用清痕+OPEN 异常落点、同批有效单四路并发 apply-due 合计 applied=1；R123-03 OMP 重置密码旧令牌 401 吊销；R123-04 二次验证错码 5 次锁定第 6 次仍拒、attempt_count=5 EXPIRED 落库；R123-05 PDA 绑定令牌八路并发恰一注册+REVIEW_SCAN 拒绝回 REJECTED duplicate 回执；E2E omp-round123 3 例（令牌分端键/角色回读失败禁用保存/请求 30s 超时 NETWORK_ERROR）+ 登录助手分端键与公告发布二次确认 harness 同步 §119 | ✅ 第 123 轮落地（2026-12-25，5 场景+3 E2E，零缺陷零隔离）；Cucumber **530 passed** / E2E **132 passed**；数字见 `qa/reports/QA核验报告-第123轮-深挖二十八二十九轮黑盒.md` |
| `features/wp10-round114-deep17.feature` | 第 114 轮深挖十七轮卷（backend §143 / frontend §112）：R114-01 移库取消全量退回源行/CANCELLED 列表/终态再取消 409 再完成拒绝；R114-02 olderThanHours=0 含刚建在途单、=1 不含、负值 400；R114-03 产品范围盘点冻结期移库取消拒绝在途不退+整箱上架拒绝，解冻后均完成；页面腿 qa/e2e omp-round114 1 例（对接页目录面注入 500 连接表仍呈现+错误落区） | ✅ 第 114 轮落地（2026-12-24，3 场景，零缺陷零隔离）；Cucumber **500 passed** / E2E **110 passed**；数字见 `qa/reports/QA核验报告-第114轮-深挖十七轮黑盒.md` |
| `features/home-summary.feature` | 三端首页真实数据增量核验卷（WP-10 盘点 #1–#5 + TC-WP10-004/006/007；依据 = 契约 OMP v1.0.30 / OMS v1.0.27 / WMS v1.0.22 + backend README §81 + frontend README §65）：隔离客户真实链相对基线增量——建客户激活 OMP 客户总数/可用各 +1 且仓库员工计数不变 / 产品待审核 OMP 待审核 +1 而 OMS approvedProductCount 不变、审核后回基线且 OMS +1 / 入库预报审核 WMS 待收货 +1、OMS 在途 +6、三端在库不变 / 收货结束待收货回基线、待上架 +1 / 上架后待上架回基线、OMP/WMS 有可用库存 SKU 数各 +1、在库总数各 +6、OMS 在库 +6 在途回基线且合计公式成立 / 三端范围与口径名字面（ALL_TENANT 全租户、WAREHOUSE 当前仓库、两值分开命名）；页面呈现腿在 qa/e2e 三端 home-cards spec，C 类 #6–#8 未拍板不在本卷 | ✅ 第 58 轮落地（2026-12-13，1 场景）；E2E 页面腿三端 home-cards 扩数值断言（OMS 可用 SKU 缺席转数值、OMP 全租户+四卡+两值、WMS 五队列+两值+建设进度卡退役）；数字与核验见 `qa/reports/QA核验报告-第58轮-三端首页真实数据核验.md` |

| `features/home-range.feature` | 首页区间单量/费用卡增量核验卷（WP-10 盘点 #6/#7 + TC-WP10-006 剩余腿；依据 = D0016/P0016 + 契约 OMP v1.0.31 / OMS v1.0.28 / WMS v1.0.23 + backend README §82 + frontend README §66）：隔离客户相对基线增量——默认近 7 日与三端范围/归日/口径名字面 / 今日入出库单各 1 三端默认与今日区间双值各 +1、过去区间不变 / 通用费用 USD/EUR 今日与 USD 过去逐币种已产生增量、已结算不变、WMS 不计通用费用 / USD 出账后已结算 +额已产生不变 / 逐仓时区与当地时间留痕 / 倒置区间·非法口径·超长区间 400 三腿；页面腿在 qa/e2e 三端 home-cards spec 扩区间卡断言，#8 人效按裁定本期不做不在本卷 | ✅ 第 59 轮落地（2026-12-14，1 场景）；E2E 三端 home-cards 扩区间卡腿（默认/自定义/口径切换/重置 + OMP 错误区注入）；数字与核验见 `qa/reports/QA核验报告-第59轮-首页区间单量费用卡核验.md` |
| `features/warehouse-isolation.feature` | WMS 仓库隔离六面 + 转运建单门授权矩阵自建核验卷（近三包接续登记的转化候选，用例库无专属 TC；依据 = backend README §68 + frontend README §47/§48/§49）：两场景自建隔离仓（甲/乙，OMP REST 建仓/库区/库位）同租户同类数据互不可见六面——换标队列（恰 1 条互斥 + PENDING/PROCESSING 页签随仓）、入库列表（恰 1 条互斥）、出库处理队列（恰 1 条互斥）+ 库存汇总（两仓各总量 6/可用 4/锁定 2 独立勾稽）、异常件队列（恰 1 条互斥，统一队列 QueueItem 以 sourceId 钉）、转运台账（恰 1 条互斥）；跨仓详情读 NOT_FOUND 守卫两面（入库单/转运单以他仓维度读回 404 NOT_FOUND + 原文、本仓维度读成功对照）；转运建单门授权矩阵黑盒可达集——管理员 /me type=ADMIN 装配直通含转运节点、子账号祖先 OMS-3 / 子孙 OMS-3.1.5 / 菜单码直命中 oms.transshipment 三形态 /me 权限集与装配集逐一对照均含节点（门开）、无关授权 OMS-2.4 装配集不含节点且恰为 {oms.home, oms.inventory, oms.inventory.products}（门关）；§47 组件钉景 5「反钉」分歧态（权限集含子孙码而装配集缺节点）服务端同源推导、REST 不可造，黑盒不可达登记于 feature 头，由 frontend §47 组件钉覆盖（本卷以子孙授权一致性场景反向钉）。子账号设备信任 DbTool 夹具登记于 feature 头（同第 41 轮先例，不冒充 REST 覆盖） | ✅ 第 43 轮落地（2026-12-10，7 场景）；`./run-all.sh` 从零严格模式全套绿（API 21 例 + Cucumber 311 场景 / 3362 步）；合并树基线复核（后端 570 / 前端 938 / testid 1209 / 契约 OMP v1.0.22·141 / OMS v1.0.22·85 / WMS v1.0.20·103 / 迁移 18 支·109 表）见 `qa/reports/QA核验报告-第43轮-仓库隔离转化.md` 与第 43 轮落地注记 |
| `features/outbound-multiline.feature` | OMS 出库多行建单转化核验卷（OMS 出库多行建单包 backend README §69 / frontend README §50 的 QA 转化，用例库无专属 TC；底本 = 本包后端 8 例 + 前端 2 例 + 真后端抽查 15 项）：多行全链——2 行建单（DEV-SKU-001×4 + DEV-SKU-HEAVY×1）→ OMS 详情恰 2 行保序 → 提交 SUBMITTED 后按行锁定量勾稽（两产品可用 −行量 / 锁定 +行量 / 总量不变）→ 人工波次 + 拣货完成 → 按行复核扫描 → 打包出库完成 → OMS SHIPPED 后按行扣减勾稽（总量 −行量、锁定回基线）→ 出库费用单恰 1 张、操作费行 qty=5（两行件数合计）金额 5.0000、单据总额 = Σ行金额（4 位定点勾稽，D0008）；重复行拦截——同单同 SKU 两行（中间夹异品行）建单 400 VALIDATION_FAILED + 原文「同一产品在同一出库单中只能出现一行，请合并数量后重试: DEV-SKU-001」+ OMS 订单数不变（整单不落）+ 两产品库存三量与基线深等（零变动）；行数上限——101 行建单 400 原文含「出库单明细行数不能超过 100 行」（101 行同品走请求层 BV @Size 先行拦截、服务层原文由后端端点例钉，feature 头登记）、恰 100 行（100 个真实产品逐一建品）建单成功且详情恰 100 行后取消草稿；截断聚合（两场景隔离自建仓 + 全 REST 入库链上架）——同品两行直造单（DbTool 夹具登记于 feature 头：直插 PENDING_SUBMIT 单 + 同品两行 requested=confirmed，不冒充 REST 覆盖，直插后全程 REST）：申请合计 20 > 可用 15 → 提交回 TRUNCATION_CONFIRMATION_REQUIRED 且截断明细按产品恰一笔（requestedQty 20 / availableQty 15）→ 截断待确认期库存零锁定 → 确认重提 SUBMITTED、确认量按行序 [10, 5]、锁定 15 全量；分配 0 腿：库存 10、两行 [10, 10] → 截断明细一笔（20/10）→ 确认重提 400 INSUFFICIENT_STOCK 原文含「无量可发的行」→ 库存零锁定、订单仍 PENDING_SUBMIT。余额中性化复用 @r32balance 钩子（场景 1） | ✅ 第 44 轮落地（2026-12-10，6 场景）；`./run-all.sh` 从零严格模式全套绿（API 21 例 + Cucumber 317 场景 / 3414 步）；合并树基线复核（后端 578 / 前端 940 / testid 1212 / 契约 OMP v1.0.22·141 / OMS v1.0.23·85 / WMS v1.0.20·103 / 迁移 18 支·109 表）见 `qa/reports/QA核验报告-第44轮-出库多行建单转化.md` 与第 44 轮落地注记 |
| `features/integrity-guards.feature` | 完整性兜底转化核验卷（第十九支迁移 6 条约束落定 + 服务层配合 backend README §70 的 QA 转化，用例库无专属 TC；底本 = §70 + 第十九支迁移文件 + schema 文档）：方案编码查重三腿——同租户同码二建回 409 DUPLICATE_CODE 原文「方案编码在该租户内已存在: {code}」+ 列表恰 1 份（第二份换有效期、结论不依赖检查先后）/ 异租户同码可建（DbTool 直插他租户同码方案夹具、feature 头登记不冒充 REST 覆盖，建后清理）/ 已废弃方案编码仍占用（废弃回读 DISCARDED 后同码再建仍 409，编码不回收）；仓租档请求内重复——两档起始天数同为 1 回 400 原文「仓租表库龄档起始天数重复: 1 天（同表内各档起始天数须唯一）」+ 对照组 [1, 46] 保存成功回读两档；省州请求内重复——同省 CA 两行回 400 原文「附加费「{name}」省州费率省份重复: CA（同一附加费下同省州只允许一行费率）」+ 对照组 [CA, NY] 保存成功回读恰 2 行；盘点负数实盘——首行实盘 −1 提交回 400 VALIDATION_FAILED 原文含「缺合法实盘数」+ 详情面回读仍 IN_PROGRESS（整单回滚）→ 取消后 CANCELLED；全量替换二次写探针 R45-07——仓租表同形态 [1, 46] 再保存应成功（断言正确行为；第 45 轮实测被误拦并登记缺陷 D-45-01，第 46 轮修复后复核转绿、销项）。翻译层六路映射黑盒不可达登记（并发残窗、串行 REST 预检恒先行，由 §70 单测 DataIntegrityTranslationTest 9 例覆盖，同历轮先例）于 feature 头 | ✅ 第 45 轮落地（2026-12-10，7 场景）并于第 46 轮销项 D-45-01（2026-12-10）：修复合入后 `./run-all.sh` 从零严格模式全套绿（API 21 例 + Cucumber 324 场景 / 3465 步，`AUTOMATION ALL PASS`），TC-WP08-009 / TC-WP08-010 / R45-07 三场景断言未改自动转绿；同族补面独立抽核（模板同步同分区参数拷贝、省州费率二次保存 REST 形态）24 assertions 全过，脚本 `qa/automation/d45-01-family-spotcheck.mjs`；合并树基线复核（后端 595 / 前端 940 / testid 1212 / 契约 OMP v1.0.22·141 / OMS v1.0.23·85 / WMS v1.0.20·103 / 迁移 19 支·109 表·public 110）见 `qa/reports/QA核验报告-第46轮-D45-01销项复核.md` 与第 46 轮落地注记 |
| `features/p0011-responsibility.feature` | P0011 员工停用客户绑定转交转化核验卷（补丁单 P0011 客户绑定修订版 + D0013 + 规格 §8.4；后端 §72 / 前端 §51 / 契约 OMP v1.0.23）：TC-WP01-011 接管落点腿收口（绑定整批转直接上级、逐条审计同批次、幂等、重新启用不拉回）+ 转交链（跳祖先/走兜底/兜底缺失拦截/兜底本人先指定继任/改选祖先或兜底合法性）+ 唯一可见三维命中/空集合解除/只数启用/无绑定也拦/客户维随转交解除而仓库维恒拦/预览后复检 + 目标客户维与仓库维不可达/改选兜底救援/不自动扩范围 + 绑定权限（直属上级改绑/自解绑拒绝/目标校验/可用仓警告）+ 上级维护校验 + 紧急停用真空待办出清 + `/status` DISABLED 腿不绕拦截；`clearedInterceptions` 恒空判定为口径正确、字段冗余（S3 登记；字段已随契约 OMP v1.0.29 移除，第 57 轮断言改字段不存在）；唯一约束撞库翻译与真并发复检黑盒不可达登记（后端单测覆盖/顺序复检覆盖）于 feature 头与第 47 轮报告 | ✅ 第 47 轮落地（2026-12-11，12 场景）：`./run-all.sh` 从零严格模式全套绿（API 21 例 + Cucumber 336 场景 / 3706 步，`AUTOMATION ALL PASS`）；后端 609 / 前端 980 复跑全绿；TC-WP01-011 转全转，WP-01 卷 16 条 = 全转 12 + 部分转 2（004/006）+ 014 收官 + 未转 1（016）；详见 `qa/reports/QA核验报告-第47轮-P0011全链核验与TC-WP01-011转换.md` 与第 47 轮落地注记 |

| `features/generic-fee-record.feature` | D0003 通用费用记录自建核验卷（决策 D0003 + P0012 项三 c + 规格 §7.8，用例库无专属 TC；底本 = 后端 §73 的 11 例 + 前端 §55）：R51-01 记账不扣款 + 创建校验全腿（币种归一/5 位舍入 10.1235/负金额冲减/零与舍入后为零拒绝原文/非法币种/关联不存在 404/关联只填一半）/ R51-02 纯通用费用账单独立出账过账（总额 325.5000、账期业务日期 min~max、仓维度空、GENERIC_FEE_CHARGE 逐条流水引用 GF 单号、候选集进出）/ R51-03 账单废弃回滚冲回（回 UNBILLED 不挂账单、GENERIC_FEE_REVERSAL 等额、余额回基线、回滚后可作废）/ R51-04 作废终态（留痕人/时/原因、重复作废 409 原文、DELETE 405 无删除面、状态筛选、已出账作废拦截）/ R51-05 权限三档门（无权限创建/列表 403 原文、搜索员只读、调整员与创建员可作废）/ R51-06 汇集守卫（空汇集/他人记录/币种不一致三拦原文）/ R51-07 混合汇集（wp09 隔离仓费用单 + 通用费用同账单，总额 = 结算 + 100、仓维度只看费用单、欧元混汇拦截、废弃回滚）。身份造景 = REST 建四档财务角色/员工以本人令牌调用（qaauto 无 OMP-10，同 P0011 先例）；核销腿与租户隔离腿由后端 11 例覆盖、feature 头登记不冒充 | ✅ 第 51 轮落地（2026-12-12，7 场景）；`./run-all.sh` 从零严格模式全套绿（API 21 例 + Cucumber 343 场景 / 3826 步，`AUTOMATION ALL PASS`）；三缺陷销项与 G7 第二批见第 51 轮落地注记与报告 |

| `features/round52-sweep.feature` | 第 52 轮登记清扫卷：TC-WP01-004 聚合腿（收窄后 /report/stock 在库聚合归零、可用 SKU 与余额预警行客户级不变、角色权限不变）/ TC-WP01-016 收口腿（统一维度同一代码命名空间跨类型同码 409 订正口径 + ext_attrs 多字段往返 + 凭证保险库引用详情/列表双面只回掩码）/ TC-WP10-001 日期腿（认领失效日 LocalDate WMS/OMS 两面同值、创建时刻同源）/ TC-WP10-018 对齐腿（OMP 账单总额 = OMS/OMP 余额变化额） | ✅ 第 52 轮落地（2026-12-13，4 场景）；`./run-all.sh` 从零严格模式全套绿（API 21 例 + Cucumber 347 场景 / 3843 步，`AUTOMATION ALL PASS`）；登记清扫逐项复核与 WP-10 余项登记见第 52 轮报告与落地注记 |

另：Playwright API 套件（`api/`）已覆盖第 18 轮联合实跑场景（健康/OMP 客户+分页/预警 handle/OMS 提交门/WMS 列表分工），其中 D0007 三场景与上表 feature 同口径双轨。

### B1 批次落地注记（2026-12-07）

- **条数勾稽更正**：本表原规划 B1 为 24 条，系奠基轮估数（含跨卷引用口径）；
  用例库「按 WP 分组用例数」表 WP-06 卷实有 **12 条**（TC-WP06-001~012）。
  其中 003/004 已由 D0007 feature 落地，B1 实际范围 = 其余 **10 条**：
  首批落地 **9 条**（001/002/006/007/008/009/010/011/012），005 于
  QA 第 20 轮补转落地（见下条），B1 至此 **10 条全落地**。
- **TC-WP06-005 已于 QA 第 20 轮补转销项（2026-12-07）**：原夹具缺口
  ①②③ 已由种子客户三解决（backend/README §26：devcust3 / 5PAE003，
  无报价方案、余额 −0.1200、设备信任预置、DEV-SKU-001 在库 ×5）。
  补转 2 场景实跑通过：(a) 提交回 400 ORDERABLE_INSUFFICIENT、文案
  含「可下单金额不足」、库存/费用单相对基线不变；(b) 运行时授信
  USD 10 后重提 SUBMITTED 进 WMS 处理队列、截单 DIRECT_CANCEL 取消
  后库存回基线、无费用单。**授信方法如实注记**：OMP 契约至今无授信
  调整 REST 端点，(b) 段经 `lib/db.ts` 的 DbTool 手段（与种子同源的
  classpath 工具）直写 md_customer_credit_limit——运行时夹具操作，
  **不构成 REST 覆盖**；(a) 段以同一手段删授信行复位基线保证幂等。
  （**第 26 轮更新**：授信 REST 端点已由计费侧端点补齐包落地，两支
  授信 step 已切换 REST、DbTool 直写退役，见第 26 轮补转收官注记。）
- **数据替代注记**：TC-WP06-002 原数据 BIG 产品（计费重 200kg）种子
  没有，本 feature 以 DEV-SKU-HEAVY ×4（计费重 140kg）超种子渠道 USPS
  段上限 70kg 复现同一「计费重超段上限」校验路径；TC-WP06-012 与之
  同源造数。TC-WP06-001 的「试算显示未匹配分区」属试算展示口径，
  REST 侧以提交 outcome + 异常原因原文 + 零费用单替代断言。
- **入口注记**：截单发起现行 REST 只有 WMS 侧端点（员工令牌），与产品
  口径「OMS 发起」共用同一 InterceptionService；异常处置（OMP 取消
  口径）经 WMS 侧 dispose 端点执行（OMP 契约无出库端点）。均属现行
  契约口径，feature 头部已注明。

### B2 批次落地注记（2026-12-07）

- **条数勾稽更正**：本表原规划 B2 为 19 条，系奠基轮估数；用例库
  「按 WP 分组用例数」表 WP-05 卷实有 **15 条**（TC-WP05-001~015）。
  B2 实际范围 = 15 条：**落地 11 条**（001/003/004/005/006/007/008/
  009/010/011/015，共 13 场景），**缺口登记 4 条**（见下），未假装全转。
- **TC-WP05-002 已于 QA 第 22 轮补转销项（2026-12-08）**：原夹具缺口
  已由种子层解决（backend/README §28：DevSeedRunner 经库存内核
  putaway 备 `DEV-SKU-DEFECT` ×5、DEFECTIVE、DEVWH01-KW02、正品
  可用 0，种子 env 输出 `PRODUCT_ID_DEFECT`；QA 不以 DbTool 直插
  inv_inventory 造幻影库存的纪律不变）。补转按已定三段口径实跑
  通过：可选品目录不含该产品（且每行可用 > 0）→ 提交回
  TRUNCATION_CONFIRMATION_REQUIRED 且 truncations 明示
  requestedQty=1 / availableQty=0 → 确认截断后重提回
  INSUFFICIENT_STOCK（文案含「可用库存为 0」），草稿取消后库存与
  费用单数量相对基线不变。
- **TC-WP05-012/013/014 已于 QA 第 22 轮补转销项（2026-12-08）**：
  原端点缺口已由 Backend 补齐（backend/README §30：转运单 REST
  端点，契约 OMS v1.0.8 / WMS v1.0.9——OMS 建单/列表/详情、WMS
  列表/详情/逐箱收货/按行出库；WMS 契约的 `/inventory/transfers`
  是库内调拨、与转运单无关的注记不变）。补转实跑通过：013 ★未
  收齐守卫全断言（收 1/2 箱后出库回 409 ILLEGAL_STATE_TRANSITION
  + 原文「未收齐禁止出库关单」+ 单据保持 PARTIALLY_RECEIVED +
  traces 含 SHIP_BLOCKED + 补收后出库关单 SHIPPED）；014 部分
  转运（两行全收 → 按行出库 PARTIALLY_SHIPPED → 剩余行出库
  SHIPPED，全程费用单数量相对基线不变 = 零费用单）；012 只断
  可达性与留痕基数（OMS 详情 feeTraceNote 含箱重 1.814/27.216、
  散箱出库=2箱、实际换标件数=4，traces 含 SHIP_LINE），费用
  **金额**构成仍受机制版黄金数据集批准门约束（批准前只断结构
  与留痕存在，本条金额部分不因此销项、待批准后另钉）。
- **口径注记**：TC-WP05-007 的守卫顺序按 REST 实测取证——正常完成
  出库先过状态门（非 PENDING_OUTBOUND 回 409），到待出库后才过
  复核门（PARCEL_NOT_REVIEWED）；快捷出库直过复核门。两条路径、
  两个守卫在同一场景内分别取证。TC-WP05-009 的「跨档费用变化」
  只断言费用单生成（相对基线 +1）与计费重字段，金额不断言
  （黄金数据集未批准，FEATURE-MAP 转化原则第 4 条）。
- **清理纪律（跨批教训）**：wp05 feature 首跑曾因 004 波次订单
  锁定泄漏 + 多场景实际出库消耗，把 DEV-SKU-001 可用量耗尽，
  使其后 wp06 场景的提交撞上截断确认路径（11 红）；已立纪律——
  除断言扣减/费用单生成的场景外，wp05 场景一律经截单确认把
  库存还回基线，后续批次沿用。

### B3 批次落地注记（2026-12-08，QA 第 23 轮）

- **条数勾稽更正**：本表原规划 B3 为 26 条，系奠基轮估数；用例库
  「按 WP 分组用例数」表 WP-04 卷实有 **18 条**（TC-WP04-001~018）。
  B3 实际范围 = 18 条：**全转 14 条**（001/003/004/005/006/007/
  008/009/010/011/012/013/014/018，共 17 场景，其中 004 为 4 场景
  状态矩阵），**部分转 4 条**（002/015/016/017，共 4 场景；可达腿
  全断言，不可达腿登记缺口如下，未假装全转）。
- **缺口登记（待 Backend 补端点后由 QA 补转对应腿）**：
  ① TC-WP04-002 超收开启腿——仓库超收开关（InboundSettingsService）
  默认关且无 REST 配置端点，开关开 + 二次确认 + 超收差异落点不可达；
  本轮已断「开关关时带/不带二次确认均 400 明示未开启超收」。
  ② TC-WP04-004 取消终态腿——completeCancel 服务层有实现，但无
  REST 端点、无调度接线，REST 取消止于 CANCELLING；本轮已断四种
  可取消状态落 CANCELLING + 库存零影响、收货中 409 明示状态原因。
  ③ TC-WP04-015 到期流转腿——expireClaims 仅定时任务驱动
  （ScheduledJobs，调度总开关默认关），无手动触发 REST 端点；
  本轮已断缩比建单（失效期 +1 天落库一致）与已认领单形态。
  ④ TC-WP04-016 箱库存查询/转换腿——BoxInventoryService 无控制
  器，箱库存可查与箱→产品转换 REST 不可达；本轮已断按箱上架行
  形态（asBox/每箱件数/箱条码）与箱形态不进产品库存账。
  ⑤ TC-WP04-017 选箱引导腿——TransshipmentGuardService 的按箱
  出库选箱引导逻辑无 REST 端点；本轮已断转运 FBA 无附件前置拦截。
- **口径发现（跨批教训）**：库存汇总端点 stockOf 的 available 为
  **全质量汇总**，出库截断可用量为**正品口径**——产品有次品库存
  行时两者相差次品数。B3 首跑 TC-WP05-001 因此差 1 红（010 给
  DEV-SKU-001 留下次品行 ×1）：010 已改用 DEV-SKU-HEAVY 隔离，
  feature 头部有注记；汇总口径本身在 QA 第 23 轮报告登记观察项
  O-23-01（WMS 库存展示口径候选问题，交总控裁量）。
- **新登记缺陷 D-23-01（S3）**：退件处置库位与质量的库区匹配无
  守卫——正品部分处置入次品区库位回 200 并真实入账（第 23 轮探
  针实测），与 TC-WP02-009「次品只能入次品区」口径相悖；入库上
  架路径同源（putaway 服务层无质量↔库区校验）。feature 只走正确
  路径，守卫断言待修复后补入 010。
- **造数口径**：入库链场景一律相对基线（库存/费用单），跟踪号逐
  场景唯一（到仓扫描按跟踪号/箱唛全局匹配，重复值会串单）；退件
  清点/处置不消耗出库库存，入库上架只增库存，对 WP-05/06 卷的
  相对基线断言无泄漏（清理纪律的入库侧对应面）。

### B3 收官补转注记（2026-12-08，QA 第 24 轮）

- **缺口五项全部销项**：第 23 轮登记的 REST 缺口已由 Backend 补齐
  （backend/README §34：超收开关 WMS 设置端点、OMP complete-cancel、
  OMP 认领到期手动触发、WMS 箱库存查询/转换、WMS 转运选箱引导；
  契约合并后 OMP v1.0.8 / WMS v1.0.11），本轮逐腿补转落地，
  **WP-04 卷 18/18 全转**（wp04 feature 共 24 场景）：
  ① 002 开启腿——开关开启后未确认超收仍回 400
  OVER_RECEIPT_CONFIRMATION_REQUIRED（第二闸不因开开关消失）、
  确认后超收放行且 OVERAGE 差异落 PENDING_CONFIRM 队列；场景末
  尾关回开关（仓库级持久状态不得泄漏）。
  ② 004 终态腿——CANCELLING 经 complete-cancel 落 CANCELLED。
  ③ 015 流转腿——失效日为昨日的待认领单经手动触发落 EXPIRED 且
  abnormalLocationId 回落系统虚拟库位，已认领单不被到期。
  ④ 016 查询/转换腿——箱库存行可查（1 箱 × 每箱 6 件 × 箱条码），
  拆箱转换 1 箱后产品库存 +6、箱行耗尽不再回。
  ⑤ 017 选箱引导腿——BOX_FRAME（有箱库存）/ LOOSE_PRODUCT_GUIDANCE
  （仅散件）/ NONE（无库存新品）三态全断言且落点 id 口径齐。
- **D-23-01 守卫断言已补入 010**（修复见 backend/README §33）：
  正品处置入次品区、次品处置入正品区均回 400 VALIDATION_FAILED
  并明示质量与库区；被拦后退件行未处置、单据仍 COUNTED、库存
  相对基线 +0；改用匹配库位正常完成。**O-23-01 分质量复核同轮
  落地**：010 末断分质量可用增量（正品 +2 / 次品 +1）且分项之和
  与全质量汇总勾稽一致；另设夹具场景断仅次品产品六字段逐项
  （正品三项 0、次品总量/可用 5、汇总=分项）。D-23-01 与 O-23-01
  经第 24 轮复验**销项**（结论见 QA 第 24 轮报告）。
- **全套口径**：`./run-all.sh` 从零严格模式全套绿（API 21 例 +
  Cucumber 57 场景 / 609 步）；后端合并基线复跑 386 例全绿
  （第 23 轮 369 + §33 包 12 + §34 包 5，勾稽见第 24 轮报告）。

### B4 批次落地注记（2026-12-08）

- **条数勾稽更正**：本表原规划 B4 为 15 条，系奠基轮估数；用例库
  「按 WP 分组用例数」表 WP-03 卷实有 **12 条**（TC-WP03-001~012）。
  B4 实际范围 = 12 条：**全转 10 条**（001/002/003/004/005/006/
  007/009/010/012，共 10 场景），**部分转 1 条**（011，共 1 场景），
  **未转 1 条**（008，端点缺口），未假装全转。
- **TC-WP03-008 未转（端点缺口）**：库存调整服务层有实现
  （`InventoryService.adjust`），三端控制器无任何调整端点，REST
  不可达。待 Backend 补库存调整端点（如 `POST /api/wms/inventory/
  adjustments`）后由 QA 补转。
- **TC-WP03-011 部分转**：次品生成（DEFECTIVE_IN）、销毁
  （DEFECTIVE_DESTROY）与「全部账本行流水重演 = 账面且不为负」
  已断；**次品处置出仓的 DEFECTIVE_DISPOSE 流水腿未断**——退件
  处置出仓（退回/转售）路径场景化未及，待后续批次补。
- **TC-WP03-006 选择器腿未断**：「目标库位选择器只列可用库位」
  为页面呈现口径，REST 无选择器面，本批只断内核事实（转质量 /
  TRANSFER_OUT+IN 两条流水 / 不收费），选择器腿待 B10 页面 E2E。
- **账本行坐标例外登记（同 TC-WP06-005 授信先例）**：库存账本行
  id 是移库建单（fromInventoryId）与盘点提交（inventoryId → 实
  盘数）的必填入参，锁定落行、流水类型与盘点行留痕是 002/004/
  009/011 的断言对象，而现行契约**没有**库存行列表 / 库存流水
  列表 / 盘点行查询端点（WMS 库存面只有汇总、箱库存与动作端点，
  OMP 只有 stock 与 replay-total）。step 经 `lib/db.ts` 的 DbTool
  **只读**解析行坐标与回读账本/流水/留痕；一切状态变更 100% 走
  REST，账本零直写。**此例外不构成对缺失查询端点的 REST 覆
  盖**——待 Backend 补库存行/流水列表端点（目录端点包方向）后，
  QA 切换解析路径、断言口径不变。
- **隔离造数教训（跨批纪律）**：B4 首跑在种子仓新建正品库区造
  FIFO 第二行，导致其他卷的种子库位解析漂移（OMP 库区目录返回
  序非 id 序，`seedPositiveLocationId` 按「首个正品库区」取库位
  → 漂移到新库区），wp05 拣货合并与 wp06 回库上架两处断言连带
  红。已改：004 自建**独立隔离仓库**造两行，种子仓目录结构零触
  碰。**后续批次不得在种子仓新建库区/库位**；多行/多仓造数一律
  走场景自建仓库或专用产品隔离。
- **实测口径两条**：① TC-WP03-010(b)——盘点冻结不改账面可用数，
  提交预检不触发截断协议；锁定环节因冻结行不进 FIFO 候选而直
  接回 INSUFFICIENT_STOCK（与 012 的「汇总可用即 0 → 截断协议」
  路径不同），冻结挡出库的落点在锁定候选排除。② TC-WP03-011——
  销毁单的次品先入次品行再销毁出账：同一退件单号下 DEFECTIVE_IN
  +1 与 DEFECTIVE_DESTROY −1 配对（DbTool 回读实测），两单走完
  DEFECTIVE_IN 合计 +3、次品总量净增 +2。
- **DbTool 步超时口径**：经 DbTool 的 step 冷启 JVM 进程，负载
  高时单次可超 Cucumber 默认 5s 步超时（第 24 轮 wp06-005 同款
  环境现象）；wp03 的 DbTool 类 step 已统一放宽 90s（断言口径
  不变）。首跑另有 3 例 wp05/wp06 失败系上述库区污染连带，非产
  品缺陷，污染源消除后全套复跑绿。

### 第 25 轮收官注记（2026-12-08，WP-03 卷补转 + 回读切换）

- **TC-WP03-008 补转落地（全转）**：库存调整端点已由 Backend
  补齐（`POST/GET /api/wms/inventory/adjustments`，WMS v1.0.13，
  backend/README §36），新增 1 场景全断：正向 +2 / 负向 −1 即时
  生效（响应行 + 库位库存列表回读双证）、ADJUST 流水按场景单号
  回查（笔数 + ΣdeltaTotal）、三守卫原文（delta=0「调整量不可
  为 0」/ 击穿可用「调整后可用库存为负」/ 幽灵行「仅可调整产
  生过流水的库存」）、跨租户行 404「库存行不存在」。WP-03 卷
  至此 **12 条 = 全转 11 + 部分转 1（011）**，共 12 场景。
- **守卫夹具登记（DbTool 写例外，同 TC-WP06-005 授信先例）**：
  幽灵行与他租户行 REST 不可造景（上架必落流水 / 种子单租户），
  按 Backend §36.3 接法经 `lib/db.ts` 直落**零量**行触发守卫——
  调整必被拒、永不入账，场景内即落即清（DELETE 收尾）。夹具
  函数与纪律边界写在 lib/db.ts 注释；008 的调整动作与全部断言
  100% 走 REST，不构成对任何端点的冒充覆盖。
- **回读全切换 REST（B4 坐标例外销项）**：账本行 → 库位库存
  列表、流水 → 库存流水列表、盘点行 → 盘点单详情（端点见
  backend/README §35/§36），wp03 step 的 DbTool **只读**解析
  已全部退役（`inventoryRows` / `inventoryTransactions` /
  `stocktakeLines` 在 wp03 不再引用），断言口径逐条不变、切
  换后全卷复跑绿。DbTool 在本卷仅余 008 的守卫夹具（见上）。
- **TC-WP03-011 处置出仓腿维持登记（不可达，原因定案）**：
  第 25 轮复核服务层实物——`InventoryService.disposeDefective`
  存在但**无任何生产调用方**（仅 DefectiveFlowTest 单测调用）；
  退件单据层 `DefectiveDisposition` 枚举只有 NONE /
  PUTAWAY_DEFECTIVE / DESTROY，**无「退回/转售」处置项**；
  三端控制器无次品处置出仓端点。故 DEFECTIVE_DISPOSE 流水经
  REST 不可达，本轮维持部分转登记，待 Backend 在单据层补
  处置出仓路径后补转；不以服务层单测冒充 REST 覆盖。
- **wp06-005 DbTool 步超时口径补齐**：TC-WP06-005 的授信两步
  （DbTool 冷启 JVM）此前用 Cucumber 默认 5s，第 23/24/25 轮
  三度在全套负载下超时（环境现象、非产品缺陷；B4 已为 wp03
  同类步立 90s 口径）——本轮为 wp06-005 两步补齐 `{timeout:
  90_000}`，断言口径不变。
- **目录/列表端点抽验（第 25 轮任务二）**：临时探针（复验后
  删除、不入基线）真服务严格模式 23 项全过：OMP 入库单列表
  （无筛选/状态/客户筛选/分页不重叠/size=201 回 400/DbTool
  他租户行直落后 total 不变不泄露）、WMS 库位库存（分列合
  计与库存汇总端点三口径勾稽 + 行恒等式 + 缺参 400 + 不存
  在仓空集）、WMS 流水（productId/docNo/type 筛选一致性 +
  缺参 400）、产品目录两端（种子三产品在册/客户筛选/OMP
  不存在客户 404/WMS 范围外客户空列/不存在仓 404）、库位
  目录（系统虚拟库位在册且 code=Virtual_Location、种子库位
  代码与库区类型、不存在仓 404、缺参 400）。结论见 QA 第
  25 轮报告。

### WP-03 卷收官补转注记（2026-12-08，P0007/D0010 处置新面）

- **TC-WP03-011 末腿补转销项（WP-03 卷 12/12 全转）**：P0007
  裁定落地（D0010，backend/README §42，契约 WMS v1.0.15）新增
  次品弃置单生产链——申请（二次确认 + 去向必填）→ 审批 →
  执行（`InventoryService.disposeDefective` 出仓落
  DEFECTIVE_DISPOSE 流水，单据号 = 弃置单 DSP 号）+ 弃置费用单
  号回填。011 场景末段改走该真实 REST 全链：未确认申请回
  DESTRUCTION_APPROVAL_REQUIRED 原文、审批后流水相对基线
  +1 笔 / ΣdeltaTotal −1 且来源单号 = 弃置单号、次品总量净增
  由 +2 回落 +1。**WP-03 卷至此 12 条 = 全转 12 + 部分转 0**，
  第 25 轮「处置出仓腿维持登记」自此销项。
- **处置新面立卷（wp03-disposition.feature，5 场景）**：处置
  新面非用例库既有条目，为 D0010 落地面的 QA 转化——① 配置
  面：内置三态（BRAND_NEW / REPAIR_RETURN / DISPOSE）的动作、
  适用部分、计费标识（无 / REPAIR_QTY / DISPOSED_QTY）与去向
  必填绑定逐项断言；自定义状态新增后回列（非内置/启用/绑定
  一致）、重复代码「已存在」、非法代码「大写蛇形」拦截；停用
  后 process-defective 解析回「已停用」、未知代码回「处置状态
  不存在」。② 自定义状态全链计费：隔离仓 + 隔离方案挂
  DISPOSITION_QTY 费用项（dispositionAction = 状态计费标识，
  单价 0.8）→ 退件 4 件次品以该状态处置 → 退件费用单恰 1 行、
  金额 3.2000（4 × 0.8，后端样板 DisposalBillingFactsTest 已钉
  口径；**金额断言仅限该处置计费项**，其余计费金额批准门不
  变）。③ 返修商家：去向缺失回「必须指定去向」、带去向执行
  后行留痕（defectiveDispositionCode=REPAIR_RETURN、
  dispositionDocNo 以 RPR 开头、dispositionDestination 原文）
  + 单据 PROCESSED + DEFECTIVE_IN 相对基线无新增（返修不入
  账反证）。④ 弃置链一（未入账）：DISPOSE 直执回「弃置须走
  二次确认」→ 销毁三段（申请 + 审批，复用 wp04 step）→ 行
  处置态回填 DISPOSE。⑤ 弃置链二（已入账）：正品行申请回
  「仅次品库存可弃置」；驳回后次品总量不变、已驳回单重复审批
  回 409 ILLEGAL_STATE_TRANSITION；再申请 1 件审批执行后
  DEFECTIVE_DISPOSE 相对基线 +1 笔 / −1。
- **D0010 连带修正（wp04 卷）**：process-defective 入参数据化
  （disposition 枚举 → dispositionCode）后，wp04 既有 step 同步
  修正——次品上架改经自定义状态 DEFECTIVE_STOCK（动作
  PUTAWAY_DEFECTIVE，幂等保证存在且启用；与 Backend 存量测试
  同口径承接）、行回读字段改 defectiveDispositionCode、
  TC-WP04-011 直执弃置改用 DISPOSE 且拦截文案更新为实现原文
  「弃置须走二次确认」。wp04 两场景断言口径不变（守卫/三段
  链/留痕），属接口入参变更的连带适配、非覆盖降级。
- **造数与代偿注记**：本包无 DbTool 夹具、无代偿——全部动作
  与断言走 REST。自定义处置状态为租户级配置（代码/计费标识
  带时间戳后缀，场景间不复用、不回滚：状态集本为运营可增配
  置，留存不影响其他场景的按代码解析口径）；计费场景隔离仓
  代码 AUTODSPWH 为场景自建仓（不在种子仓建目录）。
- **全套口径**：`./run-all.sh` 从零严格模式全套绿（API 21 例 +
  Cucumber 191 场景 / 2096 步，`AUTOMATION ALL PASS`）；基线
  186 场景只增不减（+5 处置新面场景，011 场景原地扩腿不增数）。

### B5 批次落地注记（2026-12-08）

- **条数勾稽**：规划估数 41 条系高估。用例库原文（WP-07 章节 +
  「按 WP 分组用例数」表）核对：本卷实有 **25 条**（TC-WP07-001~025），
  与 B1~B4 同例更正（24→12 / 19→15 / 26→18 / 15→12，本批 41→25）。
  ★重点例 6 条：005、009、011、013、016、022。
- **落地形态（25 条逐条）**：
  - 全转 7 条：001（新建重叠拦截 + 改期重叠拦截；审核路径重叠校验为
    服务端纵深防御、新建已先行拦截，feature 注记）、002（2 场景：
    废弃二次确认流 + DELETE 405 / 停用 404 证无删除/停用；无生效方案
    下拉三客户对照 + 已审核方案挂项走更新路径状态不变）、003（加/减/乘
    三型接受 + 非法枚举 400 + 同项双方案调整互不影响）、005★（预览
    effectiveMultiplier=0.012 与 displayText 明示 + 未确认拦截文案含
    「实际倍率 ×0.012」+ 确认后 adjustmentConfirmed=true）、014（绑定
    GOFO 时 USPS 单无行、改绑 USPS 后新单有行；绑定在费用项级维护）、
    016★（已过期时段方案经今日单据计费解析落 EXPIRED + PLAN_EXPIRED
    未处理预警 + 费用单显式 UNBILLED 且零应收行，无「已审核却未计费」
    分裂）、017（缩短止日未确认拦截、文案含定案影响提示、确认后生效）。
  - 结构转 7 条（金额批准门，只断行存在性/计费量/落档/痕迹）：
    004（加/减双行同单落账、两行计费量均为全量 10；预期 15.0000/
    8.0000/合计 23.0000 待黄金批准钉入）、006（0.45kg 产品以件数构造
    0.99/3.97/9.92/29.76/59.5/119.05 lb 内点票重，六档依次命中
    (0,1]/(1,4]/(4,10]/(10,30]/(30,60]/(60,120]；档价待批）、007
    （MAX_SKU_WEIGHT_LB>50 条件：60lb 级重单有附加行、轻单无行）、
    008（CHANNEL_TYPE=UPLOAD_LABEL 条件：自有面单单双行、仓库面单
    单仅基础行）、009★（50×50×50cm/0.45kg 产品：体积重口径计费量
    55.1lb 级落 (50,70] 且痕迹含「体积重取大，除数 5000」口径；实重
    口径对照落 (0,1]）、015（BOX_QTY + ARRIVAL_TYPE 条件：同方式两单
    计费量同为 2 且痕迹含条件字段、EXPRESS_PARCEL 单无行——构成可
    解释）、022★（category=PACKAGING 建项 400 拒绝；种子方案试算行
    kind 恰为 OPERATION_FEE/FREIGHT/FUEL、实扣费用单无包材行）。
  - 部分转 3 条：011★（配置腿全转：CONTAINER_NO 死规则 400 文案含
    「死规则」；ARRIVAL_TYPE+LOADING_TYPE 双条件合法组合可存；触发腿
    以 ARRIVAL_TYPE 整柜/散货两单对照全转。**装柜方式触发腿未转**：
    InboundOrder.LoadingType 域内存在，但 OMS 建单 DTO 与全部 REST
    面均无 loadingType 录入字段、无 setter，任何单据无法携带该事实
    → 缺口登记①）、013★（无凭证腿全转：退件处理费行计费量=清点量 3、
    换标费行不存在或计费量=0；**有凭证计费腿未转**：BillingFactsFactory
    .forReturn 硬编码 relabelQty(0)/hasRelabelWork(false)，单据模型尚无
    换标作业记录落点，待 WP-10 工作站接入 → 缺口登记②）、023（REST 腿
    全转：种子触发事件在册、处理后新过账重新落 1 条、未处理期间第二
    次过账不重复、客户三无 BALANCE 事件；**设值腿未转**：预警余额无
    REST 设置面（建客户 DTO 无 warningBalance 字段、种子经实体直设）
    → 缺口登记③；OMS 首页弹窗/红标呈现腿属 B10 UI 卷）。
  - 跨卷/已覆盖登记 2 条：010（原文即物流费侧体积重探针，属 WP-08
    卷，留 B6 跨卷转化，不在 B5 重复造场景）、012（结构面已由
    wp05-012 落地：转运出库 feeTraceNote 基数含实际换标件数；
    $2.00 金额待黄金批准后随 B6/B7 钉入）。
  - 未转 6 条（REST 端点缺口，退回 Backend）：018/019/020/021 仓租
    全卷——方案仓租表无保存/查询端点（RentService 仅服务层）、仓租
    日结为 11:00 定时任务且调度总开关默认关、ops 面仅 claim-expiry
    一个手动触发口 → 缺口登记④（需仓租表端点 + 仓租日结手动触发
    端点）；024 授信到期——CustomerCreditService 仅服务层、授信行无
    任何 REST 读写端点、到期清零 00:10 定时任务无 ops 触发口 →
    缺口登记⑤（wp06-005 经 DbTool 直写授信行是夹具操作，不构成
    REST 覆盖）；025 全局计费设置——BillingSettingsService 仅服务
    层、无设置 REST 控制器，前置计费开关/名单不可经 REST 维护 →
    缺口登记⑥。
- **造数与污染纪律**：单据计费场景一律自建隔离仓库 + 场景方案
  （与种子方案不同仓不重叠），不在种子仓新建库区/库位；演示客户
  可下单额度由场景内「充值 1000 + 运营审核」步自理，023 场景置于
  全部充值场景之前以保种子预警触发前提（预警余额 200 > 当前可下单
  金额）；wp07 文件名序最后执行，其过账不伤同轮其他卷，跨轮污染
  由 run-all 的 DB reset 清除。006 的 lb 档以 0.45kg 产品件数构造
  内点票重（避开 kg→lb 换算的档界精度风险），档界命中机制不变。
- **step/调用层增量**：`lib/api-client.ts` 新增 WP-07 共享调用
  （方案 CRUD/审核/废弃/改期/挂项/调整预览/无方案客户下拉、费用项
  CRUD、费用单详情、试算、预警列表/处理、充值提交/审核、DELETE
  探针、全字段出库建单）；`wp07.steps.ts` 费用项以参数表驱动
  （category/calcVariable/pricingMode/tiers/condition(s)/
  applicableChannels），通用拦截断言复用 wp05 的 attemptResult 通道。

### 第 26 轮补转收官注记（2026-12-08，WP-07 卷）

计费侧端点补齐包（backend/README §39，契约 OMP v1.0.10 / OMS
v1.0.10）落地后，B5 登记的缺口①③④⑤⑥全部 REST 可达，本轮逐腿
补转（接法 §39.4），新增 8 场景（wp07 卷 20 → 28 场景），缺口
登记逐项销项：

- **① TC-WP07-011 装柜方式触发腿销项**：OMS 建单带 loadingType
  （PALLETIZED 打板单命中 ARRIVAL_TYPE+LOADING_TYPE 双条件费用项、
  FLOOR_LOADED 地堆单不命中、省略录入单 loadingType=null 且条件
  不命中——null 不命中的反面对照成立）；建单回执装柜方式逐单回读。
  011 至此全转（配置腿 + 到仓腿 + 装柜腿）。
- **③ TC-WP07-023 设值腿销项**：预警余额经 REST 设 999999 → 客户
  详情回读 → 过账（种子仓出库）落 BALANCE 预警且文案含新阈值；
  REST 清除（传 null）→ 回读为空 → 再过账不触发；场景末恢复种子
  阈值 200。023 的 REST 面至此全转（OMS 首页弹窗/红标呈现腿仍属
  B10 UI 卷，不在本卷 REST 口径内）。
- **④ TC-WP07-018~021 仓租四条销项（新转）**：018（未配表查询
  404 明示 → 保存仅 12 月费率回缺月报警 11 条、首条含「缺 1 月
  费率/禁止静默 0」→ 回读勾稽 → 2027-01 触发日结，缺月仓租单
  BILLED、总额 0、痕迹标注缺月原因）；019（缩比费率档逐日触发：
  库龄 1/2/3/4 天逐日出单、痕迹档费率 0/0.5/0.65/0.75 逐日递进、
  同日复触发 createdCount=0 幂等；逐日金额受黄金批准门未断）；
  020（免仓期档内触发：仓租单生成、总额 0、状态 BILLED 已计费
  未出账）；021（明细四要素：痕迹表头仓租日期与触发日一致、库存
  类型/计算单位/计费体积合计 0.01 CBM 与批次实计体积同源勾稽）。
  触发口径注记：日结为租户级全量生成，场景断言以本仓本方案单据
  恰 1 张 + 生成数下限（≥1）与复触发归零（=0）组合钉死，不受同日
  其他已配表方案同源生成影响；批次日期经库位库存列表回读锚定。
- **⑤ TC-WP07-024 销项（新转）**：授信行 REST 读写（USD 过期行/
  EUR 未过期行回读勾稽）→ ops 到期清零触发（清零数 ≥1）→ 过期行
  额度归零且到期日清空、未过期行不动 → 复触发清零数 =0 幂等；
  场景末复位 EUR 行为 0。**连带切换**：wp06-005 两支运行时授信
  step 由 DbTool 直写切换为同一 REST 端点（复位以额度 0 覆盖行
  实现——REST 无删除端点，可下单口径等价；到期日同钉
  2027-12-31），第 25 轮为其所立的 DbTool 90s 超时口径随之作废；
  lib/db.ts 的 setCustomerCreditLimit 退役（无调用方，注释留痕）。
- **⑥ TC-WP07-025 销项（新转）**：计费设置 REST 读写（默认关/
  名单空回读 → 设开关名单回读 → 收尾关停回读）+ 前置计费行为
  三腿：关时收货完成费用单数 0、上架后 1；开且名单内收货完成
  即 1、上架后仍 1（不重单不重扣）；开且名单外收货完成 0、
  上架后 1（不前置）。
- **WP-07 卷 25 条收官勾稽**：全转 14（001/002/003/005/011/014/
  016/017/018/020/021/023/024/025）+ 结构转 8（004/006/007/008/
  009/015/019/022，金额受黄金数据集批准门）+ 部分转 1（013：无
  凭证腿全转，有凭证腿缺口②维持登记——换标作业记录落点待 WP-10
  工作站接入）+ 跨卷/已覆盖登记 2（010 留 B6、012 已由 wp05-012
  覆盖结构）。B5 缺口登记仅余②一项。
- **step/调用层增量**：`lib/api-client.ts` 新增计费缺口面调用
  （客户详情/预警余额/授信读写/到期触发/仓租表保存查询/日结
  触发/计费设置读写）；`wp07.steps.ts` 的 stockIn 拆出
  stockInUntilReceived 分段（收货完成时点断言面）并支持
  loadingType 录入；新增 `wp07-gaps.steps.ts` 承载本轮全部新
  step；world 增 wp07LastInbound/wp07BatchDate/wp07RentCreated/
  wp07CreditCleared。

### B6 批次落地注记（2026-12-08，WP-08 卷）

- **条数勾稽更正**：本表原规划 B6 为 59 条，系估数（含跨卷引用
  口径）；用例库原文核对：WP-08 卷实有 **41 条** = TC-WP08-001~028
  （主卷，★重点 7 条：007/009/012/015/018/022/024）+ TC-WP08-029~041
  （机制版扩展例，用例库文末 WP-08 机制节）。另 TC-WP07-010（物流费
  侧体积重探针）按 B5 登记跨卷落在本批。**B6 实际范围 = 41 + 1 条**。
- **落地勾稽（21 场景）**：全转 5（009★ 模板快照隔离/同步状态/
  一键同步、010 段表导入整文件原子回滚+覆盖二次确认、011 段界
  归一化不连续拦截、017 首段落段明示、025 calcFuel 前置校验）+
  结构转 3（002 续重构成试算+实扣双腿、004 拆包裹按包裹构成、
  005 分包两箱落段构成；金额受黄金数据集批准门，只断痕迹构成）+
  跨卷结构转 1（TC-WP07-010 体积重 25 → 计费重 25 → 落段探针）+
  部分转 12（003 体积重落段腿、007★ 空行报警腿、008 哨兵行保存腿、
  013 进位配置回读腿、016 英制建置腿、019 四件建置顺序腿、021
  FedEx 两线段表建置腿、027 OMP 试算+实扣两方腿、028 快速导入腿、
  034/035 日期窗保存腿、038 费率表配置腿）+ **未转 21**（001、006、
  012★、014、015★、018★、020、022★、023、024★、026、029~033、
  036、037、039、040、041——全部卡在下述端点缺口，不硬凑）。
- **B6 缺口登记（退回后端补端点，QA 不改业务代码）**：
  ① **方案↔物流费关联无 REST 端点**——`FreightService.attachToPlan`
  仅服务层，OMP 契约与 `FreightController` 均无关联操作；计算只遍历
  方案已关联物流费（`FreightCalculationService` 按 planId 查
  planFreight）。后果：凡需「场景自建物流费 + 关联场景方案 + 试算/
  实扣」的计算路径全部不可达——未转 21 条的主因，及部分转 12 条的
  行为/命中腿（003 的 0 元分区价、007★/008 命中、013 行为、016/019
  命中、021 挂方案、034/035/038 行为、036/037 互斥行为、039 历史
  不漂移、040/041 税费行为）。种子方案只挂种子物流费，故种子试算/
  实扣路径（002/004/005/027/TC-WP07-010）不受影响。
  ② **分区参数无 REST 端点**——`FreightService.saveZoneParam` 仅服务
  层；公式型（FORMULA）与首续重（FIRST_CONTINUED）的分区参数
  B/P/M/F0/P 无任何 REST 写入面，029~033 的配置面本身不可达
  （其计算腿同缺口①）。
  ③ **OMS 侧试算端点缺失**——OMS 契约无试算操作，027 的 OMS 试算
  腿不可达。
  另注记两处 REST 面现状（非缺口，场景已按现状口径落地）：
  物流费无列表端点、附加费无回读端点（保存回执 `{freight,
  affectedPlanCodes}` 为唯一确认面）；快速导入的分隔符多样性经
  REST 控制器拼行后不可达（控制器以逗号拼行，分隔符兼容为服务层
  口径，028 按「成功 + 格式错误行定位」两腿落地）。
- **观察项（留总控裁量）**：同步状态比对为结构面口径
  （`FreightService.syncStatus` 实测：方式/除数/进位/触发模式/单位/
  分区行数/段数），**纯段价变化不触发未同步提示**——009 场景以
  「改价 + 增段」的结构漂移触发 OUT_OF_SYNC，改价快照隔离腿单独
  断言。用例原文为「可提示」（permissive），暂不立缺口；段价级
  漂移提示是否需要，请总控裁量。
- **step/调用层增量**：`lib/api-client.ts` 新增物流费配置面调用
  （分区方案保存/快速导入/行回读、模板保存/详情/段表导入、物流费
  直建/从模板生成/详情/分区行替换/段表回读/段表导入/同步状态/
  一键同步、附加费保存、燃油费率表建表/追加/列表）；新增
  `wp08.steps.ts`（含种子仓出库全链与种子产品补货上架 helper）；
  world 增 wp08Schemes/wp08Templates/wp08Freights/wp08Result/
  wp08Trial/wp08Bands/wp08OrderIds/wp08FeeDoc/wp08FuelTableId。
  本批无 DbTool 使用。

### 第 27 轮补转收官注记（2026-12-08，WP-08 卷）

- **前置销项**：B6 缺口①②③已随物流费端点补齐包落地（backend/README
  §40，契约 OMP v1.0.11 / OMS v1.0.11 / WMS v1.0.14）：方案↔物流费
  挂载 POST/GET/DELETE `/api/omp/pricing-plans/{id}/freights`、分区
  参数 POST `/api/omp/freights/{id}/zone-params` 与模板侧同名端点、
  OMS 试算 POST `/api/oms/billing/trial`、物流费列表与附加费回读。
  B6 注记中「物流费无列表端点、附加费无回读端点」的现状注记一并
  销项。本轮按 §40.5 造景口径补转：场景自建隔离仓库 + 场景方案
  （演示客户、已审核、宽有效期），配置面对象全部场景内自建，物流费
  经挂载端点挂到场景方案后走 OMP 试算 / OMS 试算 / 隔离仓实扣链
  断言；029~033 先经 zone-params 端点配参。
- **补转勾稽（+31 场景，wp08 feature 共 52 场景）**：
  - 未转 21 条全部转化：全转 9（006 分区优先级、018★ 一方案多物流
    费+跨仓跨方案共挂+解绑、023 按票固定附加费、024★ 地址区分附加
    费、036 互斥取大、037 互斥优先级、039 燃油费率快照防漂移、040
    税费三基数、041 省州表+回退留痕）+ 结构转 12（001 辰狮双票、
    012★ 盎司带、014 盎司带回归、015★ 带表小数位、020 鲸达通四票、
    022★ 燃油基数口径、026 组合计算、029 公式型、030 公式最低收费
    （相对关系）、031 首续重、032 首续重边界（相对关系）、033 公式
    型模板参数+实扣）。
  - 部分转 12 条中 11 条行为/命中腿补齐：003（0 元分区价腿→整条
    结构转）、007★（命中腿→全转）、008（命中腿→全转）、013（进位
    行为腿→全转）、016（命中腿→全转）、019（命中腿→全转）、021
    （挂方案腿→全转）、027（OMS 试算腿+他人客户 403→全转）、034
    （行为腿→全转）、035（行为腿→全转）、038（快照行为腿→全转）。
  - 028 维持部分转：分隔符多样性经 REST 控制器拼行后不可达
    （控制器以逗号拼行），为 REST 垫片限制，非端点缺口，不在本轮
    销项范围。
  - **WP-08 卷 41 条最终勾稽：全转 24 + 结构转 16 + 部分转 1
    （028）+ 未转 0**；另跨卷 TC-WP07-010 结构转（不变）。
- **观察项确认（同步状态）**：按 backend/README §40.2 定案维持
  B6 现口径——同步比对为结构面粒度，纯段价变化不提示未同步；
  009 场景不改动。本轮确认知悉，不立新缺口。
- **本轮实测注记（非缺陷，登记备查）**：
  ① 无段表的 BAND_TOTAL 物流费试算返回空行集——物流费行不出、
  固定附加费/燃油/税费行亦不出（首跑实测 lines=[]）；场景直建物流
  费须配段表方有计算面。此形态是否应给「无段表」警告留痕，请总控
  裁量（本轮按造景纪律处理：直建物流费一律配单段）。
  ② 试算痕迹与实扣费用单痕迹的计费重打印精度不一致（试算打印
  原始值如 `计费重 4`、实扣打印 3 位小数 `计费重 4.000`；LB 试算
  打印 6 位小数原始换算值如 1.000899，落段比较按 3 位小数量级
  执行——001/012/015 锚点行为均成立）。属留痕格式面，不影响金额
  与落档，登记备查。
  ③ B6 建置口径的 FedEx 分区段（Z8=10000-29999）不覆盖用例锚点
  30301→Z8（B6 仅建置未跑命中，未暴露）；本轮造景按锚点取
  Z8=10000-39999，命中成立。
  ④ 实扣腿与 D0007 提交门的资源交互：多场景累计实扣会耗尽演示
  客户可下单金额，后段实扣场景曾被提交门拦截（试算 11.0000 >
  可下单 9.900000）；造景纪律——实扣腿物流费段价取最小值（价 1），
  本轮四条实扣腿（023/024/033/039）合计实扣约 22.6 USD，全套从零
  复跑无再发。
- **step/调用层增量**：`lib/api-client.ts` 新增 §40 端点方法
  （attachPlanFreight/listPlanFreights/detachPlanFreight、模板/物流
  费 zone-params 保存与回读、listFreights/listFreightSurcharges、
  omsTrialOutbound）；新增 `wp08-gaps.steps.ts`（隔离仓+场景方案
  造景、挂载/解绑、分区参数、附加费补充形态、外挂费率表别名、
  隔离仓试算/实扣与费用单断言）；world 增 wp08WarehouseId/
  wp08WarehouseId2/wp08LocationId/wp08Plans/wp08FuelTables/
  wp08OmsTrialAttempt/wp08PrevFreightAmount。本批无 DbTool 使用。
- **金额门不变**：结构转各条的试算/实扣金额仍待机制版黄金数据集
  批准后另批钉入；本轮新钉的仅为场景自设输入在痕迹/回读中的回显
  （段价/参数/费率/固定附加费金额，配置回读口径）与相对关系
  （030/032 的保底/越界金额递增）。

### B7 批次落地注记（2026-12-08，WP-09 卷）

- **条数勾稽更正**：本表原规划 B7 为 20 条，系估数；用例库 WP-09
  章节实有 **15 条**（TC-WP09-001~015，「按 WP 分组用例数」表同为
  15），按实有条数转化，差额 5 条为规划估数偏差（同 B1~B6 先例）。
  **B7 实际范围 = 15 条，落地 15 场景**（`wp09-billing-closeout.feature`）。
- **逐条勾稽**：全转 11（002 续重锚结构+恒等、003 账单全生命周期+
  废弃回滚+重复确认 409 拦截、004★ 核销同步 OMS 两段对账、006 导出
  双分支、009 成本双面单结构勾稽、010★ 无应付显性未计、011 无方案
  显性 UNBILLED、012 D0008 舍入恒等、013 流水链复算+双端逐项一致、
  014 仓租单节奏结构、015 任务中心双类型+重计双分支）+ 结构转 1
  （001★ 一单到底：隔离仓场景方案自建入库费/出库费/物流费同链，
  试算=实扣=扣减三方恒等；90210 金额锚待黄金批准）+ 部分转 3
  （005 按勾选生成 REST 面全转、日期选择器「选择今日」页面腿无
  REST 面留 B10；007 充值全链全转、OCR 识别本身无 REST 面登记
  缺口；008 调整全链全转、操作日志查询无 REST 面登记缺口）。
  **WP-09 卷 15 条 = 全转 11 + 结构转 1 + 部分转 3 + 未转 0**。
- **收口恒等口径（本卷断言核心）**：计费金额受黄金数据集批准门
  只写结构与恒等，不钉试算/实扣绝对金额；钉死的是——试算总额 =
  费用单结算金额 = |FEE_CHARGE 流水|（001/002）、行金额 ≤4 位小数
  且 Σ行 = 显示总额 = 结算金额 = 实扣额（012，D0008）、账单总额 =
  所含费用单结算之和且账期 = 各单业务日期 min~max（005）、核销金额
  与 writeOffState 在 OMS 列表与 OMP 详情逐项一致（004）、余额流水
  末三笔（充值/扣费/调整）逐笔 balanceAfter 可复算且 OMS/OMP 流水
  全表逐项一致（013）、调整金额出账前不扣余额、出账时经
  ADJUSTMENT_CHARGE 一次合并过账（008）。场景自设输入（段价/费率/
  调整额/核销额/充值额）为配置输入，其回显与增量照常断言。
- **B7 缺口登记（QA 不改业务代码）**：
  ① TC-WP09-005 日期选择器「选择今日」腿：账单生成弹窗的日期交互
  为页面行为，REST 仅有按勾选生成面——留 B10 页面卷补转。
  ② TC-WP09-007 OCR 识别腿：充值凭证 OCR 在页面/外部服务侧完成，
  无识别 REST 面；「识别结果可更正」的业务腿已由更正端点覆盖
  （错额 100 → 更正 120 → 按更正值入账）。
  ③ TC-WP09-008 操作日志腿：费用单调整的审计日志仅服务层落库
  （AuditService），OMP 契约无审计日志查询端点，REST 不可达——
  如需页面外核验，退回 Backend 评估补查询端点（低优先）。
  **【B8/B9 补转销项（2026-12-08）】**审计查询端点已随 OMS 账号/
  角色管理 REST 面补齐包落地（backend/README §41，OMP v1.0.12），
  本腿已在 wp09 场景末尾以审计查询端点回读 FEE_DOCUMENT_ADJUSTED
  留痕补转，008 转全转（见 B8/B9 补转落地注记）。
- **本轮实测注记（非缺陷，登记备查）**：
  ① FEE_CHARGE 流水 `refId` 在部分过账路径为空（如出库完成路径
  落账的流水 refId=null），`refDocNo`（费用单号）恒有值且为服务层
  过账幂等键——台账与费用单的关联以 refDocNo 为准，本卷
  feeChargeFlow 已按此关联；refId 空值请总控转 Backend 评估是否
  统一补齐（S4 观察，不影响金额与落档）。
  ② 状态机拦截的 HTTP 口径：重复确认、已核销后超额核销均回
  **409 ILLEGAL_STATE_TRANSITION**（非 400），场景按实测钉 409。
  ③ ADJUSTMENT_CHARGE 流水关联对象为账单（refId=账单 id、
  refDocNo=账单号），非费用单——008 按账单号关联断言。
  ④ 015「补方案后重计」腿改在 WP-09 隔离仓内自建：种子仓客户三
  应收方案时段已被 B5 各场景占满（2026-03/05/07/08/10/11 月，
  且重叠校验含未审核单），隔离仓内客户三无任何方案、口径等价
  且互不污染；011 的 UNBILLED 成因经核为业务日期（今日）无生效
  方案（WP07-P017 最终有效期缩至 2026-11-30，不覆盖今日）。
- **step/调用层增量**：`lib/api-client.ts` 新增 WP-09 收口面调用
  （billableDocuments/createBill/listBillsOmp/getBill/billDocuments/
  auditBill/writeOffBill/discardBill/exportBill、OMS bills 列表与
  confirm、fee-documents detail/list/adjustments/recalculate、
  tasks 列表/详情、recharges correct/reject、OMP/OMS balances 与
  flows）；新增 `wp09.steps.ts`（隔离仓+场景方案造景、隔离仓/种子
  仓出入库全链、试算同源断言、账单全链、充值全链、调整、成本双
  面、流水链、仓租触发、重计任务）；world 增 wp09WarehouseId/
  wp09LocationId/wp09Plans/wp09Freights/wp09Products/wp09Dims/
  wp09InboundFeeDoc/wp09OutboundFeeDoc/wp09Trial/wp09Bills/
  wp09BillResult/wp09BalanceBase/wp09Recharges/wp09Serials/
  wp09RechargeResult/wp09Task/wp09RentDate。本批无 DbTool 使用。
- **金额门不变**：001/002 的金额锚（90210 锚、35kg 续重锚）、005
  分类合计金额、009 成本金额、014 仓租金额，待机制版黄金数据集
  v0.1.0 批准后另批钉入。

### B8 批次落地注记（2026-12-08，WP-01 卷）

- **条数勾稽更正**：本表原规划 B8 为 23 条，系估数；用例库 WP-01
  章节实有 **16 条**（TC-WP01-001~016，「按 WP 分组用例数」表同为
  16），按实有条数转化，差额 7 条为规划估数偏差（同 B1~B7 先例）。
  **B8 实际范围 = 16 条，落地 14 场景**（`wp01-platform.feature`）。
- **逐条勾稽**：全转 4（005★ 菜单隐藏≠权限：无库存菜单子账号直链
  报表 403 原文钉死、有菜单含按钮级授予 OMS-2.4.1 与管理员可达；
  007★ 子账号个人中心回显本人邮箱/电话、与管理员本人回显对照；
  010★ 客户停用：旧令牌 /me 403 ACCOUNT_DISABLED + 停用原文
  （用例口径「会话刷新即失效且须有明确提示」——领星静默掉线为缺陷、
  复刻侧修正为显性拒绝，非 401 静默失效，接手轮按用例语义校准）、
  正确密码登录 403 ACCOUNT_DISABLED
  原文钉死、错密只报 401 AUTH_FAILED 不泄露停用；013 多币种 EUR：
  EUR 仓币种原生落库 + EUR 授信行 + EUR 仓方案建审通过三腿）
  + 部分转 5（001★ 权限树枚举：OMP/WMS 两树经平台角色创建级联展开
  钉死 418/509 计数、OMP-1 单父级展开 35 含按钮级后代不越树、角色名
  重复 409；OMS 树 348 无角色/目录 REST 面缺口；004★ 子账号仓库范围
  收窄：效果经 /me 全量断言——仓库集 2→1、角色权限与客户视图不变，
  设置动作面无端点以夹具代偿，在库总数/SKU/资产三腿聚合面未暴露
  缺口；006 子账号下单：服务端守卫腿全转——无权限 403 原文钉死、
  有创建节点 OMS-2.3.1 可建草稿，菜单/直链/卡片三腿 UI 面留 B10；
  012 客户代码唯一：系统生成代码互异 + 格式 5PAE 序 + 管理员账号
  重复 409，软删后不复用腿因软删无 REST 端点缺口；015 操作日志腿：
  建客户/状态变更/授信设置/到期清零四动作经 DbTool 只读回读
  platform_audit_log 核对，预警记录腿已由 TC-WP07-023 落地不重复）
  + 未转 7（002 员工数据范围三维、003 子账号建号校验、008 子账号
  密码重置链、009 OMP→OMS SSO、011 员工禁用与单据接管、014 汇率/
  品牌/公告设置、016 平台维度与密钥不回显——均为服务层独有、
  无 REST 面，见缺口登记）。
  **WP-01 卷 16 条 = 全转 4 + 部分转 5 + 未转 7**。
- **子账号夹具口径（本卷造数核心）**：OMS 子账号/角色管理无 REST
  端点，`lib/db.ts` 新增 WP-01 夹具组（与 TC-WP06-005 授信行、
  TC-WP03-008 守卫夹具、QA 第 24 轮转运子账号同先例）：oms_role +
  oms_role_menu_permissions、oms_account（密码哈希复制该客户管理员
  行——子账号与管理员同演示口令，登录走 loginOms 真实链路）、
  oms_trusted_device（种子设备）、oms_account_warehouses；隔离客户
  管理员口令取演示口令同值以保证复制哈希可登录。夹具只负责「有
  这样一个子账号」，登录与全部断言走 REST，不构成子账号管理的
  REST 覆盖；场景结束 After 钩子逐条删夹具行。种子客户二停用腿
  带 After 恢复（ACTIVE + 令牌缓存失效，wp06 同纪律）。
- **B8 缺口登记（QA 不改业务代码，退回对象 = 总控转 Backend 评估）**：
  ① OMS 权限树（348 节点）无枚举/角色 REST 面：001 的 OMS 树计数
  无法黑盒钉死（目录代码由 permission-catalog.tsv 生成、OMS 角色
  管理仅服务层）——如需全量钉死，评估补 OMS 角色/目录查询端点。
  ② OMS 账号管理整面无 REST：子账号建号（含 003 角色不能为空
  校验）、仓库范围设置（004 设置腿）、密码重置（008）、员工数据
  范围（002，OMP 侧 updateDataScope）、员工禁用（011）均仅服务
  层——属同一缺口簇，建议按「OMS 子账号/角色管理 REST 面」整包
  评估（与总控台账「OMS 子账号/角色管理 REST 面」候选包同源）。
  ③ SSO 跳转（009，ssoLogin 仅服务层）：OMP 端无 SSO 发起端点。
  ④ 系统设置面（014，汇率/品牌/公告 SystemSettingService 仅服务
  层）与平台/店铺面（016，SourcePlatform/Store 仅服务层）无 REST。
  ⑤ 客户软删（012 复用腿）仅服务层 softDeleteCustomer，无端点；
  复刻口径已定（软删不释放代码、序号单调），待端点后补转。
  ⑥ 审计日志无查询端点（015）：本卷以 DbTool 只读回读代偿
  （B4 先例），与 TC-WP09-008 登记的同一缺口合并跟踪。
  ⑦ 004 的在库总数/SKU 数/资产估值聚合（OmsScopedStockService）
  未暴露 REST，收窄对三者的影响面暂不可黑盒验证。
- **本轮实测注记（非缺陷，登记备查）**：
  ① 权限目录代码为位置编码：目录 TSV 解析实测 OMP 418（一级 15/
  二级 58/按钮 345）、WMS 509（14/75/420）、OMS 348（17/50/281），
  与用例库枚举口径一致；角色创建按代码级联展开（入参为中文名时
  按自由字符串保存的骨架宽容不在断言内）。
  ② 重复类拦截 HTTP 口径为 **409**（DUPLICATE_CODE /
  ILLEGAL_STATE_TRANSITION 均映射 CONFLICT），场景按实测钉 409。
  ③ 客户代码为系统生成（建客户入参无代码字段），012 原文「以
  已存在代码新建被拒」在复刻口径下不可表达，已按可达腿转化并
  在 feature 头注登记。
  ④ 管理员账号重复文案为「OMS 管理员账号已存在： <账号>」（带
  账号后缀），断言按「文案含」口径；005/006 的权限拦截文案无
  后缀、按原文全等钉死。
- **step/调用层增量**：`lib/api-client.ts` 新增 WP-01 面调用
  （createPlatformRole/createCustomer/omsProfile/omsReportStock/
  omsMe/omsMeWithToken/omsLoginRaw）；`lib/db.ts` 新增 WP-01 夹具
  组（seedAdminPasswordHash/insertOmsRoleFixture/
  insertOmsSubAccountFixture/updateOmsSubAccountScope/
  deleteOmsSubAccountFixture/auditActionsFor）；新增
  `wp01.steps.ts`（14 场景）；world 增 wp01* 字段组。
- **金额门不变**：本卷无计费金额断言；013 只断言 EUR 授信行的
  存在性与币种，金额数值待机制版黄金数据集批准后另批钉入。

### B9 批次落地注记（2026-12-08，WP-02 卷）

- **条数勾稽更正**：本表原规划 B9 为 11 条，系估数；用例库 WP-02
  章实有 **TC-WP02-001~010 共 10 条**（用例库计数表 WP-02 行同为
  10）。**B9 实际范围 = 10 条，落地 8 场景**（`wp02-masterdata.feature`）。
- **逐条勾稽（10 条闭合）**：
  - 全转 1：007 入库预报单号三端同源（OMS 建单号 IB+流水 = OMP
    列表同号同 id = WMS 详情 order.docNo）。
  - 部分转 6：
    001 仓库编码唯一 + 停用——编码唯一（含停用仓同码再建 409
    DUPLICATE_CODE）、停用落库、OMP 全量列表含停用仓三腿全转；
    「停用仓不进业务下拉」为页面下拉面（留 B10），REST 无业务
    下拉端点（listBusinessWarehouses 仅服务层）；
    002 客户代码唯一 + 自动产物——代码唯一腿已由 TC-WP01-012
    落地不重复；API Key 产物腿以 DbTool 只读回读代偿（恰 1 行、
    四要素齐，secret 只断长度不出原文）；ceshi 不生成腿全转
    （新客户产品列表为空，规格 §4.1 显式决定不复刻系统测试产品）；
    003 产品 SKU 重复/删除/停用——重复建拦截全转；改码
    （updateProduct）/删除（deleteProduct）/停用（setRetired）
    仅服务层 → 缺口；
    004 产品审核流 + 客户内唯一——非免审 PENDING_REVIEW / 免审
    APPROVED 初始状态与 SKU 客户内唯一（D0006：同客户撞码 409、
    跨客户同码放行）全转；审核动作面（approveProduct/
    rejectProduct）与入库可选产品面（listApprovableForInbound
    无生产消费方、无 REST）→ 缺口；
    006 产品体积必填——建面逐项点名全转（全缺四项全点名、只缺
    高只点名 heightCm（高））；入库单导入逐行报错腿：三端无入库
    导入 REST 端点，且复刻口径下无体积产品不可存在（必填前移
    主数据建面、领星缺陷修正）→ 登记为口径转化；
    009 库区/库位类型与系统对象——区类型与库位映射（目录
    zoneType 回读 + 自建仓新建面）全转；「次品只能入次品区」入账
    守卫腿已由 TC-WP04-010（D-23-01）落地不重复；Virtual_Location
    目录在册（systemVirtual=true）全转；删除虚拟区/位
    （deleteZone/deleteLocation）与业务可选库位面
    （listLocationsForBusiness）仅服务层 → 缺口。
  - 未转 3（端点缺口）：005 组合产品（createComboProduct/expand
    仅服务层）、008 箱型主数据（BoxTypeService 无任何控制器）、
    010 店铺主数据（StoreService 无任何控制器，与 B8 缺口④的
    016 平台/店铺面同簇）。
- **B9 缺口登记（QA 不改业务代码，退回对象 = 总控转 Backend 评估）**：
  ① 产品管理动作面无 REST：update/delete/retire/approve/reject/
  combo 全仅服务层（ProductService/ProductGovernanceService）——
  003/004/005 三条的未达腿同簇，建议按「产品管理 REST 面」整包
  评估（含入库可选产品查询面）。
  ② 箱型主数据无控制器（008）：BoxTypeService 服务层完整
  （含被引用删除拦截、客户内条码唯一），补控制器即可达。
  ③ 店铺主数据无控制器（010）：StoreService 服务层完整
  （shopCode 不可改、ext_attrs、credentialRef 只存引用），与
  ①②同属「主数据 REST 面缺口簇」。
  ④ 仓库业务下拉面（listBusinessWarehouses）与库区/库位删除、
  业务可选库位面仅服务层（001/009 未达腿）。
  ⑤ 客户 API Key 查询面（listApiKeys）仅服务层（002，本卷以
  DbTool 只读回读代偿，B4/B8 先例）。
- **本轮实测注记（观察项，交总控裁量，非 QA 断言）**：
  ① **停用仓经 OMS 建入库单不被拦截**（探针实测回 200 建单
  成功）：用例 TC-WP02-001 口径为「停用仓不得进 OMS 建单页」，
  页面下拉过滤属前端面（B10 核），但 REST 建单面亦未校验仓库
  enabled——若口径要求服务端守卫，需 Backend 评估在入库建单面
  补 enabled 校验；本卷未把「不拦」钉成期望断言，仅登记。
  ② 重复类拦截 HTTP 口径与 B8 一致为 409（仓库编码/SKU 均
  DUPLICATE_CODE）；产品尺寸缺失为 400 VALIDATION_FAILED 且
  文案逐项点名缺失字段（中英对照），按实测钉死。
  ③ 新客户状态 PENDING_ACTIVATION 起，管理员登录回 403
  ACCOUNT_PENDING_ACTIVATION，OMP 激活（→ACTIVE）后方可登录
  （与 TC-WP01-010 的停用拦截同状态机）。
- **夹具注记（如实登记，不冒充 REST 覆盖）**：隔离客户管理员
  登录需设备信任——`lib/db.ts` 新增 WP-02 节：trustDeviceFor
  AdminAccount 补 oms_trusted_device 一行（与 WP-01 子账号夹具
  同先例，登录与断言全走 REST，After 钩子删行）；
  customerApiKeySummaries 为只读回读（secret 只取长度）。
- **step/调用层增量**：`lib/api-client.ts` 新增 WP-02 面调用
  （empPut/updateWarehouse/listWarehouses/omsProducts）；
  `lib/db.ts` 新增 WP-02 节（见上）；新增 `wp02.steps.ts`
  （8 场景）；world 增 wp02* 字段组。DbTool/登录链 step 沿
  90s 超时口径（B8 先例）。
- **金额门不变**：本卷无计费金额断言。

### B8/B9 补转落地注记（2026-12-08，WP-01 卷剩余腿 + TC-WP09-008 审计腿）

- **前置**：OMS 账号/角色管理 REST 面补齐包已合入 main（backend/README
  §41；契约 OMP v1.0.12 / OMS v1.0.12）——B8 缺口登记①②③⑤⑥ 的端点
  全部落地（权限树枚举、角色 CRUD、子账号管理/重置/仓库范围/启停、
  员工 data-scope/启停、客户软删、OMP 代管重置、SSO 发起、OMP 审计
  日志查询）。本批按 §41.5 接法逐条补转，`wp01-platform.feature`
  追加 **14 场景**（step 见 `wp01-followup.steps.ts`），wp09 的 008
  场景末尾补审计腿 1 步。Cucumber 累计 **200 场景 / 2112 步**
  （补转前 186 / 2010，只增不减）。
- **逐条勾稽（WP-01 卷，补转前 → 补转后）**：
  - 001 部分转 → **全转**：OMS 树腿改走 `GET /api/oms/permissions/tree`
    直断 total=348、L1/L2/L3=17/50/281、nodes 348、首节点 OMS-1
    （不再 DbTool 数表）；OMP/WMS 两树级联展开腿不变。
  - 002 未转 → **全转**：员工腿 = 建员工 → data-scope 两维设置 →
    回读生效且第三维不动 → 只设第三维 → 三维互不串扰（GET 回读
    断言）；OMS 腿 = 角色建置/详情回读 + 子账号绑定角色与仓库范围
    建号回读 + 账号列表。员工跨租户 404 腿在严格令牌模式下不可
    黑盒表达（令牌租户覆写 X-Tenant-Id，隔离由覆写机制本身承接；
    后端 MockMvc legacy 模式已覆盖），未硬凑。
  - 003 未转 → **全转**：不传 omsRoleId → 400 ROLE_REQUIRED
    「角色不能为空」原文钉死；账号重复 409 DUPLICATE_CODE；缺密码
    400 VALIDATION_FAILED；建号响应原文不含 passwordHash。密码
    独立腿：OMP 代管重置管理员密码后，子账号旧密码 begin 仍回
    VERIFICATION_REQUIRED（密码有效）、以新主密码登子账号 401
    AUTH_FAILED、管理员以新主密码 begin 回 MUST_CHANGE_PASSWORD。
  - 004 部分转 → **部分转（设置腿销项）**：设置动作改走
    `POST …/warehouse-scope` 真实 REST（响应 + 账号回读双断），
    收窄效果仍经子账号 /me 全量断言（仓库集 2→1、角色权限不变）；
    B8 的「夹具改范围行」代偿退役。在库总数/SKU 数/资产估值聚合
    （OmsScopedStockService）仍未暴露 REST——004 维持部分转的唯一
    剩余腿。
  - 008 未转 → **全转**：双路径重置——OMS 自助面重置后旧密 401、
    新密 begin 回 MUST_CHANGE_PASSWORD、mustChangePassword 回读
    为真；OMP 代管面同口径，跨客户路径 404 ACCOUNT_NOT_FOUND。
    改密规则：过短 → PASSWORD_POLICY_VIOLATION「密码长度须为」、
    含连续段 → 「密码不得包含连续字符段」原文片段钉死。设备信任
    后改密直达 SUCCESS 且令牌可 /me 装配本人、重登直进——其中
    「设备信任」以 DbTool 夹具补行代偿（如实登记：验证码为随机
    码、只存哈希、明文绝不落日志，verify 挑战黑盒不可达；代偿的
    只是信任行本身，改密/登录/装配断言全走 REST）。
  - 009 未转 → **全转**：SSO 发起回 stage=SUCCESS + 双令牌非空，
    bearerToken 调 /me 回管理员本人（type=ADMIN）；停用客户再发起
    回 403 ACCOUNT_DISABLED 定案原文。会话互斥的深口径（跳 B 后
    A 会话被挤下线）经 /me 无法直接验（后端交付单 §41.4 同注），
    由后端服务层测试覆盖，黑盒侧以双跳各自成功 + 本人装配侧证。
  - 011 未转 → **部分转（停用腿销项）**：子账号停用后 begin 回
    403 ACCOUNT_DISABLED 原文、重启用后恢复 VERIFICATION_REQUIRED；
    管理员自停回 400「管理员账号不可在此停用」文案钉死；员工禁用
    /启用状态落库回读。**接管/改派腿维持结构性缺口登记**：服务层
    无单据接管/改派实物（backend/README §41.2），总控已登记待裁量，
    不硬凑——011 维持部分转的唯一剩余腿。
  - 012 部分转 → **全转**：软删腿走 `DELETE /api/omp/customers/{id}`
    ——删除响应与详情回读 deleted=true、业务列表排除、软删后新建
    客户代码 ≠ 被删代码（序号单调不复用）、重复删除幂等。
  - 015 部分转 → **全转**：操作日志腿改走 `GET /api/omp/audit-logs`
    真实查询——action+targetId 命中恰 1 条 CUSTOMER_CREATED、四
    动作集（CREATED/STATUS_CHANGED/CREDIT_LIMIT_SET/
    CREDIT_EXPIRED_CLEARED）全量命中、action+targetType+targetId
    组合筛选逐条双条件 + actorAccount 叠加不扩集、size=1 分页
    两页不重复、时间窗（近窗命中 / 过去终点空页）、不存在动作
    空页。DbTool 只读回读代偿退役（原 B8 场景保留并行核对）。
    租户隔离空页腿在严格令牌模式下不可黑盒表达（同 002 注记），
    后端 MockMvc 已覆盖（他租户查同 action 回 total=0）。
  - 014 / 016 未转 → **维持未转**（不在本包：系统设置面 / 平台
    店铺面未排期，B8 缺口④不变）。
  - **范围守卫附加断言**（§41.5 口径，独立守卫场景实断）：子账号
    操作员以本人令牌调管理面（建角色/列账号）回 403 FORBIDDEN，
    建角色文案含「仅客户管理员账号可管理子账号与角色」；跨客户
    读角色回 404、读子账号回 404 ACCOUNT_NOT_FOUND（另 008 的
    OMP 代管跨客户路径同码实断）；管理员自停 400 已由 011 实断。
  - **WP-01 卷补转后 = 全转 11（001/002/003/005/007/008/009/010/
    012/013/015）+ 部分转 3（004 聚合腿、006 UI 三腿留 B10、011
    接管腿）+ 未转 2（014/016），共 28 场景**。
- **TC-WP09-008 审计腿（与 015 合并销项）**：wp09 008 场景末尾新增
  断言步——以 targetType=FEE_DOCUMENT + targetId=费用单单号 +
  action=FEE_DOCUMENT_ADJUSTED 查审计端点，两笔调整各留 1 条
  （total ≥ 2）且逐条对象/动作/操作者核对。**WP-09 卷补转后 =
  全转 12 + 结构转 1（001）+ 部分转 2（005 日期选择器腿留 B10、
  007 OCR 腿）**。
- **夹具注记（如实登记，不冒充 REST 覆盖）**：本批子账号/角色全部
  经新 REST 管理面创建，B8 的 oms_role/oms_account 直落夹具在补转
  场景中退役（原 14 场景的夹具口径不变、仍服务 004 效果腿等既有
  断言）；新保留夹具只有设备信任行（`trustDeviceForAdminAccount`
  复用 + 新增 `trustDeviceForAccountId`），用途 = 隔离客户管理员
  与 REST 建号子账号的登录前置（种子信任名单外 + verify 挑战
  黑盒不可达，见 008 注记），After 钩子逐条删行。
- **step/调用层增量**：`lib/api-client.ts` 新增 §41 面调用组
  （omsPermissionTree、角色 CRUD、账号管理全组、ompReset
  OmsAccountPassword、ompSsoLogin、ompDeleteCustomer、listCustomers、
  员工三件、listAuditLogs、omsLoginBeginRaw / omsChangePasswordRaw /
  omsLoginWithPassword 原文登录组）；`lib/db.ts` 新增
  trustDeviceForAccountId；新增 `wp01-followup.steps.ts`（14 场景）；
  wp09.steps 增 008 审计腿 1 步；world 增 wp01f* 字段组。
- **金额门不变**：本批无计费金额断言。

### WP-02 收官补转注记（2026-12-08，主数据 REST 面合入后）

- **前置**：主数据 REST 包已合入 main（契约 OMP v1.0.14 / OMS
  v1.0.13 / WMS v1.0.16，后端 433），接法逐条见 backend/README
  §44.5。B9 登记的缺口簇①~⑤（产品管理动作面/箱型/店铺/业务面/
  API Key 查询面）随该包销项；本轮把 WP-02 卷未达腿全部补转，
  并顺带补转 TC-WP01-016 的来源平台面腿（OMP source-platforms）。
- **逐条勾稽（补转前 → 补转后，10 条闭合）**：
  - 全转 7：001（业务可选双面相对基线 + 停用仓四面建单守卫
    WAREHOUSE_DISABLED 原文，B9 观察项①正式销项——服务端守卫
    已落地）、002（API Key 查询面 REST 直断：appKey 全文 +
    appSecretLength + appSecretMasked 恰 "********" + 原文不回
    断言，DbTool 只读回读降为对照、不再冒充覆盖）、003（改码
    撞码 409 原文 / 被引用删除拦截——真实入库→收货→结束收货→
    上架造库存行后 DELETE 回「仅可废弃」原文 / 废弃后建单面
    排除）、004（OMP approve/reject 动作面：驳回空理由 400、
    驳回后 reviewReason 回读、入库可选面只含已审未废弃）、
    005（组合建 + expand 展开回组分×数量、普通产品恒等展开）、
    007（B9 已全转，不变）、010（店铺全动作：建/改/删、shopCode
    不可改 400 IMMUTABLE_FIELD 原文、跨客户 404、凭据引用只回
    ****+末四位掩码；来源平台建/查同场景）。
  - 口径转化 1：006（B9 定格不变：导入腿在复刻口径下不成立）。
  - 部分转 2（卡点证据如下，其余腿全转）：008、009。
  - **TC-WP01-016 来源平台面腿补转落地**（wp01 卷新增 1 场景）：
    source-platforms 按 sourceType=PLATFORM/ERP 分面（同码跨
    类型可并存）、代码唯一 409 原文；016 其余腿（平台/店铺
    服务层口径）维持 B8 登记不变。
- **卡点登记（不硬凑，退回对象 = 总控转 Backend 评估）**：
  ① **TC-WP02-008 被引用删除拦截腿不可达**：BoxTypeService 删除
  走 `ObjectProvider<BoxTypeReferenceChecker>.getIfAvailable()`，
  全仓无该 SPI 的任何生产实现（grep 零命中），且入库/库存代码
  从不引用 BoxType——「箱型被单据/库存引用」关系在系统中不
  存在，拦截永不触发。008 其余腿（建/改/删、条码唯一 409 原文、
  跨客户 404）全转；「箱条码可作箱库存单位」腿已由 wp04 卷
  TC-WP04-016 落地。
  ② **TC-WP02-009 虚拟库区删除保护腿不可达**：Zone.systemVirtual
  只有 deleteZone 守卫消费，全仓无任何生产代码生成 systemVirtual
  库区（种子亦未建 Virtual_Zone；虚拟库位落在正品区内）——虚拟
  区对象不存在，保护腿无从触发。009 其余腿全转（虚拟库位删除
  400 SYSTEM_OBJECT_PROTECTED 原文实测钉死——注意实测 HTTP 为
  400 而非控制器 javadoc 所述 409，已按实测钉；业务可选双面在
  正品区内含普通位且排除虚拟位）。
  ③ 店铺无删除端点（StoreService 无 delete）：010 删除腿以
  「服务层无此动作」如实登记，未虚构端点断言。
- **本轮实测注记**：SYSTEM_OBJECT_PROTECTED 的 HTTP 口径实测
  400（统一 BizException 映射），与 WarehouseController javadoc
  的 409 表述不符，已按实测钉死并在此登记，供 Backend 对齐文档。
- **step/调用层增量**：`lib/api-client.ts` 新增 WP-02 补转面调用
  （omsPut/omsDelete、业务仓双面、产品改/删/废弃/审核/组合/展开、
  API Key 查询面、箱型 CRUD、来源/店铺、区/位删除与业务可选双
  面）；新增 `wp02-followup.steps.ts`（7 个 wp02 场景 + 1 个
  wp01-016 场景）；world 增 wp02 补转字段组。造数纪律沿 B9：
  RUN 后缀隔离、场景自建仓/客户、不在种子仓建目录；003 库存行
  造数对实际上架量做自检（防上架单未切单时静默空转）。
- **收尾门实测**：`./run-all.sh` 从零严格模式（2026-12-08）：
  Playwright 21 例全过；Cucumber 194 场景 191 过 / 2133 步
  2101 过。余 3 失败全部为 wp03/wp04 卷的 dispositionCode 既有
  失败（P0007/D0010 后端已要求处置码、该两卷 step 适配归并行
  分支 feat/qa-wp03-disposition，其自身 run-all 已全绿）——本包
  基线 510586e 未含该分支合并，非本包回归；总控合并两分支后
  预期全套转绿。本包自有卷面 wp01 15/15、wp02 15/15 全过
  （含全量门内复核）。

### QA 第 28 轮合并树集成验证注记（2026-12-08）

- 上注记预期的「合并后全套转绿」已兑现：在合并树（main
  `025325d`）上 `./run-all.sh` 从零严格模式整轮复跑——Playwright
  API 21 例全过；Cucumber **213 场景（213 passed）/ 2321 步
  （2321 passed）**，`AUTOMATION ALL PASS`。WP-02 收官补转时
  余留的 3 个 dispositionCode 失败（wp03 ×1、wp04 ×2）在合并
  树上已随 wp04 steps 适配消除，零失败。
- 各包分支自报的 213 场景累计口径（200 / 191 / 194 合并累计）
  至此由合并树实测确认，无更正。详见
  `qa/reports/开发验证-QA-第28轮-合并树集成验证.md`。

### TC-WP02-008 末腿补转注记（2026-12-08，箱型引用检查 SPI 落地后）

- **前置**：后端「箱型引用检查 SPI 落地」包已合入 main
  （backend/README §46）：`InboundBoxTypeReferenceChecker` 生产
  Bean 落地，引用以箱条码字符串为据（InboundBox 收货留痕 /
  BoxInventory 账本，含已耗尽箱库存行）；被引用删除回 400 +
  VALIDATION_FAILED +「箱型已被入库单引用，不可删除: {条码}」，
  跨客户删除仍走范围守卫 404。WP-02 收官补转注记卡点登记①
  自此销项。
- **补转内容**：`wp02-masterdata.feature` 新增 1 场景
  （TC-WP02-008 末腿）：隔离客户自建箱型 → 同客户产品以该箱型
  条码整箱收货入库（真实链造引用）→ 跨客户删除回 404
  NOT_FOUND「箱型不存在」（范围守卫优先于引用拦截）→ 本客户
  删除回 400 VALIDATION_FAILED 原文且箱型仍在列表。steps 落
  `wp02-followup.steps.ts` 008 节（整箱收货造引用 step + 列表
  含断言 step）。
- **WP-02 卷终账**：10 条 = 全转 8（001/002/003/004/005/007/
  008/010）+ 口径转化 1（006）+ 部分转 1（009，仅剩虚拟区删除
  保护腿——系统无虚拟区对象，维持收官补转注记卡点登记②）。
- **收尾门实测**：`./run-all.sh` 从零严格模式（2026-12-08）：
  Playwright `21 passed`；Cucumber `214 scenarios (214 passed)`
  / `2336 steps (2336 passed)`，`AUTOMATION ALL PASS`（基线
  213 场景只增不减）。

### 黄金数据集金额钉入注记（2026-12-08，机制黄金数据集 v0.1.0 批准生效）

- **批准与状态翻转**：用户于 2026-12-08 批准机制黄金数据集 v0.1.0
  （24 条）。`database/golden-dataset/mechanisms/` 8 个含用例分册
  （band/zone/bw/form/fuel/sur/fee/rent）的 manifest 状态已由
  DRAFT-待批准 翻转为 APPROVED v0.1.0，差异记录见
  `database/golden-dataset/变更记录-20261208-机制数据集v0.1.0批准生效.md`
  ——**内容逐字未动，无任何数字修正**。`first/`、`tax/` 两分册保持
  FRAMEWORK-待补（0 用例、无数字，不在本次批准范围内）。
- **钉入载体**：新增 `golden-mechanisms.feature`（24 场景，一条用例
  一个场景、场景名以 GDS ID 开头，报告即逐条清单）+
  `step-definitions/golden.steps.ts`。期望值一律运行时读取
  `expected-results.json` 按 ID 比对（AGENTS.md §7.2 第 3/5 条），
  feature/step 中不写预期金额；feature 中出现的段价/费率/档价均为
  `source-data.json` 输入参数。既有 TC-WP07/WP-08 结构场景**不改断言**
  （其造景配置与数据集票例并不逐字相同，金额不适用），其「待黄金
  数据集批准后钉入」的门注记自此由本卷承接销项。
- **逐卷钉入状态**：

  | 分册 | 条数 | 钉入面 | 状态 |
  |---|---|---|---|
  | band | 5 | OMP 试算物流费行 | ✅ 全钉（BAND-004/005 段界对按 BandMatcher 粒度定标口径复现） |
  | zone | 2 | 试算命中分区 + 金额 / 试算预警 + 真实提交落异常链 | ✅ 全钉（ZONE-002 为行为钉入，无金额） |
  | bw | 4 | 试算计费重（痕迹管线值）+ 落段金额 / 超段提交链 | ✅ 全钉（BW-002 为行为钉入） |
  | form | 1 | CNY 仓 + CNY 方案试算物流费行 | ✅ 全钉 |
  | fuel | 2 | 方案级燃油（FUEL-001，plan.fuelPct × 仅运费）/ 附加费式燃油基数含附加费（FUEL-002） | ✅ 全钉 |
  | sur | 4 | 试算附加费行（固定/地址类/EUR 日期窗内/窗外） | ✅ 全钉（SUR-004 钉「无行 + 痕迹不在生效窗」） |
  | fee | 4 | 入库费用单行（FEE-001）/ 试算操作费行（分档/渠道范围） | ✅ 全钉 |
  | rent | 2 | 仓租单逐日总额（RENT-001 第 1–6 天）/ 缺月 0 元单 + 无费率标注（RENT-002） | ✅ 全钉 |
  | first | 0 | — | 框架卷、无金额可钉（保持既有 TC-WP08 首续重结构断言） |
  | tax | 0 | — | 框架卷、无金额可钉（保持既有 TC-WP08-040 税费三基数结构断言） |

- **24 条映射表**（钉入载体均为 `golden-mechanisms.feature` 同 ID 场景；
  「机制旁证」= 既有结构场景，配置与数据集票例不逐字相同、只作旁证）：

  | 用例 ID | 钉入结果 | 机制旁证（既有场景） | 构造注记 |
  |---|---|---|---|
  | GDS-MECH-BAND-001 | ✅ 试算运费 = 数据集预期 | TC-WP08-016（同表值、结构断言） | — |
  | GDS-MECH-BAND-002 | ✅ | TC-WP08-021（平台段配置回读） | 段表 1–13lb 逐段同价复现平台段 |
  | GDS-MECH-BAND-003 | ✅ | 无直接对应（种子方案公制段同族） | 数据集渠道「无需物流服务」以 USPS 占位（机制与渠道无关）；体积 400cm³ = 10×10×4 |
  | GDS-MECH-BAND-004 | ✅ 落 1lb 段 | TC-WP08-015（段界结构腿） | 整数段表 → 计费重定标整数位；2lb 段为探针价 9.9999（非数据集值，落段错误才显形） |
  | GDS-MECH-BAND-005 | ✅ 落 1–2lb 段 | TC-WP08-015（同上） | 含小数段表 → 定标 3 位小数；0.994/1 两段为探针价 |
  | GDS-MECH-ZONE-001 | ✅ 命中 Z8 + 运费一致 | TC-WP08-016（30301 结构腿） | Z3 段价 7.3025 为探针（领星原误命中价，出自数据集核验注记；正确命中 Z8 时不显形） |
  | GDS-MECH-ZONE-002 | ✅ 行为全钉（试算预警 + $0、提交落 ZONE_WEIGH_VALIDATION、无费用单、不锁库存） | TC-WP06-001（未分区落异常结构腿） | 试算票重数据集未给，以 0.5kg 构造 |
  | GDS-MECH-BW-001 | ✅ 计费重 = 数据集预期 | TC-WP07-010（跨卷体积重探针） | 体积重 25kg 以 50×50×50cm 复现（125000cm³ ÷ 5000） |
  | GDS-MECH-BW-002 | ✅ 计费重 + 提交落异常全钉 | TC-WP06-002/012（超段结构腿） | 段表上限 70kg 为构造输入（数据集只钉「超段」行为） |
  | GDS-MECH-BW-003 | ✅ 进位关落 oz 段 | TC-WP08-012（进位结构腿） | — |
  | GDS-MECH-BW-004 | ✅ 进位开落 1lb 段 | TC-WP08-012（同上） | 进位步长 1（数据集「进位」口径） |
  | GDS-MECH-FORM-001 | ✅ CNY 运费 = 数据集预期 | TC-WP08-029（公式参数结构腿） | 分区以全域区间行 Z1 00000–99999 构造（数据集目的地 NZ、无邮编段） |
  | GDS-MECH-FUEL-001 | ✅ 方案级燃油行一致 | TC-WP08-022（燃油基数结构腿） | 基础运费 5.0000 为输入回声（单段价构造），数据集只钉燃油行 |
  | GDS-MECH-FUEL-002 | ✅ 燃油行一致（29% ×（运费+附加费），4dp 进位） | TC-WP08-021/022 | 住宅附加以固定附加费构造（金额同数据集输入；地址类形态由 SUR-002 钉） |
  | GDS-MECH-SUR-001 | ✅ 附加费行一致 | TC-WP08-023（固定附加费结构腿） | 分区行 10000–19999 覆盖票例邮编 10001（构造） |
  | GDS-MECH-SUR-002 | ✅ 附加费行一致 | TC-WP08 地址区分场景（结构腿） | 「不区分」以住宅/商业同额 2.4931 + RESIDENTIAL 试算复现；渠道名 FedExGround 为占位 |
  | GDS-MECH-SUR-003 | ✅ EUR 窗内附加费行一致 | TC-WP08 日期窗场景（结构腿） | 数据集 MM-DD 跨年窗以绝对窗 2026-11-15→2027-01-15 复现（计费日 2026-12-01） |
  | GDS-MECH-SUR-004 | ✅ 无行 + 痕迹「不在生效窗」 | TC-WP08 日期窗场景（结构腿） | 同 SUR-003 配置，计费日 2026-03-01 在窗外 |
  | GDS-MECH-FEE-001 | ✅ 入库费用单行一致 | TC-WP07 入库操作费结构场景 | 票例 qty=1（数据集口径） |
  | GDS-MECH-FEE-002 | ✅ 试算操作费行一致（落 2.2–5lb 档） | TC-WP07-006（票重分档，档表为场景自设六档） | 票重 3.99lb 以实重 1.8098kg 试算复现 |
  | GDS-MECH-FEE-003 | ✅ 无操作费行 + 物流费行存在 | TC-WP07-014（渠道绑定未绑腿，扁平费形态） | 数据集同票运费分量 8.9880 属原领星票例配置、未复现，只钉「运费正常计（行存在且 >0）」 |
  | GDS-MECH-FEE-004 | ✅ 操作费行一致 | TC-WP07-014（绑后有行腿） | 同 FEE-003 档表，渠道绑定 USPS |
  | GDS-MECH-RENT-001 | ✅ 第 1–6 天逐日总额全一致 | TC-WP07-019（同费率档结构腿） | 数据集未给费率档原文，按金额反推构造并经实跑证实：体积 0.01CBM（10 件 × 10×10×10cm）× 库龄档费率 0/0.5/0.65/0.75/1.0/1.0（与 TC-WP07-019 场景费率档互证） |
  | GDS-MECH-RENT-002 | ✅ 11 月仓租单总额 0 + 痕迹「无费率」+ 保存缺月报警 11 条 | TC-WP07-018（缺月矩阵结构腿） | 结算日取 2027-11-15（数据集钉「11 月」口径；批次为 2026-12 上架，须取次年 11 月使库存在仓） |

- **跨卷纪律（本卷新增）**：黄金卷场景**不得给演示客户充值**——
  TC-WP07-023 的触发前提是种子预警余额 200 高于演示客户当前可下单
  金额，本卷首跑时 FEE-001 的充值步把余额抬过阈值使其预警腿失效
  （实测教训）；已移除该步并在 feature 头注记。仓租日结为租户级
  触发，本卷触发会为其他已配表方案同源生成仓租单，断言一律按
  本场景仓库过滤，不受影响。
- **收尾门实测**（2026-12-08）：Playwright `21 passed`；Cucumber
  `238 scenarios (238 passed)` / `2580 steps (2580 passed)`，
  `AUTOMATION ALL PASS`（基线 214 场景只增不减，+24 黄金场景）。
  执行坐标说明：共享 dev 环境被并行 worktree 的 dev 周期占用
  （共享 PG 被重置致种子装载中断），收尾门在隔离坐标（PG 15458 /
  应用 18080 / 独立 env 文件）按 run-all 全量模式同构步骤执行，
  代码基线与步骤口径一致；详见 `qa/reports/开发验证-QA-第29轮-
  黄金数据集金额钉入.md`。

### 第 30 轮落地注记（2026-12-09，预警模块卷）

- **来源与范围**：预警模块为 P0009 新模块、用例库无专属 TC 编号，
  本卷 16 场景为 QA 自建核验用例，依据逐项登记于 feature 文件头
  （规格 §10.3 + D0011 + 契约 OMP v1.0.17 + backend README §47/§49）。
  核验轮先行独立探针（隔离实例，38/38 通过）再行转化，探针与场景
  断言同口径。
- **run-all.sh 启动环境变更（本轮唯一套件级改动）**：后端两次启动
  统一注入 QA_SERVER_ENV——① 调度仅开 warning-scan（cron 每 10 秒，
  其余四子任务关闭）：超时扫描无手动触发 REST 端点，超时类场景靠
  调度真实扫描产生消息；既有各卷「无调度」基线语义不变（实测全卷
  无回归）。② JAVA_TOOL_OPTIONS = webhook 假端点 truststore
  （`webhook-stub-setup.sh` 生成：JDK cacerts 副本 + 本地 CA）+
  `-Djava.net.preferIPv4Stack=true`（本沙箱 Java 直连既有必备项，
  与 MAVEN_OPTS 同理；缺失时 localhost 走 IPv6 回环被沙箱拦截、
  webhook 推送报 plaintext 传输失败——第 30 轮对照实验定位，
  环境口径、非产品缺陷）。假端点为 `lib/webhook-stub.ts`（本地
  HTTPS，按路径回放 errcode 0/93000/45009 并记录请求体），
  场景结束 AfterAll 关闭以释放进程事件循环。
- **夹具登记（DbTool，非 REST 覆盖、已在 feature 头注记）**：
  `backdateDocUpdatedAt`（四类单据表 updated_at 回拨，超时口径 =
  单据最近状态时间点的夹具实现）、`backdateWarningRuleLastPush`、
  `insertWaveFixtures`/`deleteWaveFixtures`（波次行直落/回收）。
  造景一律走真实业务链（OMS 建单→审核→收货、手动波次、复核打包
  等），仅时间与波次行用夹具；波次行场景后 After 钩子批量删除。
- **覆盖边界（诚实登记）**：24 类条件中已接数据来源 10 类（代码
  实读：扫描 7 类 + 事件钩子 3 类），本卷行为转化 9 类；余 1 类
  ORDER_EXCEPTION_DROPSHIP 已接源（OutboundExceptionService /
  OutboundService 双钩子）但本轮未转化（触发需出库异常流造景，
  登记待补转，见第 30 轮报告）；14 类无数据来源（承运商揽收/
  签收/滞留/退件签收等无承运商跟踪面、中转拦截未建模、波次生成/
  打包超时状态机未建模、次品库存阈值无聚合面），按 §47「无来源
  不造候选」不设场景；企微 20 次/分钟上限为平台侧限额，本地无从
  行为触发，仅代码级核对（发送端无客户端限速器、限额靠同规则
  聚合 + 60 秒最小间隔收敛，errcode 45009 判定已行为实证）。
- **观察登记（非缺陷，待总控裁定，见第 30 轮报告）**：O-30-01
  出库状态机 PENDING_REVIEW（待复核）无超时条件覆盖；O-30-02
  规则 name 空时回 Bean Validation 英文原文（与服务层中文校验
  文案风格不一致，行为正确）。
- **收尾门实测**（2026-12-09）：Playwright `21 passed`；Cucumber
  `254 scenarios (254 passed)` / `2731 steps (2731 passed)`，
  `AUTOMATION ALL PASS`（基线 238 场景只增不减，+16 预警场景；
  第 29 轮共享坐标复跑欠账至此销项）。

### 第 31 轮落地注记（2026-12-09，预警补转）

- **来源与范围**：第 30 轮欠项与后续裁定落地项三件，全部并入
  既有 `warning-module.feature`（16 → 19 场景），依据 backend
  README §50（O-30-02 落地）/ §51（O-30-01 再裁定落地）与第 30
  轮报告欠项登记；只写 `qa/`，未改 backend/frontend/contracts。
- **O-30-01 转化**：场景「出库单待复核超时扫描」——造景走真实
  业务链（OMS 建单→提交→手工成波次→完成拣货），以 WMS 视图
  回读钉住订单停留在 PENDING_REVIEW 中间态；新鲜待复核经一个
  扫描周期不生成 → 回拨 out_outbound_order.updated_at 2 小时
  （夹具沿用第 30 轮登记）后生成 DROPSHIP_PICKING_TIMEOUT 消息
  （单据/仓库/客户落点齐备断言）→ 再过一个扫描周期仍恰 1 条
  （未处理去重）→ 收尾完成出库。拣货中（PICKING）滞留生成由
  既有出库三态场景乙单继续钉住，本轮实测不回归。
- **ORDER_EXCEPTION_DROPSHIP 补转**：场景「订单异常事件钩子
  生成预警」——成波次 → 波次内标记异常（回读钉 ABNORMAL_HOLD）
  → 以原因确认异常（回读钉异常单 ABNORMAL_CONFIRMED / OPEN）
  → confirmAbnormal 即时钩子生成 ORDER_EXCEPTION_DROPSHIP
  消息（落点齐备：OUTBOUND_ORDER + 种子仓/客户 + NOT_REQUIRED）
  → RELEASE_AND_CANCEL 处置收尾。至此 24 类条件中已接源 10 类
  行为转化 **10/10 全覆盖**（第 30 轮为 9/10）。
- **O-30-02 行为复核**：新增场景「规则名称校验中文文案」两腿
  （name 空白 / name 字段整体缺失），均断 400 + VALIDATION_FAILED
  + message 含「规则名称不能为空」且**不含** "must not be blank"；
  同步修订第 30 轮首场景「名称为空」腿的期望原文（英文原文 →
  中文文案，与 §50 后端落地口径一致，该场景其余八腿原文不变）。
- **收尾门实测**（2026-12-09）：Playwright `21 passed`；Cucumber
  `257 scenarios (257 passed)` / `2752 steps (2752 passed)`，
  `AUTOMATION ALL PASS`（基线 254 场景只增不减，+3）。

### 第 32 轮落地注记（2026-12-09，费用项计费命中卷）

- **来源与范围**：前端主数据簇包与费用项条件编辑面对齐包两度登记
  的重点核验项（费用项 real 保存后计费命中），新建独立卷
  `feeitem-billing-hit.feature`（4 场景）+ `feeitem-hit.steps.ts`；
  只写 `qa/`，未改 backend/frontend/contracts，未动黄金数据集。
- **核验结论：零缺陷**。条件求值链四面全实证——CHANNEL_CODE
  EQ/NE、ARRIVAL_TYPE × 分档组合、条件整体替换后新旧条件命中
  切换、MAX_SKU_WEIGHT_KG 四算子边界语义（compareTo 口径）；
  金额断言全部由场景自设单价 × 计费量推导（非黄金锚点），逐项
  与引擎输出比对一致（0.3~24 USD 共 14 处金额断言）。
- **渠道覆盖前置发现**：CHANNEL_CODE 条件的非种子渠道腿（GOFO）
  首跑落 `VALIDATION_FAILED_ABNORMAL`「分区称重校验：收件邮编
  超出物流渠道的分区范围」——出库提交校验要求订单渠道有覆盖
  收件邮编的分区段（覆盖段 = 过渡表 ∪ 该渠道全部物流费分区行
  派生，`FreightCoverageSource`/`OutboundValidationService` 实读），
  与计费同源、属设计口径而非缺陷。处置：GOFO 腿先经 REST 直建
  GOFO 物流费（无段表 → 不出物流费行）+ 设置 90000-99999 分区
  行派生覆盖段（复用 wp08 既有 step），登记于 feature 文件头。
- **跨卷干扰与余额中性化夹具**：本卷真实计费约 51 USD 边际压低
  演示客户可下单，全量两跑均使 wp05-001（TC-WP05-001 截断重提）
  红于同一断言点（重提 HTTP 400）；对照实验三组——无本卷全量
  （wp05-001 通过）、仅本卷 + wp05-001 隔离跑（通过）、带本卷
  全量（两跑均红）——定性为本卷扣费与他卷累计消耗叠加越过
  D0007 试算覆盖前提。处置：`lib/db.ts` 新增第 32 轮夹具组
  （customerBalanceAmount / setCustomerBalanceAmount），本卷每
  场景 Before 快照演示客户 USD 余额、After 逐分还原
  （@r32balance 标签钩子，其他卷场景不触发）；隔离实测本卷
  4 场景跑后余额恰回种子基线 100.000000。红线承接第 30 轮登记：
  不走充值面、不落账户流水（TC-WP09-013 只核自身三笔链内勾稽，
  不受影响）；最终全量门 261/261 通过且 wp05-001 恢复绿。
- **环境事件**：本轮迭代期运行环境多次重启（/tmp 两度清空、首轮
  全量中途状态漂移），首轮全量结果未采信；结论以从零重跑的
  对照/隔离实验与最终 `./run-all.sh` 收尾门为准。对照跑另有一例
  d0007 场景 step 5 秒超时（环境慢速抖动，该场景在带本卷两跑与
  最终收尾门中均通过），登记为环境抖动、非产品缺陷。
- **收尾门实测**（2026-12-09）：Playwright `21 passed`；Cucumber
  `261 scenarios (261 passed)` / `2845 steps (2845 passed)`，
  `AUTOMATION ALL PASS`（基线 257 场景只增不减，+4；步数
  2752 → 2845，+93 与本卷 step 数勾稽一致）。

### 第 34 轮落地注记（2026-12-09，OMS 入库 real 全链转化）

- **来源与范围**：后端 §55 接续登记的转化候选（OMS 入库三端点：
  客户维度列表 / 行级详情 / 差异客户确认，契约 OMS v1.0.14）+
  frontend/README §30 real 升级的 QA 侧核验。新建独立卷
  `oms-inbound-real.feature`（4 场景）+ `oms-inbound.steps.ts`；
  `lib/api-client.ts` 新增三端点方法（omsInboundList /
  omsInboundDetail / omsConfirmDiscrepancy）；造链 step（建单/提交/
  审核/收货/上架/状态同源）复用 wp04 既有原文，不另写一套。只写
  `qa/`，未改 backend/frontend/contracts，未动黄金数据集。
- **核验结论：零缺陷（S1/S2/S3 均无）**。四面全实证——① 全链逐
  节点 OMS 回读：SUBMITTED（行 10/0/0）→ 少收收货后 RECEIVED
  （10/7/0）+ 差异 SHORTAGE 差 3 PENDING_CONFIRM → 客户确认
  CONFIRMED → 上架后 COMPLETED（10/7/7）且 OMS 状态端点与 WMS
  同源；② 列表筛选服务端行为：关键字（单号/跟踪号/大小写不敏
  感）/ 状态 / 仓库（种子仓命中、不存在仓 0）/ 创建时间窗（当前
  窗命中、历史窗 0）/ 服务端分页（size=1 两页各 1 条且单据不同、
  合集恰为双单）；③ 越权面：他客户列表不可见、自报 customerId
  不扩围、详情 404 NOT_FOUND「入库单不存在」、确认 404
  NOT_FOUND「差异记录不存在」、不存在单据详情 404；④ 重复确认
  409 ILLEGAL_STATE_TRANSITION + 服务层原文「差异记录已处理，
  不可重复确认」。
- **基础设施修正（本轮唯一非新增改动）**：`feeitem-hit.steps.ts`
  的 @r32balance 前后钩子补显式 `timeout: 30_000`。两钩子经
  DbTool 子进程（JVM 冷启动 + 单文件源码编译）访问数据库，
  runSql 本身允许 60 秒，钩子停留在 Cucumber 默认 5 秒时高负载
  下必超时——本轮前两次 run-all 收尾门均红于 Before 钩子同一
  位置（场景本体未跑）。与 warning.steps.ts 对 DbTool 类 step
  给 30~60 秒显式超时的既有惯例对齐；快照/还原语义与全部断言
  一字未动，不构成降标。修正后定点复跑 @r32balance 卷 4/4 全过。
- **环境事件**：本轮运行环境一度重启（/tmp 清空）；重启后冷启
  动下 run-all 两度止于员工自举（DevSeedRunner 装载完成晚于
  dev-up 健康检查、种子坐标文件未及落盘，竞态在既有脚本层、
  非产品缺陷），预热后恢复。另收尾门前三跑各有一例 5 秒 step
  超时随机落于不同卷（d0007 建单步 / 预警聚合等待 / TC-WP01-004
  会话装配读取步），与并行包构建（vite build / surefire）的机器
  负载峰值同期，定性环境抖动、非产品缺陷；最终收尾门在相对
  安静窗口全绿。
- **收尾门实测**（2026-12-09）：Playwright `21 passed`；Cucumber
  `265 scenarios (265 passed)` / `2885 steps (2885 passed)`，
  `AUTOMATION ALL PASS`（基线 261 场景只增不减，+4；步数
  2845 → 2885，+40 与本卷 step 数勾稽一致）。


### 第 35 轮落地注记（2026-12-09，异常件处置数据驱动转化）

- **来源与范围**：异常件处置数据驱动化包（backend/README §56，
  契约 WMS v1.0.17）与队列行字段名对齐包（§57）的接续转化候选。
  新建独立卷 `exception-disposition.feature`（5 场景）+
  `exception-disposition.steps.ts`；`lib/api-client.ts` 新增异常件
  队列/详情/确认处置/销毁申请/销毁审批五方法，`listDispositionStates`
  扩可选 scope 参数；`support/world.ts` 新增本卷场景状态。退件链
  造数（建品/建退件单/到仓/清点/结束清点）与费用单回读
  （feeDocOf）复用 wp03/wp04/wp07 既有 step，不另写一套。只写
  `qa/`，未改 backend/frontend/contracts，未动黄金数据集。
- **核验结论：零缺陷（S1/S2/S3 均无）**。四面全实证——① 内置
  四态等价：scope=EXCEPTION_PARCEL 列表逐项断言四内置态的
  scope/actionType/targetPart=DEFECTIVE/billingAction=null/
  builtIn/enabled（EXC_RETURNED destinationRequired=false 等价
  口径在内）；落点逐态实证（RESTORED 关闭、RETURNED 带去向
  关闭且留痕回读、EXC_TO_DEFECTIVE 转次品入账、EXC_DISPOSE
  直执 400「不可直接确认处置」→ 未确认申请 400
  DESTRUCTION_APPROVAL_REQUIRED → 申请/审批后回填 EXC_DISPOSE
  关闭）；三件内置态关闭后逐件按来源查无费用单（零计费反向
  钉）。② 自定义状态端到端：隔离仓 + 隔离方案（费用项
  DISPOSITION_QTY 按自定义 billingAction、单价 1.5）下，去向
  必填拦截原文「必须指定去向」→ 带去向关闭（代码/去向详情
  回读）→ 费用单来源 EXCEPTION_PARCEL 恰 1 行 2 × 1.5 =
  3.0000、总额一致。③ 守卫面：停用状态确认回 400「已停用」、
  未知状态回 400「处置状态不存在」、REPAIR_RETURN 用于异常件
  回 400「不适用于异常件」、EXC_TO_DEFECTIVE 用于退货行回
  400「不适用于次品部分」（双向交叉拒绝）。④ 队列 wire：待
  处理行 dispositionCode=null、已关闭行 = EXC_RESTORED，且
  两行均断言旧字段名 disposition 不出现（§57 对齐钉）。
- **跨卷干扰处置（本轮唯一回改）**：首跑全量中 TC-WP05-001
  （截断确认）红——本卷转次品腿原以种子产品登记异常件，
  EXC_TO_DEFECTIVE 入账使种子产品可用量 50 → 52，污染 WP-05
  卷对种子产品可用量的绝对断言（差值恰 2 = 本场景件数）。
  定性为 QA 侧造数隔离问题、非产品缺陷：转次品腿改绑场景
  新建产品（AUTO-WP35-EXC2），落点断言改场景产品次品总量
  相对基线；改后同库定点复跑本卷 5/5 + TC-WP05-001 1/1
  全过，收尾门全量复跑全绿。教训与既有纪律一致：凡入账类
  落点不得直接作用于种子产品。
- **收尾门实测**（2026-12-09）：Playwright `21 passed`；Cucumber
  `270 scenarios (270 passed)` / `2939 steps (2939 passed)`，
  `AUTOMATION ALL PASS`（基线 265 场景只增不减，+5；步数
  2885 → 2939，+54 与本卷 step 数勾稽一致）。

### 第 37 轮落地注记（2026-12-09，盘点列表 + OMS 异常件面转化）

- **来源与范围**：盘点单列表端点包（backend/README §59，契约
  WMS v1.0.19）+ StockView real 列表接线（frontend/README §35）、
  OMS 异常件只读面（backend/README §60，契约 OMS v1.0.16）+
  OMS 异常件只读页（frontend/README §36）的接续转化候选。新建
  两卷：`stocktake-list.feature`（5 场景）+ `stocktake-list.steps.ts`、
  `oms-exception-parcels.feature`（3 场景）+ `oms-exception.steps.ts`；
  `lib/api-client.ts` 新增盘点发起/列表（+Raw）、异常件移异常区、
  OMS 异常件列表/详情/写方法探针七方法；`support/world.ts` 新增
  两卷场景状态。造数（建品/入库上架/隔离仓）与登录、种子回读
  复用 wp03/d0007 既有 step，不另写一套。只写 `qa/`，未改
  backend/frontend/contracts/database，未动黄金数据集。
- **核验结论：零缺陷（S1/S2/S3 均无）**。盘点面——列表全量
  回读为单头集（无 lines）且 id 降序、状态/范围/客户筛选逐项
  命中、服务端分页两页合集恰为三单且 total 恒等、创建时间窗
  双闭边界（窄窗命中/未来窗与 2020 窗落空/单边窗）、跨仓隔离
  （隔离仓自建，种子仓窗内 0 / 隔离仓恰 1）、守卫原文
  （size=0 与 page=-1 → 400 VALIDATION_FAILED「分页参数非法」、
  缺 warehouseId 400、不存在仓 total=0）逐项实证。OMS 异常件
  面——客户定界（五件造景：本客户三件恰现、他客户件与无主件
  不入列）、行全形逐字段、落点非空且移区件落点 = 系统虚拟
  库位、筛选分页、倒置窗 400、详情留痕（移区两段/关闭件
  CLOSED + EXC_RESTORED + closedAt）、四路 404 NOT_FOUND
  「异常件不存在」原文、写方法全 405 逐项实证。另做独立
  REST 抽核（非套件内）16/16 全过：盘点跨仓隔离/时间窗边界/
  客户筛选 + OMS 他客户 404/无主件不可见/落点非空 + 异
  account 探针回 403（坐实 ACCOUNT_NOT_FOUND 黑盒不可达、
  令牌↔账号绑定先行，与 feature 头登记一致，该腿由后端单测
  `OmsExceptionParcelFacesTest` 覆盖）。
- **时间窗隔离口径教训（本轮主要回改）**：两卷以「场景时间窗
  [起点， 当前+5 分钟] + 客户」圈定断言集，起点回拨量三易其
  稿——60 秒（首跑：上一场景尾部单据落窗，盘点分页总数 6≠3、
  OMS 列表总数 6≠3）、1 秒（快速环境下仍落窗：总数 5≠3、
  隔离场景种子仓 1≠0）、最终**不回拨**（同机同时钟、全套串行、
  本场景单据都在记录后经产品/入库链数秒才建成）后定点 8/8
  与收尾门全量双绿。回拨注释与定案理由已写入 steps 文件。
- **基础设施修正（QA 侧，非产品）**：`warning.steps.ts` 全局
  After 钩子补显式超时 60 秒——其清理经 DbTool 子进程（JVM
  冷启动，runSql 本身允许 60 秒），默认 5 秒在高负载下超时
  判红（收尾门首跑实证：webhook 截断场景本体全过、After 钩子
  5 秒超时）。与第 34 轮 @r32balance 钩子同口径，清理语义与
  断言未动。
- **收尾门实测**（2026-12-09）：Playwright `21 passed`；Cucumber
  `278 scenarios (278 passed)` / `3018 steps (3018 passed)`，
  `AUTOMATION ALL PASS`（基线 270 场景只增不减，+8；步数
  2939 → 3018，+79 = 两卷 79 步勾稽一致）。过程注记：收尾门
  前两跑均因 VM 重启被中断于 BDD 中途（分别约 1600 步与
  88/278 场景处，中断前已完成部分含 Playwright 21 全过与
  本轮两卷多场景全过），第三跑完整收官；中断不构成产品
  证据，已以完整跑为准。

### 第 38 轮落地注记（2026-12-10，汇率腿 + 报表 F4 转化）

- **来源与范围**：TC-WP01-014 汇率腿（系统设置面补齐包
  backend/README §62，契约 OMP v1.0.20；前端 §38 汇率管理页
  抽验 12 项）与 TC-WP10-005 ★ 报表 F4（报表口径补全包
  backend/README §63，契约 OMP v1.0.21 / OMS v1.0.18；前端
  §39 统计分析两页抽验 17 项）的接续转化候选。新建两卷：
  `exchange-rates.feature`（4 场景）+ `exchange-rates.steps.ts`、
  `report-f4.feature`（4 场景）+ `report-f4.steps.ts`；
  `lib/api-client.ts` 新增汇率四方法与报表四方法（OMP/OMS
  期间统计 + 库龄分析）；`lib/db.ts` 新增脏账流水夹具
  insertOrphanTxFixture / deleteOrphanTxFixture；
  `support/world.ts` 新增两卷场景状态。造数（建品/入库上架）
  复用 wp03 既有 step、退件处置链经 api-client 既有方法以
  产品 id 重走（wp04 退件 step 以种子 SKU 寻址，不能用于场景
  新品）。只写 `qa/`，未改 backend/frontend/contracts/
  database，未动黄金数据集。
- **TC-WP01-014 勾稽更新**：014 三腿 = 汇率腿**本轮全转**
  （B8 缺口④的汇率面部分销项）；品牌腿随 D0011 定案关闭
  （不开 REST 面）、公告腿随 P0010 提案待 Justin 批准，均
  **维持未转登记**——014 整体口径由「未转」改「部分转
  （汇率腿全转 + 品牌/公告两腿按决策关闭/待批）」。WP-01 卷
  16 条累计口径相应更新：全转 11 + 部分转 4（004/006/011/
  014）+ 未转 1（016，其中来源平台面腿已随 WP-02 收官补转
  落地，见 WP-02 注记）。
- **核验结论：零缺陷（S1/S2/S3 均无）**。汇率面——维护回读
  （rate 精确比对 + 双时间留痕）、keyword 不分大小写包含
  搜索逐腿、同币对 upsert 原地更新（id 不变、列表恒 1 条、
  操作日志 UPDATED 恰 2 条）、校验六腿 400 中文原文、删除
  落 DELETED 审计恰 1 条 + 重复删/不存在 404 逐项实证。
  报表 F4 面——次品单独列行（正品行 期初 0/入库 10/退件 2/
  期末 12、次品行 退件 3/期末 3）、合计逐列 = 明细之和
  （回读数据逐列复算）、期末与 stockOf 分质量勾稽、OMS/OMP
  同口径逐行逐值一致；库龄分段（0~30 段 6 件、平均库龄以
  账本批次日期独立复算勾稽）+ 合计件数与库存汇总总量勾稽；
  负值脏账期末 −5 照实呈现 + anomaly + 原因原文「期末库存
  为负（-5）」+ anomalies 恰 1 行 + 异常行计入合计 + OMS
  同见 + 报表期末与账本总量 4 分歧并存不修正；窗口倒置
  双端 400「统计窗口非法」原文、OMS 客户定界逐项实证。
- **夹具登记（负值腿）**：脏账流水无法由真实业务链产生
  （守卫拦截），经 DbTool 直落指向不存在账本行的
  DEDUCT_OUT 流水（与 §63 后端单测同法，报表服务口径 =
  不静默丢弃、按流水维度成行、质量回落 POSITIVE）；feature
  头已登记，After 钩子按 doc_no 删除清理。夹具只造脏账，
  不构成库存流水的接口覆盖（流水覆盖在 WP-03 卷）。
- **登记项（非缺陷）**：① 用例原文「负值进异常队列」在复刻
  口径下以响应级 anomaly 标记为落点（预警队列由 §10.3
  二十四条件驱动、无「报表负值」条件类型，是否另设条件
  类型待总控裁定，§63 差距⑥）——本卷按响应级标记断言，
  feature 头已注记。② 看板指标（周转率/周转天数/存销比）
  公式口径空白（§63 差距⑤），未实现未转，维持登记。
  ③ 前端 §38 观察登记（删除留痕 detail 的 rate 为落库
  scale-8 形、维护留痕为请求值原文）：本卷日志断言只钉
  action/条数/操作人，未钉 detail 数值形态，与前端原文
  呈现口径不冲突，维持观察登记。
- **独立 REST 抽核**（套件外脚本直打严格模式服务，验后
  删除脚本与夹具）：`SPOTCHECK ALL PASS: 21/21`——汇率
  AUD->SGD upsert 原地更新 + UPDATED 恰 2 条 + 删除
  DELETED 恰 1 条；报表种子产品期间统计合计逐列勾稽 +
  正品期末与 stockOf 勾稽 + OMS/OMP 逐行 JSON 一致 +
  库龄合计与库存总量勾稽；负值面直落脏账后期末 −7 +
  anomaly + anomalies 在列 + 计入合计 + OMS 同见，夹具
  删除后复原。
- **收尾门实测**（2026-12-10）：Playwright `21 passed`；
  Cucumber `286 scenarios (286 passed)` / `3098 steps
  (3098 passed)`，`AUTOMATION ALL PASS`（基线 278 场景
  只增不减，+8；步数 3018 → 3098，+80 = 两卷 80 步勾稽
  一致）。定点先行：两卷按 tag 定点跑 8/8 全过、tsc 无
  错误、dry-run 无未定义步。

### 第 40 轮落地注记（2026-12-10，换标链 + OMS 处置状态读面转化）

- **来源与范围**：TC-WP07-013 换标工作记录链（换标链补齐包
  backend/README §66，契约 WMS v1.0.20 / OMS v1.0.21；前端
  §44 换标作业页 + OMS 只读区抽验 19 项）与 OMS 处置状态配置
  只读面（backend/README §61，契约 OMS v1.0.17；自第 37 轮起
  挂账的接续转化候选）。新建两卷：`relabel-work.feature`
  （6 场景）+ `relabel-work.steps.ts`、
  `oms-disposition-states.feature`（3 场景）+
  `oms-disposition-states.steps.ts`；`lib/api-client.ts` 新增
  换标九方法（WMS 作业链六 + OMS 只读三）与 OMS 处置读面
  三方法；`support/world.ts` 新增两卷场景状态。造数复用
  wp03 / wp03-disposition / wp07 既有 step（建品、建退件单、
  隔离仓、方案、费用项、充值），换标与上架的拆分步骤在本卷
  steps 内走 api-client（wp07 既有组合 step 把清点与上架
  合并，无法在上架前插入换标作业）。只写 `qa/`，未改
  backend/frontend/contracts/database，未动黄金数据集。
- **TC-WP07-013 勾稽更新**：013 本体由「部分转（有凭证腿
  缺口维持）」转**全转**——无凭证零计费腿在 wp07 卷既有，
  有凭证腿本轮全转（作业全链 / 建单守卫四腿 / 上架挡板 /
  OMS 只读面 / 计费事实触发）；金额腿同时补 TC-WP07-012
  的换标金额口径（实际完成量驱动：贴换标费按 RELABEL_QTY
  实作量、二次换标费按 HAS_RELABEL_WORK 凭证 + COUNTED_QTY）。
  WP-07 卷 25 条累计口径相应更新：全转 15 + 结构转 8 +
  部分转 0 + 跨卷/已覆盖登记 2。OMS 处置读面为自建核验卷
  （用例库无专属 TC），第 37 轮挂账至此销项。
- **核验结论：零缺陷（S1/S2/S3 均无，产品面）**。换标链——
  状态机四态推进 + 跳步完成 409 原文、建单守卫四腿状态/
  错误码/文案逐字、上架挡板 409 原文与完成放行、队列页签
  与按单回查、OMS 定界（他人列表不可见 + 详情 404 + 写
  405）、计费金额逐项钉（处理费 6.0000·量 6 / 二次换标费
  3.0000·量 6 / 贴换标费 2.0000·量 4 / 合计 11.0000，容忍
  度 0）、0 件核销两换标费行缺席（合计 3.0000）逐项实证。
  处置读面——两端全表代码序一致、OMS 每行恰六字段且逐项
  同源、运营侧五字段不出面（WMS 对照态 billingAction 非空
  对照成立）、scope 两端同口径、停用态 enabled=false 且名称
  不断链、集合写 405 / 单条 404 / 无令牌 401 逐项实证。
- **跨卷干扰处置（测试基础设施，非产品缺陷）**：首跑
  run-all 1 红——TC-WP07-023 余额预警场景断言「未处理余额
  预警 1 条」实际 0 条。定位：本卷计费场景两笔充值
  （+1000 × 2）与退件实扣的净变动抬高演示客户 USD 余额
  基线，023 的余额穿越阈值触发被挤失。处置与第 32 轮
  @r32balance 同口径：换标卷带余额变动的三景（上架放行 /
  计费两景）挂 @r40balance 夹具（Before 经 DbTool 快照
  余额原文、After 逐分还原，feature 头登记）；双卷定点
  复跑 023 转绿、全量复跑收尾门全绿。产品行为无异常：
  023 的预警触发逻辑本身未被质疑，失败纯由测试卷间余额
  状态耦合引起。
- **迁移 17 落定复核**（任务附带项）：run-all 的 reset 全链
  后 DbTool 实测 `flyway_schema_history` success = **17**、
  public BASE TABLE = **108**（其中实体/集合表 107 +
  flyway 历史表 1），与第 39 轮落定基线口径一致。
- **独立 REST 抽核**（套件外脚本直打严格模式服务，验后
  删除脚本）：`SPOTCHECK ALL PASS: 27/27`——换标隔离仓走
  一单（建作业 FRST/PENDING → 挡上架 409 原文 → 完成
  COMPLETED/4 → 上架放行 → 费用单恰 1 张且三行金额/计费
  量与合计 11.0000 逐项勾稽 → OMS 本人可见/他人 404）；
  处置读面跨端代码序一致 + 六字段 + 五字段不出面 + WMS
  对照非空 + 停用后 OMS 仍回读 enabled=false 名称不断链
  + 集合 POST 405 / 单条 GET 404 / 无令牌 401。
- **收尾门实测**（2026-12-10）：Playwright `21 passed`；
  Cucumber `295 scenarios (295 passed)` / `3194 steps
  (3194 passed)`，`AUTOMATION ALL PASS`（基线 286 场景
  只增不减，+9；步数 3098 → 3194，+96 = 两卷 96 步勾稽
  一致）。定点先行：两卷按 tag 定点跑 9/9 全过、tsc 无
  错误、dry-run 无未定义步。

### 第 41 轮落地注记（2026-12-10，公告模块全链转化 + 合并树基线复核）

- **来源与范围**：公告模块（P0010 定案 / 规格 §10.4 / D0012；
  后端 §67 AnnouncementEndpointsTest 4 例、第十八支迁移落定、
  前端 §45 真后端抽验 19 项）的接续转化。新建一卷：
  `announcements.feature`（5 场景）+ `announcements.steps.ts`；
  `lib/api-client.ts` 新增公告十一方法（OMP 发布面六 + OMS
  展示面四 + 无令牌探针一）；`support/world.ts` 新增第 41 轮
  场景状态。只写 `qa/`，未改 backend/frontend/contracts/
  database，未动黄金数据集（公告不涉金额）。
- **TC-WP01-014 勾稽更新**：014 三腿至此收官——汇率腿第 38
  轮全转、公告腿本轮**全转**、品牌腿随 D0011 定案关闭（不开
  REST 面）。014 整体口径由「部分转（汇率腿全转 + 品牌/公告
  两腿按决策关闭/待批）」改「收官（可转两腿全转 + 品牌腿按
  决策关闭）」。WP-01 卷 16 条累计口径相应更新：全转 11 +
  部分转 3（004/006/011）+ 014 收官 + 未转 1（016）。
- **核验结论：零缺陷（S1/S2/S3 均无）**。公告面——状态机全
  腿原文（已发布编辑 409「已发布公告不可直接编辑，请废弃后
  新建: {id}」、废弃终态双拦、重复发布 409）、DELETE 集合/
  单条均 405（无删除面）、废弃后 OMP 回读 DISCARDED（废弃 ≠
  删除）；附件四拦与 BV/目标集校验原文逐字；受众定界（ALL
  全见、SPECIFIC 目标外不可见、草稿/废弃不可见、子账号同
  见）；OMS 回读恰六展示字段、运营字段不出面；弹窗确认按
  账号互不代偿（主账号确认后子账号与他客户待确认集仍含）、
  幂等 confirmedAt 毫秒级不变、不可见 ack 404 不泄露、错配
  403、无令牌 401 逐项实证。未知账号 ACCOUNT_NOT_FOUND 腿
  严格模式黑盒不可达（令牌↔账号绑定先行 403），由后端单测
  覆盖、feature 头登记（同第 37 轮先例），不留产品缺口。
- **菜单三方同步独立复核**（前端 §45 跨 Owner 同步改后端菜
  单种子/基线夹具 announcements 节点 locked 一字段）：静态
  三方逐项一致——前端 mock.ts 节点无 locked 字段、后端种子
  menu-catalog.tsv 该行 locked 列为空、后端基线夹具与种子
  数据行全等（165 行 diff 为零）；全表 locked 集恰两行
  （omp.product.serial-numbers / omp.system.branding）。
  运行时抽核（隔离实例 + 目录码授权员工）：GET
  /api/omp/auth/menus 回 announcements 节点 locked=false、
  回读锁定集恰 {serial-numbers, branding}、系统设置子节点
  集完整——后端菜单面行为无回归。过程注记：抽核首轮误以
  权限名（系统设置）建角色，菜单过滤按目录码匹配、系统设
  置根未现，改以目录码（OMP-7/OMP-2）授权后全符——系抽核
  脚本口径问题、非产品缺陷（AuthMenusTest 同以目录码授权）。
- **合并树基线复核**（当前 main 实测回读）：后端全量
  `Tests run: 569`（inventory 28 / inbound 58 / outbound 49
  / billing 121 / fleex-app 313）BUILD SUCCESS；前端全量
  920（shared 498 + OMP 187 + OMS 121 + WMS 114）；
  testid 1204 以 §13 台账增量勾稽复核（1168 + 36 = 1204；
  本轮三文件逐文件实测 AnnouncementsView 28 / HomeView 4 /
  ShellView 15 与 §45 登记一致；全仓唯一值复算因静态/动态
  分类口径差异不作总数断言，与历轮口径一致）；契约 OMP
  v1.0.22·141 / OMS v1.0.22·85 / WMS v1.0.20·103（版本与
  操作数机械核对）；迁移 18 支落定复核（隔离空库实例实
  测：flyway success = 18、public BASE TABLE = 110 = 实体/
  集合表 109 + 历史表 1、公告三表 platform_announcement /
  _target / _ack 齐备）。
- **过程注记 1 项**（QA 侧夹具缺陷、非产品问题，已闭环）：
  首跑 run-all 1 红——弹窗确认场景建 OMS 角色回 409
  DUPLICATE_CODE：子账号步的角色名/账号名仅以模块加载时刻
  RUN 命名、同轮两场景（受众定界/弹窗确认）同名冲突。改
  进程内序号逐次唯一后复跑全绿；产品行为无异常（同名拦截
  本身即定案口径的正确表现），断言未动、不留挂账。
- **收尾门实测**（2026-12-10）：Playwright `21 passed`；
  Cucumber `300 scenarios (300 passed)` / `3271 steps
  (3271 passed)`，`AUTOMATION ALL PASS`（基线 295 场景
  只增不减，+5；步数 3194 → 3271，+77 = 本卷 77 步勾稽
  一致）。定点先行：本卷 dry-run 5 场景/77 步无未定义步、
  tsc 无错误。

### 第 42 轮落地注记（2026-12-10，费用项五标量转化 + boxWeightLimitLb 实扣链核验）

- **来源与范围**：前端 §46 费用项标量字段编辑面补齐包（前端
  924 例、真后端抽验 18/18）登记的 QA 转化候选。新建一卷：
  `feeitem-scalars.feature`（4 场景）+ `feeitem-scalars.steps.ts`；
  `support/world.ts` 新增第 42 轮场景状态（r42FeeItemBodies /
  r42Trial / r42InboundId）。只写 `qa/`，未改 backend/
  frontend/contracts/database，未动黄金数据集（本卷金额预期
  全部由场景自设输入推导，非锚点值，与第 32 轮同口径）。
- **核验结论：零缺陷（S1/S2/S3 均无）**，首跑收尾门即全绿。
  五标量 REST 往返：创建响应与 GET 回读五值逐项保真；PUT
  改值后回读一致；四可空字段 PUT null 清空回读严格 null、
  freeQty 不受清空影响；PUT 省略 freeQty 回 0；新建显式
  null freeQty 回 0（控制器仅非 null 赋值 + 实体缺省 ZERO
  的实读口径与黑盒表现一致）。试算四判别与除数两判别金额
  逐项命中场景推导值（详见已落地表本卷行）。
- **boxWeightLimitLb 实扣链销项**（§46 登记未走通项）：源码
  实读定案事实口径——入库费用单的逐箱重量由
  BillingFactsFactory.forInbound 按「箱内产品单重（实测
  优先）× 箱内件数」推导、FeeFacts.kgToLb（÷0.45359237，
  6 位 HALF_UP）换算，系统**无逐箱称重录入面**（InboundBox
  无重量字段、收货面无箱重入参）——任务书设想的「收货逐箱
  称重」入口不存在，但这不是计费缺口：称重事实经产品实测
  重量通道进入同一推导口径。本卷按真实链路造景（逐箱收货
  登记产品/件数 → 上架完成 → 费用单），边界箱以 1.125 kg
  单重构造 kgToLb = 2.480200 lb、与 numeric(19,4) 上限
  2.4802 逐位相等的真等于边界：等于计入、上限内计入、超
  上限不计，费用单行金额 6.0000（2 × 3）、计费量 2，引擎
  compareTo ≤ 0「含等于」口径实证。feature 头已登记该事实
  口径与边界构造算式，未以 DbTool 或任何夹具直写箱重/费用
  单（本卷唯一夹具为复用的 @r32balance 余额中性化钩子，
  登记同第 32 轮）。
- **收尾门实测**（2026-12-10）：Playwright `21 passed`；
  Cucumber `304 scenarios (304 passed)` / `3321 steps
  (3321 passed)`，`AUTOMATION ALL PASS`（基线 300 场景
  只增不减，+4；步数 3271 → 3321，+50 = 本卷 50 步勾稽
  一致）。定点先行：本卷 dry-run 4 场景/50 步无未定义步、
  tsc 无错误；本轮未复跑后端/前端单测与契约/迁移基线（本
  卷不涉对应变更面，基线沿第 41 轮口径：后端 569 / 前端
  924 / testid 1209 / 迁移 18 支·109 表 / 契约 OMP
  v1.0.22·141 / OMS v1.0.22·85 / WMS v1.0.20·103）。

### 第 43 轮落地注记（2026-12-10，WMS 仓库隔离转化 + 合并树集成复核）

- **来源与范围**：近三包（backend §68 换标队列仓库定界、frontend
  §48 换标队列仓库切换面、§49 WMS 8 页 real 仓库上下文统一、§47
  OMS 转运建单门本地目录退役）接续登记的 QA 转化候选。新建一卷：
  `warehouse-isolation.feature`（7 场景）+
  `warehouse-isolation.steps.ts`；`support/world.ts` 新增第 43 轮
  场景状态（r43*）；`lib/api-client.ts` 新增仓库隔离面五方法
  （wmsInboundList / processingQueueIn / wmsTransshipmentList /
  wmsTransshipmentViewIn / omsMenusWithToken）。只写 `qa/`，未改
  backend/frontend/contracts/database。总控对 OMP
  InventoryProductsView 静态上下文的裁定（筛选维度非壳层上下文、
  登记保留不另包收口）本轮不覆盖。
- **核验结论：零缺陷（S1/S2/S3 均无）**。六面两仓互斥全断（造景
  与断言口径见已落地表本卷行）；跨仓详情守卫两面逐字钉服务层
  原文（「入库单不存在: {id}」/「转运单不存在: {id}」，404
  NOT_FOUND，本仓维度对照读成功）。异常件队列行形如实登记：
  该面为统一队列 QueueItem（source/sourceId 寻址、无顶层 id），
  本卷以 sourceId + trackingNo 双钉（首跑按裸实体 id 断言 1 红，
  系 QA 侧行形认知修正、非产品缺陷，源码实读后改断并复跑绿）。
- **转运建单门矩阵**：黑盒可达集全转——管理员直通、子账号祖先
  OMS-3 / 子孙 OMS-3.1.5 / 菜单码直命中 oms.transshipment 三形
  态（/me 权限集逐一回读 + 装配集含 oms.transshipment）、无关
  授权 OMS-2.4 门关且装配集恰为 {oms.home, oms.inventory,
  oms.inventory.products}（与 §47 真后端抽验同值）。§47 组件钉
  景 5「反钉」分歧态黑盒不可达（服务端 /me 与装配同源推导），
  登记于 feature 头、由前端组件钉覆盖，本卷以子孙授权一致性
  场景反向钉（同第 37/41 轮不可达登记先例）。子账号设备信任
  DbTool 夹具登记于 feature 头（同第 41 轮，不冒充 REST 覆盖）。
- **过程注记（均为 QA 侧夹具问题、非产品缺陷）**：① 首跑定点
  4 红——仓编码仅带 RUN 后缀、同轮多场景同名 409（RUN 为模块
  加载时刻），加进程内序号逐次唯一后消除（同第 41 轮子账号命
  名教训）；② 异常件队列行形认知修正（见上）。定点复跑
  `7 scenarios (7 passed) / 41 steps (41 passed)`。
- **合并树基线复核（本轮实测回读）**：后端全量 `mvn test`
  BUILD SUCCESS——inventory 28 / inbound 58 / outbound 49 /
  billing 121 / fleex-app 314 = **570 例全绿**；前端 `npm test`
  shared 498 + OMP 191 + OMS 122 + WMS 127 = **938 例全过**；
  testid 按 frontend README §13 登记口径 **1209**（静态 1022 +
  动态 187；§47/§48/§49 三包均登记无新增、与当前 main 一致）；
  契约 YAML 解析实测 OMP **v1.0.22·141 操作** / OMS
  **v1.0.22·85 操作** / WMS **v1.0.20·103 操作**；迁移 18 支
  文件在册、run-all 后 DbTool 实查 flyway_schema_history
  success = 18、public BASE TABLE = 110（实体/集合表 109 +
  历史表 1）。
- **收尾门实测**（2026-12-10）：`./run-all.sh` 从零严格模式，
  Playwright `21 passed`；Cucumber `311 scenarios (311
  passed)` / `3362 steps (3362 passed)`，`AUTOMATION ALL
  PASS`（基线 304 场景只增不减，+7；步数 3321 → 3362，+41 =
  本卷 41 步勾稽一致）。

### 第 44 轮落地注记（2026-12-10，OMS 出库多行建单转化）

- **来源与范围**：OMS 出库多行建单包（backend README §69 /
  frontend README §50）落地后的 QA 转化：领域本已多行，收口
  三处单行残留——行数上限 100、同单同 SKU 重复行建单拦截、
  提交截断改按 productId 聚合。新建一卷：
  `outbound-multiline.feature`（6 场景）+
  `outbound-multiline.steps.ts`；`support/world.ts` 新增第 44
  轮场景状态（r44*）；`lib/api-client.ts` 新增
  `omsOutboundList`（OMS 出库列表 `{order, waveCode}` 行形）；
  `lib/db.ts` 新增 DbTool 夹具 `insertDirectOutboundOrderFixture`
  （截断两场景的同品两行单直造，feature 头登记、不冒充 REST
  覆盖）。只写 `qa/`，未改 backend/frontend/contracts/database。
- **核验结论：零缺陷（S1/S2/S3 均无）**。多行全链按行勾稽全
  断（锁定 / 扣减 / 费用单操作费行 qty=5·5.0000 / 总额 = Σ行
  金额）；重复行拦截 400 原文 + 整单不落（OMS 订单数不变）+
  库存零变动；行数上限两腿（101 拦截 / 恰 100 可建）；截断聚
  合两腿（明细按产品一笔 20/15 与 20/10、确认后逐行分配
  [10, 5]、分配 0 整单 INSUFFICIENT_STOCK 且零锁定不落单）。
  底本勾稽：本包后端 8 例（outbound 53 = 49+4、billing 122 =
  121+1、app 317 = 314+3）与真后端抽查 15 项的多行组合
  （38.2000）由本卷场景 1 以独立组数（×4+×1）复断等价口径。
- **既有口径不回退勾稽（任务项 2）**：D0007 提交试算门由
  `d0007-submit-gate.feature` 既有卷、D0001 按行 FIFO 由
  wp03 卷、F1 校验失败不锁由 wp06 卷在本轮收尾门全量复跑中
  同批通过，本卷不重复造景（feature 头登记）。
- **testid 基线订正注记**：任务基线给 1209，系多行包落地前
  口径；frontend README §13 登记现行 **1212**（静态 1021 +
  动态 191；OMP 519 / OMS 339 / WMS 354），§50 记本包净 +3
  （OMS OutboundView 27 → 30）。本轮按 §13 登记口径复核为
  1212，非缺陷、属基线口径更新，报告已注记请总控知悉。
- **合并树基线复核（本轮实测回读）**：后端全量 `mvn test`
  BUILD SUCCESS——inventory 28 / inbound 58 / outbound 53 /
  billing 122 / fleex-app 317 = **578 例全绿**；前端 `npm test`
  shared 498 + OMP 191 + OMS 124 + WMS 127 = **940 例全过**
  （OMS 122 → 124 = 本包组件例 +2）；契约 YAML 解析实测 OMP
  **v1.0.22·141 操作** / OMS **v1.0.23·85 操作** / WMS
  **v1.0.20·103 操作**；迁移 18 支文件在册、run-all 从零应用
  成功（实体/集合表 109 口径沿第 43 轮 DbTool 实查）。
- **收尾门实测**（2026-12-10）：`./run-all.sh` 从零严格模式，
  Playwright `21 passed`（expected 21 / unexpected 0 /
  skipped 0 / flaky 0）；Cucumber `317 scenarios (317
  passed)` / `3414 steps (3414 passed)`，`AUTOMATION ALL
  PASS`（基线 311 场景只增不减，+6；步数 3362 → 3414，+52 =
  本卷 52 步勾稽一致）。本卷首跑即全绿，无 QA 侧夹具修正。

### 第 45 轮落地注记（2026-12-10，完整性兜底转化 + 合并树集成复核）

- **来源与范围**：完整性兜底三包（第十九支迁移 6 条约束落定
  + 服务层配合 backend README §70）落地后的 QA 转化与合并树
  集成复核。新建一卷：`integrity-guards.feature`（7 场景）+
  `integrity-guards.steps.ts`；`support/world.ts` 新增第 45
  轮场景状态（r45*）；`lib/db.ts` 新增 DbTool 夹具
  `insertForeignTenantPlanFixture` /
  `deleteForeignTenantPlanFixture`（异租户同码腿，feature 头
  登记、不冒充 REST 覆盖）。只写 `qa/`，未改
  backend/frontend/contracts/database。
- **核验结论：转化腿全过 + 1 项 S2 缺陷 D-45-01**。方案编码
  查重三腿（同租户 409 原文 + 恰 1 份 / 异租户可建 / 废弃仍
  占用）、仓租档与省州请求内重复 400 原文 + 对照组放行回读、
  盘点负数 400「缺合法实盘数」+ 状态不落终态，R45-01~06 全
  绿。**D-45-01（S2）**：第十九支唯一约束与既有「先删后插」
  全量替换写法的 JPA 冲刷顺序不兼容——派生删除/实体删除排在
  实体插入之后冲刷，新行 INSERT 先于旧行 DELETE 执行，同键
  全量替换先撞唯一约束被翻译层误拦 400。黑盒实证三场景：
  TC-WP08-010 段表整表覆盖导入、TC-WP08-009 模板段表确认覆
  盖导入（同原文「重量段段界重复（同分区内段末重量须唯一）」，
  两场景第 44 轮迁移 18 支时全绿）、R45-07 仓租表同形态二次
  保存（翻译层原文「仓租表库龄档起始天数重复（同表内各档起
  始天数须唯一）」，无「: 1 天」片段、证走撞库翻译而非预检）。
  波及面代码读证同族：`BandImportService` 段表导入、
  `RentService` 仓租档替换、`FreightService.syncFromTemplate`
  段表拷贝（未单独复现、同步腿被导入步阻断）；省州/方案编码/
  仓租表（plan×type）/counted_qty 无同族路径。约束本身无误、
  事务整批回滚无数据损坏；修复归 Backend（删除后 flush 或
  批量删除查询），修复后三场景应自动转绿、断言不改。
- **黑盒不可达登记**：翻译层六路映射触发前提为并发竞态残窗，
  串行 REST 下预检恒先行（R45-01/04/05 所断即预检原文），由
  §70 单测 `DataIntegrityTranslationTest` 9 例覆盖（feature
  头登记，同历轮先例）。
- **过程注记（QA 侧，非产品缺陷）**：首轮 run-all R45-06 因复
  用 wp03「取消该盘点单」步不回写状态缓存误读发起响应，已改
  详情面回读步转绿；一轮与前端 `npm test` 并行执行的 run-all
  出现 4 条子账号登录步 5 秒超时，无并行负载复跑消失，收尾门
  数字以无并行负载一轮为准。
- **合并树基线复核（本轮实测回读，与任务基线逐项一致）**：
  后端全量 `mvn test` BUILD SUCCESS——inventory 28 / inbound
  58 / outbound 53 / billing 126 / fleex-app 326 = **591 例
  全绿**；前端 `npm test` shared 498 + OMP 191 + OMS 124 +
  WMS 127 = **940 例全过**；testid **1212**（frontend README
  §13 登记口径：静态 1021 + 动态 191；OMP 519 / OMS 339 /
  WMS 354）；契约 YAML 解析实测 OMP **v1.0.22·141 操作** /
  OMS **v1.0.23·85 操作** / WMS **v1.0.20·103 操作**；迁移
  19 支、DbTool 实查 flyway success = 19 / public BASE
  TABLE = 110（实体/集合表 109 + 历史表）、第十九支 6 约束
  逐名齐备。
- **收尾门实测**（2026-12-10）：`./run-all.sh` 从零严格模式，
  Playwright `21 passed`；Cucumber `324 scenarios (3 failed,
  321 passed)` / `3465 steps (3 failed, 9 skipped, 3453
  passed)`，尾行 `AUTOMATION FAILED`，3 条失败全部归因
  D-45-01（TC-WP08-009 / TC-WP08-010 / R45-07），无其他失败
  （基线 317 场景只增不减，+7；步数 3414 → 3465，+51 = 本卷
  51 步勾稽一致）。

### 第 46 轮落地注记（2026-12-10，D-45-01 销项复核 + 合并树集成复核）

- **来源与范围**：D-45-01（S2）修复合入 main `abe4081`
  （backend README §71：BandImportService / RentService 档替换 /
  FreightService.syncFromTemplate 三处全量替换删除后显式 flush，
  另同族分区参数唯一与省州费率服务层替换一并修复；约束未放宽、
  翻译文案未改）后的 QA 独立销项复核。只写 `qa/`：新增同族
  补面独立抽核脚本 `qa/automation/d45-01-family-spotcheck.mjs`、
  本注记与第 46 轮报告；未改既有场景断言（修复前后
  `wp08-freight-engine.feature` / `integrity-guards.feature`
  diff 为空），未改 backend/frontend/contracts/database。
- **核验结论：D-45-01 销项，零缺陷**。收尾门
  `./run-all.sh` 从零严格模式（无令牌探针 401）：
  Playwright `21 passed`；Cucumber
  `324 scenarios (324 passed)` / `3465 steps (3465 passed)`，
  尾行 `AUTOMATION ALL PASS`。Cucumber JSON 逐场景回读：
  TC-WP08-009（19 步）、TC-WP08-010（17 步）、R45-07
  （12 步）全部 passed，三条第 45 轮失败场景断言未改自动转绿。
- **同族补面黑盒抽核**：严格模式重启后运行
  `node qa/automation/d45-01-family-spotcheck.mjs`，
  `D45-01 FAMILY SPOTCHECK ALL PASS (24 assertions)`。
  ① 模板同步同分区参数拷贝：物流费已有 Z1 参数
  （基础费 3 / 单价 2.5 / 最低收费 8），模板同分区改参
  （4 / 3 / 9）后一键同步成功，回读恰一行 Z1 且为新值。
  ② 省州费率二次保存 REST 可达形态：`POST /surcharges`
  无既有附加费 ID 入参、恒新建，同名同省州（CA/NY）二次
  POST 成功并形成两条独立附加费、各自省州行完整
  （CA5/NY7 与 CA9/NY11）；同一附加费实体内的省州行全量
  替换 REST 不可达，由后端 `ReplaceFlushOrderEndpointsTest`
  服务级回归覆盖，本抽核不冒充该路径黑盒证据。
- **合并树基线复核（本轮实测回读，与任务基线逐项一致）**：
  后端全量 `mvn -B -ntp -DforkCount=1 test` BUILD SUCCESS——
  inventory 28 / inbound 58 / outbound 53 / billing 126 /
  fleex-app 330 = **595 例全绿**；前端 `npm test` shared 498 +
  OMP 191 + OMS 124 + WMS 127 = **940 例全过**；testid
  **1212**（frontend README §13 登记口径：静态 1021 + 动态
  191；OMP 519 / OMS 339 / WMS 354）；契约 YAML 解析实测
  OMP **v1.0.22·141 操作** / OMS **v1.0.23·85 操作** / WMS
  **v1.0.20·103 操作**；迁移 19 支文件在册，run-all 从零应用
  后 DbTool 实查 flyway success = **19** / public BASE
  TABLE = **110**（实体/集合表 109 + 历史表），第十九支
  6 约束与分区参数唯一约束逐名齐备。

### 第 47 轮落地注记（2026-12-11，P0011 全链独立核验 + TC-WP01-011 转换）

- **来源与范围**：P0011（客户绑定修订版，D0013，规格 §8.4）后端 §72 +
  前端 §51 + 契约 OMP v1.0.23 + 迁移第二十支落定合入 main `bc89854`
  后的 QA 独立核验。只写 `qa/`：新增 `p0011-responsibility.feature`
  12 场景 + step 定义、`lib/db.ts` 在途入库单夹具组、bootstrap 权限
  口径修正、本注记与第 47 轮报告；未改 backend/frontend/contracts/
  database，未改既有场景断言。
- **核验结论：零 S1/S2 缺陷**。收尾门 `./run-all.sh` 从零严格模式
  （无令牌探针 401）：Playwright `21 passed`；Cucumber
  `336 scenarios (336 passed)` / `3706 steps (3706 passed)`，尾行
  `AUTOMATION ALL PASS`（基线 324 只增不减，+12）。后端全量 609
  （28/58/53/126/344）BUILD SUCCESS；前端全量 980（518/211/124/127）
  全过；契约 YAML 实测 OMP v1.0.23·152 / OMS v1.0.23·85 / WMS
  v1.0.20·103；迁移 20 支；testid 1275（§13 登记口径）。
- **TC-WP01-011 收口**：接管落点腿完整转化（客户绑定整批转上级 +
  唯一可见拦截），011 由 partial 转**全转**；WP-01 卷 16 条现口径 =
  全转 12 + 部分转 2（004 聚合腿、006 UI 三腿留 B10）+ 014 收官 +
  未转 1（016）。
- **`clearedInterceptions` 恒空判定**：口径正确、字段冗余（S3 登记）。
  命中条件与解除条件互斥（转交目标恒在 otherEnabled 内），真服务
  实证目标可见后客户维命中消失且字段仍空、仓库维恒拦，结果口径与
  P0011 §六.2 一致；字段去留交总控/Backend 定夺，QA 不改实现。
- **QA 侧修正**：bootstrap qaauto 角色权限由一级节点名改代码
  （OMP-1/2/3/4、WMS-1/3/2）——expandSelection 按代码级联，传名
  无代码权限，首轮收尾门 13 败（含 wp01 员工禁用腿随 `/status` 改走
  确认逻辑暴露）全归因于此，修正后既有 324 场景零回退。

### 第 48 轮落地注记（2026-12-12，E2E 冒烟解锁 + B10 第一批 G1/G2）

- **来源与范围**：Playwright Chromium 经 Justin 批准下载后，qa/e2e
  套件首跑打通并按路线图转化 G1/G2。只写 `qa/`：e2e lib 修正
  （ui.ts 双落点填写/下拉选定、login hash 路由判据、pages hash
  goto、api.ts REST 夹具层、config testMatch 扩 B10 spec）+
  新增 `oms-b10-g1.spec.ts` / `wms-b10-g2.spec.ts` + e2e README
  状态更新 + 本注记与第 48 轮报告；未改 backend/frontend/
  contracts/database，未改既有 Cucumber 场景断言。
- **冒烟首跑定位**：三端冒烟初跑 3 败同源——Element Plus testid
  落原生 input（`.locator('input')` 恒空）；修正后登录实达
  （hash 路由 URL `/login#/home` 判据校准）；OMS 资产页实为
  余额流水表，断言按真实结构等强校准。均为套件自身口径，
  非产品缺陷，断言未放宽。修正后冒烟 3/3 绿。
- **G1 转化**：TC-WP01-006 菜单腿/首页卡片腿/正对照 + 子账号
  管理面 4 例绿（夹具 = REST 建角色/子账号 + 设备信任行例外）；
  **直链腿发现缺陷 D-48-01（S2）**：无下单权限子账号直链
  `/service/outbound` 仍渲染出库列表 + 新建入口，违反用例
  「不得出现能进入下单表单的路径」；服务端建单守卫仍在
  （wp01 卷 403 原文）。断言按正确行为保留、`test.fixme`
  隔离，006 维持部分转，修复验收 = 去 fixme 转绿。
- **G2 转化**：处置状态两面筛选互不串扰、自定义态页面新增+
  停用、次品弃置未确认拦截→入队→驳回、退件处置落点随状态
  切换（正品态/异常件面态不入次品下拉）4 例绿。
- **收尾门**：`qa/e2e/run-e2e.sh` 从零全栈 `11 passed / 1 skipped`
  （fixme）`E2E ALL PASS`；Cucumber 收尾门数字见第 48 轮报告。

### 第 49 轮落地注记（2026-12-12，B10 第二批 G3/G4 + WITH_E2E 接入）

- **来源与范围**：按 qa/e2e 路线图转化 G3/G4，只写 `qa/`：新增
  `wms-b10-g3.spec.ts` / `omp-b10-g4.spec.ts` + `run-all.sh`
  `WITH_E2E=1` 可选段（默认关）+ e2e README / 本注记 / 第 49 轮
  报告；未改 backend/frontend/contracts/database，未改既有
  Cucumber 场景断言，D-48-01 fixme 腿未碰。
- **G3 转化**：异常件队列页全量 3 例绿（登记落点选择器只列启用
  库位→入队→详情留痕→EXC_RESTORED 处置出清回读；类型筛选互不
  串扰；未选落点拦截不入队）。**TC-WP03-006 选择器腿发现缺陷
  D-49-01（S2）**：菜单目录有移库（wms.internal.transfer，
  /internal/transfer），WMS 路由无此页落占位页——移库无页面面
  （REST 面存在、内核事实已由 wp03 卷转化）。断言按正确行为
  保留、fixme 隔离，006 维持内核全转 + 选择器腿待 Frontend 建页。
- **G4 转化**：费用项 dispositionAction 面 1 例绿（DISPOSITION_QTY
  条件呈现/空置必填拦截/填入保存真落库列表回读/切回件数消失）。
  **TC-WP09-005 日期选择器腿发现缺陷 D-49-02（S2）**：应收账单页
  mock-only（无 real 分支，real 栈下仍呈现 MOCK_BILLS 演示数据）
  且无账单生成日期选择器，规格 §9.1「允许选今日」无页面面可断。
  fixme 隔离，005 维持部分转，验收 = Frontend 接 real + 补日期面。
- **WITH_E2E 接入**：`WITH_E2E=1 ./run-all.sh` 在 API+Cucumber 后
  停 dev 后端追加 E2E 全栈（默认关；E2E 从零约 7 分 40 秒）。
  收尾门数字见第 49 轮报告。

### 第 50 轮落地注记（2026-12-12，D-48-01 销项 + B10 第三批 G5 起）

- **D-48-01 销项**：去掉 G1 直链腿 fixme 并补无权限提示面断言，
  真浏览器复跑绿（无下单权限子账号直链出库页无新建入口/下单
  表单）；TC-WP01-006 转全转，WP-01 卷 16 条 = 全转 13 +
  部分转 1（004）+ 014 收官 + 未转 1（016）。
- **G5 转化**：TC-WP07-023 首页预警弹窗/红标腿发现缺陷
  **D-50-01（S2）**——OMS 首页仪表盘仍以 MOCK_CUSTOMERS +
  omsDashboard 演示数据计算余额预警，REST 设阈值 999999 后
  真浏览器首页仍无红标/弹窗，且无对应 testid；断言按正确行为
  保留、fixme 隔离，验收 = Frontend 首页接 real 余额/预警面
  并补 testid 后去 fixme。服务端落记录/去重腿既有 wp07 卷
  转化不变，023 维持服务端全转 + 页面腿待修复。
- **G6 转化**：TC-WP02-001 停用仓不进业务下拉页面腿 3 例绿
  （转运建单仓库选择器/入库仓库筛选/异常件仓库筛选；夹具 =
  REST 建启用仓 + 停用仓正反对照）。
- **G7 第一批转化**：TC-WP10-017 OMP 深链直达客户列表/费用项
  页 + 刷新恢复 2 例绿；TC-WP10-003 OMS 出库页签计数建单后
  全部/待提交同步 +1、其余不变 1 例绿。G7 其余 TC-WP10
  条目待后续批次逐条转化。
- **收尾门**：E2E 从零全栈与 Cucumber 全量数字见第 50 轮报告；
  skipped = D-49-01/D-49-02/D-50-01 三例 fixme（原计划仅
  D-49 两例，G5 新发现 D-50-01 按缺陷纪律登记隔离，
  断言未迁就现状）。

### 第 51 轮落地注记（2026-12-12，三缺陷销项 + D0003 转换 + G7 第二批）

- **三缺陷销项**：D-49-01（移库页）/ D-49-02（账单页接 real +
  生成日期面）/ D-50-01（首页预警接 real + 后端读面）修复合入
  后，三例去 fixme 原断言真浏览器复跑全绿，E2E skipped 归零；
  TC-WP03-006 选择器腿、TC-WP09-005 日期腿、TC-WP07-023 页面
  腿收口。首跑 G1 菜单腿 2 例被首页余额预警模态弹窗拦截
  （种子预警余额 200 > 可下单 150，D-50-01 修复后真触发）——
  QA 侧 G1 局部先确认弹窗再点菜单（弹窗断言在 G5 卷），断言
  未放宽、非产品缺陷。
- **D0003 转换**：新增 `generic-fee-record.feature` 7 场景
  （记账不扣款/校验、出账过账、废弃回滚冲回、作废终态、权限
  三档门、汇集守卫、混合汇集），Cucumber 336 → 343 场景。
- **G7 第二批**：TC-WP10-002 页面腿转化绿（提交后 OMS 行状态
  即时翻仓库处理中）；WP-10 卷 18 条已转 002/003/005/017，
  其余逐条可行性登记见第 51 轮报告 §3（含悬空菜单节点观察项
  015/016：换单工作台/打印模板节点未锁定落占位页，待总控
  定夺锁定或建页，未新增 fixme）。
- **收尾门**：E2E 从零全栈 26 passed / skipped 0；Cucumber
  全量与前后端复跑数字见第 51 轮报告。

### 第 52 轮落地注记（2026-12-13，登记小项清扫与剩余用例转化）

- **WP-01 剩余腿收口**：TC-WP01-004 聚合腿随 backend §74
  /report/stock 数据面补转（收窄归零 + 客户级口径不变），004
  转全转；TC-WP01-016 补同码跨类型拦截直断——实测统一维度为
  同一代码命名空间、跨类型同码亦 409，订正 WP-02 收官注记
  「同码跨类型可并存」未实测表述；ext_attrs/保险库引用双面
  不回显直断后 016 转全转。**WP-01 卷 16 条 = 全转 15 +
  014 收官，部分转/未转清零**。
- **WP-10 可转条目**：001 日期腿（认领失效日两面同值）与
  018 对齐腿（账单总额三面变化额对齐）转化绿；WP-10 卷
  18 条已转 001/002/003/005/017/018（页面/服务端腿口径见
  第 52 轮报告），余项登记不变（004/006/007 待前端补标、
  008/009 无面登记、010–014 平台层、015/016 悬空节点观察项）。
- **登记清扫**：WP-03-011 处置出仓腿、B7 008 操作日志腿等
  过时登记已随历轮销项（本轮复核确认）；黑盒不可达登记
  （ACCOUNT_NOT_FOUND、翻译层竞态、唯一约束撞库、反钉分歧态、
  设备信任 verify）复核仍成立、维持；clearedInterceptions
  S3 字段冗余维持登记。逐项表见第 52 轮报告 §3。
- **收尾门**：Cucumber 343 → 347 场景全绿；E2E 26 例复跑
  数字见第 52 轮报告。首跑公告卷子账号登录步 5000ms 超时
  1 例（第 49 轮同型 flake），复跑全绿、断言未改。

### 第 53 轮落地注记（2026-12-13，TC-WP10-004/006/007 首页卡页面腿）

- **首页卡批转化**：三端新增 `*-b10-g7-home-cards.spec.ts`
  共 6 例（4 绿 + 2 fixme）。OMS 首页资产/库存/异常三卡、
  库存公式（在库总数 = 在库含锁定 + 在途）与 REST 真源一致、
  资产逐币种余额/可下单/授信一致、口径注明示可用 SKU 为
  在册已审核产品数且 real 可用 SKU 行缺席不冒充；出库选品
  弹窗只列正品可用库存 > 0 的 SKU（仅次品 `DEV-SKU-DEFECT`
  与新建已审核无库存产品均不入选，页面选项集与 REST 可选
  清单逐项一致）。OMP 四卡与 WMS 队列/进度卡范围标签明确，
  且不呈现与 OMS 同名的「可用 SKU」「在库总数」。
- **缺陷 D-53-01（S2）**：审核通过入库预报 7 件后
  `/report/stock` 的 `stockInTransit` 仍为 0（Expected: 7 /
  Received: 0），OMS 首页在途与总数不增。根因线索：
  `OmsScopedStockService` 汇总 `inventory.qty_in_transit`，
  生产代码无写入方；入库单据口径
  `InboundQueryService.inTransitQty` 未被首页汇总消费。
  增量例按正确行为保留并 fixme，待 Backend 修复后去 fixme。
- **缺陷 D-53-02（S2）**：real WMS 首页当前仓库卡整卡消失，
  控制台 `RangeError: Invalid time zone specified:`（空时区）。
  会话装配仓库 `timeZone` 为空串，HomeView 未兜底即格式化。
  当前仓库卡例 fixme，待 Frontend/Backend 修复后去 fixme。
- **覆盖口径**：TC-WP10-004/006/007 均**部分转**。剩余缺口：
  OMS real 可用 SKU 数据源与呈现；OMP/WMS 有可用库存 SKU 数
  与不含在途在库总数及口径名；首页自定义区间单量、费用卡、
  人效/出库效率范围标注；OMP 首页 real 供数、WMS 真实队列
  数值。WP-10 卷已转/部分转 001/002/003/004/005/006/007/
  017/018，余项登记不变（008/009 无面、010–014 平台层、
  015/016 悬空节点观察项）。
- **收尾门**：E2E 32 例 = 30 passed / 2 skipped（两缺陷
  fixme），尾行 `E2E ALL PASS`；Cucumber
  `347 scenarios (347 passed)` / `3843 steps (3843 passed)`，
  尾行 `AUTOMATION ALL PASS`，零回退。`run-e2e.sh` 本轮补注入种子
  `VITE_CUSTOMER_ID` / `VITE_WAREHOUSE_ID` 联调上下文。

### 第 54 轮落地注记（2026-12-13，D-53-01/D-53-02 销项复核）

- **双缺陷销项**：在途口径（D-53-01）与 /me 时区下发 +
  装配消费（D-53-02）修复全链合入 main 后，两处 fixme
  去掉、原断言真浏览器复跑全绿——TC-WP10-007 审核通过
  入库预报 7 件后首页在途与 OMS 总数同步增加、在库不变；
  TC-WP10-004/006/007 WMS 当前仓库卡范围与时区口径明确。
  E2E skipped 归零。
- **套件口径修正（非产品缺陷、断言未放宽）**：在途增量例
  首跑 REST 真源已正确（在途 7）而页面仍旧值 0——已在
  首页时同 hash goto 不重挂载、不重新供数；按 G5 先例
  reload 后以 expect.poll 等供数回读再断言，断言值不变。
- **覆盖口径不变**：TC-WP10-004/006/007 仍**部分转**，
  剩余缺口登记见第 53 轮报告 §3，不因销项冒充全转。
- **收尾门**：E2E 32 例 = `32 passed (2.1m)`、skipped 0，
  尾行 `E2E ALL PASS`；Cucumber 从零严格模式
  Playwright API `21 passed (6.2s)` +
  `347 scenarios (347 passed)` / `3843 steps (3843 passed)`，
  尾行 `AUTOMATION ALL PASS`，零回退。

### 第 55 轮落地注记（2026-12-13，公告附件全链核验与转化）

- **旧卷改写**：announcements 卷附件元数据四拦腿随 D0014
  双写退役改写为「保存携带元数据不落附件」腿（场景数
  不变）；**新卷** announcement-attachments 5 场景全链
  落地（见卷行）。E2E 公告附件页面腿 2 例（OMP 上传/
  移除/追溯、OMS 下载），套件 34 例 skipped 0。
- **套件口径修正（非产品缺陷、断言未放宽）**：DbTool
  夹具步/钩子显式 60s 步时限（并行负载 JVM 起动超默认
  5s）；OMS 页面腿弹窗必现等待 + overlay 退场等待
  （残留 overlay 拦截点击且超时污染后续 G1，trace 实证）。
- **收尾门**：Playwright API `21 passed` + Cucumber
  `352 scenarios (352 passed)` / `3897 steps (3897 passed)`
  + E2E `34 passed (2.2m)` skipped 0，零回退；数字原文
  与失败定性见第 55 轮报告。

### 第 56 轮落地注记（2026-12-13，外部对接一期全链核验与转化）

- **新卷** integration-phase1 6 场景全链落地（见卷行）；
  E2E 对接管理四页签页面腿 2 例，套件 36 例 skipped 0。
- **跨包回归修复（套件夹具适配，非产品缺陷）**：迁移第二十三
  支给 out_outbound_order 增双标记三列 NOT NULL 无默认值，
  outbound-multiline 卷 DbTool 直造出库单夹具未落三列首跑
  2 场景红——夹具按迁移存量回填口径补
  OMS_MANUAL/SELF_OPERATED_WAREHOUSE/PLATFORM_SETTLED，
  断言不变。观察项：新列无 DB 默认值，其他直写路径须自带
  三列（登记报告 §3）。
- **套件口径修正（非产品缺陷、断言未放宽）**：① 回调替身
  服务器须 AfterAll 关闭，否则吊住 cucumber 进程不退（首跑
  实证）；② 自动建档产品收货前须 WMS 新品维护（申报/实测
  双轨），本卷补维护步；③ E2E 后端启动补 preferIPv4Stack
  （与 run-all 同口径），否则沙箱 TCP 策略拦截回调替身；
  ④ OMS 公告附件页面腿 ack 最后一条公告弹窗自动关闭，
  关闭键点击改竞态容忍（断言仍为弹窗隐藏）。
- **收尾门**：Playwright API `21 passed` + Cucumber
  `358 scenarios (358 passed)` / `3996 steps (3996 passed)`
  + E2E 36 例 skipped 0，零回退；数字原文与失败定性见
  第 56 轮报告。

### 第 57 轮落地注记（2026-12-13，登记小项转化）

- **p0011 卷**：`clearedInterceptions` 恒空断言随契约 OMP
  v1.0.29 字段移除改字段不存在断言，客户维随转交解除结果
  口径由 interceptions 命中集合钉住（第 47 轮 S3 销项）。
- **wp09 卷新增 R57-01**：账单生成日期腿（未来日 400 拒绝
  不生成、过去日/今日落库详情+列表双读面回读、省略默认
  当日；backend/README §80、规格 §9.1）。
- **收尾门**：Playwright API `21 passed` + Cucumber
  `359 scenarios (359 passed)` / `4018 steps (4018 passed)`
  + E2E 36 例 skipped 0，零回退；首跑 warehouse-isolation
  步超时定性与数字原文见第 57 轮报告。

### 第 58 轮落地注记（2026-12-13，三端首页真实数据核验 WP-10 盘点 #1–#5）

- **新卷** home-summary 1 场景增量核验落地（见卷行）；E2E
  三端 home-cards 页面腿扩数值断言——OMS real 可用 SKU 缺席
  断言转数值（approvedProductCount 真源 + 双口径增量）、OMP
  全租户标注 + 四卡真实数/拆分 + 两值口径名、WMS 五队列 +
  两值逐值一致且建设进度卡退役缺席。套件 36 例不变 skipped 0。
- **覆盖口径**：TC-WP10-004/007 转全转；TC-WP10-006 维持
  部分转（剩余盘点 C 类 #6 区间单量/#7 费用卡/#8 人效待
  Justin 拍板）。
- **套件口径修正（非产品缺陷、断言未放宽）**：OMP 卡片
  textContent 标签与数值无空白分隔，数值正则改空白可选 +
  非数字边界（首跑 1 红实证，页面数值与真源一致）。
- **收尾门**：Playwright API `21 passed` + Cucumber
  `360 scenarios (360 passed)` / `4033 steps (4033 passed)`
  + E2E `36 passed (2.6m)` skipped 0，零回退；数字原文与
  失败定性见第 58 轮报告。

### 第 59 轮落地注记（2026-12-14，首页区间单量/费用卡核验 WP-10 盘点 #6/#7）

- **新卷** home-range 1 场景增量核验落地（见卷行）；E2E
  三端 home-cards 页面腿扩区间卡断言——默认近 7 日、自定义
  过去区间、逐币种费用、已产生/已结算切换、重置与 OMP
  错误区注入，数值与三端 `/home/range` REST 真源逐值一致。
  套件 36 例不变 skipped 0。
- **覆盖口径**：TC-WP10-006 剩余腿转全转；#8 人效按 D0016
  裁定本期不做，登记不冒充。
- **套件口径修正（非产品缺陷、断言未放宽）**：已结算口径名
  字面以服务端「已结算费用（已出账）」为准；隔离客户不限仓
  使通用费用计入 OMS（收窄时按 backend §82 不计）；/tmp
  满盘与 E2E_PGDATA chown 环境问题定性见第 59 轮报告。
- **收尾门**：Playwright API `21 passed` + Cucumber
  `361 scenarios (361 passed)` / `4045 steps (4045 passed)`
  + E2E `36 passed (2.9m)` skipped 0，零回退；数字原文与
  失败定性见第 59 轮报告。

### 第 60 轮落地注记（2026-12-14，对接执行层补齐核验盘点 A1/A2/A3）

- **新卷** integration-exec 4 场景落地（见卷行）；E2E
  omp-integration 增预报池页签例 1 例（双筛选/详情抽屉/
  放行回填 IB/终态拒绝禁用/运营拒绝/异常页双落点呈现），
  套件 36 → 37 例 skipped 0。
- **覆盖口径**：盘点 A1/A2/A3 QA 接续销项（QA56 未覆盖
  登记限流/费用回传两项 + backend §86 预报腿）；分布式
  限流、出站背压 50 条、改费再回传、预报费用回传登记
  不冒充，见第 60 轮报告 §3。
- **套件口径修正（非产品缺陷、断言未放宽）**：OMS 出库
  列表行形 `{order, waveCode}` 定位；直通无回调步定义补齐。
- **收尾门**：Playwright API `21 passed` + Cucumber
  `365 scenarios (365 passed)` / `4117 steps (4117 passed)`
  + E2E `37 passed (3.0m)` skipped 0，零回退；数字原文与
  失败定性见第 60 轮报告。

### 第 61 轮落地注记（2026-12-14，A7/A8 + A11/A12 核验盘点）

- **新卷** backlog-a7a12 4 场景落地（见卷行）；E2E 增
  omp-trial-box-weights 试算页逐箱例，套件 37 → 38 例
  skipped 0。
- **覆盖口径**：盘点 A7/A8/A11/A12 QA 接续销项；114.5
  运费段为 mock 物流费、真链复断操作构成 94.5 与单位
  判别，种子 HEAVY×2 试算 112 口径不变不混，见第 61 轮
  报告 §1/§3。
- **套件口径修正（非产品缺陷、断言未放宽）**：步文案斜杠/
  数字表达式解析；weightUnit 枚举字面 LB。
- **收尾门**：Playwright API `21 passed` + Cucumber
  `369 scenarios (369 passed)` / `4164 steps (4164 passed)`
  + E2E `38 passed (3.1m)` skipped 0，零回退；数字原文与
  失败定性见第 61 轮报告。

### 第 62 轮落地注记（2026-12-14，A5 + A14–A21 核验盘点）

- **新卷** backlog-a5a21 2 场景落地（见卷行）；E2E 增
  omp/oms-backlog-a14a21 6 例，套件 38 → 44 例
  skipped 0。
- **覆盖口径**：盘点 A5/A14/A15/A17/A18/A19/A20/A21
  QA 接续销项（A16 不在本轮派包范围）；方案页签 mock
  面、未知账号 404 黑盒不可达两项登记不冒充，见
  第 62 轮报告 §2/§3。
- **套件口径修正（非产品缺陷、断言未放宽）**：未知
  账号 403 令牌核对先行；方案确认流改 mock 方案面。
- **收尾门**：Playwright API `21 passed` + Cucumber
  `371 scenarios (371 passed)` / `4170 steps (4170 passed)`
  + E2E `44 passed (3.5m)` skipped 0，零回退；数字原文与
  失败定性见第 62 轮报告。

### 第 63 轮落地注记（2026-12-15，B1/B3/B4/B5 + A16 核验）

- **新卷** round63-b1b5 5 场景落地（见卷行）；E2E 增
  omp/oms/wms-round63-b1b5 7 例，套件 44 → 51 例
  skipped 0。两栈后端强制 ClamAV provider，跑全量前
  须确认本机 clamd 运行（scripts/clamav-local.sh）。
- **覆盖口径**：D0017 B1/B3/B4/B5 + 盘点 A16 QA
  接续销项；未覆盖登记见第 63 轮报告 §3。
- **套件口径修正（非产品缺陷、断言未放宽）**：步超时、
  目录必填参数、周转分母正品口径、菜单定位、OMS
  可信设备与余额弹窗、锁藏文案原文，见报告 §2。
- **收尾门**：Playwright API `21 passed` + Cucumber
  `376 scenarios (376 passed)` / `4180 steps (4180 passed)`
  + E2E `51 passed (5.2m)` skipped 0，零回退；数字原文与
  失败定性见第 63 轮报告。

### 第 64 轮落地注记（2026-12-15，平台层骨架核验）

- **新卷** round64-platform 4 场景 + D-64-01 缺陷隔离腿
  1 场景落地（见卷行）；E2E 增 omp-platform 2 例，套件
  51 → 53 例。QA 两栈只注入测试用 Shopify webhook
  secret（client-id/redirect 未配置），未配置明示与
  webhook 好签名进池同栈实证；跑全量前确认 clamd 运行。
- **覆盖口径**：D0017 B2 平台层骨架 QA 接续销项；真实
  凭证成功路与其余六平台未覆盖登记见第 64 轮报告 §3。
- **缺陷 D-64-01（S2）**：webhook 坏签名异常登记被
  receiveWebhook 事务回滚吞掉（§92 声称登记），断言
  保留正确行为、@d64-01 tag 隔离（cucumber.mjs 排除，
  同 fixme 口径），Backend 修复后去排除转绿验收。
- **收尾门**：Playwright API `21 passed` + Cucumber
  `380 scenarios (380 passed)` / `4188 steps (4188 passed)`
  + E2E 平台两例绿（既有 OMS 附件例弹窗超时复跑定性
  见第 64 轮报告 §2），零回退、断言未放宽。

- **新卷** wp10-round65-residual 3 场景 + R64-05 去
  @d64-01 隔离转绿（cucumber.mjs 排除移除）；E2E 增
  wms-round65-residual 2 例，套件 53 → 55 例。跑全量前
  确认 clamd 运行（重启停摆已重起复跑）。
- **覆盖口径**：盘点 A24/A26/A27 核销链/A28 白名单/
  A29 销项；A25、A27 租户隔离、A28 页面中间态、A30
  残余黑盒不可达登记见第 65 轮报告 §3，不冒充。
- **收尾门**：Playwright API `21 passed (8.4s)` +
  Cucumber `384 scenarios (384 passed)` /
  `4229 steps (4229 passed)` + E2E `55 passed (6.0m)`
  skipped 0、`E2E ALL PASS`、`AUTOMATION ALL PASS`，
  零产品缺陷、断言未放宽；首跑套件口径定性见报告 §2。

## 待转化规划（按建议批次顺序）

| 批次 | feature 文件（规划名） | 用例范围 | 条数 | 前置条件 |
|---|---|---|---|---|
| B1 | `wp06-abnormal-intercept.feature` | TC-WP06 其余（异常落点/截单/分区校验） | 10（原估 24 含跨卷引用，勾稽更正见上注记） | ✅ 已全部落地（10 条，含 TC-WP06-005 第 20 轮补转）；WP-06 卷 12 条全转 |
| B2 | `wp05-outbound-chain.feature` | TC-WP05（一件代发出库全链） | 15（原估 19，勾稽更正见 B2 注记） | ✅ **15 条全落地**（17 场景）：11 条 B2 先行 + 002/012/013/014 于 QA 第 22 轮收官补转，前置缺口（种子夹具 / 转运 REST 端点）均已销项 |
| B3 | `wp04-inbound-chain.feature` | TC-WP04（入库→上架/认领/退货） | 18（原估 26，勾稽更正见 B3 注记） | ✅ **18 条全转落地**（24 场景）：第 23 轮全转 14 条 + 部分转 4 条；第 24 轮收官补转 002/015/016/017 缺口腿与 004 终态腿（端点见 backend/README §34），WP-04 卷全转 |
| B4 | `wp03-inventory.feature` | TC-WP03（库存内核/FIFO 锁定） | 12（原估 15，勾稽更正见 B4 注记） | ✅ **12 场景落地（第 25 轮收官）**：全转 11 条（含 008 补转）+ 部分转 1 条（011 处置出仓腿维持登记：disposeDefective 无生产调用方、REST 不可达，见第 25 轮收官注记）；回读已全切换 REST |
| B5 | `wp07-billing-base.feature` | TC-WP07（报价方案/操作费/授信） | 25（原估 41，勾稽更正见 B5 注记） | ✅ **28 场景落地（B5 20 + 第 26 轮补转 8）**：全转 14 + 结构转 8 + 部分转 1（013 有凭证腿，缺口②待 WP-10 工作站；**第 40 轮已随换标作业面落地补转销项，013 转全转，WP-07 卷现口径 = 全转 15 + 结构转 8 + 部分转 0，见第 40 轮落地注记**）；010 留 B6 跨卷、012 已由 wp05-012 覆盖结构；缺口①③④⑤⑥已随计费侧端点补齐包销项（见第 26 轮补转收官注记）；金额预期已于 2026-12-08 由黄金卷（golden-mechanisms.feature）逐条钉入（见黄金数据集金额钉入注记） |
| B6 | `wp08-freight-engine.feature` | TC-WP08（物流费引擎，含机制 029~041） | 41（原估 59，勾稽更正见 B6 注记）+ 跨卷 TC-WP07-010 | ✅ **52 场景收官（第 27 轮补转）**：全转 24 + 结构转 16 + 部分转 1（028 分隔符变体为 REST 垫片限制）+ 跨卷结构转 1（TC-WP07-010）；缺口①②③已随物流费端点补齐包销项（backend/README §40）；同步状态段价漂移观察项按 §40.2 定案维持现口径（见第 27 轮补转收官注记） |
| B7 | `wp09-billing-closeout.feature` | TC-WP09（费用单/账单/核销） | 15（原估 20，勾稽更正见 B7 注记） | ✅ **15 场景落地**：全转 11 + 结构转 1（001★，金额锚待黄金批准）+ 部分转 3（005 日期选择器腿留 B10、007 OCR 腿无 REST 面、008 操作日志腿无查询端点）；收口恒等全钉（试算=实扣=扣减、D0008 三值恒等、账单总额勾稽、核销双端对账、流水链复算）；缺口与实测注记见 B7 批次落地注记；**008 操作日志腿已于 B8/B9 补转销项（008 转全转，见补转注记）** |
| B8 | `wp01-platform.feature` | TC-WP01（租户/账号/权限） | 16（原估 23，勾稽更正见 B8 注记） | ✅ **14 场景落地**：全转 4（005/007/010/013）+ 部分转 5（001 OMS 树无 REST 面、004 设置腿夹具代偿 + 聚合腿未暴露、006 UI 三腿留 B10、012 软删腿无端点、015 审计只读回读代偿）+ 未转 7（002/003/008/009/011/014/016 端点缺口）；子账号夹具 = lib/db WP-01 夹具组（断言全走 REST）；缺口与实测注记见 B8 批次落地注记；**B8/B9 补转 +14 场景后：全转 11 + 部分转 3（004/006/011）+ 未转 2（014/016），见 B8/B9 补转落地注记** |
| B9 | `wp02-masterdata.feature` | TC-WP02（主数据） | 10（原估 11，勾稽更正见 B9 注记） | ✅ **16 场景收官（B9 8 + 收官补转 7 + 008 末腿补转 1）**：全转 8（001/002/003/004/005/007/008/010）+ 口径转化 1（006）+ 部分转 1（009 虚拟区删除保护腿卡点：系统无虚拟区对象）；008 被引用删除拦截腿已随箱型引用检查 SPI 落地包（backend/README §46）补转销项；B9 观察项①（停用仓守卫）已销项；勾稽与卡点证据见 WP-02 收官补转注记与 008 末腿补转注记 |
| B10 | `qa/e2e/tests/*-b10-*.spec.ts`（浏览器 E2E，非 Gherkin） | TC-WP10（三端页面集，多为 UI 口径）+ 各卷 UI 腿 | 36 | 🔶 第一批 G1/G2（第 48 轮）+ 第二批 G3/G4（第 49 轮）+ 第三批 G5/G6/G7 第一批（第 50 轮，含 D-48-01 销项）+ 三缺陷销项与 G7 第二批（第 51 轮）+ 首页卡批（第 53 轮）+ D-53 双缺陷销项（第 54 轮）+ 公告附件 2（第 55 轮）+ 对接管理 2（第 56 轮）+ 首页真实数据扩断言（第 58 轮）已转化：冒烟 3 + G1 5 + G2 4 + G3 4 + G4 2 + G5 1 + G6 3 + G7 10 + 公告附件 2 + 对接管理 2 = 36 例，36 passed / skipped 0；TC-WP10-004/007 全转、006 部分转（C 类 #6–#8 待拍板），路线图见 qa/e2e/README |

合计与用例库 182 条的勾稽：各卷条数含跨卷引用条目（如 WP08 的 59 含被引条目），
逐条唯一计数以用例库原文为准；每批落地时在本表补「已落地」行并给出逐条编号清单。
