# 后端进度 · 飞思博物流管理体系

> 角色：后端。本轮（2026-12-05）：工具链落地 + Maven 多模块骨架 + WP-01 平台地基 + WP-02 主数据起步 + 集成测试全绿 + 启动冒烟。
> 追加（2026-12-06）：QA 第 1 轮核验两项缺陷已修复——G2（§5 冒烟命令不可照抄 + health 表述不符）已按从零实跑证据重写 §5；G3（tenant_id 不可改缺行为级回归）已补 `TenantIdImmutabilityTest` 2 例，全量 29 例全过。**本追加轮待 QA 复核。**
> 纪律：TDD、用例以领星实测证据为准、不得自证完成（待 QA 独立核验）。未推 GitHub，未改规格原文。

---

## 1. 工具链实际安装结果

| 组件 | 结果 | 版本 / 路径 |
|---|---|---|
| JDK | ✅ 用户空间安装 | Temurin OpenJDK **21.0.13.1 LTS**，`~/workspace/tools/jdk21`（tarball 同目录 `jdk21.tar.gz`） |
| Maven | ✅ 用户空间安装 | Apache Maven **3.9.9**，`~/workspace/tools/apache-maven-3.9.9` |
| PostgreSQL（系统） | ❌ 失败，已替代 | `sudo apt` 的 `apt-get update` 挂起 >8 分钟（镜像不可达）被终止，postgresql/redis 未装上；无 Docker，Testcontainers 路线排除 |
| PostgreSQL（替代） | ✅ zonky 内嵌二进制 | `io.zonky.test:embedded-postgres:2.0.7`，二进制为 **PostgreSQL 14.10**（linux-amd64），用户空间运行（进程以 nobody 身份跑），集成测试与开发库均用它。**注意：版本为 14.10，非定案的 16**；目前 JPA/SQL 用法与版本无关，但仅在 PG14 上验证过，PG16 差异待正式环境复验 |
| Redis 7 | ⏸ 暂缓 | 未安装。WP-01/02 不强依赖；待 WP-03 库存锁定时再定（届时同样走用户空间方案） |
| 开发运行库 | ✅ 已建（临时形态） | zonky 二进制手动集群：数据目录 `/tmp/pgdata-dev`、端口 15440、socket `/tmp/.s.PGSQL.15440`、trust 认证。启动/停止命令见 §5。注：`~/workspace/tools/` 下建 nobody 属主目录被沙箱权限拒绝（chown 不允许 + 路径不可穿越），故数据目录只能放 /tmp，VM 重启即失，需重建 |

### 本沙箱的三条网络约束（后续所有轮次必读）

1. **Maven 必须走出口代理 + 显式 settings**：JVM 的 `user.home` 是 `/root`，默认读不到 `~/.m2/settings.xml`。固定调用方式：
   `mvn -s /home/hatch/.m2/settings.xml -Dmaven.repo.local=/home/hatch/.m2/repository`（settings 内含代理 http/https 两条 + 校验和配置，权限 600）。
2. **必须强制 IPv4**：出口代理主机名先解析到 IPv6 且该路径不通，Java HttpClient 会卡死/报 SSL 协议错误。固定 `MAVEN_OPTS="-Djava.net.preferIPv4Stack=true"`。同理 Maven Central 的 HTTPS CONNECT 隧道在本沙箱不通，settings 里已把 central 镜像到 Google 的 HTTP 镜像（`http://maven-central.storage-download.googleapis.com/maven2`，blocked=false），依赖完整性仍由 Maven 校验 sha1。
3. **Java 进程直连 TCP 被沙箱拦截**（仅放行出口代理）：Java 用 TCP 连本机 PG 会收到注入的拒绝报文（pgjdbc 报 `Protocol error. Session setup failed`）。因此集成测试与本机启动冒烟都改走 **Unix domain socket**：pgjdbc + `junixsocket 2.10.1`（test scope），PG 固定端口 15439、`unix_socket_directories=/tmp`、socket `/tmp/.s.PGSQL.15439`。此写法只在测试基类里，应用自身数据源仍是标准 TCP 配置（application.yml），正常开发机/服务器无此限制。

标准构建命令（本目录下）：
```bash
export JAVA_HOME=~/workspace/tools/jdk21
export MAVEN_OPTS="-Djava.net.preferIPv4Stack=true"
~/workspace/tools/apache-maven-3.9.9/bin/mvn -B -s /home/hatch/.m2/settings.xml -Dmaven.repo.local=/home/hatch/.m2/repository test
```

