# qa/e2e — 浏览器 E2E 套件（B10 页面/UI 卷前置基建）

> 2026-12-08 落地。三端真实浏览器（Chromium）页面套件，与 `qa/automation`
> 的 API（Playwright request）+ Cucumber 回归套件**完全独立、互不影响**：
> 不改 `qa/automation` 任何文件与行为，`run-all.sh` 不含本套件（接入点建议见文末）。

## 当前状态（2026-12-08，基建包交付时）

- 套件代码与全栈编排完成：`./run-e2e.sh` 从零一条命令——专用 PG → 后端
  （legacy 自举 → 严格模式重启 + 401 探针）→ 三端 real 构建 → 静态托管
  （同源 /api 代理）→ Playwright 三端冒烟（每端 1 条主链）。
- **栈侧已实测打通**（2026-12-08 实跑日志）：PG reset 建库、后端种子装载
  （TENANT_ID=1 / CUSTOMER_CODE=5PAE001）、员工自举、严格模式探针 401、
  三端构建与站点启动全部通过。
- **阻塞：浏览器内核未就位，3 条冒烟尚未实跑通过。** 本机
  `/opt/meta-chromium/chrome` 为 Muse 浏览器定制构建，启动要求其自身域
  策略（实测 `Hatch WebGL domain policy is required for browser startup`），
  Playwright 通用启动参数无法驱动；改用 Playwright 自带 Chromium 时，
  `npx playwright install chromium` 的下载动作触发了平台审批且未获批准、
  下载未完成（`~/.cache/ms-playwright` 为空）。**待该下载获批后**，
  `./run-e2e.sh` 会自动补下载并跑通全套（脚本已内置该分支），
  或人工先行执行一次 `cd qa/e2e && npx playwright install chromium`。

## 启动方式

```bash
cd qa/e2e
./run-e2e.sh              # 全量：建栈 → 跑冒烟 → 停栈（一条命令）
SKIP_STACK=1 ./run-e2e.sh # 打已在跑的 E2E 栈（配合 KEEP_STACK 调试）
KEEP_STACK=1 ./run-e2e.sh # 全量但跑完保留栈
./run-e2e.sh --stop       # 停本栈（后端 + 三站点 + 专用 PG）
npm test                  # 仅跑 Playwright（栈须已就绪）
```

前置：Node ≥ 20、JDK/Maven 环境与 `scripts/dev-up.sh` 一致；首次运行自动
`npm install`（本工程）与前端依赖/构建。

## 架构与口径

| 环节 | 口径 |
|---|---|
| 后端 | 自管进程（独立 PID/日志于 `.runtime/`，不经 dev-up.sh 固定 PID 文件）；端口 **18082**；profile `dev,devseed`；种子坐标写 `.runtime/seed.env`（`FLEEX_SEED_ENV_FILE` 覆盖，不碰共享 `/tmp/fleex-dev-seed.env`） |
| 数据库 | `scripts/dev-db.sh` 环境覆盖起**专用 PG**：端口 **15461**、库 `fleex_e2e`、数据目录 `/tmp/fleex-e2e-pgdata`，每轮 reset 重建 |
| 鉴权 | 与 run-all.sh 同纪律：legacy 开态仅供员工自举（复用 `qa/automation/bootstrap-employee.mjs`，凭据落 `.runtime/employee.env`），随后**严格模式**（`legacy-header-mode=false`）重启 + 无令牌 401 探针，探针不过拒绝跑套件 |
| 前端 | 三端以 `VITE_API_MODE=real`、`VITE_API_BASE=''`（同源相对基址）、`VITE_TENANT_ID`（取种子坐标）生产构建；产物经 `server/serve.mjs` 静态托管（OMP **5183** / OMS **5184** / WMS **5185**），`/api` 由站点**同源反向代理**转发后端——后端无 CORS 配置，浏览器零跨域（纯测试基建，不动产品口径） |
| 登录 | 走真实登录页（testid 表单），令牌落 `sessionStorage`（`fleex-auth-token`）后以「离页 + 令牌在册」为成功判据；OMS 分阶段登录经 init script 预置种子受信任设备 ID（`fleex-device-id` = 种子 `AUTOMATION_DEVICE_ID`，与 API 套件 loginOms 同口径，产品验证链不变） |
| 定位 | 一律 `data-testid`（清单 frontend/README §13，现行 881 处）；动态 testid 按种子数据键拼装（如客户代码）；禁止文案/样式定位。真实数据回显断言的定位对象仍是 testid 元素（如资产表内容含种子币种） |
| 凭据 | 源文件不写口令字面量：员工凭据运行时读 `.runtime/employee.env`，OMS 演示口令读 `DevSeedRunner` 种子常量定义（单一事实源） |

