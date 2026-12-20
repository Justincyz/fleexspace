# language: zh-CN
# QA 第 86 轮：资金流水分页（backend/README §120、frontend/README §91）。
# OMP GET /api/omp/balances/flows 与 OMS GET /api/oms/billing/flows
# 由全量列表改分页视图 {items,total,page,size}：page 默认 0、
# size 默认 50 且 1~200 钳制，币种筛选与双端同源同序
# （TC-WP09-013）不变。契约 OMP v1.0.50 / OMS v1.0.35。
# 既有卷全量流水读法已由 api-client 逐页拉齐拼接适配，
# 本卷以单页原始视图断言分页口径本身。
# 隔离：造景充值流水号 RUN 后缀唯一，入账 0.01×3 不回滚
# （流水只增，与既有卷同口径）。

功能: 第 86 轮 资金流水分页钳制与双端一致

  背景:
    假如 演示种子已装载且服务可达

  场景: R86-01 流水分页默认值与 size/page 钳制
    那么 流水分页默认值与钳制正确

  场景: R86-02 流水分页切片拼接等于全量且币种筛选正确
    那么 流水分页切片与币种筛选正确

  场景: R86-03 OMS 与 OMP 流水分页逐页一致
    那么 流水分页双端逐页一致