## 2. 模块清单（9 个，根 pom 聚合）

| 模块 | 内容 | 状态 |
|---|---|---|
| fleex-common | `ApiResponse<T>` 统一响应（成功码 "0"）、`ErrorCode` 枚举、`BizException`、`BaseEntity`（id / **tenant_id 不可改** / created_at·updated_at UTC / created_by·updated_by） | ✅ |
| fleex-platform | WP-01：Tenant、Employee、PlatformRole（OMP/WMS 双权限树分开存）、OmsAccount（含子账号，**自有 email/phone 字段 = F5 口径**）、OmsRole、AuditLog（只追加）；TenantService / EmployeeService / OmsAccountService（个人中心回显本人信息、验证码手机号 = 本人优先回退同客户管理员）/ AuditService；BCrypt 密码编码 | ✅ |
| fleex-masterdata | WP-02：Warehouse / Zone / Location / Customer / Product + SequenceCounter（悲观锁序号）；代码生成（客户代码 = 租户前缀 + 三位序号，如 5PAE001）；客户状态机、产品审核状态、OMS 登录校验（OmsAuthService） | ✅ |
| fleex-inventory | WP-03 库存内核 | ⬜ 占位（package-info） |
| fleex-billing | WP-07/08/09 计费 | ⬜ 占位（package-info） |
| fleex-api-omp | `/api/omp` 仓库 / 客户 / 员工控制器（租户经 `X-Tenant-Id` 头传入，骨架形态） | ✅ 骨架 |
| fleex-api-oms | `/api/oms` 登录 / 个人中心 / 产品控制器 | ✅ 骨架 |
| fleex-api-wms | `/api/wms` 客户列表控制器（默认隐藏停用客户口径） | ✅ 骨架 |
| fleex-app | Spring Boot 装配：FleexApplication、GlobalExceptionHandler（业务异常 + 参数校验 + 缺请求头 + 请求体不可读 + 类型不匹配 → 统一结构）、application.yml（数据源环境变量驱动）、actuator 健康检查、全部集成测试 | ✅ |

### 本轮落地的关键口径（均有测试锚定）

- **仓库 code / currency 建后不可改**：实体层 `updatable=false` + 服务层显式校验抛 `IMMUTABLE_FIELD`。
- **客户状态机**：仅 待激活→可用、可用→停用、停用→可用，其余流转抛 `ILLEGAL_STATE_TRANSITION`。
- **客户创建**：系统生成客户代码 + 同步建 OMS 管理员账号 + 初始状态待激活；管理员账号租户内重复先行校验抛 `DUPLICATE_CODE`（DB 唯一约束仅兜底）。
- **产品审核**：客户免审 → 直接 APPROVED；否则 PENDING_REVIEW，审核只能从待审核态出发；SKU 客户内唯一、跨客户可重名。
- **停用客户拦截登录（规格 §4 / 开发文档 §33 顺序）**：账号不存在/密码错 → `AUTH_FAILED`（密码先验，停用客户输错密码也只报密码错，不泄露停用状态）；密码对但账号或客户停用 → `ACCOUNT_DISABLED` + 提示原文「账号已经被停用，请联系WMS管理员」；客户待激活 → `ACCOUNT_PENDING_ACTIVATION`；成功写 OMS_LOGIN 审计。
- **F5 子账号回显**：个人中心返回子账号本人 email/phone（领星实测是回显主账号信息，复刻按 F5 裁决修正）；验证码手机号本人优先、无则回退同客户管理员账号手机号。
- **WMS 客户筛选**：默认隐藏停用客户，`includeDisabled=true` 才展示（领星实测口径）。
- **tenant_id 不可改（行为级锚，QA 第 1 轮 G3 补测）**：`TenantIdImmutabilityTest` 证明——实体落库后改 tenantId 并保存（含同时改 name 证明 UPDATE 真实发出），JdbcTemplate 直查库内列值仍为原租户；另锚跨租户查询不可见（同 code 在另一租户名下 findBy/exists/list 均不可见，本租户正对照可见）。注：当前隔离靠 Repository 方法手写 tenantId 条件，无框架级过滤，此锚为现状行为锚。

## 3. 测试结果（mvn test 原文数字）

最新一轮（2026-12-06 00:00 CST，QA 第 1 轮 G3 补测后全量复跑；**此数字待 QA 复核**）：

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

（前一轮基线：27 例全过，已由 QA 第 1 轮从零复跑核实，分类计数 4/9/5/3/6 一致。）

