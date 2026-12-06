# automation — QA 自动化测试工程（Playwright）

统一用 Playwright：浏览器端 E2E + REST API 测试 + HTML 测试报告，跨 Windows/macOS/Linux（AGENTS.md §5）。

| 子目录 | 用途 |
|---|---|
| `api/` | API 集成测试：从接口契约（OpenAPI）生成/编写，验证三端 API 行为 |
| `e2e/` | 端到端测试：按主链场景走完整业务流（三端互相对照） |
| `regression/` | 回归测试：含黄金数据集核验——逐条读取 `database/golden-dataset/` 比对，输出逐条通过/失败清单（AGENTS.md §6.2 第 5 条） |
| `fixtures/` | 本工程专用测试数据（与 `database/fixtures/` 隔离，不互相引用） |

约定：
- 预期金额一律读黄金数据集，禁止在测试代码里硬编码（AGENTS.md §6.2 第 3 条）。
- 工程初始化（package.json / playwright.config）由 QA 在首个自动化工作包中落地。
