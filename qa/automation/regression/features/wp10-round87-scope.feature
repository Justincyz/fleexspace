# language: zh-CN
# QA 第 87 轮：OMS 跨客户 customerId 自报守卫（backend/README §121）。
# TokenAuthFilter OMS 面：query 参数或 JSON body 顶层 customerId
# 与令牌归属客户不一致回 403 FORBIDDEN；本客户不受影响；
# body 读后回放，下游建单字节不变。无契约/迁移/规格变更。
# 既有口径同步：oms-inbound-real 自报他客户 ID 由「忽略不扩围」
# 改守卫 403；round83 跨客户读规则由服务层 404 改过滤器先行 403，
# 均为更早拦截、断言未放宽（见第 87 轮报告）。

功能: 第 87 轮 OMS 跨客户 customerId 守卫

  背景:
    假如 演示种子已装载且服务可达

  场景: R87-01 query 自报他客户双向 403、本客户正常
    那么 OMS query 跨客户守卫正确

  场景: R87-02 body 自报他客户建单 403 且不落单、本客户建单正常
    那么 OMS body 跨客户守卫正确

  场景: R87-03 body 数字串与浮点形态他客户不得绕过守卫
    那么 OMS body 变形跨客户不得绕过