- 全部断言跑在**真实 PostgreSQL**（zonky 内嵌）上，**无 H2、无降级断言**。
- 用例覆盖：租户/员工/账号重复（含同租户拒绝、跨租户放行）、密码 BCrypt 落库、角色双权限树、状态变更审计、仓库 code/currency 不可变、**tenant_id 落库后改值不变（库内列值直查断言）+ 跨租户查询不可见**、库区/库位父级内唯一、系统虚拟库位、客户代码序号 5PAE001/5PAE002、客户状态机合法/非法流转、WMS 隐藏停用、产品免审/送审与重复审核拒绝、登录五分支 corner case（含停用+错密码只报 AUTH_FAILED）、F5 子账号回显本人信息、健康检查、统一响应/错误结构、缺 X-Tenant-Id 头回归。
- 测试基类注意：每类自带 PG 实例且 `@DirtiesContext(AFTER_CLASS)`——上下文跨类缓存曾导致连到已关闭实例的空库，已修复并注释原因。

### 启动冒烟（真实进程，非 MockMvc）

- `mvn -DskipTests package` 成功，fat jar `fleex-app/target/fleex-app-0.1.0-SNAPSHOT.jar`（50,408,926 字节，约 50MB）。
- 连 §5 开发库（Unix socket）启动成功，完整可照抄命令见 §5（QA 第 1 轮 G2 修正版，后端 2026-12-06 从零复跑：删二进制/数据目录重建 → 打包 → 启动 → 健康检查 → 停机全程通过）：`Started FleexApplication in 19.935 seconds`，Tomcat 8080；`GET /actuator/health` 返回 `{"status":"UP"}`，HTTP 200。**注意：application.yml 配置 `management.endpoint.health.show-details=never`，响应仅含 `status` 字段，不含 DB 等组件指示器**（旧版此处「含 DB 指示器 UP」的表述有误，已改）；DB 连通性由启动期 Hibernate 经 socket 连上开发库并完成 ddl-auto 建表佐证。冒烟后应用与开发库均已停止。
- 冒烟中发现并已修复：缺 `X-Tenant-Id` 头时曾漏出 Spring 默认错误体 → GlobalExceptionHandler 已补 MissingRequestHeader / HttpMessageNotReadable / TypeMismatch 三个处理器，并加了回归用例（即 27 例基线中的新增 1 例）。

## 4. 未完成与阻塞项

| 项 | 状态 | 说明 |
|---|---|---|
| Redis 7 | 未装 | apt 路线失败；WP-03 前需以用户空间方式补装或明确以 PG 行锁先行替代 |
| PostgreSQL 16 | 未达标 | 现用 zonky PG **14.10** 二进制顶替；正式开发/部署环境需 PG16 复验（尤其时间/时区与 JSON 行为） |
| 系统级 PG/Redis 安装 | 阻塞 | apt 镜像不可达；若后续镜像恢复，可再切系统安装，数据目录规划 `~/workspace/tools/pgdata`（当前沙箱权限不允许 nobody 属主目录落在此处） |
| 租户解析 | 骨架 | 现以 `X-Tenant-Id` 头传租户；正式登录态/JWT 与租户绑定未做（属 WP-01 后续深化，需总控定口径） |
| OMP/WMS 员工登录接口 | 未做 | 本轮只有 OMS 登录全链路；员工登录 + 权限拦截待下一轮 |
| WP-03 起 | 未开工 | inventory / billing 仅占位模块；WP-02 剩余：客户财务字段（授信/预警/限额）仅落字段未落行为、产品实测尺寸（WMS 新品维护）仅预留字段 |
| QA 核验 | 第 1 轮已核验，本追加轮待复核 | QA 第 1 轮（2026-12-05）从零复跑：27 例与打包/冒烟自报属实；提出 G2（§5 命令/表述）、G3（tenant_id 行为级补测）两项后端缺陷，本轮已修复（§5 重写 + 新增 2 例，全量 29 例），**修复结果待 QA 复核，不算验收通过**；WP-01/WP-02 工作包验收仍按覆盖矩阵逐例销项，未达 |

## 5. 开发库运维与启动冒烟命令（QA 第 1 轮 G2 修正版）

> 旧版缺陷（QA 照抄复现失败）：① 二进制路径 `/tmp/embedded-pg/PG-*/bin` 并不存在（zonky 只在测试运行时往临时目录解压，手抄无从取起）；② 用 `-Dloader.path` 挂 junixsocket 两 jar 对 Spring Boot 默认 JarLauncher **无效**，启动报 `ClassNotFoundException: org.newsclub.net.unix.AFUNIXSocketFactory$FactoryArg`。下述命令已废弃旧写法，由后端于 2026-12-06 **从零实跑验证**（删除二进制目录与数据目录后按本节顺序重建 → 打包 → 启动 → 健康检查 → 停机，全程通过），可整段照抄。

