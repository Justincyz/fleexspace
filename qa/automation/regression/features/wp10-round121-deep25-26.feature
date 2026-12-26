# language: zh-CN
# QA 第 121 轮：深挖二十五/二十六轮黑盒（backend §148、frontend §118）。
# REST 面核验 operator 带令牌落痕=员工账号（汇率审计/公告 createdBy，
# 旧两处 omp-operator 断言同步为 qaauto）、容量共池（凭证体积计入
# 水位+公告超限拒收中性文案）、并发 dispatch 自动确认恰尝试一次
# （到期消息 DbTool 摆位 next_retry_at，断言全走 REST）。页面面
# （P1 脏弹窗关闭路抽面/容量共池呈现/凭证拒收提示）见 qa/e2e
# omp/oms-round121。无新增 TC-WP 编号，互引 D0014 容量口径、异常
# 必有落点。legacy 无令牌回落 omp-admin/wms-admin（严格模式 REST
# 不可达）、租约过期接管/围栏、巡检分项 detail（24h 去重与第 80
# 轮巡检同窗）由 backend 单测钉住，本轮未加黑盒腿（报告登记）。

功能: 第 121 轮 深挖二十五二十六轮

  背景:
    假如 演示种子已装载且服务可达

  场景: R121-01 operator带令牌落痕为员工账号
    那么 operator落痕语义正确

  场景: R121-02 容量共池凭证计入水位公告超限拒收
    那么 容量共池语义正确

  场景: R121-03 并发dispatch自动确认恰尝试一次
    那么 并发dispatch语义正确
