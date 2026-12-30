# language: zh-CN
# QA 第 143 轮：深挖五十三轮黑盒（backend §173）。
# REST 面核验：订单池放行建单步失败落 RELEASE_HELD +
# RELEASE_BLOCKED 异常队列（推单后停用仓）；PDA 并发同
# clientActionId 只执行一次、其余 duplicate 回执。无新增
# TC-WP 编号，承接异常必有落点原则。

功能: 第 143 轮 深挖五十三轮

  背景:
    假如 演示种子已装载且服务可达

  场景: R143-01 放行建单受阻落 RELEASE_HELD 与异常队列
    那么 放行建单受阻落点语义正确

  场景: R143-02 PDA 并发同 clientActionId 只执行一次
    那么 PDA 并发同键幂等语义正确
