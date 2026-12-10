# language: zh-CN
# 费用项五标量卷（第 42 轮转化，2026-12-10）：费用项五标量
# （freeQty 免计数量 / dimDivisor 体积重除数 / boxWeightLimitLb 单箱
# 重量上限 lb / minCharge 最低收费 / maxCharge 最高收费）自前端 §46
# 编辑面补齐包起由「数据回环透传」升级为可编辑控件；本卷以 REST 面
# 独立复断其编辑往返等价与引擎消费，并补走 §46 抽验未走通的一条
# 实证——boxWeightLimitLb 的金额消费实扣全链。用例库无专属 TC
# 编号，本卷场景自建，依据逐项登记如下：
#   - frontend/README §46（五标量实读语义：freeQty 不可空、省略/null
#     ≡ 0；其余四字段可空、清空 = null = 不设限/引擎缺省；dimDivisor
#     引擎缺省 5000；min/max 经 clamp 消费；§46 真后端抽验 18 项为
#     本卷 R42-01/02/03 的底本，本卷独立复断不引用其数字下结论）；
#   - backend/README §53（FeeItemView 回读面：实体字段 + rules，
#     写读同源对称）+ FeeItemController/FeeItemService/
#     FeeCalculationService/BillingFactsFactory 实读（见下）。
#
# 引擎消费口径（后端实读，本卷断言据此推导）：
#   - freeQty 仅 PER_UNIT 消费：billable = measure − freeQty，
#     billable ≤ 0 该规则行不出线（FeeCalculationService）；
#   - minCharge/maxCharge 经 clamp() 于两定价模式统一消费：命中
#     金额 > 0 时低于下限按下限、高于上限按上限，null = 不设限；
#   - dimDivisor 仅 TICKET_WEIGHT 且 weightBasis =
#     MAX_ACTUAL_VOLUMETRIC 时消费（体积重 = 总体积 cm³ ÷ 除数，
#     kg 口径），为 null 时引擎取缺省 5000；
#   - ELIGIBLE_BOX_QTY：计费量 = boxWeightsLb 中 ≤ boxWeightLimitLb
#     的箱数（compareTo ≤ 0，含等于）；为 null 时 measure 为空、
#     规则行跳过，保存面先行拦截（FeeItemService.validate 原文
#     「按合格箱数计费须设置单箱重量上限（lb）」）。
#
# 逐箱重量事实口径（BillingFactsFactory.forInbound 实读）：
# 入库费用单事实的逐箱重量并非收货称重录入值——系统无逐箱称重
# 录入面（InboundBox 无重量字段），箱重由箱内产品单重（实测优先）
# × 箱内件数推导后 kg→lb 换算（FeeFacts.kgToLb：kg ÷ 0.45359237，
# 6 位小数 HALF_UP）。本卷 R42-04 即按此真实链路造景：逐箱收货
# （receiveBox 逐箱登记产品与件数）→ 上架完成 → 费用单实扣；
# 不存在「称重数值直入」的面可绕，本卷不造该面、不以夹具写箱重。
#
# 边界箱构造（恰等于上限）：产品单重 1.125 kg × 1 件 = 1.125 kg，
# kgToLb(1.125) = 2.480200 lb（6 位小数恰落 4 位小数 2.4802，与
# box_weight_limit_lb 列 numeric(19,4) 的落库形态逐位相等），
# 设上限 2.4802 即构造「箱重 == 上限」的真等于边界；对照箱：
# 0.5 kg × 1 件 = 1.102311 lb（上限内）、2 kg × 1 件 = 4.409245 lb
# （超上限）。合格箱数 = 2，金额 = 2 × 单价 3 = 6.0000。
#
# 试算口径：试算面 FeeFacts 不携带逐箱重量（§46 已实证），
# ELIGIBLE_BOX_QTY 在试算面 measure 恒为空——其实扣消费只能经
# R42-04 实扣链验证，本卷试算场景（R42-02/03）只覆盖
# freeQty/minCharge/maxCharge/dimDivisor 四标量的试算消费
# （试算与实扣同源 BillingTrialService → FeeCalculationService，
# 仅 OUTBOUND_OPERATION 类目）。
#
# 金额断言口径：本卷金额预期全部由场景自设输入推导（单价 × 计费
# 量 / clamp / 落档，场景原文内明示算式），非黄金数据集锚点值，
# 与 feeitem-billing-hit 卷同口径。
#
# 余额纪律：本卷带 @r32balance 标签，复用第 32 轮余额中性化钩子
# （Before 快照演示客户 USD 余额 / After 逐分还原，夹具登记见
# lib/db.ts 第 32 轮组与 feeitem-billing-hit.feature 文件头注）；
# 本卷真实计费（R42-04 入库费用单 6 USD）对下游余额状态零净
# 影响。试算不落账、不涉余额。
#
# 清理纪律：仓库/方案/费用项/产品均为场景自建（隔离仓 R42W*），
# 入库单据走完上架闭环，无残留待处理单据；租户级配置留痕与既有
# 各卷同口径（按名称/编码隔离，不删除）。

