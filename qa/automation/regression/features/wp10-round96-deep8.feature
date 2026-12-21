# language: zh-CN
# QA 第 96 轮：深挖八轮黑盒（backend/README §130）。
# ① 充值审核审计：RECHARGE_APPROVED 留痕、detail 含单号金额
#    币种客户、不落银行流水号原文。
# ② 方案废弃审计：PRICING_PLAN_CREATED/DISCARDED 留痕、
#    detail 含编码与终态。
# ③ 预警规则审计：WARNING_RULE_CREATED 归 CONFIGURATION、
#    detail 只记 remindTargetPresent、不落 webhook 原文；
#    删除后 WARNING_RULE_DELETED 留痕。
# ④ 框架三错误统一信封：未知路径 404 NOT_FOUND、方法不支持
#    405、媒体类型不支持 415，后两者 VALIDATION_FAILED，
#    均含 code/message/data 信封而非 Spring 默认错误体。
# 无新增 TC-WP 编号（182 条已收官）。

功能: 第 96 轮 深挖八轮审计完整性与框架错误信封

  背景:
    假如 演示种子已装载且服务可达

  场景: R96-01 充值审核审计留痕且不落流水号
    那么 充值审核审计语义正确

  场景: R96-02 方案废弃审计留痕
    那么 方案废弃审计语义正确

  场景: R96-03 预警规则审计留痕且不落webhook原文
    那么 预警规则审计语义正确

  场景: R96-04 框架三错误统一信封
    那么 框架三错误信封语义正确
