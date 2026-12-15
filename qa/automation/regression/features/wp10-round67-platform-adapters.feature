# language: zh-CN
# QA 第 67 轮：七平台适配器黑盒核验（Shopify 已于第 64/66
# 轮核验，本卷补 TikTok/eBay/Amazon/Walmart/Temu/Shopline
# 六平台）。口径 = backend/README §98（TikTok shop id）/
# §99（eBay 卖家用户名）/§100（Amazon sellingPartnerId、
# PII/RDT）/§101（Walmart partnerId、卖家凭证录入）/§102
# （Temu mallId、卖家 token 录入）/§103（Shopline 店铺
# 域名、private token 录入），契约 integration v1.3.2–v1.3.7。
# 造景：QA 栈不注入六平台应用凭证（run-all.sh 仅注入测试用
# Shopify webhook secret）——未配置明示拒绝、信封 webhook
# 坏签名 fail-closed + 异常落点、未授权手动触发守卫可黑盒
# 实证；真实联通（授权换令牌/拉单/回写/发货确认成功路、
# 好签名进池）待各平台申请 + 安全渠道交付凭证后另包，
# 不冒充已联通。隔离：店铺标识 RUN 后缀唯一，After 解绑
# 至 DISABLED 终态；文件名 wp10- 后排避免影响靠前各卷口径。

功能: 第 67 轮 六平台适配器

  背景:
    假如 演示种子已装载且服务可达

  场景: R67-01 六平台登记口径与未配置明示拒绝——登记待授权归一小写、发起授权 400 PLATFORM_NOT_CONFIGURED 不残留、未知平台未实现拒绝、坏 state 回调 401
    那么 六平台登记与未配置明示拒绝正确

  场景: R67-02 custom token 支持矩阵——TikTok/eBay/Amazon 不支持明示、Walmart 凭证格式与 Temu 未配置与 Shopline 坏 token 校验失败不落库状态不动
    那么 六平台 custom token 支持矩阵正确

  场景: R67-03 信封 webhook 坏签名落点——六平台信封解析定位店铺与主题、验签 fail-closed 401、异常队列逐平台登记、未知店铺 404
    那么 六平台信封 webhook 坏签名落点正确

  场景: R67-04 未授权手动触发守卫——六平台拉单 FAILED 明示未授权、库存未启用 SKIPPED、同步记录六计数、解绑清令牌
    那么 六平台未授权手动触发守卫正确
