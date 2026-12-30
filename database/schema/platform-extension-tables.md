# 平台扩展表结构与字段口径（会话 / 预警 / 公告 / 员工责任绑定 / 公告附件）

> 对应迁移：第十二支 `database/migrations/V20261207210000__add_auth_session_table.sql`（安全轮会话表）、第十五支 `database/migrations/V20261208214500__add_warning_module_tables.sql`（P0009 预警模块，决策 D0011）、第十八支 `database/migrations/V20261210130000__announcement_module_fields.sql`（P0010 公告模块目标集与确认留痕两表）、第二十支 `database/migrations/V20261211100000__add_employee_responsibility_binding.sql`（P0011 员工责任绑定三表 + 两列）、第二十二支 `database/migrations/V20261213150000__add_announcement_attachment.sql`（D0014 公告附件子资源表），均经 Infra 审核落定。
> 结构来源：fleex-platform 模块 `AuthSession` / `WarningRule` / `WarningMessage` / `Announcement` / `AnnouncementAck` / `AnnouncementAttachment` / `EmployeeCustomerBinding` / `EmployeeCustomerBindingChange` / `ResponsibilityVacuumTodo` 实体。
> 本文件为 2026-12-09 schema 补节包所建：三表自各自迁移落定起仅有 Infra 审核条目留痕、未在本目录建节，本次按既有体例补齐（核对过程见 `database/README-Infra进度.md` 2026-12-09 条目）。

## 全表通用约定

| 项 | 口径 |
|---|---|
| 公共列 | 每表含 `id`（bigint identity 主键）、`tenant_id`（bigint，非空）、`created_at` / `updated_at`（timestamptz）、`created_by` / `updated_by`（varchar(64)），来自 BaseEntity |
| 时间存储 | 一律 UTC 存储（timestamptz），按查看端时区渲染 |
| 跨表引用 | 一律 id 列、**无数据库外键**（全仓既定约定，引用完整性由应用层维护） |
| 默认值 | 状态字段的 Java 初始化默认值不落 DB DEFAULT，由应用层写入 |

## platform_auth_session — 服务端会话令牌（第十二支 V20261207210000）

不透明服务端会话令牌底座：只存令牌的 SHA-256 哈希、不存明文；三端共用（员工 OMP/WMS + OMS 账号），`active` 失效位 + `expires_at` 过期，支撑停用即时失效与登出吊销。唯一约束 `uq_platform_auth_session_token_hash`（token_hash）。

| 字段 | 类型 | 口径 |
|---|---|---|
| active | boolean 非空 | 会话有效位（停用/登出吊销即时置否；Java 初始化默认值不落 DB DEFAULT） |
| account | varchar(64) 非空 | 登录账号名 |
| client_end | varchar(8) 非空 | 客户端（CHECK）：`OMP` / `WMS` / `OMS` |
| customer_id | bigint | OMS 账号所属客户（员工会话为空） |
| device_id | varchar(128) | 设备标识（设备信任与会话互斥口径） |
| expires_at | timestamptz 非空 | 过期时间（UTC） |
| principal_id | bigint 非空 | 主体 ID（员工或 OMS 账号） |
| principal_type | varchar(16) 非空 | 主体类型（CHECK）：`EMPLOYEE` 员工 / `OMS_ACCOUNT` OMS 账号 |
| token_hash | varchar(64) 非空 | 令牌 SHA-256 哈希，全表唯一（每请求按哈希查会话为热路径） |

索引：`idx_platform_auth_session_tenant_id`（tenant_id, principal_type, principal_id；按主体查活跃会话，支撑吊销/互斥处置）。按 `expires_at` 的过期清理暂无仓储查询路径，不预建索引（第十二支审核口径）。

## platform_warning_rule — 预警规则（第十五支 V20261208214500，P0009 / D0011）

预警规则配置：条件集命中后按提醒方式向系统提示队列或企业微信群机器人推送。规则无自然唯一键，不设唯一约束（第十五支审核口径）。

