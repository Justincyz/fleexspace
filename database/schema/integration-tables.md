# 对接管道层表（外部对接一期迁移第二十三支、预报池第二十五支均已落定）

> 依据：《外部系统对接层架构设计-20261213》§4.1 + Justin 2026-12-13 批准五项推荐默认。
> 迁移 `V20261213180000__add_integration_pipeline_tables.sql` Infra 已评审、独立复验
> 通过，已落定（2026-12-13）；23 支迁移覆盖全部 121 实体/集合表（114 + 本支 7）。
> 落定修正四项 CHECK 兜底（连接/订单池/消息形状收紧 + 配对生效期），见
> `database/README-Infra进度.md` 2026-12-13 节。

| 表 | 实体 | 说明 |
|---|---|---|
| `int_connection` | IntegrationConnection | 连接注册表：客户×来源系统×环境唯一；状态 PENDING_REVIEW/ACTIVE/SUSPENDED/DISABLED（运营审核开通）；app_key 唯一、secret/callback_secret AES-GCM 密文（密钥经 `FLEEX_INTEGRATION_CREDENTIAL_KEY` 环境注入，见 Infra 进度部署面登记）；direct_release 直通规则；capability_json 能力矩阵；settlement_mode 结构位。形状 CHECK：待审核无凭证无审核留痕、开通/暂停凭证与审核人/时刻成对、停用双形态（待审核直接停用/开通后停用留痕保留） |
| `int_connection_warehouse` | IntegrationConnectionWarehouse | 连接仓库范围（定案③配对），(连接,仓库) 唯一 |
| `int_pairing` | IntegrationPairing | 配对中心：WAREHOUSE/CHANNEL/SKU 三件套，(连接,类型,外部编码) 唯一；mapping_type 类型位（ONE_TO_ONE/COMBO/SPLIT，一期仅 1:1）；生效期 CHECK（effective_from ≤ effective_to） |
| `int_order_pool` | OrderPoolEntry | 销售订单池：(连接,外部单号) 与 (客户,业务身份键) 双唯一幂等 + doc_no 唯一；状态 PENDING_RELEASE/HELD_SKU_REVIEW/RELEASE_HELD/RELEASED/SHIPPED/REJECTED/CANCELLED；source/execution 双标记 + settlement_mode 快照；金额三元组（declared/settlement/fx_rate_ref，numeric(19,4)）；platform_fulfillment_ref 平台履约引用 varchar(256) 可空（第三十四支 V20261218120000 落定，摄入持久化、发货确认回传携带，存量/ERP 单为空）。形状 CHECK：已放行/已出库须出库关联+放行时刻、已出库另须出库时刻、未出库各态出库时刻空（放行受阻/取消保留已建出库关联） |
| `int_order_pool_line` | OrderPoolLine | 池明细：外部 SKU→产品解析 + 申报轨快照（尺寸 numeric(10,2) cm / 重量 numeric(10,3) kg / 单价 numeric(19,4)），sku_status 三值，qty > 0 CHECK |
| `int_message` | IntegrationMessage | inbox/outbox：dedup_key 唯一；方向/状态（含 WAITING_ENDPOINT/DEAD_LETTER/ABANDONED）；attempts 非负/next_retry_at/owner_account；pool_entry_id/forecast_pool_entry_id 双落点（第二十五支增后者）。形状 CHECK：入站仅 RECEIVED/PROCESSED、出站仅回传五态、sent_at 与 SENT 同有同无 |
| `int_exception` | IntegrationExceptionRecord | 接口异常队列：类型八值、OPEN/RESOLVED、责任人+出清留痕（形状 CHECK：出清人/时刻成对）；pool_entry_id/forecast_pool_entry_id 双落点（第二十五支增后者） |
| `int_forecast_pool` | ForecastPoolEntry | 预报池（盘点 A2，第二十五支已落定）：入库/退件预报同池 forecast_type 定界；(连接,类型,外部预报号) 与 (客户,类型,业务身份键) 双唯一幂等 + doc_no 唯一；状态 PENDING_RELEASE/HELD_SKU_REVIEW/RELEASE_HELD/RELEASED/REJECTED/CANCELLED；双标记 + settlement_mode 快照；类型专属字段互斥 CHECK（退件类型只收 BUYER/PLATFORM，服务商退件无推单入口）；放行后 document_id/document_doc_no 关联核心入库/退件单。形状 CHECK：已放行须单据关联+放行时刻、未放行放行时刻空、已放行后取消保留关联与放行时刻、document 成对；类型互斥含入库 fba=false（落定修正两项）；expected_arrival_date 入库预报申报预计到达（第二十八支已落定，date 可空，放行转核心入库单同源落库，退件预报恒空、互斥 CHECK 兜底） |
| `int_forecast_pool_line` | ForecastPoolLine | 预报池明细（第二十五支已落定）：与订单池明细同形，申报轨快照 + sku_status 三值，qty > 0 CHECK |

