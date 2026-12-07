# 联调演示数据集（dev-demo）

> 联调轮（2026-12-07）落成。执行体：后端 `DevSeedRunner`（fleex-app，
> `com.fleexspace.app.dev`，仅 `devseed` profile 激活），启动方式见
> backend/README-后端进度.md §16 与 scripts/dev-up.sh --seed。
> 本数据集是**联调演示数据**，不是黄金数据集（黄金数据集在 `database/golden-dataset/`，
> 严格分离，见 AGENTS.md §7）；金额构成与 WP-09 黄金锚点同源（QS 式方案），
> 但数值身份是演示数据，不作核验基准。

## 装载方式与幂等

- 命令：`scripts/dev-up.sh --seed`（DB 未起时自动先起 dev-db）。
- 幂等：以租户 code `FLEEXDEV` 为锚，已存在则整包跳过并打日志；
  重装 = `scripts/dev-db.sh reset` 清库后重新启动带种子。
- 产物：关键 ID 写入 `/tmp/fleex-dev-seed.env`（TENANT_ID / CUSTOMER_ID /
  CUSTOMER_CODE / WAREHOUSE_ID / PRODUCT_ID_SKU / PRODUCT_ID_HEAVY /
  INBOUND_ID / OMS_ACCOUNT），供 scripts/dev-smoke.sh 与前端联调取用。

## 数据清单

| 对象 | 值 | 说明 |
|---|---|---|
| 租户 | code `FLEEXDEV`，名「飞思博联调演示租户」，客户代码前缀 5PAE | 经 TenantService 创建 |
| 仓库 | code `DEVWH01`「联调演示仓（洛杉矶）」，USD，时区 America/Los_Angeles | 自营仓口径 |
| 库区/库位 | `DEVWH01-ZP`（正品）/ `DEVWH01-KW01`；`DEVWH01-ZC`（次品）/ `DEVWH01-KW02`；`Virtual_Location`（系统虚拟） | |
| 客户 | 「联调演示客户」，代码由租户序列生成（空库首装为 5PAE001），状态 ACTIVE，产品免审 | 经 CustomerService 创建（自动生成 OMS 管理员账号 + 1 对 API Key） |
| OMS 管理员 | 账号 `devcust`，密码 `DevCust!2345` | **仅本机 dev 演示库**，切勿用于任何真实环境 |
| 余额 | USD 100.00 | CustomerService.updateBalance |
| 授信 | USD 50.00，到期 2027-12-31（按币种行，P0004 口径） | CustomerCreditService |
| 可下单金额 | USD 150.00（余额 100 + 授信 50） | |
| 限制下单金额 | USD 100.00 | **有意设置**，D0007 演示坐标（见下） |
| 预警余额 | USD 200.00 | 装载时 evaluate 已落 1 条真实 BALANCE 预警（可下单 150 < 200），供 OMP 预警列表/处理联调 |
| 产品 | `DEV-SKU-001`（0.5kg，10×8×5cm）；`DEV-SKU-HEAVY`（35kg，50×40×30cm），均 APPROVED | |
| 报价方案 | `DEV-QS-001` 应收，已审核，2026-01-01 ~ 2026-12-31，USD，方案级燃油 10% | 经 PricingPlanService 创建+审核 |
| 操作费 | 出库操作费 $1/件（全渠道） | 挂方案 |
| 物流费 | `DEV-USPS物流费`，渠道 USPS，段总价（kg/cm、除数 5000），分区 Z1 = ZIP 90000–99999；段价 (0,1]→$5、(1,5]→$8、(5,10]→$12、(10,30]→$20；续重 $2/kg 至 70kg | 方案挂载 |
| 库存 | DEV-SKU-001 ×20、DEV-SKU-HEAVY ×10（正品，DEVWH01-KW01，当日批次） | 经库存内核 putaway 入账（单据 SEED/DEV-SEED-001、002） |
| 入库单 | 跟踪号 `DEV-TRK-001`，CARTON 到仓，DEV-SKU-001 预报 ×5，已提交（PENDING_REVIEW） | 供 WMS 入库单列表（契约 WMS v1.0.2）与上架链联调 |
| 客户二（低余额） | 「联调演示客户二（低余额）」，OMS 账号 `devcust2`（密码同主账号），余额 USD 10.00、无授信、无限制下单金额；同名产品 DEV-SKU-HEAVY（客户内 SKU）库存 ×5；同构成方案 `DEV-QS-002` 已审核 | D0007 可下单拦截的演示坐标（见下） |

## D0007 演示坐标（与种子数值联动，改种子须同步改此表）

| 场景 | 造单 | 试算构成 | 期望结果 |
|---|---|---|---|
| 提交成功 | DEV-SKU-001 ×1，ZIP 90210 | 运费 5 + 燃油 0.5 + 操作费 1 = **6.5** ≤ 限制 100 且 ≤ 可下单 150 | SUBMITTED |
| 限制拦截 | 主客户 DEV-SKU-HEAVY ×2（70kg），ZIP 90210 | 运费 100（段封顶 20 + 续重 40×2）+ 燃油 10 + 操作费 2 = **112** > 限制 100 | `ORDER_LIMIT_EXCEEDED`，文案明示 112 与 100 |
| 可下单拦截 | 客户二 DEV-SKU-HEAVY ×1（35kg），ZIP 90210 | 运费 30（段封顶 20 + 续重 5×2）+ 燃油 3 + 操作费 1 = **34** > 可下单 10 | `ORDERABLE_INSUFFICIENT`，文案明示 34 与 10 |

注：可下单拦截不能用主客户造大件单演示——提交管线先做分区/称重校验（F1 口径：
先校验后试算），计费重超过渠道上限 70kg 的单会先落 `VALIDATION_FAILED_ABNORMAL`
异常单（如主客户 HEAVY×4 = 140kg），到不了试算门。这不是缺陷，是既定管线顺序，
客户二即为此设。