| 字段 | 类型 | 口径 |
|---|---|---|
| name | varchar(128) 非空 | 规则名称 |
| remind_type | varchar(24) 非空 | 提醒方式：`SYSTEM_NOTICE` 系统提示 / `WECOM_WEBHOOK` 企业微信群机器人推送。取值由应用层 `WarningRule.RemindType` 枚举封闭，本表不落 CHECK（第十五支落定原样） |
| remind_target | varchar(512) | 提醒对象：`WECOM_WEBHOOK` 时为群机器人 webhook 地址——**密钥规格**，应用层永不回显明文（只回掩码 + 长度）、不得写入日志；`SYSTEM_NOTICE` 时恒为 null |
| conditions | text 非空 | 条件集 JSON `[{code, thresholdHours}]`；条件全集（24 项：阈值型 + 事件型）由应用层 `WarningCondition` 枚举封闭，阈值型带小时数、事件型无阈值 |
| enabled | boolean 非空 | 启停标记（评估扫描只取启用规则） |
| last_push_at | timestamptz | 最近一次群推送时间（同规则聚合与推送间隔口径） |

索引：`idx_platform_warning_rule_tenant`（tenant_id, enabled；规则列表按租户 + 启停筛选、评估扫描取启用规则）。

## platform_warning_message — 预警消息队列（第十五支 V20261208214500，P0009 / D0011）

预警消息落点队列：每条消息绑单据 + 仓库（+ 客户）落点，处理闭环在本表留痕；群推送成败只落本表的推送留痕列，webhook 地址与 key 不入本表。消息去重键（规则 × 单据 × 条件）仅对 `PENDING` 状态成立，属**应用层口径**，以非唯一索引支撑、不落 DB 唯一约束（第十五支审核口径）。

| 字段 | 类型 | 口径 |
|---|---|---|
| rule_id | bigint 非空 | 命中规则（`platform_warning_rule.id`，无外键） |
| warning_type | varchar(48) 非空 | 预警类型 = 条件代码（`WarningCondition` 枚举值） |
| doc_no / doc_type | varchar(64) / varchar(32) 非空 | 落点单据号与单据类型（如 `WAVE_ORDER` 波次单） |
| warehouse_id | bigint | 落点仓库 |
| customer_id | bigint | 落点客户（波次类消息跨客户，可空） |
| summary | varchar(1024) 非空 | 预警摘要 |
| warned_at | timestamptz 非空 | 预警生成时间（UTC） |
| status | varchar(12) 非空 | 处理状态：`PENDING` 待处理 / `HANDLED` 已处理（应用层枚举封闭，本表不落 CHECK） |
| handler_id / handler_name | bigint / varchar(64) | 处理人（标记已处理时写入，回退处理时清痕） |
| handled_at | timestamptz | 处理时间（UTC） |
| wave_at / picked_at / outbound_at / online_at / delivered_at / received_at / counted_at | timestamptz | 作业时间戳组：波次 / 拣货 / 出库 / 上网 / 签收 / 收货 / 清点各节点时间（按消息类型取相关项，超时起算与呈现依据） |
| push_status | varchar(12) 非空 | 群推送状态：`NOT_REQUIRED`（系统提示渠道）/ `PENDING` 待推送 / `SENDING` 已认领发送中（第五十二支，深挖五十八轮多实例条件认领）/ `SENT` 已推送 / `FAILED` 推送失败（应用层枚举封闭，本表不落 CHECK；成败以企微返回 `errcode` 判定，D0011） |
| push_claimed_at | timestamptz | 推送认领时刻（第五十二支 V20261229180000）：SENDING 租约锚点，认领过期（发送实例崩溃）由冲刷回收重发；存量行空起步 |
| push_error | varchar(512) | 推送失败原文（errcode/errmsg 回填，失败终态留痕、不重试） |
| pushed_at | timestamptz | 实际推送时间（UTC） |

索引：`idx_platform_warning_message_queue`（tenant_id, status, warned_at；队列主筛选面）、`idx_platform_warning_message_dedupe`（tenant_id, rule_id, doc_no, warning_type, status；生成前去重查）、`idx_platform_warning_message_push`（tenant_id, rule_id, push_status；推送聚合按规则汇集待推送消息）。

## platform_announcement_target — 公告指定客户目标集（第十八支 V20261210130000，P0010）

Announcement.targetCustomerIds 的集合表（JPA @ElementCollection）：公告受众为 SPECIFIC 时的目标客户集，客户 id 取自客户主数据；audience=ALL 时恒为空集（服务层落库口径）。