### 5.1 备 PG 二进制（首次，或 /tmp 被清后重做）

```bash
BINJAR=~/.m2/repository/io/zonky/test/postgres/embedded-postgres-binaries-linux-amd64/14.10.1/embedded-postgres-binaries-linux-amd64-14.10.1.jar
mkdir -p /tmp/pgx /tmp/pgbin
unzip -o -q $BINJAR 'postgres-linux-x86_64.txz' -d /tmp/pgx
tar -xJf /tmp/pgx/postgres-linux-x86_64.txz -C /tmp/pgbin
chmod -R a+rX /tmp/pgbin   # txz 内目录权限为 rwxrwx---，不放开 nobody 无法穿越执行（实测踩过）
BIN=/tmp/pgbin/bin         # 内含 initdb / pg_ctl / postgres
```

### 5.2 建库并启动开发库（数据目录 /tmp/pgdata-dev，VM 重启即失，丢了重跑本节）

```bash
runuser -u nobody -- $BIN/initdb -D /tmp/pgdata-dev -A trust -U postgres          # 仅首次
runuser -u nobody -- $BIN/pg_ctl -D /tmp/pgdata-dev -o "-p 15440 -k /tmp" -l /tmp/pgdata-dev.log -w start
# 预期输出：waiting for server to start.... done / server started
```

### 5.3 打包并启动应用（沙箱内经 Unix socket 连开发库）

```bash
cd ~/workspace/fleexspace-system/backend
export JAVA_HOME=~/workspace/tools/jdk21
export MAVEN_OPTS="-Djava.net.preferIPv4Stack=true"
~/workspace/tools/apache-maven-3.9.9/bin/mvn -B -s /home/hatch/.m2/settings.xml -Dmaven.repo.local=/home/hatch/.m2/repository -DskipTests package
JUNIX=~/.m2/repository/com/kohlschutter/junixsocket
DB_URL='jdbc:postgresql://localhost:15440/postgres?socketFactory=org.newsclub.net.unix.AFUNIXSocketFactory$FactoryArg&socketFactoryArg=/tmp/.s.PGSQL.15440&sslmode=disable' DB_USERNAME=postgres \
$JAVA_HOME/bin/java -cp fleex-app/target/fleex-app-0.1.0-SNAPSHOT.jar:$JUNIX/junixsocket-common/2.10.1/junixsocket-common-2.10.1.jar:$JUNIX/junixsocket-native-common/2.10.1/junixsocket-native-common-2.10.1.jar \
  org.springframework.boot.loader.launch.JarLauncher
# 预期日志：Tomcat started on port 8080；Started FleexApplication in 约 20 seconds（2026-12-06 实测 19.935s）
# 说明：junixsocket 两 jar 必须经 -cp 与 fat jar 并列、主类显式写 JarLauncher 全名；切勿再用 -Dloader.path。
```

### 5.4 健康检查

```bash
curl -s http://localhost:8080/actuator/health
# 预期响应（HTTP 200）：{"status":"UP"}
# 注意：application.yml 配置 management.endpoint.health.show-details=never，响应仅含 status 字段，
# 不含 DB 等组件指示器；DB 连通性由启动期 Hibernate 建表成功佐证，不要按「含 DB 指示器」预期。
```

### 5.5 停止

```bash
# 应用：前台运行则 Ctrl+C；后台运行则 pkill -f JarLauncher
runuser -u nobody -- $BIN/pg_ctl -D /tmp/pgdata-dev stop -m fast
# 预期输出：server stopped
```

### 5.6 本节命令复现性核对（2026-12-06）

| README 命令 | 核对结果 |
|---|---|
| §1 标准构建命令（mvn … test） | ✅ 本轮照抄执行，29 例全过 |
| §3 `mvn -DskipTests package` | ✅ 本轮照抄执行，BUILD SUCCESS，jar 50,408,926 字节 |
| §5.1～5.5（本节） | ✅ 从零实跑全程通过（证据见 §3 启动冒烟） |
| 旧 §5 的 `BIN=$(echo /tmp/embedded-pg/PG-*/bin)` 与 `-Dloader.path` 写法 | ❌ 不可复现，已废弃删除（见本节开头说明） |
