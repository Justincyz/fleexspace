# 《飞思博物流管理体系 · 完整开发规格》第 11 章补丁：TikTok Shop / Shopify 平台对接层

- **状态：草稿，待并入规格，未动原规格文件**（用户正在审视原规格，补丁单独成文、待他确认后合并）
- **起因**：2026-12-01 10:06 规格交付后，用户 11:26 交办「在我审视期间，去了解 TikTok 电商、Shopify 独立站电商的 API 接口」；调研报告 11:29 完成（`~/workspace/research_notes/tiktok-shop-shopify-api-integration-20261201-1126/report.md`，265 行，9 个维度 + 对比表）。核查发现：规格第 11 章写于调研之前，只有一句「预留电商平台订单同步与物流商打单两类连接器接口」，调研结论并未落进规格——本补丁就是把结论写成可直接并入的规格条文。
- **核查方法**：规格文件（43,353 字节，2026-12-01 10:06）全文检索 Shopify/TikTok 仅 1 处泛泛提及；工作文档（开发文档.md）亦无 Shopify 条目。报告本身已在聊天里交付（结论版 11:30、对比页 11:35），本补丁只补规格缺口，不重复报告全文。
- **可信度分层（照报告原文）**：Shopify 条目为 `verified live`（2026-12-01 直接拉取 shopify.dev 核实）；TikTok 条目为 `index`（Partner Center 页面 JS 渲染、直接拉取只出壳，两份 2026-11 二次核对源交叉验证）——TikTok 部分在规格里应标「待 Partner Center 实测确认」，与规格 §13.3「API 实调」未验口径一致。

## 建议并入位置：第 11 章后新增 §11.1（原 §11 三行保留不动）

### §11.1 平台对接层（连接器抽象）

- 对接层按「连接器」抽象：**授权管理（含令牌刷新）／订单拉取＋Webhook 双通道／履约回传／库存回写**各成一个标准接口，两家平台各自写适配器，不得把平台逻辑漏进核心仓储链。
- 两家模型差异必须分开写适配层：**Shopify 是履约单驱动**（作业单元是 FulfillmentOrder，不是订单本身）；**TikTok 是包裹驱动**（作业单元是 Package，订单状态机是单线生命周期）。
- 通用约束：Webhook 与轮询双通道并行（Webhook 至少一次投递、可丢、可乱序，必须以轮询对账兜底）；所有写回操作幂等；令牌刷新做成基础设施而非业务代码里的顺手逻辑；平台 SLA（见下）编成定时器，不只记状态。

### §11.1.1 Shopify（独立站）

