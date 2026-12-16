# language: zh-CN
# QA 第 68 轮：自动发货确认 + A27/A30 腿核验。口径 =
# backend/README §105（出库完成自动发货确认：平台单逐包裹
# tracking 回传、失败入重试队列指数退避上限 8 次死信 +
# 异常落点、不阻断出库、dedup 防重复、ERP 单不走平台
# 确认维持 ORDER_SHIPPED 回调）+ §104（A27 通用费用租户
# 隔离腿、A30 真后端联合残余登记）。
# 造景：QA 栈 Shopify 连接无真实店铺 token（仅测试用
# webhook secret）——好签名 webhook 进池 CHANNEL_STORE →
# 放行 → 出库完成，自动确认必然失败，正好黑盒实证
# 「触发 + 失败重试队列 + 异常落点 + 不阻断 + 不重复
# ORDER_SHIPPED」；成功回传路需真实客户店铺 token，
# 登记未覆盖不冒充。ERP 腿经签名推单同链对照。
# A27：通用费用记录跨租户头错配/他客户建单黑盒隔离；
# A30 三页（公告附件 §60/对接管理 §62/订单池拒绝 §63）
# 页面联合已由 E2E 真栈 omp-announcement-attachments /
# oms-announcement-attachments / omp-integration 覆盖，
# 本轮全量复跑为据，映射见第 68 轮报告。

功能: 第 68 轮 自动发货确认与 A27 隔离

  背景:
    假如 演示种子已装载且服务可达

  # D-68-01 已修复（backend §106），第 69 轮去隔离转绿。
  场景: R68-01 平台单出库完成自动确认触发——失败入重试队列、异常落点、出库不阻断、不重复 ORDER_SHIPPED
    那么 平台单自动确认失败重试落点正确

  场景: R68-02 自动确认防重复——未到期 dispatch 不重复尝试、消息 dedup 恰一条
    那么 平台单自动确认防重复正确

  场景: R68-03 ERP 单不走平台确认——无 PLATFORM_SHIPMENT_CONFIRM、ORDER_SHIPPED 回调照发
    那么 ERP 单不触发平台确认正确

  场景: R68-04 A27 通用费用租户隔离黑盒——跨租户头错配不串读、他客户建单拒绝、记录未被动过
    那么 通用费用租户隔离黑盒正确

  # D-69-01 已修复（backend §107 手动 dispatch 同轮冲刷），
  # 第 70 轮去 @d69-01 隔离转绿，断言不变。
  场景: R69-01 自动确认到期重试——退避到期后 dispatch 重试、attempts 递增、仍停队列不伪造送达
    那么 平台单自动确认到期重试正确
