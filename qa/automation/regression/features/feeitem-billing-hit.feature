# language: zh-CN
# 费用项计费命中卷（第 32 轮转化，2026-12-09）：前端主数据簇包与费用项
# 条件编辑面对齐包两度登记的重点核验项——费用项经 real 保存面真实下发
# 条件后，计费引擎在真实单据事实上按条件求值命中/不命中是否正确。
# 用例库无专属 TC 编号，本卷场景自建，依据逐项登记如下：
#   - 契约 OMP v1.0.18（FeeItemSave 写入面 / FeeItemView 回读面：实体 +
#     rules，条件三段 Field/算子/值与写入同源对称）；
#   - frontend/README §27/§28（费用项 CRUD 接真、条件编辑面按后端
#     Field/算子/值模型对齐、real 保存真实下发条件）；
#   - backend/README §53（回读面补规则/分档）；
#   - 后端求值语义（FeeCalculationService 实读）：条件集 AND、多规则
#     命中叠加、字符串字段仅 EQ/NE、数值字段六算子 compareTo、
#     金额 = 调整后单价 × 计费量（FLAT_PER_TICKET 恒取单价）、4 位小数
#     HALF_UP；渠道绑定（applicableChannels）与条件（CHANNEL_CODE）
#     是两回事，本卷费用项一律 ALL_CHANNELS 绑定，专验条件求值。
#
# 造数口径：费用项一律经 REST 保存面创建（与页面 feeItemToSavePayload
# 同款 rules 载荷，复用 wp07.steps 的构造器）；方案/挂载/产品/入库/
# 出库全走真实业务链，费用单在上架完成（入库）/出库完成（出库）时点
# 生成后回读断言。
#
# 渠道覆盖前置（R32-01/03 的 GOFO 腿）：出库提交有「分区称重校验」——
# 订单渠道必须有覆盖收件邮编的分区段（覆盖段 = 过渡表 ∪ 该渠道全部
# 物流费的分区行派生，FreightCoverageSource 实读），无段即落
# VALIDATION_FAILED_ABNORMAL 异常单、根本到不了计费。种子仅 USPS
# 配有物流费与分区，故 GOFO 腿先经 REST 直建一条 GOFO 物流费（无段
# 表 → 计费引擎不出物流费行）并设置 90000-99999 分区行，只为派生
# 覆盖段；这是渠道可达性的真实配置面，非夹具绕行。
#
# 金额断言口径：本卷金额预期全部由场景自设输入推导（分档单价 × 计费
# 量，场景原文内明示算式），非黄金数据集锚点值——验的是「条件命中后
# 金额按命中规则分档正确计算」，与机制黄金卷的锚点比对分工不同。
#
# 余额纪律（第 30 轮登记红线承接）：不给演示客户充值——不走充值
# 面、不落账户流水。本卷费用合计约 51 USD，种子可下单 150（余额
# 100 + 授信 50）对本卷自身足额；但全量实测发现本卷扣费会边际
# 压低可下单、挤压后续卷 wp05-001 截断重提的 D0007 试算覆盖前提
# （带本卷全量两跑该场景均红于重提断言、对照跑与隔离跑均通过，
# 见第 32 轮报告），故登记余额中性化夹具（lib/db.ts 第 32 轮组）：
# 本卷每场景 Before 以 DbTool 快照演示客户 USD 余额、After 逐分
# 还原（@r32balance 标签钩子），本卷对下游余额状态零净影响；
# 本卷扣费后可下单仍低于预警余额 200，亦不改变 TC-WP07-023 的
# 预警触发前提。
#
# 清理纪律：仓库/方案/费用项/产品均为场景自建（隔离仓 R32W*），
# 单据全部走完闭环（入库上架完成、出库完成），无残留待处理单据；
# 租户级配置留痕与既有各卷同口径（按名称/编码隔离，不删除）。

@r32balance
功能: 费用项 real 保存后计费命中——条件求值链、整体替换与算子边界（第 32 轮）

背景:
假如 演示种子已装载且服务可达