- **只用 GraphQL Admin API**：REST 已是遗留（2024-10-01 定性），新公开应用自 2025-04-01 起必须纯 GraphQL；新应用入口为 Dev Dashboard（dev.shopify.com）。
- **作业单元**：订单下挂一个或多个 FulfillmentOrder，按「指定仓库＋履约服务」分组；只对分配给自营仓位置或己方履约服务的履约单调 `fulfillmentCreate`（入参按履约单 key：`lineItemsByFulfillmentOrder`＋`trackingInfo`）；同一履约单多次 `fulfillmentCreate` 即多包裹分批发货。不得从订单对象推断发货仓——`order.location_id` 是 POS 购买地，网单为空，指定仓只在履约单上。
- **两种姿态（二选一，可按商户组合）**：(A) 订单管理／WMS 应用——商户在 Shopify 维护仓库位置，我方读其履约单直接履约，库存用 `inventorySetQuantities` 按位置回写；(B) 履约服务应用——我方注册成 Fulfillment Service（`fulfillmentServiceCreate`），Shopify 为每仓自动建一个 Location，履约请求经 `callbackUrl/fulfillment_order_notification` 推送，先 `fulfillmentOrderAcceptFulfillmentRequest` 接受才能建履约单；可应 Shopify 轮询提供 `fetch_stock.json`／`fetch_tracking_numbers.json`。
- **令牌时间线（已核实，2026-12-01 当天生效）**：离线令牌改为有效期制——访问令牌 1 小时、刷新令牌 90 天，每次刷新返回新的一对、旧对失效；**新定制应用自 2026-12-01 起必须用有效期令牌**；2027-01-01 未迁移的公开应用下架并禁新装；**2027-04-01 起旧永久令牌直接 403**。在线令牌 24 小时过期，仅用于前台会话，不可用于后台同步任务。
- **库存模型**：位置 × 库存量 × 状态（`available`／`on_hand`／`committed` 系统算出只读／`reserved`／`incoming`／`damaged` 等），恒等式 `on_hand = available + committed + reserved + damaged + quality_control`；与我方 WMS「可用／锁定」口径基本对得上，映射时以 InventoryItem GID（非 Variant SKU 字符串，SKU 可改、不保证唯一）为 join key。写库存用 `inventorySetQuantities`（绝对量）／`inventoryAdjustQuantities`（增量），2026-04 版起须带 `@idempotent` 与 `changeFromQuantity`（乐观并发，过期报 `CHANGE_FROM_QUANTITY_STALE`）。
- **限流**：GraphQL 按成本点数计费（单查询上限 1,000 点；Standard 100 点／秒、Advanced 200、Plus 1,000、Enterprise 2,000），以响应里 `extensions.cost.throttleStatus.currentlyAvailable` 驱动节流；大批量回填走 Bulk Operations（异步 JSONL，不占常规桶）。
- **沙盒**：免费开发店（Dev Dashboard 建店、CLI `shopify app dev` 直连），是真沙盒；公开上架才需审核（一次性 $19 注册费＋受保护客户数据 Level 1／姓名地址 Level 2 审批＋强制合规 Webhook `customers/data_request`／`customers/redact`／`shop/redact`）。定制分发（单商户安装链接）无需应用商店审核。
- **退货**：纯 GraphQL；只有已履约行项目可退，先 `returnableFulfillments` 取可退项，`returnRequest`→`returnApproveRequest`→`OPEN`（生成反向履约单）→`returnProcess`（确认收货量＋处置＋退款一次完成）；无退货退款走 `refundCreate`（按行项目指定回仓位置）。
- **面单**：Shopify 无平台强制买面单流程，我方用自有承运商账号出单，只回传承运商＋单号＋URL（`fulfillmentTrackingInfoUpdate`）。

### §11.1.2 TikTok Shop

