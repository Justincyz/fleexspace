# UI/UX 设计交接简报 — 飞思博物流管理体系

> 给 Justin 直接发给设计 agent 用。按顺序发，每条发完等对方回复/交稿后再发下一条。
> 来历：2026-12-08 上午 Justin 在「复刻领星」侧聊问：想让另外一个 agent 做 UI/UX 设计，怎么沟通；又问如果让它直接看 GitHub，该说哪几句话。Muse 当时在侧聊里给了五条对话（2026-12-08 02:57 UTC），这份简报就是把那五条整理成一份可直接转发的文件，并补了材料索引和一条最新口径（P0007）。Muse 没有替他决定是否启用这个设计 agent，也没有联系过对方。
> **2026-12-15 更新到今日口径**（Justin 当日选定先更新简报再转发）：规格 1,165 行、四份契约、三端 82 页面、简报后新增模块清单、Shopify custom app token 口径、落地顺序。旧版（12-08）已过期，不要再按旧版画。

## 仓库

- 私有仓库：`github.com/Justincyz/fleexspace`（给设计 agent **只读**权限就够了；设计工作不需要写权限）
- 设计决策记录要交回仓库时，让它先发给 Justin 转交，或等 Justin 验收后再给写权限
- 本地核对（2026-12-15）：以下路径在仓库里都存在；规格 1,165 行；契约四份 OpenAPI；三端共 82 个页面（OMP 33 / OMS 24 / WMS 25）

## 第 1 条 · 开场定调（先发这条，等它读完复述后再发第 2 条）

> 你负责一个跨境物流仓储系统的 UI/UX 设计。先不要动手设计，先完整读这个仓库：github.com/Justincyz/fleexspace（私有仓，我给你访问权）。阅读顺序：① 根目录 AGENTS.md 和 README.md ② 开发文档/飞思博物流管理体系-完整开发规格.md（这是产品口径的唯一权威，1,165 行）③ 开发文档/UI界面记录.md（原系统界面的实测记录）④ contracts/ 四份 OpenAPI 契约 ⑤ frontend/ 现有代码和 frontend/README-前端进度.md。读完后先复述给我：这个系统有哪三端、每端给谁用、核心业务链是什么。

材料索引（按仓库根目录）：
- `AGENTS.md`、`README.md` — 协作规矩与仓库结构
- `开发文档/飞思博物流管理体系-完整开发规格.md` — 产品口径唯一权威（1,165 行）
- `开发文档/UI界面记录.md` — 领星原系统界面的实测记录
- `开发文档/权限树完整清单.md` — 菜单可见性按权限节点走，导航必须对得上
- `contracts/omp.openapi.yaml`（v1.0.40）、`contracts/oms.openapi.yaml`（v1.0.32）、`contracts/wms.openapi.yaml`（v1.0.25）、`contracts/integration.openapi.yaml`（v1.3.5）— 每页能显示的字段以此为准
- `frontend/`（Vue 3 + TypeScript + Element Plus）与 `frontend/README-前端进度.md` — 现有实现与进度

三端一句话：OMP 是飞思博中台（运营方用），仓库用 WMS，客户用 OMS；飞思博卖服务不卖系统（定位 D0009）。

**页面家底（2026-12-15 盘点，三端 82 页，设计稿要覆盖的全部范围）：**
- OMP 中台 33 页：Home、GlobalOrders（全局订单）、Customer、Warehouse、Employees、Roles、Pricing、FreightSetup、Logistics（含物流优选/选仓配置）、Integration（平台连接/token 录入）、SourcePlatforms、Announcements、WarningRules/WarningQueue/WarningMessages、InventoryGlobal/InventoryProducts/InventoryAnalysis、AgeAnalysis、Bills、FeeDocuments、CostReconcile、ExchangeRates、RechargeAudit、ProductReview、Ops、Tasks、Trial、AuditLogs、Profile、Login、Shell、Placeholder
- OMS 客户 24 页：Home、Outbound、Inbound、Products、ProductStock、InventoryAnalysis、AgeAnalysis、Claims（认领）、ExceptionParcels、OutboundExceptions、ReturnOutbound、Relabel、Transshipment、Stores、Accounts、AccountAssets、OmsBills、OmsRecharge、BoxTypes、ApiInfo、Profile、Login、Shell、Placeholder
- WMS 仓库 25 页：Home、Receiving、ArrivalScan、Putaway、Stock、Waves、Picking、WeighPack、QuickOutbound、OutboundPending、Exceptions、DefectiveDisposal、Destroy、Interception、Returns、Relabel、Review、Transfer、Transshipment、NewProduct、MasterData、Settings、Profile、Login、Shell、Placeholder

