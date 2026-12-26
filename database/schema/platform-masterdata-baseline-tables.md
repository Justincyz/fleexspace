# 平台/主数据基线 33 表结构与核对清单（WP-01 / WP-02 基线补齐）

> 对应迁移：`database/migrations/V20261207080857__add_platform_masterdata_baseline_tables.sql`
> 状态：**已落定**（Backend 提出 2026-12-07；Infra Owner 按 AGENTS.md §8 审核通过并经总控确认，2026-12-07 落定：六项转写决定逐项认可、14 条索引全数保留，审核与独立复验记录见 `database/README-Infra进度.md` 2026-12-07 Infra 审核条目）。
> 结构来源：fleex-platform / fleex-masterdata 模块实体定义。转写方法：Hibernate create-drop 在 PG 16.4 实建结构经 pg_catalog 转储，再逐项转写并与实体逐列核对。
> 背景：联调轮后端就绪包登记——WP-01/WP-02 表此前无 Flyway 迁移，dev 环境靠 `ddl-auto=update` 补齐；本草案补齐基线、拆掉该拐杖。

## 计数更正（以实际核对为准）

就绪包登记为「21 张表（platform_* 8 + md_* 9 + oms_* 4）」，该数字只数了部分实体表。**实际核对结果为 33 表**：实体表 24 + `@ElementCollection` 集合表 9。其中 fleex-platform 模块 22 表（platform_* 15 = 实体 10 + 集合 5；oms_* 7 = 实体 5 + 集合 2），fleex-masterdata 模块 11 表（实体 9 + 集合 2）。全仓实体/集合表总计 99，既有十支迁移覆盖 66，差集恰为本清单 33，无多无漏（机械比对：实体 `@Table`/`@CollectionTable` 全集 − 迁移 `create table` 全集）。

## 全表通用约定

| 项 | 口径 |
|---|---|
| 公共列 | 实体表含 `id`（bigint identity 主键）、`tenant_id`（bigint，非空）、`created_at` / `updated_at`（timestamptz）、`created_by` / `updated_by`（varchar(64)），来自 BaseEntity；两处例外见下 |
| tenant_id | 落库后不可改目前由 JPA `updatable=false` 在**应用层**保证，**数据库层无约束兜底**，本草案不擅自加 DB 限制（QA 第 1 轮 G3 定性备案） |
| 时间存储 | 一律 UTC 存储、按查看端时区渲染（规格 §2.3） |
| 枚举 | varchar + CHECK 约束落库，值集与实体枚举逐字一致（清单见各表备注与迁移文件） |
| 跨表引用 | 一律 id 列、**无数据库外键**（全仓既定约定，引用完整性由应用层维护） |
| 索引 | 迁移内含二级索引 14 条（集合表连接列 + 少数高频查询路径，逐表注理由），Infra 审核全数保留 |

## 例外与转写决定（如实登记）

| # | 事项 | 处理 |
|---|---|---|
| 1 | `platform_tenant` 无 `tenant_id`、无 `created_by`/`updated_by` | 实体 Tenant 列集如此（租户本体），照实转写，不补列 |
| 2 | `md_sequence_counter` 无 `created_at`/`updated_at`/`created_by`/`updated_by` | 实体 SequenceCounter 不继承 BaseEntity 审计列（仅 id/tenant_id/current_value/seq_name），照实转写 |
| 3 | 9 张集合表在 Hibernate 实建结构中各有一条属主外键（→ 属主表 id） | 按全仓「无数据库外键」约定略去，代以连接列索引；与既有迁移对 `bl_fee_item_channels`、`in_claim_order_images` 的转写一致 |
| 4 | `md_customer_balances` 主键为 `(currency, customer_id)` | Map 型集合（币种 → 金额）的 Hibernate 实建口径，照实保留；另加 customer_id 起头索引供按属主加载 |
| 5 | `platform_tenant.status`、`md_warehouse.type`、`platform_warning_event.warning_type` 等字段无枚举 CHECK | 实体侧为 String 字段（非枚举），Hibernate 实建即无 CHECK，照实转写，不擅自补值集 |
| 6 | 唯一/CHECK 约束命名 | 迁移按全仓既有风格命名（`uq_<表>_<语义>` / `ck_<表>_<列>`），与 Hibernate 自动名不同名但同义；Hibernate validate 不校验约束名 |
| 7 | 金额精度 | 按实体原样：客户金额 `numeric(19,6)`、产品申报价 `numeric(19,4)`、尺寸 `numeric(10,2)`、重量 `numeric(10,3)`、汇率 `numeric(19,8)` |

