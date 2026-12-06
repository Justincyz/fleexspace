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

## 当前状态（2026-12-06）

仓库骨架已建：目录就位，自动化工程（Playwright）尚未初始化，待 QA 后续轮次落地。