# ---------------------------------------------------------- 渠道代码条件
场景: R32-01 渠道代码条件 EQ/NE 求值——USPS 单双命中、GOFO 单双不命中、无条件项两单照计
当 新建隔离计费仓库 "R32W01"
当 为演示客户在隔离仓新建方案 "R32-P01"，有效期 "2026-01-01" 至 "2026-12-31" 并审核通过
当 新建费用项 "R32-USPS渠道费"，参数如下：
| category | OUTBOUND_OPERATION |
| calcVariable | TICKET |
| pricingMode | FLAT_PER_TICKET |
| tierPrice | 0.5 |
| condition | CHANNEL_CODE EQ USPS |
当 新建费用项 "R32-非GOFO渠道费"，参数如下：
| category | OUTBOUND_OPERATION |
| calcVariable | TICKET |
| pricingMode | FLAT_PER_TICKET |
| tierPrice | 0.7 |
| condition | CHANNEL_CODE NE GOFO |
当 新建费用项 "R32-无条件基础费"，参数如下：
| category | OUTBOUND_OPERATION |
| calcVariable | TICKET |
| pricingMode | FLAT_PER_TICKET |
| tierPrice | 0.3 |
当 把费用项 "R32-USPS渠道费" 挂到方案 "R32-P01"
当 把费用项 "R32-非GOFO渠道费" 挂到方案 "R32-P01"
当 把费用项 "R32-无条件基础费" 挂到方案 "R32-P01"
当 演示客户新建产品 "R32-SKU-01" 并维护，参数如下：
| weightKg | 0.5 |
| lengthCm | 10 |
| widthCm | 8 |
| heightCm | 5 |
当 产品 "R32-SKU-01" 入库上架 4 件至隔离仓库位
当 运营直建物流费 "R32-GOFO覆盖甲"，渠道 "GOFO"（KG 段总价）
当 运营为物流费 "R32-GOFO覆盖甲" 设置分区行，行如下：
| zoneCode | zipFrom | zipTo |
| Z1 | 90000 | 99999 |
当 演示客户在隔离仓以渠道代码 "USPS" 完成产品 "R32-SKU-01" 出库单 1 件
那么 最近出库单费用单含费用项 "R32-USPS渠道费" 的应收行
那么 最近出库单费用单中费用项 "R32-USPS渠道费" 行金额为 0.5
那么 最近出库单费用单含费用项 "R32-非GOFO渠道费" 的应收行
那么 最近出库单费用单中费用项 "R32-非GOFO渠道费" 行金额为 0.7
那么 最近出库单费用单中费用项 "R32-无条件基础费" 行金额为 0.3
当 演示客户在隔离仓以渠道代码 "GOFO" 完成产品 "R32-SKU-01" 出库单 1 件
那么 最近出库单费用单不含费用项 "R32-USPS渠道费" 的应收行
那么 最近出库单费用单不含费用项 "R32-非GOFO渠道费" 的应收行
那么 最近出库单费用单含费用项 "R32-无条件基础费" 的应收行
那么 最近出库单费用单中费用项 "R32-无条件基础费" 行金额为 0.3