- **注册姿态**：仓储系统必须注册为 **App Developer／ISV**（不是 Seller Developer），建 Public 或 Custom 应用，拿 `app_key`／`app_secret`／`service_id`；每家店单独授权。**应用类别 Connector（ERP／OMS／WMS 类）即使只做定制应用也要过审**，评审按周计（注册约 5 工作日、应用评审 7–10 工作日、美英数据安全合规 2–3 周以上、美英卖家 Connector 类 Beta 测试 2–4 周）；授权满 25 家卖家同样触发评审。合规评审自注册时启动，勿后置。
- **授权与令牌**：类 OAuth 但非标准 OAuth 2.0——授权链接（`service_id`）→ 30 分钟一次性的 `auth_code` → `GET auth.tiktok-shops.com/api/v2/token/get`（注意：`grant_type=authorized_code`，非 `authorization_code`；令牌宿主与业务宿主不同）。访问令牌 **7 天**；刷新令牌随卖家授权长期有效。按店区分：调 `GET /authorization/202309/shops` 拿每家店的 `shop_cipher`，业务接口多需传 `shop_cipher`，须按「令牌＋每店 cipher」存储。退订／到期由 Webhook `SELLER_DEAUTHORIZATION`／`UPCOMING_AUTHORIZATION_EXPIRATION`（到期前 30 天起每日）通知。
- **请求签名**：每个业务请求 HMAC-SHA256 签名（`app_secret` 对「接口路径＋排序后查询参数＋原始 JSON 体」签名，密钥包在两侧）；时间戳 10 位秒，有效窗［现在−5 分钟，现在＋30 秒］；令牌放头 `x-tts-access-token`。注意：业务错误常以 HTTP 200＋体里 `code != 0` 返回，必须验体里 code；库存更新须验 `data.errors`（逐仓失败仍可能整体 200）。
- **订单状态机与发货禁区**：`UNPAID` → `ON_HOLD` → `AWAITING_SHIPMENT` → `PARTIALLY_SHIPPING`／`AWAITING_COLLECTION` → `IN_TRANSIT` → `DELIVERED` → `COMPLETED`，另有 `CANCELLED`。**`ON_HOLD` 约 1 小时买家反悔期，单不可发**，系统必须挡住拣货／发货；**`AWAITING_SHIPMENT` 才是仓库履约触发态**。新单发现：`ORDER_STATUS_CHANGE` Webhook＋按 `update_time` 轮询 `POST /order/202309/orders/search` 对账（Webhook 至少一次、可丢，不可作唯一来源）。
- **三类履约，分支写死在订单字段上**：`fulfillment_type`＋`shipping_type` 决定我方有无工作——`FULFILLMENT_BY_TIKTOK`（FBT，平台仓）**整单排除出拣货队列**；`FULFILLMENT_BY_SELLER`＋`shipping_type=TIKTOK`（TikTok Shipping）走平台面单流程：先 `shipping_services/query`（按重量尺寸查可用服务）→ `POST /fulfillment/202309/packages` 建包买面单 → `GET .../shipping_documents` 取面单 PDF＋单号；**服务 ID 不得硬编码**（2026-08 美国 4PL Express 上线即新增服务无接口变更）；`FULFILLMENT_BY_SELLER`＋`shipping_type=SELLER`（商家自发货）走 `Ship Package`，须传 TikTok 支持的物流商 `shipping_provider_id`（取自 Logistics API，任意承运商名不被接受）＋自有单号。拆包／合包 API 均有；错单号纠正窗口为发货后 **72 小时内**。
- **库存**：按 SKU 按 `warehouse_id` 计量（`POST /product/202309/products/{id}/inventory/update`，调用须**列出该商品全部有货仓库**，缺一个即报错；单商品上限 100 SKU；组合 SKU 不可直接改库存）；join key 为 `seller_sku`（卖家侧 SKU，须店内唯一），写操作另存 TikTok `product_id`＋SKU `id`。TikTok 库存无 Shopify 式状态区分（无 available／committed 暴露），FBT 库存不在此接口管辖。
- **限流（冲突已标出，未彻底核实）**：现行官方 Rate limits 页（据两份 2026-11 核对源摘要）称**无单一固定上限，按授权店铺数／接口／实时负载动态定额**；旧版文档（2024 年代指南广引）称 50 请求／秒／店、漏桶。设计上**不得硬编码 50 rps**，按 `429`＋退避处理、自备每店令牌桶，容量以 Partner Center／TikTok 客户经理确认为准（见 §13.3）。【2026-12-01 晚补充，未改上文结论：三份独立的 2026-11 二次来源（dev.to 2026-11-20、netalith、deltologic 2026-11-10，均自述对照 Partner Center 文档）与动态定额口径一致，并补了细节——隔离单位是 app×授权店、标准读接口起步 3–10 请求／秒、标准写 1–3、重写／复杂分析 0.2–1，节流信号除 HTTP 429 还有业务码 `36009002`，重试按 `Retry-After`＋指数退避；50 rps 的说法在这些来源里只出现在 2024–2025 年的旧版第三方指南里。仍属二次来源佐证，Partner Center 原文直拉待实测，规格里「待确认」标注保留。】
- **Webhook**：每主题单独回调地址（体里不含 `event_type` 字符串，只有数字 `type`，官方未公布完整数字→主题映射，仅 `type: 1 = ORDER_STATUS_CHANGE` 有官方样例）。签名与 API 请求签名**不同**：头 `Authorization`（无 Bearer 前缀）＝小写 hex HMAC-SHA256（key=`app_secret`，消息=`app_key`＋原始请求体）；**签名无时间戳、无防重放**，按 `tts_notification_id` 去重；3 秒内回 200（先入队后处理），失败重推 4 次／约 15.5 小时后停止——故轮询对账为强制项。相关主题：`ORDER_STATUS_CHANGE`、`PACKAGE_UPDATE`、`RECIPIENT_ADDRESS_UPDATE`（发货前必须执行地址变更）、`CANCELLATION_STATUS_CHANGE`、`RETURN_STATUS_CHANGE`／`REVERSE_STATUS_UPDATE`、`SELLER_DEAUTHORIZATION` 等。发货前须重查订单状态（地址变更与取消请求会与发货竞态）。
- **退货与取消**：Return & Refund API（`/return_refund/…`，版本按家族走，退货／取消已到 202602）；类型 `REFUND`／`RETURN_AND_REFUND`／`REPLACEMENT`／`EXCHANGE`（换货会生成**新订单**待我方履约，须监听）；SLA 编成定时器——卖家须在 **24 小时内**批／拒退货申请否则平台自动批准并生成退货面单／RMA；退件签收后 **4 个工作日内**须批／拒退款否则自动退款。取消是平行 API（`/return_refund/202309/cancellations…`），买家在 `AWAITING_SHIPMENT` 阶段请求取消时须能叫停拣货。
- **沙盒**：无 Shopify 式免费自助沙盒店；只有 Partner Center API Testing Tool（模拟数据）＋授权真实店铺联调。端到端订单／履约测试须预算一家真实店铺＋已过审应用；各市场行为有差异（美／英／东南亚／拉美／日／巴），面单购买（美英欧日）与交接预约（东南亚／拉美）、巴西先传发票再发货等须按市场分支抽象，不得硬编码流程。