**简报后新增模块（12-08 之后定案落地，旧稿大概率没覆盖，先核有没有，缺的补画）：**
1. **公告**（P0010）：OMP Announcements 管理 + OMS 首页公告区 + 新公告登录弹窗一次确认，含附件上传/下载；已发布不可直改（废弃+新建），不画物理删除、不画已读回执（一期不做）。
2. **预警**（P0009/D0011）：OMP WarningRules/WarningQueue/WarningMessages；双通道 = 系统提示队列 + 企业微信群机器人 webhook（群级触达，**没有按人推送**，不要画选人）。
3. **三端首页卡**（D0016）：区间单量可自定义、费用逐币种单列（按已产生）；**人效/出库效率卡本期不做，别画**。
4. **看板自定义**（B5）：47 字段目录（单量/库存/费用/周转/异常/时效/主数据/人效）+ 三端勾选显隐/排序/参数，前后端字段一一映射；人效字段为未采集态（null 明示），不要画成有数。
5. **平台对接七平台**（D0017 B2，顺序 Shopify → TikTok → eBay → Amazon → Walmart → Temu → Shopline）：OMP Integration/SourcePlatforms 平台连接管理。**Shopify 口径已纠正：客户在自己店铺后台建 custom app、把 Admin API access token 交给我们录入——不是 public app，不要画 OAuth 授权跳转页**；token 录入弹窗（密码框不回显、校验失败原文呈现）。其余平台按各自授权形态（OAuth/卖家凭证录入）呈现，以契约与 backend 进度为准。
6. **外部对接订单池**（D0015）：第三方 ERP 推单先进订单池、规则可配直通、未知 SKU 待审核——OMP 订单池/异常落点面要画。
7. **多仓选仓**（D0018，**只做美国**）：OMP Logistics 物流优选页签 = 按客户选仓配置（开关/承运商/仓库优先级）+ zone 表维护/导入；出库详情呈现选仓留痕（承运商/zone/依据）。非美国不进选仓，不要画全球选仓。
8. **认领监管**：OMP 认领读面 + OMS Claims；入库预计到达日期三端呈现。

## 第 2 条 · 硬约束（读完复述后再发）

> 设计必须遵守：① 技术底座是 Vue 3 + Element Plus，只能用这套组件能实现的控件和交互，不许设计原生实现不了的东西；② 每页能显示的字段以 contracts 契约为准，不许虚构字段、虚构数据、虚构功能；菜单和导航必须对得上规格里的权限结构；③ 这是仓库作业工具，不是营销页：WMS 端优先扫码效率、信息密度、少点击、大点击区，美观其次；④ 产品铁律「异常必有落点」：任何异常状态（少收、拦截、余额不足、销毁待批……）都必须有可见的队列、责任人和处理入口，你的稿子里必须画异常态；⑤ 每页必须交齐五种状态：正常、空数据、加载中、报错、无权限，缺一不可。⑥ **换肤不动骨**：现有页面带稳定的 data-testid 标记（1,719 个）保护自动化，视觉改版只换 design tokens 与样式，不动业务逻辑、不动 testid、不动字段与流程；稿子与现有字段/流程冲突时标出来等裁决，不许在稿子里悄悄改逻辑。

## 第 3 条 · 工作方式

> 按这个节奏干：① 先提问，把不清楚的列成清单问我，不许猜；② 第一轮只交信息架构和低保真线框，我确认结构后才做视觉稿；③ 按端、按模块小批交付，一批过了一批，不要整系统一稿交；④ 设计和规格或契约冲突时，停下来把冲突点标出来给我裁，不许自己改口径绕过去；⑤ 每个关键设计决策写一句理由，沉淀成一份设计决策记录放回仓库。

**落地顺序（2026-12-15 定）：**① 先抽 design tokens + 三端 Shell 框架（色/字/间距/圆角/导航，三端共用）；② 双试点验配合（一页密的 + 一页客户看的，见第 4 条）；③ 按端分批批量：WMS（作业效率优先）→ OMS（客户观感）→ OMP（运营密度），一批验收一批。

## 第 4 条 · 第一批试点（先验配合方式，别一上来全量）

> 第一批只做两页双试点：① WMS 异常件队列页（规格里搜「异常件」，验扫码效率/信息密度）：队列列表 + 详情 + 处置动作的完整交互，含空队列、待审批、被驳回三种状态；② OMS 首页（验客户观感）：公告区 + 自定义区间单量卡 + 逐币种费用卡。两页都交线框和状态说明，我看完再决定要不要放量。

**口径补充（P0007，2026-12-08 Justin 定，写进第 4 条时一并告诉它）：**次品/客户退货处置不是写死的三个按钮，是一个动态可扩展的状态集，初始三态——① 全新 → 直接入库；② 没有原则性破坏 → 返修商家；③ 无法返修 → 弃置。每个状态对应价格表里不同的计费动作。试点页的处置动作按这三态画，状态本身要画成可扩展的（后台可新增），不要画成固定枚举。

**口径补充（2026-12-15）：**OMS 首页试点按 D0016 画（区间可自定义、费用逐币种单列、人效卡不画）；若已有旧稿含 Shopify OAuth 跳转或全球选仓，按第 1 条新口径改掉再交。

## 第 5 条 · 验收标准（提前说清，省得返工扯皮）

> 交付时附一张自查表：每页字段逐项对应到契约的哪个接口、五个状态是否齐、主要操作各需要几步点击。我的开发 agent 会逐页核字段和状态，核不过的会打回并注明缺哪项，你按单改，不要整页重做。

## Justin 的纠偏习惯（日常用得上）

- 「只改第 2 条，其他不动」「这批意见我还没发完，先收集不要动」——每次纠偏指明范围，它就不容易把没让改的地方一起改了。
- 批量意见先收集、编号、全文读回确认后再动手；平时一次只给一个编号细节，按顺序来。

## 待 Justin 定

- 是否启用这个设计 agent、给谁只读权限 — 本简报只做了交接准备，没替他决定。
- 第 4 条双试点通过后是否放量 — 由他看完线框再定。
