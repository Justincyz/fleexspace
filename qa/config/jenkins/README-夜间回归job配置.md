# B17 Jenkins 夜间全量回归 job 配置

> 状态：**配置已备、落位待 Justin 定**（2026-12-17，Infra Owner）。
> 口径：决策 D0019 B17——夜间全量回归含 E2E 挂 Jenkins 自动跑，
> 白天 `run-all.sh` 默认关 E2E 现状不变。分工依据
> [`../Jenkins分工提案.md`](../Jenkins分工提案.md)（2026-12-08 已批准）：
> 提交级 CI 仍走 GitHub Actions，Jenkins 只补夜间全量一层。
> Jenkins 本体装在哪台机器属生产部署就绪清单第 4 项，Justin 拍板
> 落位与预算后照本文建 job，本目录配置无需改内容。

## Job 定义

| 项 | 值 |
|---|---|
| Job 名 | `fleexspace-nightly-regression` |
| 类型 | Pipeline（script from SCM） |
| 源码 | GitHub 仓库 `Justincyz/fleexspace` main；凭据走 Jenkins 凭据库，不落仓库 |
| Script Path | `qa/config/jenkins/Jenkinsfile.nightly` |
| 触发 | 每日 02:00 Asia/Shanghai 定时 + 手动触发（手动即里程碑回归，同 job） |
| 执行命令 | `WITH_E2E=1 ./qa/automation/run-all.sh`（唯一口径，不在 Jenkinsfile 重写测试逻辑） |
| 并发 | 禁止（dev 栈与 E2E 独立栈端口固定，并发必撞） |
| 超时 | 90 分钟（全量含 E2E 十分钟级，防挂死占节点） |
| 报告归档 | Playwright API HTML + Cucumber HTML + E2E HTML，保留 30 天 |
| 失败口径 | 夜间红 = 缺陷信号，不自动回滚、不自动开单；QA 次日归因（环境/种子/真实缺陷），真实缺陷按 S 级进 QA 报告；通知通道落位时接开发日报 |

## 节点前置清单（落位机器须齐）

- Linux 节点，标签 `fleexspace-nightly`（或落位时改 Jenkinsfile 标签行）。
- JDK 21、Maven（`JAVA_HOME` 环境变量或 Jenkinsfile 默认路径）、Node ≥ 20。
- Playwright 浏览器已安装（`qa/automation` 与 `qa/e2e` 各自 `npm install`
  后 `npx playwright install`；run-all 首次会代跑 automation 的
  `npm install`，浏览器二进制不代装）。
- **clamd 在跑**（127.0.0.1:3310）：run-all 强制
  `FLEEX_ANNOUNCEMENT_ATTACHMENT_SCAN_PROVIDER=clamav`（D0017 B4），
  clamd 不在跑时公告附件腿按 fail-closed 红灯——Jenkinsfile 前置段
  先 PING 探活，红在前置段即环境问题，不与产品缺陷混淆。装配口径：
  系统包 clamav-daemon + freshclam，或本仓 `scripts/clamav-local.sh`。
- 端口空闲：dev 栈后端 8080 / PG 15457，E2E 独立栈后端 18082 /
  PG 15461 / 三站点 5183–5185（run-all 与 E2E 自管启停，节点上
  不得有常驻进程占这些端口）。
- 磁盘：工作区 + 三份 HTML 报告 × 30 天保留，预留数 GB。
- 本 job 不需要任何业务/平台真实凭证：全量跑在本地隔离栈 + 种子
  数据上（QA 夹具口径见 run-all.sh 头注）。

## 落位待拍板（转 Justin，生产部署就绪清单第 4 项）

1. Jenkins 本体落位：本机 / 云服务器 / 与生产同机（推荐与生产隔离，
   夜间全量吃 CPU 与端口，不与生产服务抢资源）。
2. 失败通知通道：开发日报汇总（现状口径）或另接即时通知。
3. 节点是否常开：02:00 触发要求落位机器夜间在线。

拍板后 Infra 建 job 并首跑验证：手动触发一轮全量含 E2E 全绿 +
故意停 clamd 验证前置段明示红，两项证据齐才算 B17 落地完成；
在此之前 B17 状态为「配置已备、未挂载」，不冒充已自动跑。

## 互引

决策 D0019 B17、补丁 P0019（规格 §12 夜间全量回归条）、
`qa/config/Jenkins分工提案.md`、`qa/automation/run-all.sh`（WITH_E2E 口径）、
`qa/e2e/README.md`、`开发文档/生产部署就绪清单-20261216.md` 第 4 项、
`database/README-Infra进度.md` 2026-12-17 第三十三支节。
