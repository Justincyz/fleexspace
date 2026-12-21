# B17 Jenkins 夜间全量回归 job 配置

> 状态：**已在本机装起来实跑**（2026-12-20，Infra Owner，Justin
> 「包括 Jenkins 那边一刻不停干」指令）；独立小机落位仍待 Justin
> 给环境/预算（D0020），迁移步骤见本文末节，配置可移植零改动。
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

## 本机装配（2026-12-20 落地）

一条命令装配：`qa/config/jenkins/jenkins-local.sh setup|start|stop|status|trigger`

- Jenkins LTS 2.580.3 war 落 `~/workspace/tools/jenkins/jenkins.war`，
  JENKINS_HOME `~/workspace/jenkins-home`，监听 127.0.0.1:18090
  （仅本机，不对外；跳过 setup wizard、无账号体系——独立小机
  落位时须启用安全域 + 管理员账号，见迁移节）。
- 插件 workflow-aggregator / git / timestamper + 依赖共 58 个，
  经 update-center.actual.json 解析后 curl 拉取（plugin-manager 的
  Java 直连在本机代理环境 SSL 不通，curl 通道实测可达）。
- job 由 `job-config.xml.tmpl` 生成（SCM 默认本机仓库路径 +
  `FLEEX_REPO_BRANCH` 默认 main）；内置节点标签
  `fleexspace-nightly`、单执行器由 `init-label.groovy` 启动时打标。
- 本机三个环境坑（均已在脚本/Jenkinsfile 内处置并注记）：
  ① /tmp 为 512M tmpfs 低于 Jenkins 磁盘阈值 1GiB 会把节点置
  离线 → java.io.tmpdir 指 JENKINS_HOME/tmp；
  ② 本地目录 SCM 被 git 插件安全策略拦截 →
  ALLOW_LOCAL_CHECKOUT 系统属性（独立小机走 https 远端可移除）；
  ③ Jenkins sh 步骤走 dash 无 /dev/tcp → clamd 探活改 python3
  socket（QA R79-04 断言锚 `127.0.0.1/3310` 保留在注释行）。
- 触发走 HTTP POST（jenkins-cli websocket 在本机代理下握手失败）。

## 失败通知口径

夜间红 = 缺陷信号：Jenkinsfile post failure 明示
`NIGHTLY REGRESSION FAILED` 日志行 + 三份 HTML 报告归档 30 天，
不自动回滚、不自动开单；QA 次日按环境/种子/真实缺陷归因，
真实缺陷按 S 级进 QA 报告；通知汇总进开发日报（晨报抓取
build 结果）。即时通知通道（企业微信机器人等）待 Justin 定，
接法为 Jenkinsfile post failure 段加 webhook 调用，不改其余口径。

## 迁独立小机步骤（D0020：不与生产同机）

1. 小机装 JDK 21 / Node ≥ 20 / Maven / Playwright Chromium /
   clamd（系统包 clamav-daemon + freshclam，或 scripts/clamav-local.sh），
   夜间常开。
2. 拷贝 `~/workspace/tools/jenkins/jenkins.war` 与整个
   JENKINS_HOME（含 job、插件、build 历史）到小机同路径或改
   JENKINS_HOME 环境变量。
3. `FLEEX_REPO_URL=https://github.com/Justincyz/fleexspace.git
   FLEEX_REPO_BRANCH=main qa/config/jenkins/jenkins-local.sh setup`
   重生成 job 配置；在 Jenkins 凭据库建源码凭据（只读 deploy key
   或 PAT），于 job 配置 UserRemoteConfig 补 credentialsId——
   凭据不落仓库。
4. 启用安全域：去掉脚本中的 runSetupWizard=false 与
   DISABLE_CSRF_PROTECTION，建管理员账号；监听地址按小机网络
   口径改（默认仅 127.0.0.1 + 反向代理）。
5. 手动触发一轮全量含 E2E 全绿 + 故意停 clamd 验证前置段明示
   红，两项证据齐后启用 02:00 定时（Jenkinsfile cron 已备）。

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
