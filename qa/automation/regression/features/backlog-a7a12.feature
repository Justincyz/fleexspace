# language: zh-CN
# 盘点 A7/A8 + A11/A12 核验卷（QA 第 61 轮，2026-12-14）：
# 口径 = 开发文档/剩余登记项盘点-20261214.md A7 绑定清单分页 /
# A8 员工候选全量 / A11 mock 试算对齐 / A12 逐箱重量事实；
# 被核对象 = backend/README §87（契约 OMP v1.0.33）+ §88
# （契约 OMP v1.0.34 / OMS v1.0.29）+ frontend/README §68/§69。
# 造景纪律：绑定/试算全走 REST（员工/客户/隔离仓/方案/费用项
# 场景自建）；候选超 200 造景为 DbTool 夹具直落 205 名员工
# （同 backend §87 单测口径，绕建号哈希、防污染唯一可见卷），
# 断言全走 REST、场景内清理。金额预期由场景自设输入推导，
# 非黄金数据集锚点。OMS 提交门槛 114.500000 为 frontend §69
# mock 夹具构成（运费段 20 + 操作费 89 + 出库处理费 5 档 +
# JDT 订单处理费 0.5）；其根因判别 = 票总重 29.993kg 换算
# 66.13lb 落 60–120lb 档得 5（误作 kg 数值落 2.5 档得 112），
# R61-04 以真服务试算复断该判别与操作费构成 94.5
# （89 + 5 + 0.5，运费段 20 为 mock 物流费、不在种子方案内，
# 不冒充真链总计）；种子 HEAVY×2 试算 112 为另一场景
# （d0007 卷），与本口径不混。
# 余额纪律：试算不落账、不涉余额，本卷无 @r32balance。

功能: 盘点 A7/A8 绑定分页与候选全量 + A11/A12 试算五标量与逐箱事实

  背景:
    假如 演示种子已装载且服务可达

  场景: R61-01 绑定清单分页形状——筛选分页不重不漏、越界空页、非法参数与互斥 400
    假如 新建员工 "责" 无上级
    并且 新建客户 "绑一"
    并且 新建客户 "绑二"
    并且 新建客户 "未绑"
    并且 客户 "绑一" 绑定负责员工 "责"
    并且 客户 "绑二" 绑定负责员工 "责"
    那么 绑定清单按员工 "责" 分页形状正确且两页不重不漏
    并且 绑定清单未绑定筛选含客户 "未绑" 且行内员工为空
    并且 绑定清单默认分页形状正确
    并且 绑定清单非法分页与筛选互斥均回 400

  场景: R61-02 员工候选全量超 200 不截断——全状态、status 与 keyword 收窄、无 passwordHash
    那么 候选端点在 205 名夹具员工下全量下发不截断且收窄正确

  场景: R61-03 试算五标量判别与逐箱合格箱——OMP/OMS 同值、省略空集、负值 400
    当 新建隔离计费仓库 "R61W03"
    当 为演示客户在隔离仓新建方案 "R61-P03"，有效期 "2026-01-01" 至 "2026-12-31" 并审核通过
    当 新建五标量费用项 "R61-标量试算费"，参数如下：
    | category | OUTBOUND_OPERATION |
    | calcVariable | QTY |
    | pricingMode | PER_UNIT |
    | tierPrice | 2 |
    | freeQty | 2 |
    | minCharge | 5 |
    | maxCharge | 30 |
    当 新建五标量费用项 "R61-除数6000费"，参数如下：
    | category | OUTBOUND_OPERATION |
    | calcVariable | TICKET_WEIGHT |
    | pricingMode | FLAT_PER_TICKET |
    | weightBasis | MAX_ACTUAL_VOLUMETRIC |
    | tiers | (0,16]=1;(16,10000]=10 |
    | dimDivisor | 6000 |
    当 新建五标量费用项 "R61-除数缺省费"，参数如下：
    | category | OUTBOUND_OPERATION |
    | calcVariable | TICKET_WEIGHT |
    | pricingMode | FLAT_PER_TICKET |
    | weightBasis | MAX_ACTUAL_VOLUMETRIC |
    | tiers | (0,16]=1;(16,10000]=10 |
    当 新建五标量费用项 "R61-合格箱费"，参数如下：
    | category | OUTBOUND_OPERATION |
    | calcVariable | ELIGIBLE_BOX_QTY |
    | pricingMode | PER_UNIT |
    | tierPrice | 2 |
    | boxWeightLimitLb | 50 |
    当 把费用项 "R61-标量试算费" 挂到方案 "R61-P03"
    当 把费用项 "R61-除数6000费" 挂到方案 "R61-P03"
    当 把费用项 "R61-除数缺省费" 挂到方案 "R61-P03"
    当 把费用项 "R61-合格箱费" 挂到方案 "R61-P03"
    当 试算隔离仓出库：件数 10，实重 1 kg，无尺寸
    那么 试算结果含操作费行 "R61-标量试算费" 金额为 16
    并且 试算结果不含操作费行 "R61-合格箱费"
    当 试算隔离仓出库：件数 4，实重 1 kg，无尺寸
    那么 试算结果含操作费行 "R61-标量试算费" 金额为 5
    当 试算隔离仓出库：件数 20，实重 1 kg，无尺寸
    那么 试算结果含操作费行 "R61-标量试算费" 金额为 30
    当 试算隔离仓出库：件数 2，实重 1 kg，无尺寸
    那么 试算结果不含操作费行 "R61-标量试算费"
    当 试算隔离仓出库：件数 1，实重 1 kg，尺寸 50×45×40 cm
    那么 试算结果含操作费行 "R61-除数6000费" 金额为 1
    那么 试算结果含操作费行 "R61-除数缺省费" 金额为 10
    那么 逐箱试算 OMP 与 OMS 同值且省略空集与负值 400 口径正确

  场景: R61-04 OMS 提交门槛单位判别——29.993kg 换算 66.13lb 落 5 档、操作构成 94.5
    当 新建隔离计费仓库 "R61W04"
    当 为演示客户在隔离仓新建方案 "R61-P04"，有效期 "2026-01-01" 至 "2026-12-31" 并审核通过
    当 新建五标量费用项 "R61-出库操作费"，参数如下：
    | category | OUTBOUND_OPERATION |
    | calcVariable | QTY |
    | pricingMode | PER_UNIT |
    | tierPrice | 1 |
    当 新建五标量费用项 "R61-出库处理费"，参数如下：
    | category | OUTBOUND_OPERATION |
    | calcVariable | TICKET_WEIGHT |
    | pricingMode | FLAT_PER_TICKET |
    | weightUnit | LB |
    | tiers | (0,60]=2.5;(60,120]=5 |
    当 新建五标量费用项 "R61-JDT订单处理费"，参数如下：
    | category | OUTBOUND_OPERATION |
    | calcVariable | QTY |
    | pricingMode | FLAT_PER_TICKET |
    | tierPrice | 0.5 |
    当 把费用项 "R61-出库操作费" 挂到方案 "R61-P04"
    当 把费用项 "R61-出库处理费" 挂到方案 "R61-P04"
    当 把费用项 "R61-JDT订单处理费" 挂到方案 "R61-P04"
    那么 门槛构成试算 OMP 与 OMS 操作费同为 94.5 且处理费落 5 档