@r32balance
功能: 费用项五标量——编辑往返等价、试算消费判别与合格箱数实扣链（第 42 轮）

背景:
假如 演示种子已装载且服务可达

# ---------------------------------------------------------- REST 往返等价
场景: R42-01 五标量 REST 往返等价——五值保真、PUT 改值、清空回 null、freeQty 省略与 null 均回 0
当 新建五标量费用项 "R42-五标量甲"，参数如下：
| category | OUTBOUND_OPERATION |
| calcVariable | QTY |
| pricingMode | PER_UNIT |
| tierPrice | 2 |
| freeQty | 2 |
| dimDivisor | 6000 |
| boxWeightLimitLb | 2.4802 |
| minCharge | 1.5 |
| maxCharge | 99 |
那么 费用项 "R42-五标量甲" 创建响应五标量为：
| freeQty | 2 |
| dimDivisor | 6000 |
| boxWeightLimitLb | 2.4802 |
| minCharge | 1.5 |
| maxCharge | 99 |
那么 费用项 "R42-五标量甲" 回读五标量为：
| freeQty | 2 |
| dimDivisor | 6000 |
| boxWeightLimitLb | 2.4802 |
| minCharge | 1.5 |
| maxCharge | 99 |
当 运营改写费用项 "R42-五标量甲" 五标量为：
| freeQty | 5 |
| dimDivisor | 7000 |
| boxWeightLimitLb | 3.5 |
| minCharge | 2.5 |
| maxCharge | 100 |
那么 费用项 "R42-五标量甲" 回读五标量为：
| freeQty | 5 |
| dimDivisor | 7000 |
| boxWeightLimitLb | 3.5 |
| minCharge | 2.5 |
| maxCharge | 100 |
当 运营改写费用项 "R42-五标量甲" 五标量为：
| dimDivisor | null |
| boxWeightLimitLb | null |
| minCharge | null |
| maxCharge | null |
那么 费用项 "R42-五标量甲" 回读五标量为：
| freeQty | 5 |
| dimDivisor | null |
| boxWeightLimitLb | null |
| minCharge | null |
| maxCharge | null |
当 运营改写费用项 "R42-五标量甲" 并省略 freeQty
那么 费用项 "R42-五标量甲" 回读五标量为：
| freeQty | 0 |
| dimDivisor | null |
| boxWeightLimitLb | null |
| minCharge | null |
| maxCharge | null |
当 新建五标量费用项 "R42-五标量乙"，参数如下：
| category | OUTBOUND_OPERATION |
| calcVariable | QTY |
| pricingMode | PER_UNIT |
| tierPrice | 2 |
| freeQty | null |
那么 费用项 "R42-五标量乙" 创建响应五标量为：
| freeQty | 0 |
| dimDivisor | null |
| boxWeightLimitLb | null |
| minCharge | null |
| maxCharge | null |
那么 费用项 "R42-五标量乙" 回读五标量为：
| freeQty | 0 |
| dimDivisor | null |
| boxWeightLimitLb | null |
| minCharge | null |
| maxCharge | null |

