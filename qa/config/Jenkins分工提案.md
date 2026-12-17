# Jenkins 与 GitHub Actions 分工提案（已批准）

> 状态：**已批准（用户 2026-12-08 全部批准）**。用户 2026-12-06 定调自动化方向为「Cucumber + Jenkins 之类组合」，
> 本提案分工定案生效；搭建前不改 ci.yml。2026-12-17 B17 定案（D0019）后 job 配置已备：[`jenkins/Jenkinsfile.nightly`](jenkins/Jenkinsfile.nightly) + [`jenkins/README-夜间回归job配置.md`](jenkins/README-夜间回归job配置.md)（夜间 `WITH_E2E=1` 全量含 E2E、白天默认关不变）；Jenkins 本体落位待 Justin 定（生产部署就绪清单第 4 项），落位前不冒充已自动跑。

## 分工

| 层 | 工具 | 触发 | 内容 | 时长口径 |
|---|---|---|---|---|
| 提交级 CI | GitHub Actions（现状 `.github/workflows/ci.yml`，用户自提交） | push / PR 到 main | 前后端单测、契约校验、迁移验证（AGENTS.md §8.4） | 分钟级，红灯挡合并 |
| 夜间全量回归 | Jenkins | 每日定时（如 02:00 Asia/Shanghai）+ 手动触发 | `qa/automation/run-all.sh` 全量：起 dev 后端+种子 → Playwright API 套件 → Cucumber/Gherkin 回归（含后续黄金数据集逐条核验） | 十分钟级起，失败不挡合并、次日晨报汇总 |
| 里程碑回归 | Jenkins | 总控手动触发 | 同夜间全量 + 指定 feature 子集（如计费批次 B5~B7 落地后） | 按需 |

## Jenkins job 口径（确认后照此建）

- Job 名：`fleexspace-nightly-regression`；源码取 GitHub 仓库 main（凭据走 Jenkins 凭据库，不落仓库）。
- 执行环境：Linux 节点，需 Node ≥ 20、JDK 21、Maven（与 dev 脚本要求一致）；job 只调 `qa/automation/run-all.sh` 一条命令，不在 Jenkinsfile 里重写测试逻辑（逻辑以仓库脚本为唯一口径）。
- 报告归档：Playwright HTML（`qa/automation/playwright-report/`）与 Cucumber HTML（`qa/automation/regression/reports/`）以 Jenkins artifact + HTML Publisher 归档，保留 30 天；失败时把两份报告链接发开发日报通道。
- 失败口径：夜间回归失败 = 缺陷信号，不自动回滚、不自动开单；由 QA 次日核验轮次归因（环境/种子/真实缺陷三类），真实缺陷按 S 级进 QA 报告。

## 不在本提案内

- Jenkins 本体安装与节点搭建（Infra 范围，确认分工后再排）。
- 把提交级 CI 从 GitHub Actions 迁到 Jenkins（不迁：Actions 与仓库同源、现状可用，Jenkins 只补夜间全量这一层）。