| 列 | 类型 | 口径 |
|---|---|---|
| announcement_id | bigint 非空 | 公告 id（逻辑关联 platform_announcement.id，无 FK，同仓集合表先例） |
| customer_id | bigint 非空 | 目标客户 id（客户主数据） |

主键：(announcement_id, customer_id)。索引：`idx_platform_announcement_target_customer`（customer_id；OMS 可见性反查）。

## platform_announcement_ack — 公告弹窗确认留痕（第十八支 V20261210130000，P0010）

OMS 登录弹窗「一次确认」的账号维度留痕：待确认集 = 客户可见已发布公告 − 本表已确认集。仅支撑弹窗去重，**非已读回执**（P0010 开放项 3：一期不做已读回执，OMP 不呈现已读数）。

| 列 | 类型 | 口径 |
|---|---|---|
| id | bigint identity | 主键 |
| tenant_id / created_at / updated_at / created_by / updated_by | 同 BaseEntity 通用约定 | — |
| announcement_id | bigint 非空 | 公告 id |
| account | varchar(64) 非空 | 确认账号（OMS 登录账号；主/子账号各自一条、互不代偿） |
| customer_id | bigint 非空 | 账号归属客户（落痕时由账号定界回填） |
| confirmed_at | timestamptz 非空 | 确认时刻（UTC）；重复确认幂等、保留首次值 |

约束：`uq_platform_announcement_ack` unique (tenant_id, announcement_id, account)。索引：`idx_platform_announcement_ack_account`（tenant_id, account；待确认集计算）。

## platform_announcement_attachment — 公告附件子资源（第二十二支 V20261213150000，D0014，Infra 已审核落定 2026-12-13）

公告附件独立实体：文件体落存储抽象（首发本地文件系统持久卷，路径配置化），本表只存元数据/状态/校验和与不透明 `storage_key`（永不回前端）。草稿期逐个上传、发布复检、已发布不可增删、废弃后 OMS 失权且附件随记录保留不物理删除。存量 `platform_announcement.attachments` JSON 元数据由本支迁移回填为 LEGACY_UNAVAILABLE 行，JSON 列保留只读遗留。

| 列 | 类型 | 口径 |
|---|---|---|
| id | bigint identity | 主键 |
| tenant_id / created_at / updated_at / created_by / updated_by | 同 BaseEntity 通用约定 | — |
| announcement_id | bigint 非空 | 所属公告 id |
| sort_order | integer 非空 | 呈现排序（上传序） |
| file_name | varchar(256) 非空 | 原始文件名（仅展示，去路径成分） |
| extension | varchar(16) 非空 | 规范化扩展名（小写，白名单 zip/rar/xlsx/docx/pdf/png/jpeg/jpg/mp4） |
| content_type | varchar(128) 可空 | 服务端文件头探测内容类型；存量回填行 null |
| size_bytes | bigint 非空 | 实际字节数（流式计数，≤10485760）；存量行为声明值 |
| sha256 | varchar(64) 可空 | 文件体 SHA-256 hex；存量行 null |
| storage_provider | varchar(32) 可空 | 存储提供方（首发 LOCAL_FS）；存量行 null |
| storage_key | varchar(128) 可空 | 不透明存储键（随机 hex）；存量行 null |
| status | varchar(24) 非空 | READY 可下载 / QUARANTINED 扫描隔离 / REMOVED 草稿移除留痕 / LEGACY_UNAVAILABLE 存量无文件体（CHECK 四值） |
| scan_status | varchar(16) 非空 | PASSED / INFECTED / NOT_SCANNED（首发未配置扫描服务如实 NOT_SCANNED，CHECK 三值） |
| scan_detail | varchar(256) 可空 | 扫描结论说明 |
| uploaded_by | varchar(64) 可空 | 上传员工账号 |
| removed_at / removed_by | timestamptz / varchar(64) 可空 | 草稿移除留痕 |

约束：`uq_platform_announcement_attachment_storage_key` unique (storage_key)；状态/扫描值域 CHECK、size_bytes 与 sort_order 非负 CHECK、状态形状 CHECK（落定收紧：READY 须有存储落点且扫描 PASSED/NOT_SCANNED、QUARANTINED 须有落点且扫描 INFECTED、LEGACY_UNAVAILABLE 存储/校验/内容类型四列全空且扫描 NOT_SCANNED、上三者移除留痕均空、REMOVED 移除时刻/移除人成对非空白；枚举域外值放行形状 CHECK、由枚举 CHECK 按名拦截）。索引：`idx_platform_announcement_attachment_announcement`（tenant_id, announcement_id, sort_order）。文件体持久卷：dev 口径根目录 `$HOME/workspace/fleexspace-data/announcement-attachments`（dev-up.sh 注入 `FLEEX_ANNOUNCEMENT_ATTACHMENT_ROOT`），水位巡检 `scripts/dev-attachment-volume-check.sh`，备份与 DB 同窗口协调。