## 逐表清单

### fleex-platform（22 表）

| 表 | 类别 | 实体类 | 备注 |
|---|---|---|---|
| platform_tenant | 实体 | Tenant | 租户本体；例外 #1；`code` 全局唯一 |
| platform_employee | 实体 | Employee | 运营方员工（OMP/WMS 同一账号体系）；(tenant_id, account) 唯一；status 枚举 ENABLED/DISABLED |
| platform_role | 实体 | PlatformRole | 运营方角色；(tenant_id, name) 唯一 |
| platform_role_omp_permissions | 集合 | PlatformRole | OMP 权限节点集合 |
| platform_role_wms_permissions | 集合 | PlatformRole | WMS 权限节点集合 |
| platform_employee_omp_warehouses | 集合 | Employee | 数据范围：OMP 可见仓（规格 §8.2） |
| platform_employee_wms_warehouses | 集合 | Employee | 数据范围：WMS 可见仓（规格 §8.2） |
| platform_employee_visible_customers | 集合 | Employee | 数据范围：可见客户（规格 §8.2） |
| platform_announcement | 实体 | Announcement | 公告（P0010 / 规格 §10.4）；content_html 为 text；status 枚举 DRAFT/PUBLISHED/DISCARDED；第十八支（已落定）补 push_system（固定 OMS，CHECK 唯一档）/ audience（ALL/SPECIFIC，CHECK）/ permanent / attachments（附件元数据 JSON），扩展两表见 platform-extension-tables.md 公告节 |
| platform_audit_log | 实体 | AuditLog | 审计留痕；detail varchar(1024) 写入/回读双重脱敏；第三十二支（已落定 2026-12-17）增 category varchar(24) 非空默认 OPERATION（BATCH/CONFIGURATION/CONNECTION/OPERATION 四值 CHECK，存量按动作口径回填）与分类/操作者/动作三条查询索引 |
| platform_brand_setting | 实体 | BrandSetting | 品牌设置；tenant_id 唯一（租户级一行） |
| platform_exchange_rate | 实体 | ExchangeRate | 自维护汇率；(tenant_id, from_currency, to_currency) 唯一；rate numeric(19,8) |
| platform_warning_event | 实体 | WarningEvent | 预警事件（OMP 预警列表/处理数据源）；warning_type 为 String（例外 #5） |
| platform_source_platform | 实体 | SourcePlatform | 统一来源维度（规格 §4.5）；source_type 枚举 PLATFORM/ERP；(tenant_id, code) 唯一 |
| platform_store | 实体 | Store | 店铺（规格 §4.5）；ext_attrs jsonb；credential_ref 只存保险库引用；(tenant_id, customer_id, source_code, shop_code) 唯一 |
| oms_account | 实体 | OmsAccount | OMS 账号；type 枚举 ADMIN/SUB；(tenant_id, account) 唯一 |
| oms_account_warehouses | 集合 | OmsAccount | 子账号仓库数据范围集合 |
| oms_role | 实体 | OmsRole | OMS 客户侧角色；(tenant_id, customer_id, name) 唯一 |
| oms_role_menu_permissions | 集合 | OmsRole | OMS 角色菜单权限节点集合 |
| oms_session | 实体 | OmsSession | 登录会话；token 全局唯一；login_type 枚举 PASSWORD/SSO |
| oms_trusted_device | 实体 | TrustedDevice | 可信设备；(tenant_id, account_id, device_id) 唯一 |
| oms_verification_challenge | 实体 | VerificationChallenge | 二步验证挑战；只存 code_hash；channel 枚举 SMS/EMAIL；status 枚举 PENDING/USED/EXPIRED；attempt_count 错码计数（迁移42，达 5 置 EXPIRED） |

