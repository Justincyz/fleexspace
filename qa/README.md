# qa — QA 独立资产

主负责人：QA（Independent Reviewer）。**QA 不承担主要业务开发**（AGENTS.md §3 独立性红线）；
QA 独立测试工程不取代前后端各自的单元测试（AGENTS.md §5）。

## 目录

| 子目录 | 内容 |
|---|---|
| `automation/api/` | API 集成测试（Playwright） |
| `automation/e2e/` | 端到端测试（Playwright） |
| `automation/regression/` | 回归测试，含黄金数据集逐条核验 |
| `automation/fixtures/` | QA 自动化专用测试数据 |
| `reports/` | 每轮 QA 核验报告（合并验收凭据之一，AGENTS.md §9） |
| `config/` | QA 环境与运行配置 |

验收基准：QA《领星证据全量测试用例库》（169 例，★重点 corner case 38 例，存「开发文档」）。

## 当前状态（2026-12-07）

自动化工程已奠基并实跑通过（分支 feat/qa-automation-foundation）：Playwright API 套件
+ Cucumber/Gherkin 第一份 feature（D0007 提交门，3 场景），一条命令
`qa/automation/run-all.sh` 从零全量绿。182 条用例的 feature 转化规划见
`automation/regression/FEATURE-MAP.md`；Jenkins/Actions 分工提案见
`config/Jenkins分工提案.md`（待用户/总控确认）。

安全轮适配（2026-12-07，分支 feat/qa-automation-token）：套件全面改走令牌鉴权
（登录拿令牌、业务请求带 Bearer），`run-all.sh` 默认以严格模式
（legacy-header-mode=false，含员工自举与 401 探针）从零跑全套——API 套件
21 例（含严格模式复验 6 例、行级详情复核 3 例）+ Cucumber 3 场景全绿。
