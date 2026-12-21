# language: zh-CN
# QA 第 91 轮：深挖四轮黑盒腿（backend/README §123 + frontend/README §95）。
# ① 账单审计留痕：审核/OMS 确认/核销/废弃四资金动作落审计
#    （BILL_AUDITED/BILL_CONFIRMED/BILL_WRITTEN_OFF/BILL_DISCARDED，
#    actorType/detail 口径 backend §123）。
# ② 账单确认跨客户：他客户令牌确认账单 404 不泄露存在性、
#    账单状态不变，本客户确认正常（§122 登记本轮造景销项）。
# ③ 凭证引用：充值 voucherRef 落单回读、参与幂等指纹
#    （同键同凭证回原单、同键异凭证 409；文件体上传后端无端点登记维持）。
# 页面腿（OMP 流水页/凭证引用呈现/脏离开）见 qa/e2e/tests/
# omp-round91-deep4.spec.ts 与 oms-round91-deep4.spec.ts。
# 无新增 TC-WP 编号（182 条已收官）。

功能: 第 91 轮 账单审计与凭证引用

  背景:
    假如 演示种子已装载且服务可达

  场景: R91-01 账单四动作审计留痕且跨客户确认 404
    那么 账单审计留痕与跨客户确认语义正确

  场景: R91-02 充值凭证引用落单回读且参与幂等指纹
    那么 充值凭证引用语义正确
