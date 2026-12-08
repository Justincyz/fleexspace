# 开发验证 · QA 第 2 轮独立复核报告：G2 / G3 遗留问题

- 角色：QA / Independent Reviewer（仓库 AGENTS.md §3 的 Agent 4）。本报告只核验、只记录证据，不修改任何实现代码。
- 复核日期：2026-12-06
- 复核对象：第 1 轮报告（《开发验证-QA-第1轮-WP01-WP02与前端第0波》）遗留缺陷 **G2**（后端 README §5 冒烟命令不可照抄复现 + health 表述不符）与 **G3**（tenant_id 不可改无行为级回归测试）
- 复核对象代码：`~/workspace/fleexspace-system/backend/`（含后端 2026-12-06 自报修复：README §5 重写 + 新增 `TenantIdImmutabilityTest` 2 例，自报全量 29/29）
- 方法：全部数字由 QA 在本机**从零复跑**取得，不引用实现方日志；G2 严格按 README §5 现行原文一步不差执行（执行前先清空 `/tmp/pgx`、`/tmp/pgbin`、`/tmp/pgdata-dev`，确保真从零）；G3 除复跑外逐行审读测试源码断言质量。

---

## 1. 结论总览

| 项 | 后端自报 | QA 复核 | 判定 |
|---|---|---|---|
| G3：mvn test 全量 | 29 例全过（含新类 2 例） | **29 例全过**，分类计数 4/9/5/3/6/2 与自报逐项一致 | ✅ 通过 |
| G3：TenantIdImmutabilityTest 断言质量 | DB 列级断言 + 跨租户不可见 | 源码审读：断言为行为级，含防假绿正对照，非空壳（见 §2.2） | ✅ 通过（机制定性见 §2.3） |
| G2：README §5 从零照抄冒烟 | 全程通过 | §5.1→§5.5 一步不差全程通过，输出与文档预期逐项一致（见 §3） | ✅ 通过 |
| WP-01 / WP-02「QA 核验」关 | — | G2、G3 **关闭**；但工作包验收仍**未达**（覆盖矩阵未变，见 §4） | ⚠️ 缺陷关闭 ≠ 验收通过 |

---

## 2. G3 复核：tenant_id 不可改行为级测试

### 2.1 全量复跑（QA 独立执行）

命令（照后端 README §1 标准构建命令）：

```bash
export JAVA_HOME=~/workspace/tools/jdk21
export MAVEN_OPTS="-Djava.net.preferIPv4Stack=true"
~/workspace/tools/apache-maven-3.9.9/bin/mvn -B -s /home/hatch/.m2/settings.xml -Dmaven.repo.local=/home/hatch/.m2/repository test
```

输出关键行原文：

