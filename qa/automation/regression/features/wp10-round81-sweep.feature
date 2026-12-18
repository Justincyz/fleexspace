# language: zh-CN
# QA 第 81 轮：清扫腿核验。口径 = backend/README §115
# （入库试算只算 INBOUND_OPERATION、freightTotal 恒 0；
# platformFulfillmentRef 池单呈现、ERP 单 null；存量
# capabilityJson 列表刷新）+ frontend/README §87/§88
# （首页无权限呈现、按钮门、入库试算面/池单引用呈现，
# 页面腿归 E2E omp-round81）。

@round81
功能: 第 81 轮 清扫腿

  背景:
    假如 演示种子已装载且服务可达

  场景: R81-01 入库试算只计入库操作费、运费恒零
    那么 入库试算只计入库费且运费为零

  场景: R81-02 池单履约引用呈现——ERP 单为空、平台引用原样呈现
    那么 池单履约引用呈现正确

  场景: R81-03 存量能力声明列表刷新为现行矩阵
    那么 存量能力声明刷新正确