## 员工责任绑定（第二十支 V20261211100000，P0011 / D0013）

存量表补列：`platform_employee.superior_employee_id` bigint 可空（直属上级，null = 未设上级；`ck_platform_employee_superior_not_self` 兜底非本人，防环/指派时启用服务层校验）+ 索引 `idx_platform_employee_superior`（tenant_id, superior_employee_id）；`platform_tenant.responsibility_fallback_employee_id` bigint 可空（租户兜底责任管理员，null = 尚未指定）。存量均空起步、无回填推断。

### platform_employee_customer_binding — 员工-客户责任绑定

一客户至多一负责员工、一员工可绑多客户；无行 = 未绑定显式状态。列：BaseEntity 六列 + `customer_id` bigint 非空 + `employee_id` bigint 非空。约束：`uq_platform_employee_customer_binding_customer` unique (tenant_id, customer_id)。索引：`idx_platform_employee_customer_binding_employee`（tenant_id, employee_id；名下客户/停用转交清单）。

### platform_employee_customer_binding_change — 绑定变更留痕

只增不改。列：BaseEntity 六列 + `customer_id` 非空 + `from_employee_id` / `to_employee_id` 可空（绑/解绑端）+ `trigger_type` varchar(32) 非空（MANUAL_BIND / MANUAL_REBIND / MANUAL_UNBIND / DISABLE_TRANSFER / EMERGENCY_DISABLE_TRANSFER，CHECK）+ `transfer_batch_no` varchar(64) 可空（同批转交共用）+ `operator_account` varchar(64)。约束：`ck_platform_employee_customer_binding_change_shape` 兜底形状——MANUAL_BIND 须 from 空/to 非空/无批次，MANUAL_REBIND 须 from/to 非空且相异/无批次，MANUAL_UNBIND 须 from 非空/to 空/无批次，两类停用转交须 from/to 非空且相异且批次号非空白。索引：客户维、批次维各一条。

### platform_responsibility_vacuum_todo — 数据范围真空待办

紧急停用绕过拦截后的落点队列。列：BaseEntity 六列 + `employee_id` 非空（待办责任人）+ `customer_id` / `warehouse_id` 可空（按维度落点）+ `dimension` varchar(24) 非空（WMS_WAREHOUSE / OMP_WAREHOUSE / VISIBLE_CUSTOMER，CHECK）+ `reason` varchar(512) 非空 + `status` varchar(16) 非空（PENDING / RESOLVED，CHECK）+ `resolved_by` / `resolved_at` 可空。约束：`ck_platform_responsibility_vacuum_todo_target`（客户维须 customer_id 非空且 warehouse_id 空；仓库维须 warehouse_id 非空，customer_id 可作在途客户上下文）、`ck_platform_responsibility_vacuum_todo_reason`（reason 非空白）、`ck_platform_responsibility_vacuum_todo_resolution`（PENDING 须 resolved_by/resolved_at 均空；RESOLVED 须二者非空且 resolved_by 非空白）。索引：`idx_platform_responsibility_vacuum_todo_owner`（tenant_id, employee_id, status）、`idx_platform_responsibility_vacuum_todo_status`（tenant_id, status）。

## PDA 扫码面三表（第三十九支，2026-12-20 草案、2026-12-21 落定）

- `wms_pda_device`：设备注册表，绑定仓库，凭证只存 SHA-256 哈希，`enabled=false` 即全扫码端点 403；`(tenant_id, device_serial)` 唯一，心跳回写版本/电量/待同步条数。
- `wms_pda_bind_token`：一次性绑定令牌，只存哈希，24h 过期，消费留痕（consumed_at/consumed_device_id）。
- `wms_pda_scan_action`：扫码动作留痕与幂等键，`(tenant_id, device_id, client_action_id)` 唯一，重发回原回执；审计双记 employee_account + device_id。
