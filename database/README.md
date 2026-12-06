# database — 数据库资产

主负责人：Infra（Database / Infrastructure Owner）。规则见仓库根 `AGENTS.md` §6（黄金数据集）、§7（Flyway）。

## 目录

| 子目录 | 内容 | 规则要点 |
|---|---|---|
| `migrations/` | Flyway 版本迁移脚本 | 时间戳版本号 `V<yyyyMMddHHmmss>__<desc>.sql`；Infra 统一审核后落库；已应用迁移禁止修改，只能追加新迁移 |
| `schema/` | 表结构、字段口径、ER 图 | 与 migrations 保持同步 |
| `seed/` | 初始化系统所需基础数据 | 可按版本维护 |
| `fixtures/` | 测试场景数据 | 可更新 |
| `golden-dataset/` | 黄金数据集（业务规则核验基准） | **严格控制**：原始数据不可覆盖、输入与预期分离、变更走 AGENTS.md §6.2 批准路径；**禁止混入 seed** |

## 当前状态（2026-12-06）

仓库骨架已建：五个子目录与黄金数据集 appendix-a 四件套模板就位。
后端目前仍靠 Hibernate 自动建表，尚无正式迁移脚本；切换 Flyway 的时点由 Infra 与 Backend 协商（首个迁移落地时同步接通 CI 的迁移验证，见 `.github/workflows/ci.yml` 占位步骤）。
黄金数据集 appendix-a 仅有空模板，真实报价数据迁入走 §6.2 批准路径，由 Infra + QA 执行。