# ---------------------------------------------------------- 到仓方式 + 分档组合
场景: R32-02 到仓方式条件与数量分档组合——整柜两档金额、散货不命中、无条件项照计
当 新建隔离计费仓库 "R32W02"
当 为演示客户在隔离仓新建方案 "R32-P02"，有效期 "2026-01-01" 至 "2026-12-31" 并审核通过
当 新建费用项 "R32-整柜分档费"，参数如下：
| category | INBOUND_OPERATION |
| calcVariable | QTY |
| pricingMode | PER_UNIT |
| tiers | (0,10]=1.5;(10,100]=1.2 |
| condition | ARRIVAL_TYPE EQ FCL_20GP |
当 新建费用项 "R32-入库基础费"，参数如下：
| category | INBOUND_OPERATION |
| calcVariable | QTY |
| pricingMode | PER_UNIT |
| tierPrice | 0.2 |
当 把费用项 "R32-整柜分档费" 挂到方案 "R32-P02"
当 把费用项 "R32-入库基础费" 挂到方案 "R32-P02"
当 演示客户新建产品 "R32-SKU-02" 并维护，参数如下：
| weightKg | 0.5 |
| lengthCm | 10 |
| widthCm | 8 |
| heightCm | 5 |
当 产品 "R32-SKU-02" 以 "FCL_20GP" 到仓方式入库上架 5 件至隔离仓库位
那么 最近入库单费用单含费用项 "R32-整柜分档费" 的应收行
那么 最近入库单费用单中费用项 "R32-整柜分档费" 行金额为 7.5
那么 最近入库单费用单中费用项 "R32-入库基础费" 行金额为 1
当 产品 "R32-SKU-02" 以 "CARTON" 到仓方式入库上架 5 件至隔离仓库位
那么 最近入库单费用单不含费用项 "R32-整柜分档费" 的应收行
那么 最近入库单费用单中费用项 "R32-入库基础费" 行金额为 1
当 产品 "R32-SKU-02" 以 "FCL_20GP" 到仓方式入库上架 20 件至隔离仓库位
那么 最近入库单费用单中费用项 "R32-整柜分档费" 行金额为 24
那么 最近入库单费用单中费用项 "R32-整柜分档费" 行的计费痕迹含 "落档(10,100]"

# ---------------------------------------------------------- 条件整体替换
场景: R32-03 费用项条件整体替换后按新条件求值——旧条件不再命中、新条件命中
当 新建隔离计费仓库 "R32W03"
当 为演示客户在隔离仓新建方案 "R32-P03"，有效期 "2026-01-01" 至 "2026-12-31" 并审核通过
当 新建费用项 "R32-可替换渠道费"，参数如下：
| category | OUTBOUND_OPERATION |
| calcVariable | TICKET |
| pricingMode | FLAT_PER_TICKET |
| tierPrice | 0.9 |
| condition | CHANNEL_CODE EQ USPS |
当 新建费用项 "R32-替换反证基础费"，参数如下：
| category | OUTBOUND_OPERATION |
| calcVariable | TICKET |
| pricingMode | FLAT_PER_TICKET |
| tierPrice | 0.3 |
当 把费用项 "R32-可替换渠道费" 挂到方案 "R32-P03"
当 把费用项 "R32-替换反证基础费" 挂到方案 "R32-P03"
当 演示客户新建产品 "R32-SKU-03" 并维护，参数如下：
| weightKg | 0.5 |
| lengthCm | 10 |
| widthCm | 8 |
| heightCm | 5 |
当 产品 "R32-SKU-03" 入库上架 6 件至隔离仓库位
当 运营直建物流费 "R32-GOFO覆盖乙"，渠道 "GOFO"（KG 段总价）
当 运营为物流费 "R32-GOFO覆盖乙" 设置分区行，行如下：
| zoneCode | zipFrom | zipTo |
| Z1 | 90000 | 99999 |
当 演示客户在隔离仓以渠道代码 "USPS" 完成产品 "R32-SKU-03" 出库单 1 件
那么 最近出库单费用单中费用项 "R32-可替换渠道费" 行金额为 0.9
当 运营把费用项 "R32-可替换渠道费" 的条件替换为 "CHANNEL_CODE EQ GOFO"
当 演示客户在隔离仓以渠道代码 "USPS" 完成产品 "R32-SKU-03" 出库单 1 件
那么 最近出库单费用单不含费用项 "R32-可替换渠道费" 的应收行
那么 最近出库单费用单含费用项 "R32-替换反证基础费" 的应收行
当 演示客户在隔离仓以渠道代码 "GOFO" 完成产品 "R32-SKU-03" 出库单 1 件
那么 最近出库单费用单中费用项 "R32-可替换渠道费" 行金额为 0.9