存量扩展：`out_outbound_order` 增 `source_type`（存量回填 OMS_MANUAL）/
`source_connection_id`/`external_order_no`/`execution_type`（回填
SELF_OPERATED_WAREHOUSE）/`settlement_mode`（回填 PLATFORM_SETTLED）五列，
三列 NOT NULL + 值域 CHECK。

预报池迁移 `V20261214180000__add_integration_forecast_pool.sql`（第二十五支，
Backend 提出草案，Infra 已评审、独立复验通过，已落定 2026-12-14）：新表
2 张（预报池+明细）+ `int_message`/`int_exception` 各增
`forecast_pool_entry_id` 落点列；落定修正两项（状态形状容纳已放行后取消
+ document 成对、入库 fba=false）。25 支迁移覆盖 123 实体/集合表。
实现与口径见 backend/README §86，审核记录见 `database/README-Infra进度.md`。

## 平台层骨架（D0017 B2，Shopify 首发）

> 依据：决策 D0017 B2 + Justin 2026-12-15 排期（Shopify → TikTok →
> eBay → Amazon → Walmart → Temu → Shopline）+ 双路调研报告
> `research_notes/platform-api-verification-20261214`。迁移
> `V20261215030000__add_platform_skeleton_tables.sql`（第二十七支，
> Infra 已评审、独立复验通过，已落定 2026-12-15，落定修正：无）；
> 实现见 backend/README §92。27 支迁移覆盖 128 实体/集合表。

| 表 | 实体 | 说明 |
|---|---|---|
| `int_platform_connection` | PlatformConnection | 平台×店铺授权状态机（PENDING_AUTHORIZATION/AUTHORIZING/AUTHORIZED/AUTH_EXPIRED/SUSPENDED/DISABLED）；OAuth access/refresh 令牌 AES-GCM 密文（永不回显）、state 只存哈希、订单水位、库存同步公式配置（比例/固定/临界兜底，规格 §11.1.6.1）；integration_connection_id 指向 backing 对接连接（authType=OAUTH，订单池管道身份）；auth_method OAUTH/CUSTOM_TOKEN 两接入方式并存（custom app token 录入校验即授权、无 refresh，webhook 以客户 app secret 密文验签，第二十九支落定）；(租户,客户,平台,店铺) 唯一；解绑形状 CHECK（DISABLED 无令牌/secret） |
| `int_platform_sku_mapping` | PlatformSkuMapping | 平台 SKU↔系统产品 + 平台商品/变体/库存项不可变标识（库存回写以不可变 ID 为准）；(租户,连接,平台 SKU) 唯一；维护时同步 upsert int_pairing 供订单池 SKU 解析 |
| `int_platform_location_mapping` | PlatformLocationMapping | 平台位置↔系统仓（仓库配对）；决定订单分仓落点与库存回写来源仓；(租户,连接,平台位置) 唯一 |
| `int_platform_sync_run` | PlatformSyncRun | 同步运行记录：ORDER_PULL/INVENTORY_PUSH/FULFILLMENT_CONFIRM/WEBHOOK × RUNNING/SUCCEEDED/PARTIAL/FAILED/SKIPPED，水位区间 + 六计数（fetched/accepted/duplicates/held/rejected/excluded），漂移只登记不自动抹平 |
| `int_platform_order_rule` | PlatformOrderRule | 平台订单规则（TC-WP10-012/规格 §11.1.5，第三十五支 V20261219090000 落定）：客户级配置，条件组 JSON（平台44代码/站点/店铺/收货国家·省州·城市·邮编开头匹配/产品/估算重量/跟踪号/标签/平台专属仓与承运商）、动作三件套（发货仓库+物流渠道三类面单+自动审核，无拦截动作）、延时 0–24h、列表序优先级首命中；订单池 matched_rule_id/rule_due_at/rule_applied_at/label_type/rule_auto_audit 命中留痕 |
