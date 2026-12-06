# 飞思博物流管理体系（Fleexspace Logistics Management System）

分布式跨境仓配平台的三端系统：OMP 运营管理后台 / OMS 客户门户 / WMS 仓库作业端，含库存、计费、订单履约与平台对接能力。

## 先读

- [AGENTS.md](AGENTS.md) — 多 Agent 协作规则（所有 Agent 必须遵守，用户 2026-12-06 定案）
- `开发文档/` — 完整开发规格与全部项目文档（规格是唯一契约）

## 目录索引

| 目录 | 内容 | 主负责人 |
|---|---|---|
| `backend/` | 后端代码（Java 21 + Spring Boot 3，多模块 Maven） | Backend |
| `frontend/` | 前端代码（Vue 3 + TypeScript，OMP/OMS/WMS 三端） | Frontend |
| `database/` | 迁移（Flyway 时间戳版本）、表结构口径、种子/测试数据、黄金数据集 | Infra |
| `qa/` | QA 独立测试工程（Playwright：API/E2E/回归）与核验报告 | QA |
| `scripts/` | 开发、构建、测试、部署脚本 | Infra |
| `开发文档/` | 开发规格、批次实测报告、用例库等全部文档 | 全体共同维护 |
| `.github/` | CI/CD 工作流与 CODEOWNERS（目录权责） | Infra |

## 协作要点（详见 AGENTS.md）

- 规格是唯一契约；实现者不得自证完成，须经 QA 独立核验 + 总控抽查 + 集成确认。
- 数据库迁移用时间戳版本号、由 Infra 统一审核、已应用迁移只追加不修改。
- 黄金数据集（`database/golden-dataset/`）严格控制：原始数据不可覆盖、变更走批准路径。