# ---------------------------------------------------------- 试算四判别
场景: R42-02 试算四判别——扣 freeQty 量、minCharge 下限、maxCharge 封顶、全额减免不出线
当 新建隔离计费仓库 "R42W02"
当 为演示客户在隔离仓新建方案 "R42-P02"，有效期 "2026-01-01" 至 "2026-12-31" 并审核通过
当 新建五标量费用项 "R42-标量试算费"，参数如下：
| category | OUTBOUND_OPERATION |
| calcVariable | QTY |
| pricingMode | PER_UNIT |
| tierPrice | 2 |
| freeQty | 2 |
| minCharge | 5 |
| maxCharge | 30 |
当 把费用项 "R42-标量试算费" 挂到方案 "R42-P02"
当 试算隔离仓出库：件数 10，实重 1 kg，无尺寸
那么 试算结果含操作费行 "R42-标量试算费" 金额为 16
当 试算隔离仓出库：件数 4，实重 1 kg，无尺寸
那么 试算结果含操作费行 "R42-标量试算费" 金额为 5
当 试算隔离仓出库：件数 20，实重 1 kg，无尺寸
那么 试算结果含操作费行 "R42-标量试算费" 金额为 30
当 试算隔离仓出库：件数 2，实重 1 kg，无尺寸
那么 试算结果不含操作费行 "R42-标量试算费"
当 试算隔离仓出库：件数 1，实重 1 kg，无尺寸
那么 试算结果不含操作费行 "R42-标量试算费"

# ---------------------------------------------------------- dimDivisor 两判别
场景: R42-03 dimDivisor 两判别——自定义除数 6000 落一档、缺省 5000 落二档
当 新建隔离计费仓库 "R42W03"
当 为演示客户在隔离仓新建方案 "R42-P03"，有效期 "2026-01-01" 至 "2026-12-31" 并审核通过
当 新建五标量费用项 "R42-除数6000费"，参数如下：
| category | OUTBOUND_OPERATION |
| calcVariable | TICKET_WEIGHT |
| pricingMode | FLAT_PER_TICKET |
| weightBasis | MAX_ACTUAL_VOLUMETRIC |
| tiers | (0,16]=1;(16,10000]=10 |
| dimDivisor | 6000 |
当 新建五标量费用项 "R42-除数缺省费"，参数如下：
| category | OUTBOUND_OPERATION |
| calcVariable | TICKET_WEIGHT |
| pricingMode | FLAT_PER_TICKET |
| weightBasis | MAX_ACTUAL_VOLUMETRIC |
| tiers | (0,16]=1;(16,10000]=10 |
当 把费用项 "R42-除数6000费" 挂到方案 "R42-P03"
当 把费用项 "R42-除数缺省费" 挂到方案 "R42-P03"
当 试算隔离仓出库：件数 1，实重 1 kg，尺寸 50×45×40 cm
那么 试算结果含操作费行 "R42-除数6000费" 金额为 1
那么 试算结果含操作费行 "R42-除数缺省费" 金额为 10

# ---------------------------------------------------------- 合格箱数实扣链
场景: R42-04 合格箱数实扣链——无上限保存拦截、等于上限边界箱计入、超上限箱不计
当 尝试新建五标量费用项 "R42-无上限箱费"，参数如下：
| category | INBOUND_OPERATION |
| calcVariable | ELIGIBLE_BOX_QTY |
| pricingMode | PER_UNIT |
| tierPrice | 3 |
那么 五标量尝试被拦截，HTTP 状态码为 400，文案含 "按合格箱数计费须设置单箱重量上限（lb）"
当 新建隔离计费仓库 "R42W04"
当 为演示客户在隔离仓新建方案 "R42-P04"，有效期 "2026-01-01" 至 "2026-12-31" 并审核通过
当 新建五标量费用项 "R42-合格箱费"，参数如下：
| category | INBOUND_OPERATION |
| calcVariable | ELIGIBLE_BOX_QTY |
| pricingMode | PER_UNIT |
| tierPrice | 3 |
| boxWeightLimitLb | 2.4802 |
当 把费用项 "R42-合格箱费" 挂到方案 "R42-P04"
当 演示客户新建产品 "R42-SKU-EQ" 并维护，参数如下：
| weightKg | 1.125 |
| lengthCm | 10 |
| widthCm | 8 |
| heightCm | 5 |
当 演示客户新建产品 "R42-SKU-LO" 并维护，参数如下：
| weightKg | 0.5 |
| lengthCm | 10 |
| widthCm | 8 |
| heightCm | 5 |
当 演示客户新建产品 "R42-SKU-HI" 并维护，参数如下：
| weightKg | 2 |
| lengthCm | 10 |
| widthCm | 8 |
| heightCm | 5 |
当 演示客户多箱入库上架至隔离仓库位，箱明细如下：
| sku | qty |
| R42-SKU-EQ | 1 |
| R42-SKU-LO | 1 |
| R42-SKU-HI | 1 |
那么 多箱入库单费用单中费用项 "R42-合格箱费" 行金额为 6，计费量为 2