## 资源隔离口径（与 API 套件 / dev 环境错峰）

| 资源 | dev / run-all.sh | 本套件 |
|---|---|---|
| 后端端口 | 8080 | 18082 |
| PG | 15457 / fleex_dev / `/tmp/fleex-dev-pgdata` | 15461 / fleex_e2e / `/tmp/fleex-e2e-pgdata` |
| PID / 日志 / 坐标 | `/tmp/fleex-dev-app.*`、`/tmp/fleex-dev-seed.env` | `qa/e2e/.runtime/*` |
| 前端站点 | vite dev 5173/5174/5175（联调人工用） | 静态托管 5183/5184/5185 |
| 员工凭据文件 | `/tmp/fleex-qa-employee.env` | `.runtime/employee.env` |

两套件可先后独立运行；**不要同时全量运行**（后端构建与 PG 二进制解压等
共享机器资源，且并行 QA 包有既定错峰纪律）。

## 冒烟场景（基建验证，非 B10 正式转化）

| 文件 | 链路 | 真实数据回显断言 |
|---|---|---|
| `tests/omp.spec.ts` | 员工登录 → 客户列表 | 种子主客户行（行 testid 以 `CUSTOMER_CODE` 为键）在册 |
| `tests/oms.spec.ts` | 客户主账号登录 → 出库单列表 → 账户资产 | 资产表含种子主客户 USD 余额行 |
| `tests/wms.spec.ts` | 员工登录 → 异常件队列 → 处置状态配置 | P0007/D0010 内置三态 `BRAND_NEW / REPAIR_RETURN / DISPOSE` 行在册（后端懒种子经真实 API 落页） |

## B10 转化路线图（26 条 TC-WP10 页面集 + 各卷 UI 腿）

转化在下一包（B10 转化包）执行，本包只备基建。分组与前置 testid 状态：

| 组 | 内容（来源） | testid 就绪 | 备注 |
|---|---|---|---|
| G1 OMS 账号/下单守卫 | TC-WP01-006 UI 三腿（无下单权限子账号：菜单隐藏 / 直链拦截 / 卡片不可达）；子账号管理面（账号簇新页） | ✅ 已就绪（账号簇包） | 需子账号夹具：经 OMS 账号管理 REST 建子账号 + 角色（转化包内以 API 预置，断言全走页面） |
| G2 WMS 处置簇 | 处置状态配置页 / 退件次品处置面 / 次品弃置单面（P0007 新面，页面级复核） | ✅ 已就绪（处置簇包，`wms-disposition-*`、`wms-returns-defective-*`） | 可与 G1 并行先行 |
| G3 WMS 入库/库存 | TC-WP03-006 目标库位选择器腿（只列可用库位）；异常件队列页全量 | ✅ 主体就绪 | 选择器下拉项为 Element Plus 浮层，定位口径在转化包定（优先 testid 祖先 + 结构定位，不用文案） |
| G4 OMP 计费页 | TC-WP09-005 账单生成日期选择器「选择今日」腿；费用项 `dispositionAction` 输入（`omp-pricing-fee-disposition-action-input`） | ✅ 已就绪 | 日期面板同 G3 浮层口径 |
| G5 OMS 预警呈现 | TC-WP07-023 OMS 首页预警弹窗 / 红标腿 | ✅ 已就绪 | 需余额预警触发夹具（REST 设预警余额 + 过账触发，API 套件已有同链场景可复用造数） |
| G6 主数据下拉 | TC-WP02-001 业务下拉腿（停用仓不进业务下拉）等各页下拉呈现 | ✅ 已就绪 | 覆盖 OMS 建单仓选择器等 |
| G7 TC-WP10 页面集其余 | 三端页面集 26 条中未被 G1–G6 吸收者（逐条以用例库为准） | 逐条核对 §13 清单后排期 | 缺 testid 的页面先回 Frontend 补标，再转化 |

## run-all.sh 接入点建议（本包未并入，待总控定）

- 建议形态：`qa/automation/run-all.sh` 增可选段 `WITH_E2E=1` 时在本套件
  全绿后追加调用 `qa/e2e/run-e2e.sh`（独立栈、独立报告），默认关——
  浏览器下载与构建使全量时长显著增加，夜间回归（Jenkins 分工提案）
  再考虑默认开。接入须由 QA 在转化包一并落地并复跑两套件互扰验证。