# ---------------------------------------------------------- 数值算子边界
场景: R32-04 数值条件四算子边界——最重 SKU 恰 2kg 时 GTE/LTE 命中而 GT/LT 不命中，两侧对照
当 新建隔离计费仓库 "R32W04"
当 为演示客户在隔离仓新建方案 "R32-P04"，有效期 "2026-01-01" 至 "2026-12-31" 并审核通过
当 新建费用项 "R32-GTE重量费"，参数如下：
| category | OUTBOUND_OPERATION |
| calcVariable | TICKET |
| pricingMode | FLAT_PER_TICKET |
| tierPrice | 1.1 |
| condition | MAX_SKU_WEIGHT_KG GTE 2 |
当 新建费用项 "R32-GT重量费"，参数如下：
| category | OUTBOUND_OPERATION |
| calcVariable | TICKET |
| pricingMode | FLAT_PER_TICKET |
| tierPrice | 1.2 |
| condition | MAX_SKU_WEIGHT_KG GT 2 |
当 新建费用项 "R32-LTE重量费"，参数如下：
| category | OUTBOUND_OPERATION |
| calcVariable | TICKET |
| pricingMode | FLAT_PER_TICKET |
| tierPrice | 1.3 |
| condition | MAX_SKU_WEIGHT_KG LTE 2 |
当 新建费用项 "R32-LT重量费"，参数如下：
| category | OUTBOUND_OPERATION |
| calcVariable | TICKET |
| pricingMode | FLAT_PER_TICKET |
| tierPrice | 1.4 |
| condition | MAX_SKU_WEIGHT_KG LT 2 |
当 把费用项 "R32-GTE重量费" 挂到方案 "R32-P04"
当 把费用项 "R32-GT重量费" 挂到方案 "R32-P04"
当 把费用项 "R32-LTE重量费" 挂到方案 "R32-P04"
当 把费用项 "R32-LT重量费" 挂到方案 "R32-P04"
当 演示客户新建产品 "R32-SKU-W2" 并维护，参数如下：
| weightKg | 2 |
| lengthCm | 10 |
| widthCm | 8 |
| heightCm | 5 |
当 演示客户新建产品 "R32-SKU-W3" 并维护，参数如下：
| weightKg | 3 |
| lengthCm | 10 |
| widthCm | 8 |
| heightCm | 5 |
当 演示客户新建产品 "R32-SKU-W1" 并维护，参数如下：
| weightKg | 1 |
| lengthCm | 10 |
| widthCm | 8 |
| heightCm | 5 |
当 产品 "R32-SKU-W2" 入库上架 2 件至隔离仓库位
当 产品 "R32-SKU-W3" 入库上架 2 件至隔离仓库位
当 产品 "R32-SKU-W1" 入库上架 2 件至隔离仓库位
当 演示客户在隔离仓完成产品 "R32-SKU-W2" 出库单 1 件
那么 最近出库单费用单中费用项 "R32-GTE重量费" 行金额为 1.1
那么 最近出库单费用单不含费用项 "R32-GT重量费" 的应收行
那么 最近出库单费用单中费用项 "R32-LTE重量费" 行金额为 1.3
那么 最近出库单费用单不含费用项 "R32-LT重量费" 的应收行
当 演示客户在隔离仓完成产品 "R32-SKU-W3" 出库单 1 件
那么 最近出库单费用单中费用项 "R32-GT重量费" 行金额为 1.2
那么 最近出库单费用单中费用项 "R32-GTE重量费" 行金额为 1.1
那么 最近出库单费用单不含费用项 "R32-LTE重量费" 的应收行
那么 最近出库单费用单不含费用项 "R32-LT重量费" 的应收行
当 演示客户在隔离仓完成产品 "R32-SKU-W1" 出库单 1 件
那么 最近出库单费用单中费用项 "R32-LT重量费" 行金额为 1.4
那么 最近出库单费用单中费用项 "R32-LTE重量费" 行金额为 1.3
那么 最近出库单费用单不含费用项 "R32-GT重量费" 的应收行
那么 最近出库单费用单不含费用项 "R32-GTE重量费" 的应收行