### fleex-masterdata（11 表）

| 表 | 类别 | 实体类 | 备注 |
|---|---|---|---|
| md_warehouse | 实体 | Warehouse | 仓库；(tenant_id, code) 唯一；type 为 String（例外 #5） |
| md_zone | 实体 | Zone | 库区；(tenant_id, warehouse_id, code) 唯一；type 枚举 POSITIVE/DEFECTIVE |
| md_location | 实体 | Location | 库位；(tenant_id, zone_id, code) 唯一 |
| md_customer | 实体 | Customer | 客户；(tenant_id, code)、(tenant_id, admin_account) 双唯一；status 枚举 PENDING_ACTIVATION/ACTIVE/DISABLED；second_factor_channel 枚举 SMS/EMAIL；软删 deleted |
| md_customer_api_key | 实体 | CustomerApiKey | API 密钥对；(tenant_id, app_key) 唯一 |
| md_customer_balances | 集合 | Customer | 多币种余额 Map；例外 #4 |
| md_customer_usable_warehouses | 集合 | Customer | 客户可用仓库集合 |
| md_product | 实体 | Product | 产品；(tenant_id, customer_id, sku) 唯一（D0006 客户内唯一口径）；kind 枚举 NORMAL/COMBO；status 枚举 PENDING_REVIEW/ APPROVED/REJECTED（REJECTED 时 review_reason 必填非空白，第三十三支 `ck_md_product_rejected_reason` 落库兜底） |
| md_product_component | 实体 | ProductComponent | 组合品构成；(tenant_id, combo_product_id, component_product_id) 唯一 |
| md_box_type | 实体 | BoxType | 包材/箱型；(tenant_id, customer_id, barcode) 唯一 |
| md_sequence_counter | 实体 | SequenceCounter | 编号序列计数器；例外 #2；(tenant_id, seq_name) 唯一 |

注：`md_customer_credit_limit`（WP-07 授信按币种）已在既有迁移 `V20261206171131` 覆盖，不在本清单。

## 验证记录

（2026-12-07，Backend 于一次性 dev 实例实跑，命令与输出原文见本轮交付单与 `database/README-Infra进度.md` 本轮条目；同日 Infra 独立复验：另一一次性 PG 16.4 实例（独立端口 15583 / 独立数据目录）空库全链 11 支全部 success、flyway_schema_history success 11 行、public 表 100、ddl-auto=none 启动 + devseed 装载完成、dev-smoke 输出 SMOKE ALL PASS，复验后实例已销毁。）

- 空库全链：Flyway 按序应用 11 支迁移（既有 10 + 本草案）全部 success（flyway_schema_history 11 行 success=t），public 表 100 = 99 实体/集合表 + 历史表。
- `ddl-auto=none` 启动：dev + devseed profile 在纯迁移建库上启动成功、种子装载完成（tenant/customer/warehouse/plan/inbound 全落库），dev-smoke 输出 SMOKE ALL PASS——证明不再需要 update 拐杖。
- validate（scoped）：以 Boot 实际命名策略（CamelCaseToUnderscores）对本草案 24 实体 / 33 表单独构建 SessionFactory 并 validate 连迁移实建库——**通过**。
- validate（全应用）：启动被一处**既有备案差异**挡住、与本草案 33 表无关——`bl_async_task.file_content`：实体 `@Lob byte[]` 的 Hibernate 口径为 oid，而已落定迁移 `V20261206190036` 已在文件内备案改落 bytea（该迁移第 74/164 行注）。全应用 validate 要转绿须先由总控/Infra 就该备案另行裁定（改实体映射或改迁移口径），不在本轮范围，本轮如实登记。
- 结构比对：迁移实建结构 vs Hibernate create-drop 实建结构逐表比对（列名/类型/可空/identity、主键列集、唯一列集、CHECK 列与值集）——33 表全部一致（比对问题 0）；差异仅余按约定略去的 9 条集合表外键与约束命名/草案追加索引（均已在本文件登记）。
