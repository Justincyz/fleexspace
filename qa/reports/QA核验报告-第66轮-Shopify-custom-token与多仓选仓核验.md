# QA 核验报告 · 第 66 轮：Shopify custom token + 多仓选仓核验

- 日期：2026-12-15
- 范围：backend/README §96（Shopify custom app token
  接入，契约 OMP v1.0.39）+ §97（多仓选仓第一阶段只做
  美国，D0018/P0018/规格 §5.9，契约 OMP v1.0.40）+
  frontend/README §77（选仓配置/zone 维护面 + token
  录入面）黑盒核验
- 基线：Cucumber 384、E2E 55（main `2af6813`，后端
  688/前端 1165/testid 1682/迁移 30 支/130 表）
- 跑全量前确认 clamd 运行（第 63 轮口径；中途运行时
  重启致 clamd 停摆，`scripts/clamav-local.sh start`
  重起后复跑）

## 1. 做了什么

- **Cucumber 新卷 wp10-round66-routing-token（4 场景）**
  （文件名 wp10- 后排避演示余额/库存级联）：
  - **R66-01 custom token 录入拒绝两态**：空 token
    400「不能为空」；坏 token 回读校验失败 401
    AUTH_FAILED「校验失败」明示、响应不回显 token
    原文；状态不动（PENDING_AUTHORIZATION、
    authMethod=OAUTH、hasWebhookSecret=false、视图无
    三密文字段）；接口异常队列登记「custom app token
    校验失败」落点（独立事务，同 D-64-01 口径）；
    解绑后录入 409「已解绑」。
  - **R66-02 选仓配置与 zone 数据面守卫**：未配置
    客户 GET 404 不冒充；优先级重复仓 400、不存在仓
    明示拒绝；合法保存回读一致；zone 非正整数/邮编
    段倒置 400 不落值；整表导入含坏行整表原子拒绝、
    全好行落值、再导入整表替换旧段不残留。
  - **R66-03 选仓成功**（隔离客户双仓造景：可用仓
    双仓 + 充值 + 自建产品双仓备货）：优先级 B 在前
    但 A zone 2 < B zone 7 → 选 A，SUBMITTED、
    routingCarrier/Zone/Trace 落单（留痕含各仓
    zone=7/zone=2）、锁定落在选中仓（A locked=1、
    B locked=0）；同 zone 均为 2 → 优先级定序选 B。
  - **R66-04 异常落点与非美国跳过**：申请量超两仓
    可用 → ROUTING_FAILED_ABNORMAL + ABNORMAL +
    OMS 异常队列一条 ROUTING_FAILED「无有货仓」；
    比较承运商无 zone 表 → 同样落异常；非美国（DE）
    订单维持指定仓、routing 留痕为空。
- **E2E 新 spec omp-round66-routing-token（2 例，
  55→57）**：物流优选页签选客户配置回读/未配置空态
  + zone 单行维护落表；平台 token 弹窗坏录校验失败
  原文落弹窗错误区、弹窗不关闭、取消后行仍待授权、
  token 原文不出现在页面文本。E2E lib 新增
  routingAdminFixture（OMP-6.4 具权限员工）。

## 2. 测试数字原文

- 首跑 `WITH_E2E=1 ./run-all.sh`：API `21 passed`；
  Cucumber `388 scenarios (4 failed, 384 passed)`——
  本卷 4 场景全红 403（QA 员工 qaauto 无 OMP-11.7/
  OMP-6.4 节点，服务端真校验）；E2E `56 passed +
  1 failed`（物流优选页 zone 保存同因 403）。
  套件造景口径非产品缺陷：两套件各建具权限员工夹具
  （同 R64 先例）。
- 次跑（运行时重启中断一轮后重起 clamd 复跑）：
  Cucumber `388 scenarios (1 failed, 387 passed)`——
  R66-03 留痕仅种子仓：种子客户可用仓仅种子仓，
  隔离仓被候选集正确排除（产品口径无误），改隔离
  客户双仓造景；E2E `56 passed + 1 failed`（OMS
  公告附件弹窗超时，第 64/65 轮已登记同型偶发）。
- 三跑：Cucumber `388 (1 failed)`——R66-03 库存汇总
  字段名断言误写（实际 `locked=1` 产品正确），修正
  字段名；E2E 同型偶发 1 红。
- 终跑全量：API **`21 passed (6.3s)`** + Cucumber
  **`388 scenarios (388 passed)` / `4237 steps
  (4237 passed)`**（384→388 只增不减）+ E2E
  **`57 passed (4.9m)`、skipped 0、尾行
  `E2E ALL PASS`**，`AUTOMATION ALL PASS`。
  **零产品缺陷**，断言未放宽。

## 3. 覆盖与未覆盖登记

- §96/§97/§77 黑盒面转化销项。无新增/变更 TC-WP
  编号（D0017 B2/D0018 定案实现，承接 TC-WP10-010
  –014 平台层与 TC-WP05 提交锁定口径）。
- 未覆盖登记（黑盒不可达，不冒充）：
  - **custom token 成功路**（好 token 回读店铺 →
    AUTHORIZED、custom secret webhook 验签进池、
    解绑清密、OAuth 发起互斥）：需真实客户店铺
    token，待首个客户交付后验证；后端替身测试
    （§96，681 例内）覆盖维持。
  - **拆单/跨仓调拨/zone 表来源/库存预留时点**：
    D0018 待定四项，未实现不验。
  - **OMS/WMS 出库详情选仓留痕呈现**：前端 §77
    登记未另设（DTO 同源，OMP 监管面先行），本轮
    以 OMS 单据回读三字段实证数据面。