```
[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 0 -- in com.fleexspace.app.ApiSmokeTest
[INFO] Tests run: 9, Failures: 0, Errors: 0, Skipped: 0 -- in com.fleexspace.app.MasterDataTest
[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0 -- in com.fleexspace.app.OmsAuthCornerCaseTest
[INFO] Tests run: 3, Failures: 0, Errors: 0, Skipped: 0 -- in com.fleexspace.app.OmsProfileF5Test
[INFO] Tests run: 6, Failures: 0, Errors: 0, Skipped: 0 -- in com.fleexspace.app.PlatformFoundationTest
[INFO] Tests run: 2, Failures: 0, Errors: 0, Skipped: 0 -- in com.fleexspace.app.TenantIdImmutabilityTest
[INFO] Tests run: 29, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

`TenantIdImmutabilityTest` 真实存在（`fleex-app/src/test/java/com/fleexspace/app/TenantIdImmutabilityTest.java`）且 2/2 通过；总数 29 = 第 1 轮基线 27 + 新增 2，与自报一致，无虚报。

### 2.2 测试源码审读（断言质量）

逐行审读结论：**行为级断言，非空壳**，且刻意设了防假绿对照：

- **用例 1 `tenantIdImmutable_modifyAfterPersist_dbValueUnchanged`**：落库后用 `JdbcTemplate` 直查 `SELECT tenant_id FROM md_warehouse` 取基线（绕开 JPA 一级缓存，只认库内原始列值）；随后 `setTenantId(另一租户)` **并同时改 name**，`saveAndFlush` 后断言：`name` 已变为新值（证明 UPDATE 语句真实发出并落库，排除「压根没更新所以 tenant_id 也没变」的假绿）∧ `tenant_id` 库内值仍为原租户。此设计正对第 1 轮 G3 的要害。
- **用例 2 `crossTenantQuery_invisible`**：先正对照——本租户 `findByTenantIdAndCode` 可见、`findByTenantId` 列表含该仓（排除查询本身失效造成的假绿）；再断言跨租户三路不可见：单查 `isEmpty`、`existsBy` 为 `false`、列表 `doesNotContain`。

### 2.3 机制定性（如实备案，不影响本项通过）

- 不可改的实际机制是 JPA 映射层 `updatable=false`：走应用持久化路径的 UPDATE **静默不写** tenant_id 列——不是抛异常「拒绝」，也**没有 DB 层约束**（触发器/列权限）兜底；绕过 JPA 的直写 SQL 不受此保护。第 1 轮 G3 的要求是补齐行为级回归锚，此点已达标，故判通过；但「不可改」的强度定性须按本节记录，不得在后续文档中升级表述为「DB 层强制」。
- G3 原文的另两项观察**不在本次修复范围、现状未变**：① 租户隔离靠 Repository 手写 tenantId 条件，无框架级过滤（用例 2 锚定的正是这一现状行为）；② 租户身份由 `X-Tenant-Id` 请求头直接传入（后端 README §4 已自认骨架形态）。两项随 WP-01 深化处理，不因 G3 关闭而消失。

**G3 判定：✅ 通过，缺陷关闭。**

---

## 3. G2 复核：README §5 冒烟流程从零照抄

执行前处理：删除 `/tmp/pgx`、`/tmp/pgbin`、`/tmp/pgdata-dev`、`/tmp/pgdata-dev.log`，确认无残留目录、无运行中的 postgres/JarLauncher 进程，即文档所称「首次，或 /tmp 被清后」的起始状态。以下各步命令均为 README §5 现行原文，未改一字（仅 §5.3 的应用启动在 QA 侧以后台方式运行以便随后执行 §5.4，命令本身不变）。

| 步 | 文档预期 | QA 实跑结果 | 判定 |
|---|---|---|---|
| §5.1 备二进制 | 解出 initdb/pg_ctl/postgres | ✅ `postgres (PostgreSQL) 14.10`；文档新增的 `chmod -R a+rX /tmp/pgbin` 步骤存在且必要（txz 内目录权限 rwxrwx---） | ✅ |
| §5.2 initdb + 启动 | `waiting for server to start.... done` / `server started` | ✅ 输出逐字一致：`waiting for server to start.... done`、`server started` | ✅ |
| §5.3 打包 | BUILD SUCCESS，jar 50,408,926 字节 | ✅ BUILD SUCCESS；jar 实测 **50,408,926 字节**，与文档记载分毫不差 | ✅ |
| §5.3 启动 | Tomcat 8080；Started 约 20 秒 | ✅ `Tomcat started on port 8080`；`Started FleexApplication in 23.091 seconds`（文档记 19.935s 并表述为「约 20 seconds」——同量级环境波动，不构成不符）；启动日志 `ERROR` 计数 0；`Initialized JPA EntityManagerFactory` 成功（Hibernate 经 Unix socket 连上开发库，DB 连通佐证成立） | ✅ |
| §5.4 健康检查 | HTTP 200，`{"status":"UP"}`，仅 status 字段 | ✅ 实测响应逐字一致：`{"status":"UP"}`，HTTP 200。文档已明确注明 `show-details=never`、不含 DB 指示器——第 1 轮指出的「含 DB 指示器 UP」错误表述已消除 | ✅ |
| §5.5 停止 | `server stopped` | ✅ 应用已停（8080 无响应）；`pg_ctl stop -m fast` 输出 `waiting for server to shut down.... done` / `server stopped`，与文档一致 | ✅ |

旧 §5 的两处缺陷（`/tmp/embedded-pg/PG-*/bin` 路径不存在、`-Dloader.path` 对 JarLauncher 无效）在现行文档中已废弃删除，新写法（`-cp` 并列 junixsocket 两 jar + 显式 JarLauncher 全名）经本轮从零实跑成立。

**G2 判定：✅ 通过，缺陷关闭。**

---

## 4. WP-01 / WP-02 在「QA 核验」关的状态

- 第 1 轮结论维持：本轮自报范围（工具链 + 骨架 + WP-01 地基 + WP-02 起步）自报属实；本轮新增的 G2/G3 修复自报亦属实，两项遗留缺陷正式关闭。
- **但 WP-01 / WP-02 工作包验收仍未达**：本轮复核未新增用例库覆盖——G3 补测锚定的是 tenant_id 行为，不构成《领星证据全量测试用例库》任一条目的完整销项。覆盖矩阵仍为第 1 轮口径：**WP-01 完整覆盖 1/16、部分 4、未覆盖 11；WP-02 完整覆盖 0/10、部分 5、未覆盖 5**。按仓库 AGENTS.md §13 合并验收标准，两包须待后续轮次按覆盖矩阵逐例销项、另行提测后由 QA 出具验收结论。
- 第 1 轮其余备案项（G1 绿灯误读风险、G4 自动产物显式决定、G5 前端应用层零行为测试、PG16 复验窗口、Redis 路线）不在本轮复核范围，状态不变，仍挂账。

---

## 5. 本轮判定汇总

- G2（README §5 可复现性 + health 表述）：**✅ 通过，关闭**
- G3（tenant_id 行为级回归）：**✅ 通过，关闭**（机制定性见 §2.3，后续文档不得升级表述）
- WP-01 / WP-02 QA 核验关：缺陷遗留清零；**工作包验收未达**，覆盖矩阵口径不变（§4）
- 本轮未发现新的功能性缺陷；未修改任何实现代码；复核现场已清理（应用与开发库均按 §5.5 停止）
