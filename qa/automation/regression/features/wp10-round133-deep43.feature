# language: zh-CN
# QA 第 133 轮：深挖四十三轮黑盒（backend §163）。
# REST 面核验：出站 SSRF 守卫——callbackUrl/webhook 私网保存期
# 拒绝（创建+更新双面）、公网放行、存量/rebinding 发送期拒绝；
# 重算意外异常落任务中心 FAILED 且原单未变更、NOT_FOUND 维持
# 404。无新增 TC-WP 编号，承接 D0011 预警与外部对接层口径。

功能: 第 133 轮 深挖四十三轮

  背景:
    假如 演示种子已装载且服务可达

  场景: R133-01 callbackUrl私网保存拒绝公网放行
    那么 callbackUrl私网保存拒绝语义正确

  场景: R133-02 webhook私网保存拒绝公网放行
    那么 webhook私网保存拒绝语义正确

  场景: R133-03 发送期私网目标拒绝不真发
    那么 发送期私网拒绝语义正确

  场景: R133-04 重算意外异常落任务中心FAILED
    那么 重算意外异常落点语义正确