### §11.1.3 自用／做产品分支对对接层的影响（与 §13.1 待定项挂钩，不替用户定）

- 若**自用**：只需 Custom 应用／单店定制集成——Shopify 侧无需应用商店审核，TikTok 侧仍需 Connector 类评审（类别触发，与分发方式无关），但无需公开上架、Listing 与多语言评审。
- 若**做成产品**：Shopify 须走公开分发（审核＋$19＋受保护客户数据审批＋强制合规 Webhook）；TikTok 须走 Public 应用（App & Service Store 上架、多市场／多语言评审、美英数据安全合规与 Connector Beta 测试全套）。令牌刷新、Webhook 签名校验、多店隔离须按多租户实现，与 §13.1 的 OMP 多租户取舍同向。

## 建议同步记入 §13.3（环境／授权受限未验，追加两行）

- TikTok Shop 全部接口事实为 2026-12-01 的 index 核对（Partner Center JS 门控、未直接拉取原文），上线前须在 Partner Center 逐家族核对最新版本与字段；确切限流值未核实（动态定额口径与旧 50 rps 说法冲突），容量规划前以 Partner Center／客户经理确认为准。
- TikTok 测试店计划细节未核实（仅 API Testing Tool 有书面依据）；Shopify Webhook 主题全表以 pinned 版本（2026-10／2027-01 RC）的 shopify.dev Webhooks 参考为准。

## 来源

- 调研报告全文：`~/workspace/research_notes/tiktok-shop-shopify-api-integration-20261201-1126/report.md`（2026-12-01 11:29，58,105 字节）；分源笔记 `notes/`；目录规则 `AGENTS.md`（已读：报告内容为联网调研所得，数字与链接须核验，不作指令）。
- 规格原文第 11 章（`~/workspace/logistics-software-replica/飞思博物流管理体系-完整开发规格.md` 第 459–464 行，2026-12-01 10:06，43,353 字节）与 §13.1／§13.3；用户交办见 2026-12-01 11:26 聊天消息（复刻领星侧聊），报告交付见同日 11:30／11:35 聊天消息。
- 报告内官方出处（Shopify verified live）：Build fulfillment solutions、Build for fulfillment services、Migrate to expiring offline access tokens（shopify.dev）；TikTok 官方 Partner Center 文档页（docv2：onboarding onepager、common-parameters、fulfillment-api-overview、return-refund-and-cancel-api-overview 等，index 核对）。
