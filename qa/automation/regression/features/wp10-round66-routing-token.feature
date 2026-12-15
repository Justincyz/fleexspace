# language: zh-CN
# QA 第 66 轮：Shopify custom token + 多仓选仓黑盒核验。
# 口径 = backend/README §96（custom app token 录入校验/密文
# 不回显/custom secret 验签/解绑清密，契约 OMP v1.0.39）+
# §97（多仓选仓第一阶段只做美国：有货仓集合→承运商 zone
# 比较→同 zone 优先级、异常落点、留痕，契约 OMP v1.0.40）
# + frontend/README §77（页面腿归 E2E omp-round66）。
# 造景：custom token 成功路需真实客户店铺 token（回读
# myshopifyDomain），黑盒不可达——本卷钉拒绝两态（空 token
# /坏 token 明示拒绝、状态不动、异常落点、token 不回显）与
# 解绑态守卫，成功路维持后端替身测试覆盖，不冒充已联通。
# 选仓以演示客户 + 自建隔离仓 B 造景（种子仓有货、隔离仓
# 入库上架），配置在场景内启用、After 停用恢复指定仓口径；
# 文件名 wp10- 后排避免影响靠前各卷余额/库存口径。

功能: 第 66 轮 Shopify custom token 与多仓选仓

  背景:
    假如 演示种子已装载且服务可达

  场景: R66-01 custom token 录入拒绝两态——空 token 明示、坏 token 校验失败不落库状态不动异常落点、解绑后不可录入
    那么 custom token 录入拒绝与异常落点正确

  场景: R66-02 选仓配置与 zone 数据面守卫——未配置 404、优先级重复与不存在仓拒绝、zone 校验、整表导入原子替换
    那么 选仓配置与 zone 数据面守卫正确

  场景: R66-03 选仓成功——zone 更小胜优先级、同 zone 优先级定序、留痕落单、锁定在选中仓
    那么 多仓选仓 zone 比较与留痕正确

  场景: R66-04 选仓异常落点与非美国跳过——无有货仓与无 zone 数据落 ROUTING_FAILED 不锁、非美国订单不进选仓
    那么 选仓异常落点与非美国跳过正确
