# language: zh-CN
# QA 第 130 轮：深挖四十轮黑盒（backend §160 + frontend §133）。
# REST 面核验：充值凭证 summary 双端定界与剩余递减、容量水位
# breakdownBytes 三分项和=usedBytes。前端腿在 qa/e2e round130 卷。
# 无新增 TC-WP 编号，承接 D0014。

功能: 第 130 轮 深挖四十轮

  背景:
    假如 演示种子已装载且服务可达

  场景: R130-01 充值凭证summary双端定界与剩余递减
    那么 充值凭证summary语义正确

  场景: R130-02 容量水位三分项和等于已用
    那么 容量水位分项语义正确
