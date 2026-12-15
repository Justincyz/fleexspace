# language: zh-CN
# QA 第 64 轮：平台层骨架核验（REST 数据面；页面腿归 E2E
# omp-platform）。口径 = D0017 B2 + backend/README §92（连接/
# 授权/webhook/三适配面 + Shopify 适配器，契约 OMP v1.0.37 /
# integration v1.3.0）+ §93（未配置凭证异常映射 400）+
# frontend/README §75（平台连接管理面）。
# 造景口径：QA 两栈后端只注入测试用 webhook secret
# （FLEEX_SHOPIFY_CLIENT_SECRET，run-all.sh / run-e2e.sh），
# client-id/redirect-uri 保持未配置——begin-authorization 仍
# 明示 400 PLATFORM_NOT_CONFIGURED（§93 腿），webhook 验签
# 只依赖 secret，好签名可实证进池幂等。真实 Shopify 联通
# （授权回调换令牌/拉单/回写/发货确认成功路）待凭证注入后
# 另包，未授权手动三触发以 FAILED/SKIPPED 运行记录实证守卫。
# 隔离：店铺标识 RUN 后缀唯一；连接无删除路径，After 解绑
# 至 DISABLED 终态。

功能: 第 64 轮 平台层骨架

  背景:
    假如 演示种子已装载且服务可达

  场景: R64-01 登记与授权状态机——待授权登记、重复与未实现平台拒绝、未配置凭证明示 400 不残留、解绑后不可再授权
    那么 平台连接登记授权状态机与未配置明示正确

  场景: R64-02 webhook 验签进池——坏签名 401、好签名进池 CHANNEL_STORE、重复事件幂等、已履约硬排除、未知主题忽略、卸载解绑
    那么 平台 webhook 验签进池幂等与解绑事件正确

  场景: R64-03 映射维护与同步设置守卫——SKU 待审核与激活同键更新、位置映射、比例越界 400 不落值
    那么 平台映射维护与同步设置守卫正确

  场景: R64-04 手动三触发与同步记录——未授权拉单与发货确认 FAILED、库存未启用 SKIPPED 启用后 FAILED、六计数齐备、解绑清令牌
    那么 平台手动三触发守卫与同步记录六计数正确

  # D-64-01 第 65 轮去隔离转绿（backend §94 修复验收）。
  场景: R64-05 webhook 坏签名异常登记落点（D-64-01 转绿）
    那么 平台 webhook 坏签名异常登记落点正确
