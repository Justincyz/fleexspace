# scripts — 开发 / 构建 / 测试 / 部署脚本

主负责人：Infra。本目录存放仓库级脚本，分类口径如下：

| 分类 | 文件名前缀建议 | 说明 |
|---|---|---|
| 开发环境 | `dev-*` | 本地环境准备、工具链检查、开发库启停 |
| 构建 | `build-*` | 后端打包、前端构建的统一入口 |
| 测试 | `test-*` | 全量回归、迁移验证、黄金数据集比对的统一入口 |
| 部署 | `deploy-*` | 部署与回滚脚本（须与 CI/CD 流程一致） |

约定：
- 脚本须可重复执行（幂等），失败时以非零码退出，不吞错误。
- 脚本内不得写死密钥与个人路径；环境差异走参数或环境变量。
- 新增脚本在本文件登记一行（名称 + 用途 + 负责人）。

登记（联调轮 2026-12-07，负责人 Backend）：
- `dev-db.sh` — 联调 dev 数据库（本机 PG 16.4 / 15457 / fleex_dev）启停与重置。
- `dev-up.sh` — 联调后端服务构建与启动（固定端口 8080，profile=dev；`--seed` 装载演示种子；`--stop` / `--restart`）。`--seed` 返回成功即代表种子坐标文件已就绪可读：health UP 后按文件头「种子就绪语义」有界等待（2026-12-09 竞态根治，上限 `SEED_WAIT_TIMEOUT` 默认 120s）。
- `dev-smoke.sh` — 对运行中服务的 REST 冒烟（curl + jq，含 D0007 两错误码断言）。
- `DbTool.java` — dev-db.sh 的建库/巡检小工具（zonky PG 包不含 psql 的替代）。
- `dev-attachment-volume-check.sh` — 公告附件持久卷水位只读巡检（Infra，2026-12-13，D0014）：根目录默认 `$HOME/workspace/fleexspace-data/announcement-attachments`（dev-up.sh 注入 `FLEEX_ANNOUNCEMENT_ATTACHMENT_ROOT`），报文件数/占用/文件系统使用率，达阈值（默认 80%）非零退出；备份与 DB 协调口径见脚本头注。
