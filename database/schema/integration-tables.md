# 对接管道层表（外部对接一期，迁移第二十三支已落定）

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
| `int_order_pool` | OrderPoolEntry | 销售订单池：(连接,外部单号) 与 (客户,业务身份键) 双唯一幂等 + doc_no 唯一；状态 PENDING_RELEASE/HELD_SKU_REVIEW/RELEASE_HELD/RELEASED/SHIPPED/REJECTED/CANCELLED；source/execution 双标记 + settlement_mode 快照；金额三元组（declared/settlement/fx_rate_ref，numeric(19,4)）。形状 CHECK：已放行/已出库须出库关联+放行时刻、已出库另须出库时刻、未出库各态出库时刻空（放行受阻/取消保留已建出库关联） |
| `int_order_pool_line` | OrderPoolLine | 池明细：外部 SKU→产品解析 + 申报轨快照（尺寸 numeric(10,2) cm / 重量 numeric(10,3) kg / 单价 numeric(19,4)），sku_status 三值，qty > 0 CHECK |
| `int_message` | IntegrationMessage | inbox/outbox：dedup_key 唯一；方向/状态（含 WAITING_ENDPOINT/DEAD_LETTER/ABANDONED）；attempts 非负/next_retry_at/owner_account。形状 CHECK：入站仅 RECEIVED/PROCESSED、出站仅回传五态、sent_at 与 SENT 同有同无 |
| `int_exception` | IntegrationExceptionRecord | 接口异常队列：类型八值、OPEN/RESOLVED、责任人+出清留痕（形状 CHECK：出清人/时刻成对） |

存量扩展：`out_outbound_order` 增 `source_type`（存量回填 OMS_MANUAL）/
`source_connection_id`/`external_order_no`/`execution_type`（回填
SELF_OPERATED_WAREHOUSE）/`settlement_mode`（回填 PLATFORM_SETTLED）五列，
三列 NOT NULL + 值域 CHECK。
