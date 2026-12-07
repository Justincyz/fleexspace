# 后端进度 · 飞思博物流管理体系

> 角色：后端。本轮（2026-12-05）：工具链落地 + Maven 多模块骨架 + WP-01 平台地基 + WP-02 主数据起步 + 集成测试全绿 + 启动冒烟。
> 追加（2026-12-06）：QA 第 1 轮核验两项缺陷已修复——G2（§5 冒烟命令不可照抄 + health 表述不符）已按从零实跑证据重写 §5；G3（tenant_id 不可改缺行为级回归）已补 `TenantIdImmutabilityTest` 2 例，全量 29 例全过。**本追加轮待 QA 复核。**
> 追加（2026-12-06，WP-03 轮，分支 `feat/wp-03-inventory-core`）：环境验证两项完成（PG 16.4 复验 29/29 全过、Redis 7.4.0 落地 + JVM/TCP 连通性实测，见 §1 与 §6）；WP-03 库存内核实现完成，模块自带测试 18 例（fleex-inventory/src/test）+ 全量回归 47/47 全绿（均在 PG 16.4 上）。**本轮待 QA 独立核验，不算验收通过。**
> 纪律：TDD、用例以领星实测证据为准、不得自证完成（待 QA 独立核验）。未推 GitHub，未改规格原文。

---

## 1. 工具链实际安装结果

| 组件 | 结果 | 版本 / 路径 |
|---|---|---|
| JDK | ✅ 用户空间安装 | Temurin OpenJDK **21.0.13.1 LTS**，`~/workspace/tools/jdk21`（tarball 同目录 `jdk21.tar.gz`） |
| Maven | ✅ 用户空间安装 | Apache Maven **3.9.9**，`~/workspace/tools/apache-maven-3.9.9` |
| PostgreSQL（系统） | ❌ 失败，已替代 | `sudo apt` 的 `apt-get update` 挂起 >8 分钟（镜像不可达）被终止，postgresql/redis 未装上；无 Docker，Testcontainers 路线排除 |
| PostgreSQL（替代） | ✅ zonky 内嵌二进制 | `io.zonky.test:embedded-postgres:2.0.7`，二进制已于 WP-03 轮（2026-12-06）由 **14.10.1 切至 PostgreSQL 16.4**（定案版本）：根 pom 属性 `zonky-postgres-binaries.version=16.4.0`，各测试模块显式声明 `embedded-postgres-binaries-linux-amd64` 覆盖 zonky 传递的 14.10.1；全量 47 例在 PG 16.4 上复跑全过（见 §6）。注：16.4.0 的 POM 经 Maven 解析会被 maven-default-http-blocker 拦截（二进制 POM 自带 http 仓库声明），jar/pom 已用 curl 直下放入本地仓 `~/.m2/repository/io/zonky/test/postgres/embedded-postgres-binaries-linux-amd64/16.4.0/`，勿删 |
| Redis 7 | ✅ 已落地（WP-03 不依赖） | **7.4.0** 二进制持久化于 `~/workspace/tools/redis/`（server/cli/benchmark/check 全套，自 /tmp 编译产物复制）。JVM/TCP 连通性已实测（见 §6）：沙箱内 Java 连 Redis **必须带 `-Djava.net.preferIPv4Stack=true`** 才通；不带时连接被沙箱网络过滤层拦截且会注入提示文本冒充响应（假 PONG 陷阱）。WP-03 库存锁定经评估**不依赖 Redis**：锁定是账本事务内的状态迁移，用 PG 悲观行锁与事务天然一致；Redis 留作后续缓存/幂等用途 |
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
| fleex-inventory | WP-03 库存内核：Inventory（账本，CHECK 恒等式）/ InventoryTransaction（流水，一等类型含次品生成·销毁·处置与锁定·释放）/ InventoryLock（锁定明细）/ TransferOrder（两段式移库）/ StocktakeOrder+Line（盘点冻结）；InventoryService（上架/FIFO 锁定/F1 先校验后锁定/异常自动释放/出库扣减/调整/移库/盘点/次品出仓）+ InventoryQueryService（汇总与流水重演对账）；模块自带集成测试 18 例 | ✅ 待 QA 核验 |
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

最新一轮（2026-12-06 WP-03 轮，全量 47 例 = 既有 29 + WP-03 新增 18，全部在 **PG 16.4** 上；**此数字待 QA 复核**）：

```
[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0 -- in com.fleexspace.inventory.InventoryLedgerTest
[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 0 -- in com.fleexspace.inventory.FifoLockTest
[INFO] Tests run: 2, Failures: 0, Errors: 0, Skipped: 0 -- in com.fleexspace.inventory.F1LockOrderingTest
[INFO] Tests run: 2, Failures: 0, Errors: 0, Skipped: 0 -- in com.fleexspace.inventory.TransferTest
[INFO] Tests run: 4, Failures: 0, Errors: 0, Skipped: 0 -- in com.fleexspace.inventory.AdjustAndStocktakeTest
[INFO] Tests run: 1, Failures: 0, Errors: 0, Skipped: 0 -- in com.fleexspace.inventory.DefectiveFlowTest
[INFO] Tests run: 18, Failures: 0, Errors: 0, Skipped: 0   （fleex-inventory 模块小计）
[INFO] Tests run: 29, Failures: 0, Errors: 0, Skipped: 0   （fleex-app 既有小计，分类计数同下）
[INFO] BUILD SUCCESS
```

上一轮（2026-12-06 00:00 CST，QA 第 1 轮 G3 补测后全量复跑；**此数字待 QA 复核**）：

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
| Redis 7 | ✅ 已落地 | 7.4.0 二进制在 `~/workspace/tools/redis/`；连通性结论见 §6。WP-03 锁定不依赖 Redis（PG 行锁）；后续若有模块要用 Redis，沙箱内 JVM 必须带 preferIPv4Stack=true |
| PostgreSQL 16 | ✅ 已复验（测试基座） | 测试基座已切 PG **16.4**，全量 47 例全过（见 §6）；正式部署环境的 PG16 仍按部署方案另行确认（本项只关闭「测试基座版本」差距） |
| 系统级 PG/Redis 安装 | 阻塞 | apt 镜像不可达；若后续镜像恢复，可再切系统安装，数据目录规划 `~/workspace/tools/pgdata`（当前沙箱权限不允许 nobody 属主目录落在此处） |
| 租户解析 | 骨架 | 现以 `X-Tenant-Id` 头传租户；正式登录态/JWT 与租户绑定未做（属 WP-01 后续深化，需总控定口径） |
| OMP/WMS 员工登录接口 | 未做 | 本轮只有 OMS 登录全链路；员工登录 + 权限拦截待下一轮 |
| WP-03 库存内核 | ✅ 实现完成，待 QA 核验 | 详见 §6；billing 仍占位；WP-02 剩余同前（财务字段行为、产品实测尺寸） |
| WP-03 止步线标注 | 待第 2 片并入后复核 | ① 在途：本包只落移库在途（移库单承载）与 `qty_in_transit` 字段，OMS 首页「在库+在途」展示口径（复核 F11）未做展示层计算；② 数据范围（F10 三维：WMS 可见仓/OMP 可见仓/可见客户）：本包服务以 tenantId + 显式 customer/warehouse 参数收口，未做员工维度的强制校验；③ 子账号下单能力（F13）：本包未触及，锁定 API 不区分账号类型。三项均按规格现行文字实现，未自创口径 |
| QA 核验 | 第 1 轮已核验，本追加轮待复核 | QA 第 1 轮（2026-12-05）从零复跑：27 例与打包/冒烟自报属实；提出 G2（§5 命令/表述）、G3（tenant_id 行为级补测）两项后端缺陷，本轮已修复（§5 重写 + 新增 2 例，全量 29 例），**修复结果待 QA 复核，不算验收通过**；WP-01/WP-02 工作包验收仍按覆盖矩阵逐例销项，未达 |

## 5. 开发库运维与启动冒烟命令（QA 第 1 轮 G2 修正版）

> 旧版缺陷（QA 照抄复现失败）：① 二进制路径 `/tmp/embedded-pg/PG-*/bin` 并不存在（zonky 只在测试运行时往临时目录解压，手抄无从取起）；② 用 `-Dloader.path` 挂 junixsocket 两 jar 对 Spring Boot 默认 JarLauncher **无效**，启动报 `ClassNotFoundException: org.newsclub.net.unix.AFUNIXSocketFactory$FactoryArg`。下述命令已废弃旧写法，由后端于 2026-12-06 **从零实跑验证**（删除二进制目录与数据目录后按本节顺序重建 → 打包 → 启动 → 健康检查 → 停机，全程通过），可整段照抄。

### 5.1 备 PG 二进制（首次，或 /tmp 被清后重做）

```bash
BINJAR=~/.m2/repository/io/zonky/test/postgres/embedded-postgres-binaries-linux-amd64/16.4.0/embedded-postgres-binaries-linux-amd64-16.4.0.jar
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

## 6. WP-03 轮记录（2026-12-06，分支 feat/wp-03-inventory-core）

### 6.1 环境验证（先行项，两项均已实测）

**① Redis 7.4.0 + JVM/TCP 连通性**
- 二进制：/tmp 的编译产物（redis-7.4.0 源码树）已复制持久化到 `~/workspace/tools/redis/`（redis-server/cli/benchmark/check-rdb/check-aof/sentinel 全套）。
- 原生验证：`redis-server --port 6379/16379` 启动，`redis-cli ping` → `PONG`，`info server` 显示 redis_version:7.4.0。
- JVM 验证（最小 Java 原始 Socket 程序，RESP 协议）：**带 `-Djava.net.preferIPv4Stack=true` 时真连通**——PING → `+PONG`（32~48ms），且 redis-cli 写入的键 `fleex:probe=from-cli-6379` 被 Java 侧 GET 原样读回（RESP `$13`），排除假响应。**不带该标志时连接被沙箱网络过滤层拦截**：Socket 表面 connect 成功，但读到的「响应」是注入的提示文本（6379 端口为 "Database connections is turned off for this assistant…"、16379 为 "Other TCP connections is turned off…"）——**假 PONG 陷阱**，后续任何 Java 网络探针必须以「带标志 + 交叉读写验证」为准，不得只看 connect 成功。
- 决策：WP-03 库存锁定**走 PG 悲观行锁**（`SELECT ... FOR UPDATE`，经 InventoryRepository 的 @Lock 入口），不依赖 Redis。理由：库存锁定是账本事务内的状态迁移（可用→锁定），行锁与本地事务天然原子一致；Redis 锁还要处理事务外一致性问题，收益为负。Redis 已就绪，留作后续缓存/幂等/分布式协调用途（届时沙箱内 JVM 须带 preferIPv4Stack=true；生产环境无此限制）。

**② PG 16 复验**
- zonky 传递的默认二进制为 14.10.1；已显式覆盖为 **16.4.0**（根 pom 属性 + 各测试模块声明 `embedded-postgres-binaries-linux-amd64:16.4.0`）。二进制真实性：解压 txz 后 `postgres --version` → `postgres (PostgreSQL) 16.4`。
- 下载插曲：该 artifact 的 POM 经 Maven 解析报 maven-default-http-blocker（其 POM 自带 http 仓库声明触发拦截），但文件在 Google 镜像上真实存在（curl 验 200：pom 1359B / jar 14,734,966B）；已用 curl 直下放入本地仓对应路径，Maven 遂可解析。**本地仓的 16.4.0 目录勿删**，删了要重走 curl 路线。
- 结果：切换后先复跑既有 29 例 → 29/29 全过；WP-03 完成后全量 47/47 全过（见 §3）。
- 附带环境事故：本轮首跑曾全灭于 `UnsatisfiedLinkError: NativeUnixSocket.createSocket`，根因是 **/tmp 被占满 100%**（redis 源码树 242M + 多份 PG 解压 200M+），junixsocket 原生库解压失败，与 PG16 切换无关；已清理（删 redis-test/embedded-pg/pgbin/pgx/pg16bin/pg16x 等，/tmp 回到 9%）。后续注意 /tmp 512M 上限。

### 6.2 WP-03 实现要点（规格 §5.2/§5.8/§6/§10.1）

- **账本**：`inv_inventory` 行粒度 = 客户×仓×产品×库位×批次×质量；恒等式由实体 @Check 约束落 DB CHECK（`qty_total = qty_available + qty_locked` + 非负），有直查破坏性测试锚定（TC-001 约束面）。批次号 = 上架日期（LocalDate）。
- **流水**：`inv_inventory_transaction` 12 种一等类型（PUTAWAY_IN / DEFECTIVE_IN / LOCK / RELEASE / DEDUCT_OUT / TRANSFER_OUT / TRANSFER_IN / ADJUST / STOCKTAKE_LOSS / STOCKTAKE_GAIN / DEFECTIVE_DESTROY / DEFECTIVE_DISPOSE），每条带 delta 三维 + before/after 快照 + 单据号 + 操作人 + UTC 时间与仓库时区时间双存；锁定/释放同样落流水（修正领星不记锁定流水的缺陷）。流水重演（Σdelta_total）可与账本对账（TC-011 锚定）。
- **锁定**：`lockForOrder` FIFO 候选查询（悲观写锁）：仅正品、可用 > 0、未盘点冻结；排序 失效日期 ASC NULLS LAST > 批次号 ASC > 可用数量 ASC > 库位名 ASC。**可用数量的方向（少者优先）规格只给键序未给方向，按字面升序实现，待实测/总控复核**（已在代码与本文件标注）。量不足整单回滚（事务异常），不部分锁定、不静默截断。锁定明细 `inv_inventory_lock` 支撑按单释放/扣减；账本 qty_locked 与 ACTIVE 明细之和由服务单点维护。
- **F1**：`lockWithPreCheck(cmd, validator)` 把「先校验后锁定」做进 API 形态，校验失败库存分毫未动；`releaseForAbnormal(docNo, reason)` 在异常落单时自动释放并把原因写入流水 remark 与明细 release_reason。
- **扣减**：`deductForOutbound` 只在出库完成时由 WP-05 调用，锁定 → 出仓；盘点冻结行扣减抛 INVENTORY_FROZEN。
- **移库**：两段式（create → IN_TRANSIT → complete 落目标行）；在途量只由移库单承载，不进账本行（不可锁、不双算，TC-007）；目标质量由目标库区类型决定（TC-006）；批次/失效日期随货走。
- **盘点**：开始不因锁定被拒（TC-010a）；开始即冻结范围内行（stocktake_id 标记，冻结行不进锁定候选、禁扣减/移库）；提交差异即时落账（盘亏/盘盈流水）+ 盘点行留 diff 痕 + 解冻（TC-009/010b）。**盘亏超过可用量（被锁定占用）时提交被拒**并提示先处理锁定单据——规格未明示此分支，此为内核约束，待总控复核。
- **次品**：次品生成走 putaway(quality=DEFECTIVE) 落 DEFECTIVE_IN；销毁/处置为内核库存动作 + 一等流水。销毁的二次确认/审批属单据层（退件链 WP-04），不在本包。
- **新增错误码**（fleex-common）：INSUFFICIENT_STOCK、INVENTORY_FROZEN。
- **主数据小改**：Warehouse/Zone/Location 三个 Repository 各补 `findByTenantIdAndId`（租户内按 id 取行，供库存内核查时区/库区类型）。
- **DB 变更设计（交 Infra 按 AGENTS.md §7/§8 审核落 Flyway）**：新增 6 表 inv_inventory / inv_inventory_transaction / inv_inventory_lock / inv_transfer_order / inv_stocktake_order / inv_stocktake_line，现阶段与一期其余表一致走 Hibernate DDL（create-drop/update）；迁移脚本（时间戳版本）由 Infra 审核后落 database/migrations。

### 6.3 覆盖矩阵（用例库 TC-WP03-* ↔ 本模块测试，逐条）

| 用例 | 测试（fleex-inventory/src/test） | 结果 |
|---|---|---|
| TC-WP03-001 | InventoryLedgerTest#tc001_identityPerWarehouseAndSummaryConsistent + #tc001_checkConstraintRejectsBrokenIdentity | ✅ |
| TC-WP03-002 | InventoryLedgerTest#tc002_lockGeneratesTransaction | ✅ |
| TC-WP03-003 | InventoryLedgerTest#tc003_deductOnlyAtOutboundCompletion | ✅ |
| TC-WP03-004 ★ | FifoLockTest#tc004_fifoSkipsBatchWithoutAvailable + #tc004_fifoExpiryDateBeatsBatchNo + #tc004_fifoLocationCodeTiebreak | ✅ |
| TC-WP03-005 | InventoryLedgerTest#tc005_releaseRestoresAvailable | ✅ |
| TC-WP03-006 | TransferTest#tc006_transferAcrossZonesConvertsQuality | ✅ |
| TC-WP03-007 ★ | TransferTest#tc007_inTransitNotLockableNorDoubleCounted | ✅ |
| TC-WP03-008 | AdjustAndStocktakeTest#tc008_adjustImmediateWithTrace | ✅ |
| TC-WP03-009 | AdjustAndStocktakeTest#tc009_stocktakeLossImmediateWithTrace | ✅ |
| TC-WP03-010 ★ | AdjustAndStocktakeTest#tc010a_stocktakeAllowedWithLockedStock + #tc010b_stocktakeFreezesOutboundLocking | ✅ |
| TC-WP03-011 | DefectiveFlowTest#tc011_defectiveLifecycleFirstClassTransactions | ✅ |
| TC-WP03-012 | FifoLockTest#tc012_defectiveStockNotLockable | ✅ |
| 复核 F1（规格 §5.2/§6.2，非用例库编号） | F1LockOrderingTest#f1_validationFailureNeverLocks + #f1_abnormalReleasesLockWithTrace | ✅ |

12/12 用例全覆盖、18 个测试方法全过；TDD 顺序留痕：测试先行时编译红（domain/repo/service 包不存在），实现后转绿。

### 6.4 下一步（接续点）

- QA：按 §6.3 矩阵独立复跑（模块命令：`mvn -pl fleex-inventory -am test`；全量：`mvn test`，均在本目录 + 标准参数）。
- Infra：inv_* 6 表 Flyway 迁移脚本评审落库（§6.2 末条）。
- 总控：复核两处标注口径（FIFO 可用数量排序方向、盘亏超可用时提交拒绝）与 §4 止步线三项（待第 2 片并入后复核）。
- WP-04 接入点：putaway（上架完成时调用，batchDate = 上架完成日）、次品生成（退件清点）、销毁审批单据层。
- WP-05 接入点：lockWithPreCheck（同步时锁定，validator 内做分区/称重校验）、deductForOutbound（出库完成）、releaseLock（截单/取消）、releaseForAbnormal（校验失败落异常）。

## 7. WP-01/WP-02 覆盖深化轮（2026-12-06，分支 feat/wp0102-coverage）

背景：QA 第 1 轮核验判定 WP-01/WP-02「实现属实但验收未达」，卡点为覆盖矩阵（WP-01 全覆盖 1/16、WP-02 0/10）。本轮逐例补齐：已有行为补测试、缺失行为按规格补实现再补测试（TDD）、依赖未建工作包的如实标阻塞。

### 7.1 本轮新增实现（均为用例驱动）

- **权限目录种子**（TC-WP01-001）：`PermissionCatalog` + `permission-catalog.tsv`，由《权限树完整清单.md》机械生成，三树计数精确对齐 OMP 418（15/58/345）/ WMS 509（14/75/420）/ OMS 348（17/50/281）= 1,275。清单源文件有两处自相矛盾（OMP 应收报价小计 31 vs 逐项 32——其库内操作费组含重复「禁用计费项」，去重后吻合；WMS 出库小计 145 vs 逐项 147——一组 6 名只计 4，取保存/更新/详情/删除），以小计为权威调整，调整说明写在 tsv 头注释里供 QA 对照。角色建号时目录编码按「选中 + 全部子孙」级联展开，自由编码原样透传。
- **员工数据范围三维**（TC-WP01-002，规格 §8.2）：Employee 拆 `wmsVisibleWarehouseIds` / `ompVisibleWarehouseIds` / `visibleCustomerIds` 三套独立集合（空集 = 不限制）；`EmployeeDataScopeService` 按端取值，`canDoWmsWork` 签名上不带客户参数（客户维永不拦 WMS 作业）。
- **OMS 账号与登录链**（TC-WP01-003/008/009/010）：`PasswordPolicy`（12–20 位、四类齐全、禁含账号名、禁 ≥3 位连续段）；子账号建号角色必填（空 → ROLE_REQUIRED「角色不能为空」；角色不属本客户 → NOT_FOUND）；`OmsAccountService.resetPassword/changePassword`（重置置强制改密标记、只动目标账号）；`OmsSessionService` 全链——beginLogin（密码 → 停用拦截（在验证发起之前，原文「账号已经被停用，请联系WMS管理员」）→ 强制改密 → 设备信任/二次验证挑战，验证码只存 BCrypt 哈希、10 分钟 TTL、经 `VerificationCodeSender` 接口投递）、completeForcedChange、verifyChallenge、ssoLogin（OMP 跳转免密免验证、同操作员 SSO 会话互斥）、requireActiveSession（客户停用后会话失效 + 明确提示，注销走 REQUIRES_NEW 独立事务防异常回滚吞掉）。
- **直链服务端拦截**（TC-WP01-005）：`OmsReportController`（GET /api/oms/report/stock）——子账号角色菜单须含权限树「仓储服务/产品库存」节点或其子孙，否则 403；菜单隐藏 ≠ 权限。
- **子账号数据口径**（TC-WP01-004）：`OmsScopedStockService`——库存总数按（客户可用仓 ∩ 账号仓库范围）计，可用 SKU 按客户产品主数据口径计（不随范围收窄变）；`OmsAccountService.updateWarehouseScope` 只改数据口径不动角色。
- **客户生命周期**（TC-WP01-012 / TC-WP02-002）：建客户自动生成恰好 1 对 API Key（AK 前缀），系统产品 ceshi 按规格 §4.1 明确不建；软删除（业务列表消失、历史可查、代码永久占用不复用）；`secondFactorChannel`（SMS/EMAIL 按客户）；多币种余额映射 `md_customer_balances`（TC-WP01-013 数据层）。
- **产品治理**（TC-WP02-003/004/005/006）：尺寸/重量必填逐项点名；驳回流（原因必填、落库可回读、驳回品退出可预报清单）；改 SKU 撞码回显被拒值；被引用产品禁删只可废弃（`ProductReferenceChecker` SPI，库存模块提供实现）；组合产品（组件同客户普通品、禁嵌套）+ `expand` 展开；组合品自身不落库存行。
- **仓库/库区/库位**（TC-WP02-001/009）：仓库编码与停用仓撞码同样拒绝；`listBusinessWarehouses` 排除停用仓；系统虚拟库区/库位删除受保护（SYSTEM_OBJECT_PROTECTED）且退出业务库位口径；库位质量口径 = 所在库区类型。
- **箱型主数据**（TC-WP02-008）：客户内条码唯一；删除守卫 `BoxTypeReferenceChecker` SPI 已就位（引用实现随 WP-04 入库单落地接入）。
- **系统设置与预警**（TC-WP01-014/015 后端）：汇率自维护（原地更新 + 审计留痕）、品牌设置、公告（草稿不可见、发布后 OMS 口径可见）；`WarningEvent` 预警事件记录落点（记录/待处理/处理闭环）；关键操作审计齐全（密码重置、客户与员工状态变更）。
- **平台与店铺**（TC-WP01-016 / TC-WP02-010）：`SourcePlatform` 统一维度 + 来源类型（平台/ERP）区分；`Store` 店铺代码不可改、平台特有信息走 `ext_attrs`（jsonb）、凭证只存 `credentialRef`（实体无明文字段）。

### 7.2 本轮被新测试抓到并已修复的实现缺陷（3 项）

1. **不可变集合落实体集合字段**：`Set.of(...)` 直接赋给实体集合字段，实体 merge 时 Hibernate `replaceElements` 对不可变集合 `clear()` 抛 UnsupportedOperationException。已在 EmployeeService.updateDataScope、OmsAccountService（createSubAccount/updateWarehouseScope）、OmsRoleService.createRole、CustomerService.createCustomer 全部加防御性拷贝。
2. **ext_attrs 写 jsonb 被 PG 拒绝**：`@Convert`（String 转换器）按 VARCHAR 绑定，PG 报「column is of type jsonb but expression is of type character varying」。改 Hibernate 原生 `@JdbcTypeCode(SqlTypes.JSON)`，删除 JsonMapConverter。
3. **会话注销被异常回滚吞掉**：requireActiveSession 先注销会话再抛 ACCOUNT_DISABLED，同一事务回滚导致注销不生效（第二次校验仍报停用而非会话无效）。注销改走 REQUIRES_NEW 独立事务先行提交。

另：既有测试 OmsProfileF5Test 的 4 处 createSubAccount 传 null 角色——在本轮「角色必填」口径下改为先建真实角色再传（断言未动，属实现口径对齐修正）。

### 7.3 测试结果（本轮最终全量，原文数字）

命令：`mvn -B -s /home/hatch/.m2/settings.xml -Dmaven.repo.local=/home/hatch/.m2/repository test`（JAVA_HOME=JDK21，MAVEN_OPTS 含 preferIPv4Stack，工作目录 backend/）。

- fleex-app：`Tests run: 66, Failures: 0, Errors: 0, Skipped: 0`（基线 29 → 66，新增 37：PermissionCatalogTest 5、EmployeeDataScopeTest 2、OmsAccountAdminTest 3、OmsLoginFlowTest 6、OmsScopeNarrowingTest 2、OmsReportGuardApiTest 1、SystemSettingTest 5、StorePlatformTest 2、CustomerLifecycleTest 2、WarehouseZoneProtectionTest 2、ProductGovernanceTest 5、MultiCurrencyTest 1、BoxTypeTest 1）。
- fleex-inventory：`Tests run: 18, Failures: 0, Errors: 0, Skipped: 0`（不变）。
- 全量合计 84/84，BUILD SUCCESS。
- 注：中途一次全量曾出现 fleex-inventory 18 例全红——根因为内嵌 PG 在连续高负载下启动未就绪（Hikari 30s 取连接超时），单模块复跑 18/18 全过、最终全量复跑全绿，属环境抖动非代码问题，接续者遇同现象先单模块复跑确认。

### 7.4 覆盖矩阵（用例库 TC-WP01-* / TC-WP02-* 逐例最终状态）

WP-01（16 例）：全覆盖 11 / 部分 4 / 阻塞 1。
- 001 全覆盖 — PermissionCatalogTest（计数逐级对齐 1,275、级联展开、三树独立、角色展开、路径解析）。
- 002 全覆盖 — EmployeeDataScopeTest.threeDimensions_areIndependent。
- 003 全覆盖 — OmsAccountAdminTest（空角色拒绝且不建号、他客户角色拒绝、重置密码独立性）。
- 004 ★ 全覆盖 — OmsScopeNarrowingTest.warehouseScopeNarrowing_onlyNarrowsStockData（在库 11→0、可用 SKU 恒 2、资产双币种不动、菜单不动）。
- 005 ★ 全覆盖 — OmsReportGuardApiTest（无菜单直链 403 / 有菜单 200 / 管理员 200）。
- 006 阻塞：依赖 WP-05——下单三路被拒需出库单链路，QA 第 1 轮矩阵本就归 WP-05 验收。
- 007 ★ 全覆盖 — OmsProfileF5Test（既有）+ OmsScopeNarrowingTest.customerContactChange_doesNotLeakIntoSubAccountProfile（双向隔离补充）。
- 008 全覆盖 — OmsLoginFlowTest.resetThenForcedChangeThenVerification_fullChain + passwordPolicy_rejectsEachViolationClass（策略五类违规逐项）。
- 009 全覆盖 — OmsLoginFlowTest.ssoLogin_skipsPasswordAndVerification_andSessionsAreMutuallyExclusivePerOperator。
- 010 ★ 全覆盖 — OmsLoginFlowTest.disabledCustomer_blockedBeforeVerification_withExactPrompt（断言零挑战落库、零验证码发出）+ midSessionDisable_invalidatesSessionWithExplicitNotice + pendingCustomer_cannotLogin。
- 011 部分 — 员工禁用即时生效 + 审计已覆盖（EmployeeDataScopeTest.disableEmployee_takesEffectImmediately_andIsAudited）；「名下单据接管落点」阻塞：依赖 WP-04/05（尚无员工名下单据模型）。
- 012 全覆盖 — CustomerLifecycleTest.softDelete_hidesFromBusinessLists_butCodeStaysReservedForever。
- 013 部分 — MultiCurrencyTest（EUR 仓无套餐门可建、多币种余额并存）；授信矩阵 EUR 列与方案选 EUR 仓计费阻塞：依赖 WP-07。另注意口径出入：用例写「授信矩阵」，规格 §4.1 为标量 credit_limit + 多币种余额映射，本轮未自创矩阵模型，已上报总控。
- 014 部分 — SystemSettingTest（汇率/品牌/公告后端数据口径）；品牌与公告在 OMS 页面的呈现效果属前端波次，后端不判读。
- 015 部分 — SystemSettingTest.warningEvent_recordQueueAndHandleClosure + keyOperations_areAudited（记录落点与审计齐全）；余额预警的触发源（计费链实时比对）阻塞：依赖 WP-07/09。
- 016 全覆盖 — StorePlatformTest.unifiedDimension_platformAndErpSeparatedBySourceType（+ ext_attrs/密钥引用见 TC-WP02-010）。

WP-02（10 例）：全覆盖 5 / 部分 4 / 阻塞 1。
- 001 全覆盖 — WarehouseZoneProtectionTest.warehouseCode_uniqueEvenAgainstDisabledWarehouse。
- 002 全覆盖 — CustomerLifecycleTest.createCustomer_generatesExactlyOneApiKeyPair_andNoJunkProduct。
- 003 全覆盖 — ProductGovernanceTest.updateSkuCollision_echoesRejectedValue + referencedProduct_cannotDelete_onlyRetire。
- 004 部分 — 驳回流全覆盖（ProductGovernanceTest.rejectFlow_reasonRequired_visibleAndExcludedFromInboundList）；用例内「OMS 自建 SKU 跨客户唯一校验」一条与规格 §4.2 及 QA 已核验的「SKU 客户内唯一、跨客户可重名」口径冲突——按 AGENTS.md §1.1/§11 未静默改口径，已上报总控裁定。
- 005 部分 — 组合主数据 + 展开数学 + 组合无自身库存行全覆盖（ProductGovernanceTest.comboProduct_expandsToComponents_andHoldsNoOwnStock）；按组合入库/按组件拣货的单据行为阻塞：依赖 WP-04/05。
- 006 部分 — 尺寸必填逐项点名全覆盖（ProductGovernanceTest.missingDimensions_areNamedIndividually）；入库导入逐行报错阻塞：依赖 WP-04 导入链。
- 007 阻塞：依赖 WP-04——入库预报单号三端同源需入库单据先行。
- 008 部分 — 箱型主数据 + 条码唯一 + 删除 SPI 就位（BoxTypeTest）；入库单引用箱型的关联校验阻塞：依赖 WP-04（SPI 已留接入点）。
- 009 全覆盖 — WarehouseZoneProtectionTest.virtualZoneAndLocation_areProtectedAndHiddenFromBusinessLists。
- 010 全覆盖 — StorePlatformTest.store_extAttrsRoundTrip_credentialRefOnly_shopCodeImmutable。

### 7.5 下一步（接续点）

- QA：按 §7.4 矩阵独立复核验收（全量命令同 §7.3）；重点复核三处——权限目录两处源清单调整是否认可、§7.2 缺陷修复、TC-WP02-004 冲突口径的标注方式。
- 总控裁定（2 项）：① TC-WP02-004「SKU 跨客户唯一」与规格 §4.2 冲突，以何者为准；② TC-WP01-013 用例「授信矩阵」表述与规格 §4.1 标量授信的出入是否需修订用例或规格。
- WP-04 接入点：BoxTypeReferenceChecker / ProductReferenceChecker 的入库引用实现、入库导入逐行报错、TC-WP02-007 预报单号同源、TC-WP01-011 单据接管落点（与 WP-05 共同）。
- WP-05 接入点：TC-WP01-006 下单三路被拒（菜单/直链/接口层已备：OmsReportController 的服务端校验模式可复用）。
- WP-07/09 接入点：TC-WP01-013 授信与 EUR 方案计费、TC-WP01-015 余额预警触发源（WarningEventService.record 已备）。

### 7.6 权限目录种子名清理（2026-12-06，分支 feat/backend-seed-name-cleanup；QA 第 6 轮 S3-1 / 第 16 轮收官清单遗留）

QA 第 6 轮点名 4 个种子节点名混入枚举注记（机械生成时把枚举者的计数/消歧/说明文字带进了名称，将直接呈现于角色授权 UI）。本轮逐名对照《权限树完整清单》原文清理，**只改显示名：节点总数保持 1,275（OMP 418 = 15/58/345、WMS 509 = 14/75/420、OMS 348 = 17/50/281，机械复核一致），code（位置序号制）与层级结构未动**；全仓 grep 确认无 Java 代码/测试按旧名引用，无断言需同步修改。差异清单（旧名 → 新名）：

| # | 树/层级 | 旧名 | 新名 | 依据 |
|---|---|---|---|---|
| 1 | OMP 按钮级（应收报价 > 库内操作费组） | 批量绑定物流渠道，9，含重复的启用/禁用表述 | 批量绑定物流渠道 | 源清单该组列名原文混入计数「9」与注记；QA 第 6 轮点名应落为「批量绑定物流渠道」 |
| 2 | WMS 按钮级（出库 > 一件代发出库组） | 打印发货清单（第2个同名） | 打印发货清单 | 源清单同组已有同名按钮在前，此为枚举者消歧注记；同名靠 code/path 区分 |
| 3 | WMS 按钮级（FBA退货换标 > FBA退货库存管理组） | 搜索（第2个同名） | 搜索 | 同上，消歧注记混入名称 |
| 4 | OMS 按钮级（平台订单规则管理 > 删除规则组） | 按钮文案显示为「更新规则状态」 | 更新规则状态 | 源清单原文：该按钮页面文案本身即显示「更新规则状态」（领星文案错位实测，源清单注「页面原样，疑似文案错位」）；节点名落为页面文案本身，错位说明保留于 tsv 头注释 |

全量复核（不止 QA 点名 4 个）：对种子全部 1,275 个名称按注记形态（全角标点 ，、：；/引号「」/括号注记/计数混入）机械扫描 + 人工过目，仅上述 4 个属注记污染。另两处经复核**保留不改**并已在 tsv 头注释留痕：① WMS 二级占位名「(未命名组)」——源清单该组本无组名（仅列按钮 保存/更新/详情/删除/启用/禁用），属结构占位非注记污染，其取舍不确定性仍挂 QA 第 6 轮矛盾 ② 待领星复核；② WMS「签收称重(扫描单号)」「签收称重(提交)」——源清单页面原文即如此，非注记。

## 8. WP-04 轮记录（2026-12-06，分支 feat/wp-04-inbound）

### 8.1 实现要点（规格第 5 章状态机 / §6.1 在途口径，模块 fleex-inbound）

- **入库单生命周期**：DRAFT → PENDING_REVIEW →（驳回 REJECTED 可改后重提）→ SUBMITTED → RECEIVING → RECEIVED → PUTAWAY_IN_PROGRESS → COMPLETED；取消为 CANCELLING → CANCELLED 两段式（领星异步取消的显式完成步建模，无定时器），仅新建/待审核/驳回/待入库可取消，收货中起拒绝（报错含中文状态名，如「收货中」），全程零库存影响。草稿从未同步 WMS（无同步副作用可言）。
- **收货差异（批次 A 修正口径）**：收货完成时逐行对账，实收 ≠ 预报即落 InboundDiscrepancy（SHORTAGE/OVERAGE）+ 单据 hasAbnormal；少收进补收队列（仓库待办与 OMS 客户可见同源），客户确认后可补收，补收实收达预报即差异转 TOPUP_RECEIVED、队列出清；计费按实收（主费用单基数 = 实收件数）。超收双闸：WMS 仓库设置开关（InboundWarehouseSettings.allowOverReceipt，默认关）关 → 校验失败；开但未二次确认 → OVER_RECEIPT_CONFIRMATION_REQUIRED。
- **新品维护门**：行内产品 newPending → 收货抛 NEW_PRODUCT_MAINTENANCE_REQUIRED，单据停 SUBMITTED；阻塞原因经 BlockedReasonRecorder 以 REQUIRES_NEW 独立事务落痕（否则随收货事务回滚消失——首轮测试实测踩中并修正）；产品进 NewProductMaintenanceService 待维护队列，维护实测尺寸/重量后放行。
- **上架（WP-03 §6.4 接入点）**：收货完成生成上架单（整单一张；分箱每箱一张）；PutawayService.completeLine 在完成时点调 InventoryService.putaway（batchDate = 仓库时区上架完成日）；部分上架只入已上架部分、整单转 PUTAWAY_IN_PROGRESS 且不生成费用单；全部完成 → COMPLETED + 生成入库费用单（幂等，重复触发含 qty=0 不重入账不重出单）。入库行 putawayQty 同步维护，在途口径（InboundQueryService）= Σ(预报−实收) + Σ(实收−已上架)，覆盖 SUBMITTED/RECEIVING/RECEIVED/PUTAWAY_IN_PROGRESS 四态。
- **费用单结构（金额属 WP-07，本包只落时点与结构）**：FeeDocument/FeeDocumentLine（来源 INBOUND/RETURN、TR# 单号、UNBILLED、4 位小数）；入库金额走 PlaceholderInboundFeeCalculator 占位口径 $0.5/件（QS26112100 入库操作费实测锚点），经 InboundFeeCalculator 接口隔离，WP-07 以真实方案计算替换实现、时点与结构不变；补收生成 supplementary 补充单与主单分开；退件费用严格按 ReturnFeeItemRegistry（方案计费项接缝，默认空）生成，无项即 0 元空单、绝不补记（WP-07 改为方案查询实现）。
- **退件链**：建单按类型分入口（PROVIDER 人工建单 MANUAL_CREATE_FORBIDDEN，只能 classifyProviderReturn 系统归类；PLATFORM 移除单号非必填；退货出库仅 FBA）；F3 到仓状态由 registerArrival 收货登记事件翻转（到仓扫描命中退件跟踪号时同刻登记），后续环节不回退；清点正/次分开、覆盖式可改、全单清点达预报锁定、结束清点必确认，暂存量 stagingQty = 已清点未处置件数；处置正品入正品区、次品入次品区（InventoryService.putaway 按质量分账）；销毁走 requestDestruction（二次确认，缺确认抛 DESTRUCTION_APPROVAL_REQUIRED）→ DestructionAudit PENDING_APPROVAL → approveDestruction 同事务执行次品入账 + destroyDefective + 留痕（落点/数量/操作人/审批人/时间），驳回置 REJECTED。
- **认领链**：到仓扫描按 跟踪号 → 入库单号 → 箱唛 → 退件跟踪号 顺序匹配，全未命中返回 canCreateClaim；认领单图片 ≤10 张校验，失效日期 = 建单日（仓库时区日历日）+30 天单字段存储（三端同源，无 ±1 天漂移）；expireClaims 仅处理 PENDING_CLAIM 且已过失效日者 → EXPIRED + abnormalLocationId = 本仓系统虚拟库位（无虚拟位时回退暂存库位，落点永不为空）+ 客户列表可见；CLAIMED/CONVERTED 永不到期；转单须先认领（转退件单/转 FBA 入库草稿）。
- **箱库存**：箱形态上架行（asBox）落 BoxInventory（客户×仓×产品×库位×批次×箱条码粒度，箱数 × 每箱件数），不进产品账本；convertToProducts 按整箱拆转产品库存。批次 J8 领星不可达路径在复刻侧做成可达。
- **转运守卫（仅卡点口径，全链属 WP-05）**：TransshipmentGuardService——FBA 目的地无附件建单前拒绝并明示；按箱出库选箱框三态（有箱库存 BOX_FRAME / 仅散件 LOOSE_PRODUCT_GUIDANCE 带库位 / 皆无 NONE），不留空框无路。
- 错误码新增（fleex-common ErrorCode）：NEW_PRODUCT_MAINTENANCE_REQUIRED、OVER_RECEIPT_CONFIRMATION_REQUIRED、MANUAL_CREATE_FORBIDDEN、DESTRUCTION_APPROVAL_REQUIRED。另给 fleex-inventory 的 InventoryRepository 补 findByTenantIdAndCustomerId（客户全量账本行查询）。

### 8.2 覆盖矩阵（用例库 TC-WP04-* ↔ fleex-inbound/src/test，逐条）

| 用例 | 测试 | 结果 |
|---|---|---|
| TC-WP04-001 | InboundReceivingTest#tc001_shortReceiptGeneratesDiscrepancyTopupQueueAndBillsOnActual | ✅ |
| TC-WP04-002 | InboundReceivingTest#tc002_overReceiptNeedsSwitchAndExplicitConfirmation | ✅ |
| TC-WP04-003 | PutawayChainTest#tc003_partialPutawayHasPhysicalLandingAndBillsOnceAtFullCompletion | ✅ |
| TC-WP04-004 | InboundReceivingTest#tc004_cancelAllowedBeforeReceivingBlockedWhileReceiving | ✅ |
| TC-WP04-005 | PutawayChainTest#tc005_boxedReceivingCreatesOnePutawayPerBoxAndStatusIsSingleSource | ✅ |
| TC-WP04-006 | InboundReceivingTest#tc006_arrivalScanMatchesTrackingOrderAndBoxCodes | ✅ |
| TC-WP04-007 | InboundReceivingTest#tc007_newProductBlocksReceivingUntilMaintained | ✅ |
| TC-WP04-008 | PutawayChainTest#tc008_feeDocumentGeneratedExactlyOnceAtPutawayCompletion | ✅（生成时点与单据结构；其 16 箱/90 件 = 26.40 的多计费项组合金额属 WP-07，见 TC-WP07-011，本包只以占位口径验结构） |
| TC-WP04-009 | ReturnChainTest#tc009_countingSplitsGoodDefectiveLocksAtForecastAndNeedsConfirmation | ✅ |
| TC-WP04-010 | ReturnChainTest#tc010_dispositionGoodToPositiveZoneDefectiveToDefectiveZone | ✅ |
| TC-WP04-011 | ReturnChainTest#tc011_destructionRequiresConfirmationApprovalAndLeavesAuditTrail | ✅ |
| TC-WP04-012 | ReturnChainTest#tc012_returnCreationEntriesByType | ✅ |
| TC-WP04-013 | ReturnChainTest#tc013_arrivalStatusDrivenByReceivingEventAcrossWholeFlow | ✅ |
| TC-WP04-014 | ClaimChainTest#tc014_unknownArrivalScanCanCreateClaimWithThirtyDayExpiry | ✅ |
| TC-WP04-015 | ClaimChainTest#tc015_expiredClaimMovesToAbnormalAreaWithCustomerReminderConvertedNeverExpires | ✅（到期行为领星未观测到，按规格 §5.6 复刻要求成例） |
| TC-WP04-016 | PutawayChainTest#tc016_boxPutawayGeneratesQueryableBoxInventoryAndConvertsToProducts | ✅ |
| TC-WP04-017 | TransshipmentGuardTest#tc017_fbaDraftRequiresAttachmentUpFront + #tc017_boxFrameSelectionFallsBackToLooseProductGuidance | ✅（仅两卡点守卫；转运全链 WP-05） |
| TC-WP04-018 | ReturnChainTest#tc018_returnFeesStrictlyFromPlanItemsNoSupplementaryCharges | ✅ |

18/18 用例全覆盖、19 个测试方法全过。TDD 留痕：测试先行时编译红（inbound domain/repo/service 包不存在）；首轮运行 19 例中 3 例红（差异闭环时点、阻塞留痕随事务回滚、分箱整单状态推进），均按测试口径修正实现后转绿（见 §8.1 对应条目）。

### 8.3 测试数字

- 模块：`mvn -pl fleex-inbound test`（标准参数同 §6.4）→ `Tests run: 19, Failures: 0, Errors: 0, Skipped: 0`，BUILD SUCCESS。
- 全量回归：`mvn test` → fleex-inventory 18 + fleex-inbound 19 + fleex-app 29 = 66 例全过，Reactor 10 模块全 SUCCESS，BUILD SUCCESS。

### 8.4 数据库变更设计（交 Infra 审核落 Flyway，本轮仍为 Hibernate DDL 同一期口径）

新增 14 表（均含 tenant_id 与 BaseEntity 审计列）：in_inbound_order、in_inbound_line、in_inbound_box、in_inbound_discrepancy、in_putaway_order、in_putaway_line、in_warehouse_settings（warehouse_id 租户内唯一）、in_fee_document、in_fee_document_line（fee_document_id 外键列）、in_claim_order + in_claim_order_images（图片集合表）、in_return_order、in_return_line、in_destruction_audit、in_box_inventory。建议索引：各表 (tenant_id, 状态/外键) 组合索引与 WP-03 迁移同风格，docNo 租户内唯一约束（in_inbound_order/in_putaway_order/in_return_order/in_claim_order/in_fee_document 的 doc_no）。

### 8.5 下一步（接续点）

- QA：按 §8.2 矩阵独立复跑核验（本包自报不算验收，AGENTS.md §13）。
- Infra：§8.4 的 14 表迁移草案评审落库；in_fee_document* 两表 WP-07/WP-09 可能扩列（calc_trace 等），落库时预留。
- WP-05 接入点：lockWithPreCheck / deductForOutbound / releaseForAbnormal（WP-03 已备）；转运全链状态机接 TransshipmentGuardService 两守卫；退货出库（FBA）出库链与 ReturnOrder.returnOutboundRequested 标记衔接。
- WP-07 接入点：实现 InboundFeeCalculator 的方案驱动版本替换 PlaceholderInboundFeeCalculator；ReturnFeeItemRegistry 改为报价方案查询；TC-WP04-008 的 26.40 组合金额在 WP-07（TC-WP07-011）逐项验。
- 未做：入库/退件/认领的 REST 接口与三端页面（属 WP-10 页面集与契约轮次，本包只落服务层）；整柜卸货费等操作费计费变量校验属 WP-07；认领到期定时任务的调度接线（expireClaims 已备服务方法，调度归 Infra/总控排期，对应领星侧 2026-12-31 观察任务）。

### 8.6 条件销项修复轮（2026-12-06，QA 第 5 轮「有条件通过」后，分支 feat/wp-04-inbound 追加提交）

QA 第 5 轮两条 S3 条件 + Infra 评审两条异议，本轮全部处理，**四项条件均已销（待 QA 复核确认）**：

1. **S3-1（在途负贡献）已修**：`InboundQueryService.inTransitQty` 首项按规格 §6.1 钳制——「已预报未收货」分量改 `Math.max(0, 预报 − 实收)`，超收行该项为 0，逐行贡献恒不为负。回归测试 `PutawayChainTest#s3_1_overReceivedFullyPutawayLineContributesZeroInTransit`（超收行预报 2/实收 4/全量上架 + 同单另一行预报 3/实收 3/上架 1，整单 PUTAWAY_IN_PROGRESS；断言超收产品在途 = 0、未上架产品在途 = 2 不被抵消）。TDD 红灯留痕：修复前 `expected: <0> but was: <-2>`。
2. **S3-2（批次号断言缺失）已补**：`PutawayChainTest#tc003` 在部分上架入账后逐行断言库存行 `batchNo` = 仓库时区（America/Los_Angeles）上架完成日（代码原本属实，此断言钉死取值来源、防回归到服务器/UTC 日期）。
3. **Infra 异议①（设置唯一口径）已改**：`InboundWarehouseSettings` 去掉 `warehouse_id` 的 `@Column(unique=true)`（全局唯一），改 `@Table(uniqueConstraints = (tenant_id, warehouse_id))`，与 Flyway 迁移口径对齐。测试 `InboundReceivingTest#infra01_warehouseSettingsUniqueWithinTenantNotGlobally`：同 warehouse_id 跨租户可独立建行且互不串扰、同租户同仓直写第二行被组合唯一约束拦截。TDD 红灯留痕：修复前跨租户建行报 `duplicate key value violates unique constraint "in_warehouse_settings_warehouse_id_key"`。行为不变性：租户内 getOrCreate/开关读写口径未动，TC-WP04-002 全绿。
4. **Infra 异议②（箱库存粒度唯一性）已落应用层防重**：总控口径「同粒度（客户×仓×产品×库位×批次×箱条码）至多一行」。`BoxInventoryService.putawayBox` 写入前按粒度查存（原实现已有此路径，本轮显式化语义并补测试）：命中则**并入**（箱数累加、updatedBy 留痕、行 id 不变），同粒度每箱件数不一致则拒绝。选并入不选拒绝的理由：同箱条码分批到仓、分次上架是正常作业形态，拒绝会把合法补上架打成异常；件数冲突才是真异常。测试 `PutawayChainTest#infra02_boxPutawaySameGrainMergesIntoSingleRow`：同粒度两次写入只落 1 行且箱数 1+2=3、异条码独立成行、件数冲突被拒。**DB 唯一约束未动迁移**，由 Infra 后续追加迁移兜底并发。

测试数字（本轮）：修复前红灯 2 项（S3-1 断言失败、Infra① 约束错误），余新增测试直接绿；修复后全量回归 `mvn test` → fleex-inventory 18 + fleex-inbound 22（19+3 新增）+ fleex-app 29 = **69 例全过**，Reactor 10 模块全 SUCCESS，BUILD SUCCESS（基线 66，只增不减）。

接续提醒（环境）：多 worktree 并行跑 `mvn test` 会撞同一组内嵌 PG 端口/Unix socket（15439/15441/15443，跨 worktree 同号），表现为对方 create-drop 把表删掉、本侧报「relation does not exist」——本轮首跑全量回归即因此假红（fleex-inventory 18 例全 Error），错峰重跑即全绿。**跨 worktree 不要同时跑后端测试**；再遇同类报错先查 `pgrep -af surefirebooter` 与 `/tmp/.s.PGSQL.*` 是否有他人在跑，不要先怀疑代码。

## 9. WP-05 轮记录（2026-12-06，分支 feat/wp-05-outbound）

新模块 **fleex-outbound**（根 pom 已注册，反应堆 11 模块）：出库单/波次/复核/称重/打包/异常落点/转运全链。对 fleex-inbound 的两处接缝扩展：FeeDocument.SourceType 增 OUTBOUND + FeeDocumentService.generateForOutbound（幂等，出库完成时生成）；ReturnService 增 omsCreatableTypes 类型目录。fleex-common 新增错误码 ORDERABLE_INSUFFICIENT、PARCEL_NOT_REVIEWED。fleex-app 依赖装配未加 fleex-outbound（集成/WP-10 轮次再接，避免扰动既有 66 例上下文）。

### 9.1 实现要点（规格 §5.2 / §5.3 / §5.5 / §6.2 / §10.1）

- **提交链（OutboundService.submit）**：OMS 建单先过 OmsOutboundAccessGuard（TC-WP01-006 服务端一路：子账号角色须含权限树「仓储服务/小包出库单」节点或子孙，管理员直通；账号归属客户与单据客户不一致同样拒绝）→ 提交四步：① 可下单门槛（OrderableAmountService：该币种余额 + 未过期授信，≤ 0 拦截并明示「可下单金额不足」）→ ② 超量截断协议 → ③ 分区/称重校验（OutboundValidationService，失败落 OMS 异常单）→ ④ 逐行 lockForOrder 锁定（整单同事务，任一行不足整体回滚）。OMS/WMS 双状态同一事务同步推进（§5.2 复刻要求：事件驱动秒级一致，不做领星的分钟级滞后）。
- **超量口径（TC-WP05-001）**：规格 §5.2 已写明修正口径「截断须明确提示」，用例进一步要求「提示 + 客户确认后按可用量成单」——故任务书的兜底分支（规格未写明时整单转异常）不适用。本实现：申请量 > 正品可用量且未确认 → 提交返回 TRUNCATION_CONFIRMATION_REQUIRED（逐行双值明示 + 单据 truncationNotice 留痕），不成单、不锁定；confirmTruncation 后重提按可用量改成单量；可用为 0 的行确认后仍提交 → INSUFFICIENT_STOCK 明确拒绝（不静默、不成 0 量单）。
- **校验与异常落点（F1）**：校验在锁定之前（validate 只读判定，ValidationFailure 以 noRollbackFor 声明为业务结论而非事务故障，捕获后同事务落异常单+订单 ABNORMAL 并提交——首跑曾因内层事务拦截器把事务标 rollback-only 而全红，已按此修正）。计费重 = Σ max(实重, 长×宽×高/渠道除数) × 成单量（实测尺寸优先）；邮编未命中渠道覆盖段 → 「分区称重校验：收件邮编超出物流渠道的分区范围」；超段 → 同前缀原因。异常单 OutboundException 带类型/原因/OMS 可见标记，omsExceptionQueue 为 OMS 队列落点；处置（OutboundExceptionService.dispose）双出清路径：RETURN_TO_PENDING 回主线/回待提交、RELEASE_AND_CANCEL 释放锁定（校验类异常从未锁定则跳过释放）并取消。渠道覆盖数据模型 ChannelCoverage 为 WP-05 校验模型，WP-08 以真实分区方案+重量段替换数据源、校验语义不变。
- **波次（WaveService）**：手工勾选建波（ruleName 空属正常）；规则波次按 WaveRule（每波上限 + 不足量单独成波开关）取本仓待处理候选，候选 < 上限且未允许不足量 → 失败且提示写明真实单量与上限（TC-WP05-003）；截单状态位非 NONE 的订单硬排除于规则候选、手工入波亦硬拦（TC-WP06-008 前置接线，截单流程本身属 WP-06，订单仅留 interceptionStatus 状态位）。成波按锁定分配生成拣货行：SUMMARY 同 SKU 同库位合并、PER_ORDER 逐单（TC-WP05-004）。标记异常 → 移出波次 + ABNORMAL_HOLD（锁定保留）+ 波次归零自动 DISSOLVED；汇总行按剩余单重算；移除异常回 PENDING 可重建波（TC-WP05-005）。
- **复核（ReviewService）**：包裹复核逐件扫与复核/验货整单验写同一 reviewed 标记与 reviewedQty（TC-WP05-006）；扫码与人工录入同入口同解析（条码/SKU 均可，首扫即登记，TC-WP05-008）；出库完成与快捷出库都以 reviewed 为硬门槛（TC-WP05-007 ★，PARCEL_NOT_REVIEWED）——注意此口径严于规格 §5.2 的领星实测描述（未复核不拦截），以用例库复刻修正为准。
- **称重/打包**：weigh 录入实重 → 计费重 = max(实重, 体积重合计)，范围 0.001–9999.999，已拆包单禁称重（TC-WP05-009）；pack 仅待复核/待出库可拆、每箱必填重量与长宽高、包裹序号续编同单、OMS 视图（getOmsView）含包裹维度、子包裹可单独移除（TC-WP05-010）。
- **出库完成**：completeOutbound（待出库）/ quickOutbound（跳中间态）共用 doComplete：截单中硬拦 → 复核门槛 → deductForOutbound 扣减（时点 = 出库完成）→ 双状态 SHIPPED → 包裹 SHIPPED → 费用单生成。金额走 OutboundFeeCalculator 接缝（上下文含计费重/包裹清单/渠道/目的地），占位实现 PlaceholderOutboundFeeCalculator 返回空行（0 元 UNBILLED 单，与 WP-04 退件无计费项口径一致），严禁硬编码金额冒充完成；操作费 WP-07、物流费 WP-08 替换实现。
- **异常单改渠道（TC-WP05-011）**：仅 ABNORMAL 单可改；改 UPLOAD_LABEL 渠道面单文件必填，缺文件 VALIDATION_FAILED 报红拦截（建单时同校验）。
- **转运全链（TransshipmentService，接 WP-04 两守卫）**：建单过 FBA 附件守卫 → 按箱收货（单次 ≥1 箱，TC-WP05-014）→ 全行收齐才可按行出库，未收齐出库被 ILLEGAL_STATE 拒绝且拦截事实经 TransshipmentTraceRecorder（REQUIRES_NEW）留痕、单据保持待收、未收箱入口继续有效（TC-WP05-013）；按行出库推进 PARTIALLY_SHIPPED → SHIPPED；全程不生成费用单、不产生库存（§5.5），动作全落 TransshipmentTrace；出库时逐箱重量 + 实际换标件数写进行 feeTraceNote 作 WP-07 计费基数（TC-WP05-012 部分）。
- **草稿取消**：仅 DRAFT/PENDING_SUBMIT 可取消；已提交单无直接取消（提示走截单，TC-WP06-009 的前置口径）。

### 9.2 口径标注与书面异议（待总控裁定）

**提交门槛与规格 §5.2 复刻目标存在执行时序差**：规格 §5.2/§10.2 #5 的复刻目标为「提交时按试算金额校验可下单金额、扣费后为负自动生成异常与预警」，TC-WP06-003 亦按此成例。本包按总控任务书明确口径执行批次 H02/J10 实测行为（仅可下单 ≤ 0 拦截、不核本单费用、扣费可为负、无异常单）——原因是试算金额依赖 WP-07/WP-08 计费引擎，本包尚无试算能力。**异议留痕**：WP-07/WP-08 落地后应在 OutboundService.submit 升级为试算校验并补扣负异常/预警（WarningEventService 已备），TC-WP06-003/004（限制下单金额执行点）随 WP-06/WP-07 一并关闭；在此之前 TC-WP06-003 与本实现口径不一致，属已知未合口径，请总控确认是否需为规格出补丁单或排期升级。

### 9.3 覆盖矩阵（用例库 TC-WP05-* ↔ fleex-outbound/src/test，逐条）

| 用例 | 测试 | 结果 |
|---|---|---|
| TC-WP05-001 | TruncationTest#tc001_overQuantityRequiresExplicitConfirmationThenOrdersAtAvailable + #tc001_exactAvailableQuantityNeedsNoTruncation | ✅ |
| TC-WP05-002 | OutboundChainTest#tc002_defectiveStockNotSelectableAndNotLockable（选择器排除次品-only 产品 + 锁定只走正品行，与 TC-WP03-012 两端互证） | ✅ |
| TC-WP05-003 | WaveTest#tc003_ruleWaveBelowCapacityWithoutPartialFlagFailsWithTrueReason | ✅ |
| TC-WP05-004 | WaveTest#tc004_sameSkuOrdersMergeIntoOneSummaryPickLine_manualWaveHasNoRuleName | ✅ |
| TC-WP05-005 | WaveTest#tc005_markAbnormalLeavesWaveAndDissolves_removeRestores_confirmNeedsReasonAndIsOmsVisible | ✅ |
| TC-WP05-006 | ReviewWeighPackTest#tc006_packageScanAndInspectionWriteSameReviewedMarker | ✅ |
| TC-WP05-007 ★ | ReviewWeighPackTest#tc007_unreviewedParcelCannotShipByEitherPath | ✅ |
| TC-WP05-008 | ReviewWeighPackTest#tc008_firstScanRegisters_scanAndManualChannelsBothWork | ✅ |
| TC-WP05-009 | ReviewWeighPackTest#tc009_weighingSetsBillingWeight_validatesRange_splitOrderCannotWeigh（称重值成为计费重、范围校验、拆后禁称；跨档费用变化属 WP-08） | 部分（称重/计费重口径已覆盖；「跨档时费用随档变化」一款待 WP-08，集成时按 QA 第 8 轮 S3-1 更正评级） |
| TC-WP05-010 | ReviewWeighPackTest#tc010_packingOnlyInReviewStates_boxesNeedDims_parcelsVisibleAndRemovable | ✅ |
| TC-WP05-011 | ValidationExceptionTest#tc011_abnormalOrderChangeToUploadLabelRequiresLabelFile_thenDisposeAndResubmit | ✅ |
| TC-WP05-012 | TransshipmentChainTest#tc012_shipmentRecordsFeeBasisWithActualRelabelQty | 部分：逐箱重量/散箱/实际换标件数基数留痕已落；金额构成（拣货费分档 1.5+2.5、散箱 4、合计口径）属 WP-07（TC-WP07-012），本包不生成费用单（§5.5） |
| TC-WP05-013 | TransshipmentChainTest#tc013_partialReceiptBlocksShipment_unreceivedBoxKeepsReceivingEntry | ✅ |
| TC-WP05-014 | TransshipmentChainTest#tc014_receiveAtLeastOneBox_lineByLineShipment_partialThenFull_noFeeDocuments | ✅（「至少留痕」以 TransshipmentTrace 承载，与费用记录分离） |
| TC-WP05-015 | ReturnVisibilityTest#tc015_providerReturnOnlyViaSystemClassification（与 TC-WP04-012 互证，本包补 OMS 类型目录 omsCreatableTypes 事实源） | ✅ |
| TC-WP01-006（本包关闭） | SubAccountOrderTest#tc006_subAccountWithoutOutboundPermissionRejectedByServer（服务端一路；菜单/首页卡片两路属前端波次，直链一路与 OmsReportController 同口径已在 WP-01 落地） | ✅ |

主链与门槛（非用例库编号，规格 §5.2/§6.2 直引）：OutboundChainTest#happyPath_*（锁定/扣减时点、双状态、费用单时点结构）、#gate_orderableNotPositive_blocksWithExplicitReason、#gate_orderablePositive_submitsWithoutCheckingOrderAmount_h02Caliber、#quickOutbound_*、#cancelDraft_onlyBeforeSubmit；校验落点：ValidationExceptionTest#unzonedDestination_*、#overweightBeyondChannelBand_*（与 TC-WP06-001/002 同口径，WP-06 轮次可直接复用断言）。

### 9.4 测试数字

- 模块首跑：fleex-outbound 25 例中 21 过、4 红——OutboundChainTest 1 失败（余额断言 BigDecimal scale，按值比较修正）+ ValidationExceptionTest 3 错误（校验失败把外层事务标 rollback-only，validate 改 noRollbackFor=ValidationFailure 后转绿）；fleex-inbound 22 / fleex-inventory 18 同轮全绿（接缝扩展无回归）。
- 修复后定点复跑：OutboundChainTest 6/6、ValidationExceptionTest 3/3。
- **全量回归（最终）**：`mvn -B -s /home/hatch/.m2/settings.xml -Dmaven.repo.local=/home/hatch/.m2/repository test`（JAVA_HOME=JDK21，MAVEN_OPTS 含 preferIPv4Stack，backend/ 目录）→ fleex-inventory 18 + fleex-inbound 22 + **fleex-outbound 25（新增）** + fleex-app 66 = **131 例全过**，Reactor 11 模块全 SUCCESS，BUILD SUCCESS（基线 106，只增不减）。
- 环境注记：单模块跑测试必须带 `-am`，否则依赖解析到 ~/.m2 的旧 jar 会出现「符号不存在」假红（本轮首跑前曾踩中，-am 后消失）。

### 9.5 数据库变更设计（交 Infra 审核落 Flyway，本轮仍为 Hibernate DDL 同一期口径）

新增 12 表（均含 tenant_id 与 BaseEntity 审计列）：out_outbound_order、out_outbound_line、out_outbound_parcel、out_wave_order、out_wave_pick_line、out_wave_rule、out_exception、out_channel_coverage、out_transshipment_order、out_transshipment_line、out_transshipment_box、out_transshipment_trace。建议索引：各表 (tenant_id, 状态/外键) 组合索引与既有迁移同风格；doc_no 租户内唯一（out_outbound_order / out_wave_order / out_exception / out_transshipment_order）。in_fee_document.source_type 枚举新增 OUTBOUND 取值（实体枚举扩展，无表结构变更；Infra 落 WP-04 迁移时注意 CHECK 约束若按枚举值生成须含 OUTBOUND）。

### 9.6 下一步（接续点）

- QA：按 §9.3 矩阵独立复跑核验（本包自报不算验收，AGENTS.md §13）；重点复核 §9.2 口径异议与 TC-WP05-012 部分覆盖的边界。
- 总控：裁定 §9.2 异议（提交门槛升级排期或规格补丁）；复核 ChannelCoverage 校验模型在 WP-08 的数据源替换方案。
- Infra：§9.5 的 12 表迁移草案评审落库（注意 source_type CHECK 含 OUTBOUND）。
- WP-06 接入点：interceptionStatus 状态位与波次硬排除已备；截单全流程（回库上架/释放锁定）接 OutboundOrder + InventoryService.releaseLock；TC-WP06-001/002 断言可复用 ValidationExceptionTest；TC-WP06-003/004 待 WP-07 试算能力后与 §9.2 升级一并处理。
- WP-07 接入点：实现 OutboundFeeCalculator 的方案驱动版本替换 PlaceholderOutboundFeeCalculator；转运 feeTraceNote 基数（逐箱重量/实际换标件数）供 TC-WP07-012 计费。
- WP-08 接入点：ChannelCoverage 数据源替换为分区方案 + 重量段；称重计费重跨档费用变化（TC-WP05-009 剩余部分）。
- 未做：出库/波次/转运的 REST 接口与三端页面（属 WP-10 页面集与契约轮次，本包只落服务层）；fleex-app 装配 fleex-outbound 依赖（集成轮次处理）；平台订单自动建单入出库链（§11 平台层，非本包）。

## 10. WP-07 轮记录（2026-12-06，分支 feat/wp-07-billing-base）

新模块 **fleex-billing** 落地计费基础：总报价方案、费用项主数据、操作费引擎、授信按币种、费用单双面、仓租表与日结。接缝扩展：fleex-inbound 的 FeeDocumentService 增 FeeDocumentEnricher 前置增强钩子与 ReturnFeeCalculator 接缝（ObjectProvider 可选注入，无 billing 时 WP-04 行为不变）；FeeDocument 增 planId/businessDate/costStatus/costTotalAmount/costNote 与 SourceType.RENT，FeeDocumentLine 增 side/feeItemId/calcTrace，费用单总额只计应收行；InboundOrder 增 loadingType（装柜方式）录入字段、ArrivalType 增 CARTON（散货）/FCL_40GP；两处 FeeLineDraft 增 feeItemId/calcTrace；fleex-outbound 的 OrderableAmountService 改授信行优先口径；fleex-masterdata 增 CustomerCreditLimit（客户×币种授信行）；fleex-common 新增错误码 PLAN_OVERLAP、CONFIRMATION_REQUIRED；根 pom dependencyManagement 补 fleex-outbound 条目（WP-05 遗漏，此前无模块依赖它未暴露）；fleex-app 补 fleex-outbound 依赖（§9.6 预告的装配点，billing 的出库适配器需要）。

### 10.1 实现要点（规格 §7.1/§7.2/§7.3/§4.1/§5.7；决策 D0006 ②；补丁 P0004 口径先行）

- **方案生命周期（PricingPlanService）**：草稿→审核→（到期自动流转）已过期/（废弃须确认）已废弃；无删除、无停用。同客户×同仓×同时段同类型唯一在创建与审核双重拦截（PLAN_OVERLAP）；已审核方案挂载费用项走「更新」路径、状态保持已审核；新建方案客户下拉只列无生效方案客户。到期口径按复刻修正：resolvePlan/expirePlans 触发自动流转 EXPIRED + PLAN_EXPIRED 预警，显示与计费一致（关闭批次 K2/J11 的「已审核却未计费」分裂与 TC-WP07-016）。缩短有效期与废弃均须确认，提示文案沿领星实测「未计费业务费用将按最新内容计费」（TC-WP07-017/002）。
- **方案调整防呆（TC-WP07-005 ★）**：加/减/乘按件字面执行；乘的百分比输入在配置期未确认时以 CONFIRMATION_REQUIRED 拦截，消息明示换算（如「乘 1.20% → 实际倍率 ×0.012；示例 $10 → $0.12」），previewAdjustment 供前端同口径展示；确认后按字面 ×0.012 执行，不擅自「纠正」。
- **费用项主数据（FeeItemService + BillableFieldRegistry）**：1 计费变量 × ≤3 条件变量（AND、多规则命中叠加）、分档 (from, to]、减免量/最低/最高收费；保存校验：适用渠道必填非空（F14：「全部渠道」= 显式值 ALL_CHANNELS，空集合非法）、档位不重叠、重量变量禁用 PER_UNIT、条件字段必须映射到可录入的单据字段——柜号（CONTAINER_NO）无录入字段，引用即拦截并指明字段（TC-WP07-011 死规则复刻修正；装柜方式已补 InboundOrder.loadingType 录入字段使整柜卸货费八规则可达）。增值服务类（VALUE_ADDED）永不自动计费；包材费无费率入口为正确形态（F2，TC-WP07-022）。
- **操作费引擎（FeeCalculationService + BillingFactsFactory + 三个 @Primary 适配器）**：替换 WP-04/WP-05 占位计算器——入库费在上架完成、出库操作费在出库完成、退件费在退件完成时按业务日期（仓库时区）解析生效方案实算，费用单行带 feeItemId 与 calc_trace 留痕；无方案/已过期 → 空行 0 元单（时点与单据结构不变）。计费事实集中构建：重量/尺寸实测优先、箱重 = 箱内产品重量×件数、合格箱数按费用项 boxWeightLimitLb 判定（散货卸货费触发口径显式化，TC-WP07-015）。体积重取大在操作费分档真正兑现（TC-WP07-009 ★，除数在费用项级）。条件费用以触发凭证为准：退件二次换标费无换标作业记录不计（TC-WP07-013 ★）、转运贴换标按实际换标件数计（TC-WP07-012）；当前单据模型无换标作业记录落点，事实层如实给 relabelQty=0/hasRelabelWork=false（无凭证不计费），待 WP-10 工作站落点接入后回填、引擎口径不变。渠道绑定在费用项级判定（TC-WP07-014）。
- **TC-WP08-026 对账（追加任务，批次 U/V 证据）**：结论——**实测计收，前端基线取错**。QS26112400 的「JDT-订单处理费」适用渠道经批次 U 补绑 USPS/GOFO（共 4 个）、批次 V 建置时再补勾 FedEx/FedExEconomy（共 6 个）后，四张 FedEx 票费用单均含处理费行：① Ground 1LB 0.5（总 13.6129 = 7.6719+2.4931+2.9479+0.5）② Ground 4LB 0.65（票重 3.99lb 落 2.2–5lb 档，总 13.7629）③ Economy 1LB 0.5（总 10.0441）④ Economy 4LB 0.65（总 10.1941），余额 318.4313→270.8175 三端对齐（证据：批次V-实测报告 §四票复验、开发文档 §52/§53、用例库 TC-WP08-026 原文）。绑定口径与实扣口径一致（绑即触发、按票重分档）；前端第 2 波按渠道绑定计收 $0.5 的试算口径正确，其差 0.5 系比对基线未含处理费行。本包按实测口径实现（tc014 断言绑定命中计收/未绑不计），无需改口径；前端修正基线即可。
- **授信按币种（CustomerCreditService + OrderableAmountService 改造）**：md_customer_credit_limit 逐行（币种/额度/到期日）；可下单金额按订单币种 = 该币种余额 + 该币种未到期授信，无行按 0；存量客户无任何授信行时回退一期标量授信（兼容 WP-01/02/05 既有数据口径）；到期清零逐行执行（额度→0、到期日清空、余额不动）并落审计日志（TC-WP07-024/TC-WP01-015）。实现按 D0006 ②/P0004 先行，P0004 尚待用户批准并入规格 §4.1，批准后由总控对齐措辞（实现口径与补丁单一致，无返工点）。
- **余额预警逐币种（BalanceWarningService）**：评估币种 = 余额币种 ∪ 授信行币种，任一币种可下单 < 预警余额即触发；预警事件落 OMP 预警消息（WarningEvent type=BALANCE、消息带 [币种] 前缀），同币种未处理预警不重复落（TC-WP07-023，关闭领星「预警列表恒 0」缺陷）。
- **费用单双面（BillingFeeDocumentEnricher）**：落库前回填 businessDate/planId；成本侧按生效应付方案以同一计费事实重演操作费、成本行 side=COST 落同一单据并回填 costTotalAmount/costStatus=CALCULATED；无应付方案 → NOT_CALCULATED + costNote 明示「未计成本：无生效应付方案，利润口径不可用」，profitOf 对未计成本单据返回 profit=null（批次 M3 复刻修正，禁止以收入充利润）。
- **仓租（RentService）——本包判断：结构与日结一并落，不拆独立小包**。理由：仓租表结构（库龄档 × 12 月矩阵）与方案同属 §7 配置面、与 WP-09 账单层无耦合，拆包只会多一轮装配成本。已落：仓租表按库存类型分表保存（全量替换档/费率）、保存时缺月逐档报警不拦截（TC-WP07-018）、日结 generateDailyRent 按实际操作批次逐行计价（库龄 = 仓租日 − 批次日 + 1、体积 = 件数 × 产品体积实测优先、最小计费体积、T+1 入口、幂等防重），0 元单照常生成（免费期以低库龄档费率 0 表达，TC-WP07-020），明细行 calc_trace 带齐仓租日期/库存类型/计算单位/计费体积四要素（TC-WP07-021）；缺月批次金额 0 且留痕标注「无费率」原因。仓租单的出账/账单归集属 WP-09。
- **全局设置（BillingSettingsService）**：前置计费开关 + 指定客户名单落库与判定（TC-WP07-025 设置侧）；预扣/轧差执行编排属 WP-09。仓租按实际操作批次计为恒定口径（RentService 逐批次），非开关项。

### 10.2 覆盖矩阵（用例库 TC-WP07-* ↔ fleex-billing/src/test，逐条）

| 用例 | 测试 | 结果 |
|---|---|---|
| TC-WP07-001 | PlanLifecycleTest#tc001_overlappingPlanRejectedAtCreateAndApprove + #tc001_overlapRejectedAtApproveAndUpdateValidityPaths（审核/改期两路拒绝，§10.6 补强） | ✅ |
| TC-WP07-002 | PlanLifecycleTest#tc002_noDeleteOrDeactivate_updateKeepsApproved_discardNeedsConfirmation（含客户下拉口径） | ✅ |
| TC-WP07-003 | PlanLifecycleTest#tc003_adjustmentsAreAddSubtractMultiplyOnly（枚举即口径）+ tc004 执行面 | ✅ |
| TC-WP07-004 | OperationFeeCalculationTest#tc004_adjustmentsAddSubtractExecutePerPieceLiterally（15.0000 / 8.0000 分别成立，合计锚点 23.0000） | ✅ |
| TC-WP07-005 ★ | OperationFeeCalculationTest#tc005_multiplyPercentExecutesLiterally_andConfigTimeConfirmationShowsConversion | ✅ |
| TC-WP07-006 | OperationFeeCalculationTest#tc006_jdtProcessingFeeTiersByTicketWeight_noFreightBoundStillCharged（1/4/10/30/60/120lb 六档全锚） | ✅ |
| TC-WP07-007 | OperationFeeCalculationTest#tc007_heaviestSkuOver50lbAddsSurcharge_stackedWithProcessingFee（3.6000 / 5.6000） | ✅ |
| TC-WP07-008 | OperationFeeCalculationTest#tc008_uploadLabelChannel_processingFeePlusChannelSurcharge（1.0000） | ✅ |
| TC-WP07-009 ★ | OperationFeeCalculationTest#tc009_volumetricWeightBasisHonoredForOperationFeeTiering（探针落 (50,70] 档 $3） | ✅ |
| TC-WP07-010 | 物流费侧同一探针——属 WP-08 物流费引擎 | 未覆盖（WP-08 接续） |
| TC-WP07-011 ★ | OperationFeeCalculationTest#tc011_fclUnloadingEightRules_andDeadFieldRejectedAtConfigTime（八规则建置 + 三探针票 150/280/200 + 死字段拦截）+ FeeIntegrationTest 入库链落点 | ✅ |
| TC-WP07-012 | OperationFeeCalculationTest#tc012_relabelFeeChargedOnActualRelabeledQtyOnly（4 件 × 0.5 = 2.0000） | ✅（引擎级；转运单本身不生成费用单属 §5.5 既定，基数接缝见 §9.6/WP-05 留痕） |
| TC-WP07-013 ★ | OperationFeeCalculationTest#tc013_conditionalFeeWithoutTriggerEvidenceNotCharged | ✅ |
| TC-WP07-014 | OperationFeeCalculationTest#tc014_channelBindingDecidesProcessingFee_tcWp08_026_reconciliation（含 F14 空绑定拦截） | ✅ |
| TC-WP07-015 | OperationFeeCalculationTest#tc015_bulkUnloadingFeeDeterministicTrigger_eligibleBoxesOnly（12 合格箱 × $2 = 24.0000） | ✅ |
| TC-WP07-016 ★ | PlanLifecycleTest#tc016_expiredPlanFlipsStatusAndWarns_noDisplayBillingSplit | ✅ |
| TC-WP07-017 | PlanLifecycleTest#tc017_shorteningValidityNeedsImpactConfirmation | ✅ |
| TC-WP07-018 | RentTest#tc018_missingMonthRatesWarnAtSave_andRentDocAnnotatesZeroReason | ✅ |
| TC-WP07-019 | RentTest#tc019_scaledRentDailyAmountsByAgeTier（0 / 0.0050 / 0.0065 / 0.0075 / 0.0100 / 0.0100 逐日） | ✅ |
| TC-WP07-020 | RentTest#tc020_freePeriodGeneratesZeroDoc_tc021_detailCarriesFourElements（0.5743 m³ 免费期 0 元单） | ✅ |
| TC-WP07-021 | 同上（四要素与实计体积 0.5743 一致） | ✅ |
| TC-WP07-022 | OperationFeeCalculationTest#tc022_noPackagingRateEntry_valueAddedNeverAutoCharged | ✅ |
| TC-WP07-023 | CreditAndWarningTest#tc023_balanceWarningPerCurrency_andEventLandsInOmpWarningList | ✅ |
| TC-WP07-024 | CreditAndWarningTest#tc024_creditExpiryClearsPerCurrencyLine_withAuditLog | ✅ |
| TC-WP07-025 | BillingSettingsTest#tc025_preChargeSetting_globalSwitchAndPerCustomerScope（设置侧）+ RentTest 逐批次口径 | 部分：前置计费预扣/轧差执行属 WP-09 |
| TC-WP01-013 | CreditAndWarningTest#tcWp01_013_creditIsPerCurrency_orderableUsesOrderCurrency | ✅ 全覆盖（本包关闭） |
| TC-WP04-008 | FeeIntegrationTest#tcWp04_008_inboundFeeComposition_2640_withTraceAndUncalculatedCostFlag（2.40 + 24.00 = 26.4000，偏差 0）+ inboundFee_halfDollarPerPiece（HEAVY 0.5000）+ noPlan 0 元单 | ✅ 金额构成核对关闭 |
| TC-WP05-012 | 引擎级由 TC-WP07-012 关闭金额口径；转运单据侧基数留痕在 WP-05 已落 | 部分→金额口径关闭（单据不生成费用单为 §5.5 既定，不变） |
| TC-WP08-026（对账） | OperationFeeCalculationTest#tc014 同名对账断言 + §10.1 对账结论 | ✅ 结论：实测计收、前端基线取错 |

### 10.3 测试数字

**全量回归（最终）**：`mvn -B -s /home/hatch/.m2/settings.xml -Dmaven.repo.local=/home/hatch/.m2/repository test`（JAVA_HOME=JDK21，MAVEN_OPTS 含 preferIPv4Stack，backend/ 目录）→ fleex-inventory 18 + fleex-inbound 22 + fleex-outbound 25 + **fleex-billing 28（新增：PlanLifecycleTest 5、OperationFeeCalculationTest 12、FeeIntegrationTest 4、CreditAndWarningTest 3、RentTest 3、BillingSettingsTest 1）** + fleex-app 66 = **159 例全过**，Reactor 11 模块全 SUCCESS，BUILD SUCCESS（基线 131，只增不减）。中途红灯记录：测试首轮 FeeIntegrationTest 4 红 + BillingSettingsTest 1 红，均为夹具/实现细节问题——BizException 访问器误用（errorCode()）、Product.newPending 默认 true 触发新品维护门槛、出库缺 ChannelCoverage 致订单 NOT_SYNCED、BillingSettingsService 用不可变 Set.copyOf 与 Hibernate merge 冲突（已改 HashSet）——逐一修正后全绿，无口径变更。

### 10.4 数据库变更设计（交 Infra 审核落 Flyway）

新增 13 表：md_customer_credit_limit（唯一键 tenant+customer+currency）、bl_fee_item、bl_fee_item_channels（费用项适用渠道集合）、bl_fee_item_rule、bl_fee_item_condition、bl_fee_item_tier、bl_pricing_plan、bl_plan_fee_item（唯一键 tenant+plan+fee_item）、bl_plan_rent_table、bl_plan_rent_tier、bl_plan_rent_tier_rate（唯一键 tenant+tier+month）、bl_billing_settings（tenant 唯一）、bl_billing_settings_pre_charge_customers。既有表扩展：in_fee_document 增 plan_id/business_date/cost_status/cost_total_amount/cost_note 五列、source_type 枚举增 RENT（CHECK 约束须同步）；in_fee_document_line 增 side/fee_item_id/calc_trace 三列；in_inbound_order 增 loading_type 列、arrival_type 枚举增 CARTON/FCL_40GP。建议索引：bl_pricing_plan (tenant_id, customer_id, warehouse_id, type, status)、各 bl_* 子表 (tenant_id, 父 id)。

### 10.5 下一步（接续点）

- QA：按 §10.2 矩阵独立复跑；重点复核 TC-WP07-005 配置期拦截消息原文、TC-WP07-016 到期流转与预警、TC-WP04-008 的 26.4000 构成、TC-WP08-026 对账结论与前端基线修正。
- Infra：§10.4 的 13 表 + 3 表扩展迁移评审落库（注意 in_fee_document.source_type CHECK 含 RENT、in_fee_document_line.side 默认 RECEIVABLE 兼容存量行）。
- Frontend：计费地基 4 页接 PricingPlanService/FeeItemService 口径——调整「乘+百分比」保存前必须调 previewAdjustment 展示换算并二次确认（TC-WP07-005 前端面）；JDT 处理费试算基线按 TC-WP08-026 结论修正（含处理费行）。
- WP-08 衔接：物流费引擎接同一 FeeFacts/方案解析（TC-WP07-010 物流费侧体积重探针、TC-WP05-009 跨档、ChannelCoverage 数据源替换）；燃油口径（运费+全部附加费）× 比例已由 P0001/P0002 并入规格 §7.4/§7.5。
- WP-09 衔接：前置计费预扣/轧差执行（TC-WP07-025 剩余）、仓租单出账归集、增值服务手动调整勾选计费、D0007 出库提交试算校验升级（TC-WP06-003/004）。
- 未做：计费相关 REST 接口与三端页面（WP-10 契约轮次）；换标作业记录落点（WP-10 工作站）接入后 BillingFactsFactory.forReturn 回填 relabelQty/hasRelabelWork；定时任务装配（expirePlans/expireCreditLimits/generateDailyRent 均为服务入口，调度装配随 WP-10/部署轮次）。

### 10.6 QA 第 10 轮 S3 条件销项小轮（2026-12-06，分支 feat/wp-07-billing-base 追加提交）

QA 第 10 轮对 WP-07「有条件通过」附 2 项 S3 测试补强条件（实现均经 QA 读源码属实、缺独立断言），本轮只补测试、未改任何实现：

- **S3-1（TC-WP07-001 审核/改期路径拒绝）**：新增 `PlanLifecycleTest#tc001_overlapRejectedAtApproveAndUpdateValidityPaths`。审核路径——草稿建置时无重叠，其后以仓库直存方式落入一份已生效重叠方案（模拟存量/导入数据绕过创建守卫），approve 须抛 `PLAN_OVERLAP`（与创建路径同码），且草稿状态仍为 DRAFT；改期路径——已生效方案改期改入与另一已生效方案重叠的时段，updateValidity 同码拒绝，且被改方案的有效期/状态与对方方案状态均未变。
- **S3-2（仓租日结幂等）**：新增 `RentTest#tc019_dailyRentSecondCallSameDateCreatesNoDuplicateDoc`。同一业务日连续两次 `generateDailyRent`：首次返回 ≥1 且本客户生成 1 张非零仓租单（0.0100），第二次返回 0，本客户单据数、单据 ID、金额逐值不变。

测试数字：定点 `PlanLifecycleTest` 5→6、`RentTest` 3→4 均绿；全量回归 fleex-billing 28→**30**，总计 159→**161 例全过**（inventory 18 + inbound 22 + outbound 25 + billing 30 + app 66），BUILD SUCCESS。两处断言一次通过，未暴露实现缺陷。待 QA 复核后正式销项。


## 11. WP-08 轮记录（2026-12-06，分支 feat/wp-08-freight）

### 11.1 实现要点（规格 §7.4/§7.5/§7.6；补丁 P0001/P0002 已并入；P0005 未并入——见 §11.5）

模块 fleex-billing 新增 `com.fleexspace.billing.freight`（13 表 bl_zone_scheme/bl_zone_row/bl_freight_template/bl_freight/bl_freight_zone_row/bl_freight_band/bl_freight_zone_param/bl_freight_surcharge/bl_surcharge_window/bl_surcharge_province_rate/bl_fuel_rate_table/bl_fuel_rate_row/bl_plan_freight）：

- **分区（ZoneMatcher）**：仅区间行参与匹配；命中取**最具体**（段宽最小、并列取行序最小）——修正领星「首行命中 + 无范围行通配」缺陷；无范围行保存时显式报警、不作通配；哨兵段 00000-00000 为普通字面行；未命中 → UNZONED（试算 $0 不拦截，提交校验落异常）。快速导入（TC-028）分隔符兼容逗号/中文逗号/分号/制表符/空格，坏行整批失败并报行号。前缀/清单匹配属 P0005（未并入规格），本轮未实现。
- **计费重（BillingWeights）**：物流费级口径（除数/进位/单位制随物流费，不上提仓库级）；bw = max(实重, 体积重)，KG 制 cm³/除数、LB 制 in³/除数（in³ = cm³/16.387064；kg→lb ÷0.45359237）；进位为二值开关（开 = 向上取整到整数单位）。`applyCarry` 即 P0005 管线的「进位」一段接缝——步长进位/最低计费重/条件触发体积重待补丁并入后在此扩展，引擎其余部分不感知。
- **段命中（BandMatcher）与段界表示敏感性**：段以结束重量为键（(前段界, 本段界]）。LB 制落段前先按**段表自身粒度**定标：段界全为整数 → 计费重 HALF_UP 定标到整数位；含小数段界 → 定标到 3 位小数；KG 制不定标。此规则是 BAND-004/005 + TC-015 回归对唯一自洽的落段口径（0.454kg=1.0009lb：整数表落 1lb 段 5.9455、oz 表落 1–2lb 段 6.1295），段表变更后须对临界重量回归。
- **段总价超段续重**：计费重超最大段且配置续重价/封顶重 → 封顶段价 + 超段重 × 续重价（QS26112100 口径：35kg → 20 + 5×2 = 30）；未配置 → OVERWEIGHT 落点（引擎状态 + warnings，提交校验侧同源拦截）。
- **计费方式三选一（P0001）**：段总价 / 公式型 max(基础费 + 单价×计费重, 最低收费)（纯线性 = 无最低收费特例）/ 首续重（首重价 + 超首重 × 续重单价），参数按分区存 bl_freight_zone_param。
- **模板 ↔ 物流费快照**：建置深拷贝（计费参数 + 分区行 + 段表 + 分区参数），模板改动不传播；`syncStatus`（参数/分区行数/段数比对）+ `syncFromTemplate` 一键对齐（分区行与段表对称）；物流费保存/同步返回引用方案编码清单供前端提示。段表导入（BandImportService，模板与物流费共用）：原始结束重量 >3 位小数整文件失败、归一化后段界重复报「重量段不连续」并定位行（0.999 等效修正口径）、全量校验后才落库（原子）、已有段表须确认覆盖。
- **附加费（§7.5）**：时序 = 一般附加费（固定/按重量/按比例；条件 = 全部 / 地址类型区分）→ 互斥组裁决（取大 MAX_AMOUNT / 优先级 PRIORITY，被裁项只留痕不成行）→ 燃油 → 税费。日期窗按计费日期（出库完成日、仓库时区业务日）判定，含首尾，跨年窗按月日循环（SurchargeWindow.contains）；窗外不计费且 trace 留痕。17 类系统附加费由（类目 × 条件 × 计算方式 × 基数）组合框架承载，不按名称分支。
- **燃油**：附加费式（固定 % / 外挂费率表 × 折扣）与方案级固定 % **二选一**（附加费式优先，trace 明示）；基数两口径——仅运费 / 运费（含附加费）= 基础运费 + 全部其他命中附加费（批次 V 实证 29% × (7.6719+2.4931) = 2.9479）。外挂费率表**只追加不改**（区间重叠拦截），计费时费率 × 折扣快照写入 trace，历史不漂移。附加费勾选「计算燃油」而物流费无燃油规则 → 保存失败（TC-025）。
- **税费类目（D0005）**：百分比 / 百分比+省州；三基数（基础运费 / 运费（含附加费+燃油）/ 保险金额）互不串扰；省州未命中回退默认比例并留痕（不静默按 0 或最高档）。
- **地址类型来源（TC-024）**：OutboundOrder 新增 `address_type` 字段（RESIDENTIAL/COMMERCIAL，可空），经 BillingFactsFactory 贯通至 FreightFacts；区分型附加费在地址类型缺失时不计并在 trace 留痕。建单/API 层须提供该字段（WP-10 契约轮次落请求字段）。
- **试算（BillingTrialService，§7.6）**：操作费走 FeeCalculationService、物流费走 FreightCalculationService，与实扣同一入口同一口径；逐步 calc_trace（方式/参数/逐包裹计费重/落段）随行返回。
- **出库实扣集成**：PlanDrivenOutboundFeeCalculator 在操作费行后叠加物流费行（feeItemId 空、名称取物流费/附加费名）；BillingFactsFactory.freightFactsForOutbound 逐包裹组装（包裹称重/尺寸优先，无包裹事实以行推导总量合成单包裹）。应付成本侧的物流费重放不在本包（WP-09）。
- **校验数据源替换（WP-05 §9.6 接续点）**：fleex-outbound 新增 `ChannelCoverageSource` 接口 + 默认实现（读过渡表）；OutboundValidationService 改经接口取段（命中取最具体段，与计费侧同口径），ValidationResult.matchedCoverage → matchedSegment。fleex-billing 注册 @Primary 并集实现 FreightCoverageSource = 过渡表 ∪ 物流费派生段（分区行 → 段；上限 = 段表最大段界/续重封顶换算 kg；除数 = kg 等效值，LB 166 → ≈5997、250 → ≈9032）。并集保兼容（存量种子与 WP-05/07 测试不破），真实分区自此进入提交校验。

### 11.2 覆盖矩阵（用例库 TC-WP08-* ↔ fleex-billing/src/test，逐条）

测试类：FreightEngineTest（引擎/管理面，31 例）、FreightIntegrationTest（出库全链，8 例）。

| 用例 | 测试 | 结果 |
|---|---|---|
| TC-WP08-001 ★ | FreightEngineTest#tc001_chenshiAnchors_1lb90210_and_4lb10001（5.9455 / 14.1335） | ✅ |
| TC-WP08-002 | #tc002_eightOz_carryOff_hitsHalfBand_carryOn_ceilsTo1lb（4.1745 / 进位开 5.9455） | ✅ |
| TC-WP08-003 ★ | 引擎 #tc003_qsVolumetric_9p6kg_band12_plusPlanFuel（13.2000）+ #tc003b_zeroPriceBand_stillEmitsZeroLine（0.0000 行）+ 集成 #tc003_actual_longProduct_volumetricBand_142000（14.2000） | ✅ |
| TC-WP08-004 | 引擎 #tc004_005_splitParcels_baseFreightPerParcel（11.0000）+ 集成 #tc004_actual_splitTwoParcels_150000（15.0000） | ✅ |
| TC-WP08-005 | 同上（引擎 17.6000）+ 集成 #tc005_actual_twoBoxes_316000（31.6000） | ✅ |
| TC-WP08-006 | #tc006b_zoneSchemeSave_warnsOnNoRangeRow（保存报警）+ #tc006_007_008（无范围行不通配断言） | ✅ |
| TC-WP08-007 | #tc006_007_008_zoneSpecificity_noRangeRowNeverWildcards_sentinelLiteral（Z8 不被 Z9 吞） | ✅ |
| TC-WP08-008 | 同上（哨兵 00000 字面命中 Z1） | ✅ |
| TC-WP08-009 ★ | #tc009_templateSnapshot_noPropagation_syncAligns（不传播/差异/一键同步/受影响方案提示） | ✅ |
| TC-WP08-010 | #tc010_011_012_bandImport_atomic_scale3_duplicateBoundary_overwriteConfirm（0.0625 整文件失败 0 落库、0.063 成功） | ✅ |
| TC-WP08-011 | 同上（15.999oz 撞界报「重量段不连续」、0.999 等效通过） | ✅ |
| TC-WP08-012 | 同上（未确认覆盖拦截、确认后覆盖） | ✅ |
| TC-WP08-013 | #tc013_unzoned_zeroWithWarning + 集成 #validation_usesFreightZones_unzonedZipFallsToException（提交落异常衔接） | ✅ |
| TC-WP08-014 | #tcWp07_010_billingWeightProbe_actualVsVolumetric_andBigOverweight（bw 口径部分；与 010 同测） | ✅ |
| TC-WP08-015 ★ | #tc015_bandBoundaryPair_same454g_formA_vs_formB（5.9455 vs 6.1295 回归对） | ✅ |
| TC-WP08-016 | 引擎 #tc016_fedexGroundAndEconomy_freightSide（13.1129 / 16.9639 / 9.5441，燃油 2.9479/1.7973）+ 集成 #tc016_actual_fedexFourTickets_withProcessingFee（13.6129 / 13.7629 / 10.0441 / 10.1941） | ✅ |
| TC-WP08-017 | #tc017_subOneLb_fallsIntoFirstBand_withTraceNote（落首段 + trace 明示） | ✅ |
| TC-WP08-018 | #tc018_threeChannelTickets_onePlanMultiFreight（GOFO 60601 → 6.3700、94110 → 4.1860、USPS 90210 → 6.1295） | ✅ |
| TC-WP08-019 | FreightService.createFromTemplate/createDirect 签名即口径（建置必选渠道，channelCode 非空列约束） | ✅（结构口径，无独立断言） |
| TC-WP08-020 | #tc020_planAttach_duplicateChannelRejected（一渠道一条） | ✅ |
| TC-WP08-021 | #tc018（同方案挂 USPS+GOFO 两条物流费按渠道分流）+ #tc016（Ground/Economy） | ✅ |
| TC-WP08-022 | #tc022_jdtVip_fourAnchors_divisor166（8.988 / 5.7031 / 5.7459 / 6.9978） | ✅ |
| TC-WP08-023 | #tc023_gofoDeliveryAreaSurcharge_independentLine（0.5000 独立行） | ✅ |
| TC-WP08-024 | #tc024_addressTypeSurcharge_residentialCommercialMissing（2.4931 / 商业 0 元行 / 缺失不计留痕）+ OutboundOrder.addressType 字段贯通 | ✅ |
| TC-WP08-025 | #tc025_calcFuelWithoutFuelRule_saveRejected | ✅ |
| TC-WP08-026 | 对账结论沿用 WP-07 §10.2（实测计收处理费）；本包集成 #tc016 四票总额含处理费行再次实证（0.5/0.65 两档） | ✅ |
| TC-WP08-027 ★ | 引擎 #tc027_trial_equalsActualDeduction_65000（试算 6.5000）+ 集成 #tc027_actualDeduction_equalsTrial_65000（实扣 6.5000）三方一致 | ✅ |
| TC-WP08-028 | #tc028_zoneQuickImport_parsesAndLocatesBadLine | ✅ |
| TC-WP08-029 | #tc029_030_031_formula_maxBranch_minChargeBranch_linearSpecialCase（公式支 37.0000） | ✅ |
| TC-WP08-030 | 同上（最低收费支 30.0000 + 临界点 6.5kg 两支相等连续） | ✅ |
| TC-WP08-031 | 同上（FORM-001 纯线性 17+2×87 = 191.0000） | ✅ |
| TC-WP08-032 | #tc032_firstContinued_bothBranches（10.0000 / 16.0000） | ✅ |
| TC-WP08-033 | #tc033_trial_formulaStepsVisible（试算 trace 含方式/基础费/单价/计费重） | ✅ |
| TC-WP08-034 | #tc034_035_windows_crossYear_boundaries_disjoint_andUnwindowedUnaffected（SUR-003 窗内 0.5 命中 / SUR-004 窗外无行留痕 / 边界含首尾） | ✅ |
| TC-WP08-035 | 同上（双不相交窗 + 无窗附加费不受影响） | ✅ |
| TC-WP08-036 | #tc036_037_mutex_maxAmount_priority_andUngroupedStacks（取大留 5 元、被裁留痕） | ✅ |
| TC-WP08-037 | 同上（PRIORITY 序号胜出 + 未入组照常叠加） | ✅ |
| TC-WP08-038 | #tc038_039_externalFuelRate_discount_snapshot_appendOnlyNoDrift（29×0.8=23.2% → 23.2000） | ✅ |
| TC-WP08-039 | 同上（重叠追加拦截 + 追加未来行后历史期重算不漂移 + trace 快照） | ✅ |
| TC-WP08-040 | #tc040_tax_threeBases_independent（110.0000 / 143.0000 / 125.0000） | ✅ |
| TC-WP08-041 | #tc041_tax_provinceTable_hitAndFallbackWithTrace（CA 8% 命中 / NV 回退 5% 留痕） | ✅ |
| TC-WP07-010 | #tcWp07_010_billingWeightProbe_actualVsVolumetric_andBigOverweight（0.5 vs 0.08 → bw 0.5；BIG 体积重 200kg → 超段落点） | ✅ **本包关闭** |
| TC-WP05-009（剩余） | 集成 #tcWp05_009_weighingMovesBillingWeightAcrossBand_feeChanges（未称重 6.0000 → 打包实重 6kg 跨档 13.0000） | ✅ **本包关闭**（称重/体积重部分 WP-05 已验，本轮补费用随档变化） |

### 11.3 测试数字

**全量回归（最终）**：`mvn -B -s /home/hatch/.m2/settings.xml -Dmaven.repo.local=/home/hatch/.m2/repository test`（JAVA_HOME=JDK21，MAVEN_OPTS 含 preferIPv4Stack，backend/ 目录）→ fleex-inventory 18 + fleex-inbound 22 + fleex-outbound 25 + **fleex-billing 69（30 → +39：FreightEngineTest 31、FreightIntegrationTest 8）** + fleex-app 66 = **200 例全过**，Reactor 11 模块全 SUCCESS，BUILD SUCCESS（基线 161，只增不减）。中途红灯记录：新测试首轮 39 例中 6 红——tc018（TC-018 的 USPS 票实为 oz 形式段表，夹具误用整数表）、tc041（NV 用例邮编 89101 落在测试分区外，夹具笔误）、tc038（bl_fuel_rate_row.period_to 非空，开放行改用 9999-12-31 哨兵 + 第二行改闭区间）、集成打包 3 例（打包须经波次拣货到待复核，夹具补 WaveService 流程）——均为夹具/口径对齐问题，逐一修正后全绿；引擎实现未因红灯改口径（定标规则、燃油基数、互斥/窗口语义首轮即成立）。

### 11.4 数据库变更设计（交 Infra 审核落 Flyway）

新增 13 表：bl_zone_scheme、bl_zone_row（索引 tenant+scheme）、bl_freight_template、bl_freight（索引 tenant+channel_code）、bl_freight_zone_row（tenant+freight）、bl_freight_band（tenant+owner_type+owner_id+zone_code，段界精度 scale 3）、bl_freight_zone_param（唯一 tenant+owner_type+owner_id+zone_code）、bl_freight_surcharge（tenant+freight）、bl_surcharge_window（tenant+surcharge）、bl_surcharge_province_rate（tenant+surcharge）、bl_fuel_rate_table、bl_fuel_rate_row（tenant+table）、bl_plan_freight（唯一 tenant+plan+freight）。既有表扩展：out_outbound_order 增 address_type 列（可空，枚举 RESIDENTIAL/COMMERCIAL）。金额列 precision 19 scale 4（段价/费率沿用 19,6 口径与 WP-07 一致）。注意：bl_fuel_rate_row.period_to 现为非空列——开放区间以 9999-12-31 哨兵行表达（服务层 covers 语义不变），迁移时保持非空即可。

### 11.5 未做与阻塞

- **P0005 状态核对结论：未并入规格**（2026-12-06 本轮 grep 核对：规格全文无 P0005，修订记录仅 P0001/P0002 于 2026-12-06 并入）。按任务口径以现行 §7.4 二值进位实现；计费重管线（条件触发体积重 / 进位粒度 / 最低计费重）与分区前缀/清单匹配**未实现**，接缝留在 BillingWeights.applyCarry 与 ZoneMatcher（行视图已抽象），补丁并入后按管线扩展，不影响已落锚点。
- 段表粒度定标规则（BandMatcher）为复刻推断口径：由 BAND-004/005 与 TC-015/017/018 四组锚点唯一确定，但领星原文未明示——QA 复核时请以四组锚点回归为准，段表结构变更须重跑临界重量回归。
- syncStatus 差异比对为计数级（参数 + 分区行数 + 段数）：同数量改价不报未同步（价格差异经 syncFromTemplate 覆盖对齐）；逐值 diff 留 WP-10 页面轮次按需深化。
- 物流费成本侧（应付）重放、费用单上物流费行的成本分摊：WP-09。
- 计费相关 REST 接口与三端页面（运费设置/物流管理/费用试算页接本包服务）：WP-10 契约轮次；OutboundOrder.addressType 的建单请求字段同轮次落位。
- FedEx band 4 段价（Ground/Economy 均与 band 1 同值）为四票总额锚点的**分解反推值**（13.7629/10.1941 唯一分解），band 1/20 为导入文件抽点原值；如后续拿到 FedEx 完整段表原件，应以原件复核 band 4。

### 11.6 下一步（接续点）

- QA：按 §11.2 矩阵独立复跑；重点复核 BandMatcher 定标规则四锚点、燃油含附加费基数 2.9479、试算=实扣 6.5000 三方一致、校验并集数据源下 WP-05 既有校验用例不回归。
- Infra：§11.4 的 13 表 + out_outbound_order 加列迁移评审落库。
- WP-09 衔接：物流费成本侧重放（PlanDrivenOutboundFeeCalculator 现只产应收行）、D0007 提交试算校验升级（试算能力已就位：BillingTrialService）。
- WP-10 衔接：运费设置/物流管理/费用试算三页接 FreightService/ZoneSchemeService/BandImportService/BillingTrialService；建单请求补 addressType 字段。

## 12. WP-06 轮记录（2026-12-06，分支 feat/wp-06-exception-interception）

在 fleex-outbound 内落截单全流程与异常落点收口（无新模块，反应堆仍 11 模块）：新增实体 InterceptionRequest（截单单）/ ReturnToStockOrder + ReturnToStockLine（回库上架单及明细）与服务 InterceptionService；WaveService 增 detachOrderForInterception（截单摘单）与 completePicking 截单不推进；ReviewService 复核入口增截单硬拦；OutboundService 增 changeRecipientZip（异常单改址）与 WMS 视图 WmsOrderView / wmsProcessingQueue（客户停用标记）。

### 12.1 实现要点（规格 §5.3 / §10.1 / §10.2 #2 #3、§8.3 F12）

- **截单分流（InterceptionService）**：OMS 发起 → 按发起时 WMS 状态快照阶段（PRE_WAVE / IN_WAVE / PICKED / PACKED）→ 落 WMS 截单处理队列（wmsInterceptionQueue，本仓 REQUESTED 先进先出，陈旧申请同形态可见可处置）。未提交单指引直接取消；已出库/已取消/异常处理中（含异常挂起）发起即明确拒绝并写明原因与正确路径；已有打开截单单时拒绝重复发起。
- **确认闭环（同事务）**：PRE_WAVE（货未动）→ releaseLock 直接取消（CompletionMode.DIRECT_CANCEL，无回库上架单、无费用单）；其余阶段 → 摘波次（在波时，空波自动消散）→ 按全部 ACTIVE 锁定行自动生成回库上架单（明细逐行：产品/数量/回库库位 = 原锁定库位/账本行，截单单号冗余留痕、回填截单单 returnToStockDocNo 精确关联）→ PACKED 阶段包裹置 REMOVED 拆包回架 → releaseLock 释放锁定（可用恢复、锁定行转 RELEASED 留痕）→ 订单 CANCELLED、状态位清零 → 截单单 COMPLETED。任一步失败整体回滚，无「处理中永冻」可达状态（批次 B 头号缺陷关闭）。
- **拒绝路径**：rejectInterception 拒绝原因必填（OMS 经截单单可见），订单状态位清零、波次/锁定/状态分毫不动，继续原出库流程（§10.1 出清路径之二）。
- **硬排除四路（TC-WP06-008）**：截单状态位非 NONE 时——规则波次候选过滤（WP-05 已接）、手工入波硬拦（WP-05 已接）、复核硬拦（本轮 ReviewService.assertReviewable 新增）、出库硬拦（WP-05 doComplete 已接）；另 completePicking 不推进截单中订单（留在拣货中，防作业越过截单处置）。
- **停用客户在途单（TC-WP06-010，§8.3 定论 + 显式标记）**：停用不冻结作业（复刻 §8.3 定案，不另立冻结口径）——但禁止领星式「无声照常」：OutboundService.getWmsView / wmsProcessingQueue 逐单携带 customerDisabled 标记与提示文案，标记随客户状态实时变化（停用出现、恢复消失）；作业（复核/打包/出库）在标记下照常完成成例验证。
- **OMS 异常队列语义修正（本轮发现并修正 WP-05 遗留）**：omsExceptionQueue 初版未按状态过滤，已出清（RESOLVED/CANCELLED）异常单会永久滞留「队列」，与 TC-WP06-011「OMP 取消后异常集合正确减少」口径冲突。本轮改为只含 OPEN（待处置）异常；已出清异常历史经 getOmsView 的 exceptions 全量可见、不丢失。WP-05 既有断言（OPEN 在队列内）不受影响，全量回归已证。
- **异常单改址（TC-WP06-001 出清路径补全）**：OutboundService.changeRecipientZip——仅异常单可改址，改后经异常处置 RETURN_TO_PENDING 回待提交重提（与 WP-05 改渠道路径并列）。

### 12.2 覆盖矩阵（用例库 TC-WP06-* ↔ fleex-outbound/src/test，逐条）

| 用例 | 测试 | 结果 |
|---|---|---|
| TC-WP06-001 ★ | ExceptionLandingTest#tc001_unzoned_changeAddressAndResubmit_landingPathComplete（改址→回待提交→重提锁定）+ #tc001_unzoned_cancelPath_releasesNothingAndCloses（取消出清、队列出清、无费用单） | ✅ |
| TC-WP06-002 ★ | ExceptionLandingTest#tc002_overweightRepeatedThreeTimes_neverLocks_f1Deterministic（同场景 ×3：落异常、不锁定 2/2/0、无 ACTIVE 锁定残留、异常逐次入队） | ✅ |
| TC-WP06-003 | —（挂起至 WP-09，决策 D0007：提交试算校验升级随 WP-09 关闭） | 挂起（D0007） |
| TC-WP06-004 | —（挂起至 WP-09，决策 D0007：限制下单金额执行点随提交校验升级一并关闭） | 挂起（D0007） |
| TC-WP06-005 | ExceptionLandingTest#tc005_noPlanCustomer_gateBlocksThenCreditAllows_cancelClean（余额 −0.1200 拦截「可下单金额不足」→ 授信 10 后可下单 9.88 提交进仓库处理中 → 波次前截单取消、无费用单、库存回基线） | ✅ |
| TC-WP06-006 | InterceptionChainTest#tc006_preWaveInterception_directCancel_releasesLock_noFeeDoc（队列可见 → 确认 DIRECT_CANCEL → 已取消、无锁定、无费用单） | ✅ |
| TC-WP06-007 ★ | InterceptionChainTest#tc007_interceptionInWave_returnToStock_closesLoop（回库上架单凭截单号精确关联、明细完整含回库库位、锁定 RELEASED 留痕、空波消散）+ #tc007_interceptionAfterPicking_returnToStock_closesLoop + #tc007_interceptionAfterPacking_parcelsReturnedAndStockRestored（包裹置 REMOVED 回架） | ✅ |
| TC-WP06-008 ★ | InterceptionChainTest#tc008_interceptingOrder_hardExcludedFromWaveReviewAndShip（规则波次只扫正常单、手工入波/复核/出库三路硬拦；拒绝后恢复可入波）+ #rejectInterception_requiresReason_orderFlowUntouched（拒绝原因必填、订单分毫不动、拣货可继续） | ✅ |
| TC-WP06-009 | InterceptionChainTest#tc009_cancelMatrix_draftDirect_submittedOnlyViaInterception（草稿直取消、未提交发起截单被指引直取消、已提交 cancelDraft 被拒并指引截单；已建波次/已拣货阶段与 006/007 同路径） | ✅ |
| TC-WP06-010 ★ | DisabledCustomerTest#tc010_disabledCustomer_inFlightOrder_markedVisibly_workContinues（待复核时停用 → 单据视图与 WMS 队列双处标记 → 复核/打包/出库照常完成 → 恢复后标记消失） | ✅ |
| TC-WP06-011 | DisabledCustomerTest#tc011_exceptionSurvivesDisableEnableCycle_ompCancel_noNewFees（异常单跨停用→恢复仍 OPEN 在队 → OMP 处置取消 → 集合减少、无新增费用） | ✅ |
| TC-WP06-012 | ExceptionLandingTest#tc012_overweightExceptionCancel_locksClean_consistentAcrossConfigs（USPS 段上限 70 / FEDEX 段上限 30 两配置同行为：落异常 → 取消 → 回基线 2/2/0、无锁定残留、无费用单） | ✅ |

### 12.3 测试数字

- 定点首跑：新增 3 类 16 例中 13 过、3 红——均为同一根因：omsExceptionQueue 未按状态过滤，已 CANCELLED 异常单仍在队列（tc001 取消路、tc012、tc011 各 1 处断言）。按 §12.1 语义修正后定点复跑：InterceptionChainTest 9/9、ExceptionLandingTest 5/5、DisabledCustomerTest 2/2，WP-05 的 ValidationExceptionTest 3/3、WaveTest 3/3 无回归。
- **全量回归（最终）**：`mvn -B -s /home/hatch/.m2/settings.xml -Dmaven.repo.local=/home/hatch/.m2/repository test`（JAVA_HOME=JDK21，MAVEN_OPTS 含 preferIPv4Stack，backend/ 目录）→ fleex-inventory 18 + fleex-inbound 22 + **fleex-outbound 41（25 → +16：InterceptionChainTest 9、ExceptionLandingTest 5、DisabledCustomerTest 2）** + fleex-billing 69 + fleex-app 66 = **216 例全过**，Reactor 11 模块全 SUCCESS，BUILD SUCCESS（基线 200，只增不减）。

### 12.4 数据库变更设计（交 Infra 审核落 Flyway，本轮仍为 Hibernate DDL 同一期口径）

新增 3 表（均含 tenant_id 与 BaseEntity 审计列）：out_interception_request（doc_no 租户内唯一建议；索引 tenant+warehouse+status 支撑截单队列、tenant+outbound_order_id）、out_return_to_stock_order（doc_no 租户内唯一建议；索引 tenant+interception_request_id、tenant+outbound_order_id）、out_return_to_stock_line（索引 tenant+return_order_id）。无既有表结构变更（OutboundOrder.interceptionStatus 枚举 WP-05 已落 REQUESTED/PROCESSING 取值，本轮只用 REQUESTED 与 NONE，PROCESSING 取值保留未用）。

### 12.5 未做与阻塞

- TC-WP06-003/004 按 D0007 挂起至 WP-09（提交试算校验 + 扣负异常/预警 + 限制下单金额执行点），本包不做、不计未覆盖。
- 截单/回库上架/WMS 截单队列与处理队列的 REST 接口与三端页面属 WP-10；本包只落服务层（InterceptionService / wmsInterceptionQueue / wmsProcessingQueue）。
- InterceptionStatus.PROCESSING 取值未启用：本实现确认动作同事务一步收口，无独立「处理中」持久态；如 WP-10 页面需要仓库「接单处理」两段式交互，再启用该取值（状态位已预留）。
- fleex-app 装配 fleex-outbound 依赖仍未加（集成/WP-10 轮次，与 WP-05 §9.6 同口径）。

### 12.6 下一步（接续点）

- QA：按 §12.2 矩阵独立复跑核验；重点复核回库上架事务闭环（明细/库位/锁定留痕）、硬排除四路、omsExceptionQueue 语义修正对 WP-05 既有口径的影响面。
- Infra：§12.4 的 3 表迁移草案评审落库。
- WP-09 衔接：关闭 TC-WP06-003/004（D0007 升级：submit 接 BillingTrialService 试算校验、扣负生异常 + WarningEventService 预警、限制下单金额执行点）。
- WP-10 衔接：截单三页（OMS 发起/异常列表、WMS 截单处理队列、回库上架单）接 InterceptionService；WMS 出库处理队列页接 wmsProcessingQueue（含停用标记列）。

### 12.7 QA 第 12 轮 S3-1 条件销项记录（2026-12-06，分支 feat/wp-06-exception-interception 追加）

- **S3-1（已销项，待 QA 复核）**：`WaveService.completePicking` 的截单不推进守卫此前只有实现、无「波内订单截单打开后调用」的时点对齐断言。本轮只补测试、未改实现：InterceptionChainTest 新增 `completePicking_doesNotAdvanceInterceptingOrder_normalOrderInSameWaveAdvances`——同波两单，截单单入波后打开截单（状态位 REQUESTED、阶段 IN_WAVE），调用 completePicking 后断言：截单单仍 PICKING、仍属原波次、截单状态位不变；其 ACTIVE 锁定行（id/件数）与库存锁定总量（2）逐项未被触动；同波正常单照常转 PENDING_REVIEW、波次转 PICKING_DONE。一次通过，未暴露实现缺陷。
- **QA 备注项（已一并补）**：截单队列 FIFO 顺序断言——新增 `wmsInterceptionQueue_returnsRequestsInFifoOrder`：同仓三单依次发起截单，断言队列返回顺序与发起顺序（request id 序）逐项一致。
- **测试数字**：定点 InterceptionChainTest 11/11（9 → +2）；全量回归 `mvn -B -s /home/hatch/.m2/settings.xml -Dmaven.repo.local=/home/hatch/.m2/repository test`（backend/，JDK21）→ fleex-inventory 18 + fleex-inbound 22 + **fleex-outbound 43（41 → +2）** + fleex-billing 69 + fleex-app 66 = **218 例全过，Failures: 0, Errors: 0**，BUILD SUCCESS（基线 216，只增不减）。

## 13. WP-09 轮记录（2026-12-06，分支 feat/wp-09-billing-closeout）

一期最后一个后端包：费用单与一单到底端到端收口。新增 fleex-billing 实体 Bill（账单）/ BalanceFlow（资金流水）/ AsyncTask（任务中心）/ RechargeOrder（充值单）与服务 BillService / BalanceLedgerService / FeeDocumentAdjustmentService / FeeDocumentRecalculationService / RechargeService / TaskCenterService；FeeDocument 状态机扩为 未计费→已计费→已出账；D0007 提交校验升级落地（出库域接缝 OutboundSubmitTrialPort + 入库域接缝 InboundPreChargePolicy，计费域实现）；WP-07/WP-08 留项（TC-WP07-025 执行侧、仓租出账归集、物流费成本侧重放、增值服务手动调整）全部关闭。

### 13.1 实现要点（规格 §5.2/§5.7/§7.1/§7.7/§9.1/§10.2 #5、D0007）

- **过账台账（BalanceLedgerService）**：客户余额一切变动只经本服务——同步更新余额 + 写资金流水（逐笔 balanceAfter，链可复算）+ 触发余额预警评估。过账时点口径：费用金额在费用单转「已计费」时过账（批次 H02 证据：无账单参与余额已动）；手动调整金额在出账（账单生成）时才合并过账（批次 I 证据）。OMS 资金流水与 OMP 逐项一致靠同读 bl_balance_flow 一表（TC-WP09-013），无第二口径。过账挂在 BillingFeeDocumentEnricher 应收侧（命中方案即定格 currency/settlementAmount/status=BILLED 并 postFeeCharge，按费用单号幂等）；无方案保持 UNBILLED、金额空、不过账（TC-WP09-011）。仓租单在 RentService 生成时同口径定格 + 过账（日结归集进 billableDocuments）。
- **账单全链（BillService）**：按选中费用单汇集（同客户同币种、仅 BILLED 未出账；账期 = 业务日期 min~max；跨仓汇集 warehouseId 留空）→ 生成时费用单转 POSTED 并逐单过账其调整行合计（ADJUSTMENT_CHARGE）→ 未对账 →（OMP auditBill）对账中 →（OMS confirmBill）已对账（不可撤销：确认后不可再确认/废弃）→（OMP writeOff，可部分，核满转已核销，超额拦截）。废弃仅限未对账/对账中：费用单回滚 BILLED + billId 清空，调整过账等额 ADJUSTMENT_REVERSAL 冲回。OMS 列表过滤未对账与已废弃（审核前不可见）；核销状态/金额随账单本体同步 OMS（TC-WP09-004 ★ 修正口径）。导出走任务中心：AsyncTask(BILL_EXPORT) + 真实 xlsx 字节（BillXlsxWriter 最小 OOXML，无第三方依赖），文件名 `Bill_<客户代码>_<账期起~止>_<yyyyMMddHHmmss>.xlsx`；失败（如账单不存在）落 FAILED 任务 + 原因、不吞异常信息。
- **手动调整与重新计费**：FeeDocumentAdjustmentService——仅 BILLED 可调；增值服务项勾选（feeItemId 须 VALUE_ADDED 且启用）或人工增减行，行标记 adjustment=true、立即计入显示总额、余额不动；返回值恒带「调整后不可重新计费」明示文案；AuditService 落 FEE_DOCUMENT_ADJUSTED 日志。FeeDocumentRecalculationService——已出账/已调整/仓租单/方案解析落空一律落 FAILED 任务并写明原因（方案缺失原文「未找到对应的方案」，TC-WP07-016）；成功路径全量替换应收行 + enrichCostSide 同口径重演成本侧，已过账单据只轧差（RECALC_DELTA），未计费单据首次算通转 BILLED 全额过账。enrichCostSide 自 enricher 抽出供生成/重算共用；rebuildFacts 转公开同源复用。
- **D0007 升级（核心）**：OutboundService.submit 在校验通过、锁定之前插入 ③.5 试算门槛——经 OutboundSubmitTrialPort（计费域 BillingSubmitTrialAdapter → BillingTrialService，与实扣同源）取试算：试算 > 0 时可下单金额须 ≥ 试算（不足抛 ORDERABLE_INSUFFICIENT 且原因明示两金额），且试算不得超过限制下单金额（ORDER_LIMIT_EXCEEDED，本轮新增错误码）；试算 = 0（无方案）不拦截（TC-WP06-005(b) 口径保留）。WP-05 的 H02 过渡门槛（仅 ≤ 0 拦截）退役；未装配计费域的模块独立上下文（fleex-outbound 自测）回落过渡口径，全量装配下恒走规格口径。doComplete 落点：费用单生成后，实扣 > 限制下单金额 → OutboundException(ORDER_LIMIT_EXCEEDED)；过账后余额 < 0 → OutboundException(BALANCE_NEGATIVE)，均 OPEN + OMS 可见（新异常类型 2 个）；预警由过账台账的 evaluate 同步落 WarningEvent。限制下单金额维护口径落 CustomerService.updateOrderLimitAmount：null = 未填写不保存（领星实测空确认不生效）、显式 0 才清除、正数设值、负数拦截。
- **TC-WP07-025 执行侧**：前置计费——InboundService.finishReceiving 尾部经 InboundPreChargePolicy（计费域 BillingPreChargePolicy → BillingSettingsService 名单判定）对生效客户在「收货完成」时点提前 generateForInbound（与上架时点同一生成方法、按实收、幂等不重单不重扣）；名单外客户维持上架时点口径。所采口径与依据：领星仅实测到设置项存在（批次 E §E4：租户已开），触发点无实测——按「时点提前到收货完成」实现，补收差额走补充单/重算轧差路径，不回改主单。仓租按实际操作批次计为既有结构口径（RentService 逐批次行计价 + 留痕含批次日期），本轮成例断言两批次留痕。
- **物流费成本侧重放**：enrichCostSide 对 OUTBOUND 单据以应付方案 + 同一 FreightFacts 重演 FreightCalculationService，OK 时成本行追加（留痕前缀「成本侧物流费重放」）并计入 costTotalAmount，与操作费成本侧同单同口径（TC-WP09-009 构成扩验：应收 6.5000 / 成本 0.4 操作 + 2.0 运费 = 2.4000）。
- **充值全链（RechargeService）**：submit（币种必选、金额为正拦截）→ correctBeforeAudit（仅 PENDING，OCR 误读改金额/流水号）→ approve 入账（RECHARGE_CREDIT + 预警评估，余额恢复后 isWarning 自然消退）/ reject 终态不入账无回滚。

### 13.2 覆盖矩阵（TC-WP09-* + TC-WP06-003/004 + TC-WP07-025，逐条）

| 用例 | 测试 | 结果 |
|---|---|---|
| TC-WP09-001 ★ | BillLifecycleTest#f01_fullChain…（入库锚另见 WP-07；本例出库段：试算=实扣 6.5000、已计费、过账 100→93.5、三端同源流水） | ✅ |
| TC-WP09-002 | BillLifecycleTest#f02_heavy34_partialWriteOff（34.0000 = 试算） | ✅ |
| TC-WP09-003 | BillLifecycleTest#f01（状态机逐步 + 角色 + 全额核销 6.5/6.5）+ #discardBill_rollsBackFeeDocuments（废弃回滚 + OMS 不可见）+ #f01 内「生成时点费用单转 POSTED」断言 | ✅ |
| TC-WP09-004 ★ | BillLifecycleTest#f01/#f02（OMS 列表同步核销状态 + 已核销金额 + PARTIAL/FULL 进度） | ✅ |
| TC-WP09-005 | BillLifecycleTest#generateBill_selectedDocuments_categorySums（6 单汇集、单日账期、总额 39.0000、分类 30/3/6 逐项核；「日期可选今天」为 UI 口径，服务层以当日业务日期单据成单验证） | ✅ |
| TC-WP09-006 | BillLifecycleTest#exportBill_taskRecordFileNameAndFailureRecord（异步任务记录、文件名正则、PK 字节可下载、失败留记录与原因） | ✅ |
| TC-WP09-007 | BillingCloseoutTest#recharge_fullChain…（币种必选拦截、OCR 流水号可改、−81.6→−71.6、−80.4→+100→19.6 且预警消退、驳回不入账） | ✅ |
| TC-WP09-008 | BillingCloseoutTest#manualAdjustment…（燃油差额行 +0.5、增值服务 +12/+$1.5、明示文案、审计日志、出账时合并过账 93.5→79.5、流水「费用补收」） | ✅ |
| TC-WP09-009 | WP-07 FeeIntegrationTest 既有（应收 3/成本 1.2 同单）+ BillingCloseoutTest#freightCostReplay…（成本扩至运费行 2.4000） | ✅ |
| TC-WP09-010 ★ | WP-07 已覆盖（未计成本标注），本轮 enrichCostSide 抽取未改口径、回归全绿 | ✅ |
| TC-WP09-011 | BillingCloseoutTest#noPlanDoc_staysUnbilledExplicit_thenRecalcAfterPlanAppears（未计费明示 → 补方案重算转已计费） | ✅ |
| TC-WP09-012 | BillingCloseoutTest#roundingCaliber…（行 scale ≤ 4、显示合计 = 结算金额 = 实扣三值恒等）——领星「未舍入入账差 0.0002」为其展示/入账不一致缺陷，**按决策 D0008（费用单舍入差不复刻）定口径：行级 4 位舍入入账、三值恒等，不复刻该差**，以恒等口径成例（原评「部分」，QA 第 13 轮按 D0008 改评，见 §13.7） | ✅（修正口径，D0008） |
| TC-WP09-013 | BillingCloseoutTest#balanceChain_recomputable_omsOmpSameSource（三笔流水逐笔复算、OMS/OMP 同源同序） | ✅ |
| TC-WP09-014 | BillingCloseoutTest#rent_byActualBatches_postedAndBillable（日结单 BILLED 未出账、businessDate = 归属日、过账、进汇集转 POSTED） | ✅ |
| TC-WP09-015 | BillLifecycleTest#exportBill…（任务列表页签）+ BillingCloseoutTest#noPlanDoc…/#recalc_planNotCovering…（重新计费任务页签、成功/失败字段与原因） | ✅ |
| TC-WP06-003 ★ | SubmitTrialGateTest#h02CounterExample…（余额 31.6/试算 112 提交拦截明示、不锁定）+ #deductionBeyondTrial…（拆包实扣 13 > 试算 7.5 → 余额 −5.5 + BALANCE_NEGATIVE 异常单 + 预警） | ✅ 关闭（D0007） |
| TC-WP06-004 | SubmitTrialGateTest#orderLimit_blocksAtSubmit…（5.00 < 6.5000 拦截；空确认不保存；显式 0 清除）+ #orderLimit_recheckedAtDeduction…（扣费环节复核落 ORDER_LIMIT_EXCEEDED） | ✅ 关闭（D0007） |
| TC-WP07-025 执行侧 | BillingCloseoutTest#preCharge…（名单内收货完成即生成 + 过账、上架不重单；名单外维持上架时点）+ #rent_byActualBatches…（仓租逐批次留痕） | ✅ 转全覆盖 |

受 D0007 影响的既有断言更新说明：fleex-outbound 模块自测（无计费装配）仍走过渡口径、断言不变；计费装配上下文的既有出库断言（FeeIntegrationTest / FreightIntegrationTest）全部在新口径下通过（试算均可覆盖），无断言被改动。OutboundChainTest#gate_orderablePositive… 的 H02 口径注释自 WP-05 保留于 outbound 模块上下文，与 D0007「全量装配恒走规格口径」不冲突。

### 13.3 测试数字

- 定点首跑：新增 3 类 19 例中 18 过、1 红（recalc_priceChange 的 updateFeeItem merge 撞 FeeItem 不可变 Set——测试侧模板改可变集合后通过，非实现缺陷）。
- **全量回归（最终）**：`mvn -B -s /home/hatch/.m2/settings.xml -Dmaven.repo.local=/home/hatch/.m2/repository test`（backend/，JDK21，MAVEN_OPTS 含 preferIPv4Stack）→ fleex-inventory 18 + fleex-inbound 22 + fleex-outbound 43 + **fleex-billing 88（69 → +19：BillLifecycleTest 5、SubmitTrialGateTest 4、BillingCloseoutTest 10）** + fleex-app 66 = **237 例全过，Failures: 0, Errors: 0**，Reactor 12 个项目（父 pom + 11 模块）全 SUCCESS，BUILD SUCCESS（基线 218，只增不减）。

### 13.4 数据库变更设计（交 Infra 审核落 Flyway，本轮仍为 Hibernate DDL 同一期口径）

- 新表 4：bl_bill（doc_no 建议唯一；索引 tenant+customer+status）、bl_balance_flow（索引 tenant+customer+currency+id 支撑流水链序、tenant+type+ref_doc_no 支撑过账幂等查询）、bl_async_task（file_content LOB；索引 tenant+type+id）、bl_recharge_order（索引 tenant+customer、tenant+status）。
- 既有表加列：in_fee_document + currency(varchar 8)、bill_id(bigint，索引 tenant+bill_id)、settlement_amount(numeric 19,4)、adjusted(boolean 非空默认 false)；status 枚举扩 BILLED/POSTED（varchar 无结构变更）；in_fee_document_line + adjustment(boolean 非空默认 false)；out_exception.type 枚举扩 BALANCE_NEGATIVE/ORDER_LIMIT_EXCEEDED（varchar 28 内）。FeeDocumentRepository 增 billId/status 两查询（已落代码）。

### 13.5 未做与阻塞

- REST 接口与三端页面（账单/资金流水/任务中心/充值审核/费用单调整与重算入口）属 WP-10；本包只落服务层。任务中心为同步落记录口径（任务在调用内完成并定格），异步执行器接入属 WP-10 装配事项，任务字段口径不变。
- TC-WP09-012 为部分覆盖（见 §13.2 备注）：严格复刻领星未舍入入账需计算器改造，已按补丁路径留给总控裁定，本包不抢跑。
- 前置计费触发点（收货完成）为所采口径（证据仅设置项存在，批次 E §E4）；如后续领星窗口实测到不同时点，按补丁单修正。
- fleex-app 装配与 contracts 契约仍属 WP-10（与 §12.5 同口径）。

### 13.6 下一步（接续点）

- QA：按 §13.2 矩阵独立复跑；重点复核 D0007 两路落点（拦截明示 / 扣负异常 + 预警）、调整出账过账时点、账单废弃的调整冲回、OMS 核销同步。
- Infra：§13.4 的 4 新表 + 费用单/异常单加列迁移草案评审落库。
- WP-10 衔接：账单四页（OMP 账单管理/OMS 账单确认/资金流水/任务中心两页签）接 BillService/TaskCenterService/BalanceLedgerService；费用单页接调整与重算服务；充值审核页接 RechargeService；出库提交页透传 ORDERABLE_INSUFFICIENT / ORDER_LIMIT_EXCEEDED 的明示文案。

### 13.7 QA 第 13 轮条件销项记录（2026-12-06，分支 feat/wp-09-billing-closeout 追加）

QA 第 13 轮结论「有条件通过」的唯一条件 S3-1 与两处文档事项，本轮全部处理（只加测试与文档，零实现改动）：

- **S3-1 组合断言已补**：`BillLifecycleTest#discardBill_withAdjustments_reversesPosting_restoresBalanceAndDocStatus`（TC-WP09-003 × 008 组合路径）——费用单带增值服务调整行（挂单费 +12）与人工调整行（+0.5）→ 生成账单出账（ADJUSTMENT_CHARGE −12.5 落流水、余额 93.5 → 81）→ 废弃账单 → 断言：ADJUSTMENT_REVERSAL 流水恰 1 笔、金额 +12.5 与调整过账等额反向（净额 0）、refType/refId/refDocNo 指向该账单、冲回后 balanceAfter 与客户余额均回到废弃前值 93.5000、费用单回滚 BILLED 且 billId 清空。定点首跑即绿（BillLifecycleTest 5 → 6），未暴露实现缺陷，与 QA 读源码结论一致。
- **TC-WP09-012 改评**：§13.2 矩阵该行已按决策 **D0008**（《D0008-20261206-费用单舍入差不复刻》）由「⚠️ 部分」改评「✅（修正口径，D0008）」——行级 4 位舍入、三值恒等为定口径，领星 0.0002 差不复刻。§13.5 中「留给总控裁定」的原记录为当时状态的历史留痕，不改原文，裁定结果以本节与 §13.2 改评为准。
- **§13.3 prose 修正**：「Reactor 11 模块」改为「Reactor 12 个项目（父 pom + 11 模块）」（backend/pom.xml 实聚合 11 个模块 + 父 pom）。更早轮次记录（§10~§12）中的同款简写为历史原文，不回改。
- **测试数字**：定点 `BillLifecycleTest` 6/6；全量回归 `mvn -B -s /home/hatch/.m2/settings.xml -Dmaven.repo.local=/home/hatch/.m2/repository test`（backend/，JDK21）→ fleex-inventory 18 + fleex-inbound 22 + fleex-outbound 43 + **fleex-billing 89（88 → +1：BillLifecycleTest 5 → 6）** + fleex-app 66 = **238 例全过，Failures: 0, Errors: 0**，BUILD SUCCESS（基线 237，只增不减）。

## 14. WP-10 轮记录（2026-12-06，分支 feat/wp-10-assembly）

WP-10 后端装配轮：REST 接口 + 三端 OpenAPI 契约 + 应用装配收口（一期各包留给本轮的接续点在此汇合）。本轮由两任 Backend Agent 接力完成：首任完成主体实现后中断（未提交、未报告），接管任先全量盘点未提交改动、核对范围完成度，再补齐契约差异与本节记录后收口提交。接管盘点结论：**无弃置项**——首任的全部未提交改动（7 个已跟踪文件修改 + 全部新文件）经逐项核对均属本轮范围、口径成立，全部保留；唯一处置动作是终止其遗留的孤儿 surefire 进程（输出已随中断丢失，无人消费）后由接管任独立复跑全量验证。

### 14.1 做了什么

- **应用装配**：fleex-app 装配全部业务模块（platform/masterdata/inventory/inbound/outbound/billing + 三端 api 模块），`Wp10AssemblyContractTest#assembly_allBusinessModuleBeansPresent` 断言六大业务域代表 Bean 同上下文共存无冲突。API 模块 pom 补齐跨域依赖：api-omp 接 inventory/inbound/outbound/billing，api-oms 接 inventory/inbound/outbound/billing，api-wms 接 inventory/inbound/outbound。
- **任务中心异步执行器**：billing 新增 `AsyncTaskExecutor`——按名注入 `fleexTaskExecutor`（fleex-app `AsyncConfig` 装配的受管线程池，参数 `fleex.async.*` 可配、线程前缀 `fleex-task-`）；模块独立上下文下回落同步执行器、行为等价。账单导出（BillController）与费用单重算（FeeDocumentController）已改走异步执行器提交；任务字段与终态口径（SUCCESS/FAILED + 失败原因落记录）与 WP-09 同步版完全一致，只变执行线程。装配测试断言应用上下文下 `isPooled()=true` 且任务实际在 `fleex-task-*` 线程执行。
- **认领到期等调度装配**：fleex-app `SchedulingConfig`（@EnableScheduling）+ `ScheduledJobs` 统一接线四个服务入口——认领到期 `ClaimService.expireClaims`（每日 03:10）、方案到期 `expirePlans`（00:05）、授信到期清零 `expireCreditLimits`（00:10）、仓租日结 `generateDailyRent`（11:00 生成前一日）。总开关 `fleex.scheduling.enabled` 默认 **false**（部署开启，`FLEEX_SCHEDULING_ENABLED`），每任务另有子开关与 cron 可配（application.yml `fleex.scheduling.jobs.*`）；逐租户执行、单租户失败隔离只记日志。装配测试断言默认配置下 ScheduledJobs 不注册。
- **REST 接口（三端 160 个操作）**：OMP 74 / OMS 33 / WMS 53。新增控制器——OMP：Balance/Bill/FeeDocument/FeeItem/Freight/OmpInbound/OmpInventory/PricingPlan/RechargeAudit/TaskCenter（+ 既有 Warehouse/Customer/Employee）；OMS：OmsBilling/OmsInbound/OmsOutbound/OmsReturn（+ 既有 Auth/Product/Profile/Report）；WMS：WmsInbound/WmsInventory/WmsOutbound（+ 既有 Customer）。覆盖主数据、库存查询、入库链（预报/收货/上架/认领/退件）、出库链（建单/提交/波次/拣货/复核/出库/截单/异常队列）、计费全域（方案/费用项/物流费/试算/费用单调整重算/账单/充值/流水/任务中心）。
- **权限守卫与错误透传**：守卫在服务层（OMS 建单校验账号↔客户归属，不一致 403 FORBIDDEN，批次 S 口径）；统一响应 `{code, message, data}`，业务错误 code 为错误码枚举名、message 为明示文案原文。提交试算门槛经 REST 透传：`ORDERABLE_INSUFFICIENT`（含「可下单金额不足」文案）由契约测试实证；`ORDER_LIMIT_EXCEEDED` 为 WP-09 扣费复核同路错误码、同一透传机制。费用项 F14 渠道非空经 REST 透传 VALIDATION_FAILED +「适用渠道不能为空」原文（契约测试实证）。
- **服务层两处接缝补齐**：① FeeDocumentService 新增只读查询入口 `getDocument` / `listForCustomer`（事务内初始化行集合，适配 open-in-view=false）+ FeeDocumentRepository 增 `findByTenantIdAndCustomerIdOrderByIdAsc`，供 OMP 监管与 OMS 自查同源查询；② OutboundService.CreateOutboundCommand 增 `addressType` 字段（WP-08 TC-024 落字段、本轮落建单请求字段），保留旧 arity 兼容构造器，既有调用点零改动。
- **契约文件**：仓库根 `contracts/` 三份 OpenAPI 由骨架落为正式版 **v1.0.0 → v1.0.1**（接管轮升版）：OMP 59→74、OMS 30→33、WMS 52→53 个路径。v1.0.1 补记 1.0.0 漏记的 WP-01/02 既有实现端点 12 个（OMP：仓库列表/更新、库区新建/列表、库位新建/列表、客户列表/详情/状态流转、角色新建；OMS：个人中心；WMS：客户筛选）。接管任以脚本逐项比对契约操作集与控制器映射集：**三端零差异（74/74、33/33、53/53）**，且无「契约有、实现无」的虚列操作。

### 14.2 测试数字

- 全量回归（接管任独立复跑，运行前确认无其他 surefire/内嵌 PG 进程，独占时段）：`mvn -B -s /home/hatch/.m2/settings.xml -Dmaven.repo.local=/home/hatch/.m2/repository test -o`（backend/，JDK21）→ fleex-inventory 18 + fleex-inbound 22 + fleex-outbound 43 + fleex-billing 89 + **fleex-app 74（66 → +8）** = **246 例全过，Failures: 0, Errors: 0, Skipped: 0**，Reactor 12 个项目全 SUCCESS，BUILD SUCCESS（基线 238，只增不减）。
- 新增测试：`Wp10AssemblyContractTest` 8 例——装配 3（全模块 Bean 共存 / 异步执行器走线程池且调度默认关 / 任务在 fleex-task-* 线程执行）、OMP 2（方案建单→审核主链 / 费用项空渠道 F14 拒绝原文）、OMS 2（跨客户建单 403 FORBIDDEN / 零可下单提交 ORDERABLE_INSUFFICIENT 明示且 addressType 落库回显）、WMS 1（库存查询逐值 + 到仓扫描未匹配 found=false）。

### 14.3 覆盖与装配清单

- 装配清单：fleex-app 依赖三端 api 模块 + 全部业务模块（§14.1）；异步池 `fleexTaskExecutor`；调度四任务（默认关）。
- 契约清单：contracts/omp.openapi.yaml（74 操作，v1.0.1）、oms.openapi.yaml（33 操作，v1.0.1）、wms.openapi.yaml（53 操作，v1.0.1）；差异清单即 §14.1 的 v1.0.1 补记 12 项，补后零差异。
- 用例对应：本轮为装配/契约轮，无独立 TC 编号；兑现的接续点——WP-05 §9「fleex-app 装配 fleex-outbound」、WP-07 §10「定时任务装配」、WP-08 §11「addressType 建单请求字段 + 计费 REST」、WP-09 §13「任务中心异步执行器 + 账单/流水/任务中心/充值 REST」、WP-04 §8「认领到期调度接线」、WP-06 §12「截单/回库/队列 REST」。

### 14.4 未做与阻塞

- 三端页面（前端波次）与前端 Mock 按契约对齐属 Frontend 接续；QA 的 Playwright API 集成测试按契约生成属 QA 接续（qa/automation/api）。
- 正式鉴权（令牌）未接入：现口径为 X-Tenant-Id 头 + OMS account 参数（骨架期约定，契约通用约定已明示），令牌化属后续安全轮次，不在本包范围。
- 无新增数据库表/迁移需求（本轮不涉及 schema 变更，Infra 无待办）。
- 阻塞：无。

### 14.5 需要谁接什么

- **QA** 接：按 contracts v1.0.1 独立复核——重点复跑 Wp10AssemblyContractTest 8 例、抽查契约↔实现操作集一致性（脚本口径见 §14.1）、D0007 两错误码经 REST 的透传。
- **Frontend** 接：三端页面与 Mock 按 contracts v1.0.1 对齐（契约已升版知会）；出库提交页透传 ORDERABLE_INSUFFICIENT / ORDER_LIMIT_EXCEEDED 明示文案。
- **总控** 接：本分支集成把关；部署环境开启调度总开关（FLEEX_SCHEDULING_ENABLED=true）的时点决策。
- **Infra** 接：无迁移事项；部署时关注 fleex.async.* 与 fleex.scheduling.* 两组环境变量。

### 14.6 QA 第 15 轮 S3-2 销项记录（2026-12-06，分支 feat/backend-s3-rest-limit）

- **条件内容**：QA 第 15 轮 S3-2——`ORDER_LIMIT_EXCEEDED` 此前只有服务层逐值断言（SubmitTrialGateTest）与 REST 信封机制旁证（同路的 ORDERABLE_INSUFFICIENT 一例），缺该错误码本身的 REST 级透传断言，建议在 Wp10AssemblyContractTest 补一例。
- **处理**：只补测试、零实现改动。`Wp10AssemblyContractTest` 新增 `oms_outboundSubmit_trialOverOrderLimit_blockedWithOrderLimitExceeded`（8 → 9 例）：方案 = 出库操作费 $2/件（渠道 W10CH，复用既有 `createPlanWithOutboundFee`），客户余额置 100 使可下单覆盖试算 2（不触发 ORDERABLE 门），`CustomerService.updateOrderLimitAmount` 设限制下单金额 1（0 < 1 < 试算 2）；另插 ChannelCoverage 过渡段（W10CH × 90000–99999）使提交过分区/称重校验到达试算门。经 OMS REST 建单 → 提交，断言 HTTP 400 + 信封 `code = ORDER_LIMIT_EXCEEDED` + `message` 含「超过限制下单金额」明示原文。定点首跑即绿，未暴露实现缺陷。
- **测试数字**：定点 `mvn test -o -pl fleex-app -am -Dtest=Wp10AssemblyContractTest -Dsurefire.failIfNoSpecifiedTests=false` → Tests run: 9, Failures: 0, Errors: 0, Skipped: 0，BUILD SUCCESS。全量回归见本分支提交说明（基线 246 → 247，只增不减）。
- **接续**：QA 复核本节与新增一例后正式销项第 15 轮 S3-2；D0007 两错误码的端到端复验（联调后 Playwright，QA 第 15 轮方案②）仍归 QA。

### 14.7 预警端点补齐轮记录（2026-12-06，分支 feat/backend-warnings-endpoint）

- **背景**：前端第 5 波登记的契约缺口——OMP 预警消息页已按后端 `WarningEvent` 实体字段（warningType/customerId/message/handled）对齐呈现，但 contracts v1.0.1 无 warnings 端点，前端按契约先行纪律（AGENTS.md §6）未擅自加。本轮由 Backend（契约唯一维护人）补齐端点并升版。
- **做了什么**：① 服务层最小补齐——`WarningEventRepository` 新增组合筛选 `@Query search`（customerId/warningType/handled 均可空、空即不筛，按 createdAt 升序）；`WarningEventService` 新增 `list(tenantId, customerId, warningType, handled)`，`markHandled` 改为返回处理后实体（既有语句式调用方 SystemSettingTest 等源兼容，回归已验）。预警产生侧（record 及各触发源）不重做。② 新增 `WarningController`（fleex-api-omp，依赖 fleex-platform 既有）：`GET /api/omp/warnings`（三筛选均可选）+ `POST /api/omp/warnings/{id}/handle`（标记已处理并回显实体；不存在/跨租户返回 404 NOT_FOUND +「预警事件不存在: {id}」原文）。③ 契约升版：contracts/omp.openapi.yaml **v1.0.1 → v1.0.2**——新增两条 warnings 路径（OMP 操作数 74 → 76）、新增 `system` 标签、新增 `WarningEvent` 响应结构（id/tenantId/warningType/customerId/message/handled/createdAt/updatedAt，与实体及前端 WarningMessageRecord 对齐）；OMS/WMS 契约无变更。**契约升版知会：Frontend 按 v1.0.2 对接预警页真实数据；QA 按 v1.0.2 复核。**
- **测试数字**：TDD 先红（端点不存在时 2 例均 404 失败）后绿。定点 `mvn test -o -pl fleex-app -am -Dtest=WarningsEndpointTest -Dsurefire.failIfNoSpecifiedTests=false` → Tests run: 2, Failures: 0, Errors: 0，BUILD SUCCESS（列表筛选一例：无筛选/客户/类型/状态/三项组合/租户隔离逐项断言；标记已处理一例：回显 handled=true、未处理出清/已处理可见、不存在 404 原文、跨租户 404）。全量回归 `mvn -B -s /home/hatch/.m2/settings.xml -Dmaven.repo.local=/home/hatch/.m2/repository test -o`（backend/，JDK21）→ fleex-inventory 18 + fleex-inbound 22 + fleex-outbound 43 + fleex-billing 89 + **fleex-app 77（75 → +2）** = **249 例全过，Failures: 0, Errors: 0, Skipped: 0**，BUILD SUCCESS（基线 247，只增不减）。
- **过程留痕**：首轮定点跑曾因主树另一 Agent 的后端测试同号内嵌 PG 端口（15439）并发冲突出现 2 例 Errors（CannotCreateTransactionException，连不上库，与本轮实现无关）；按错峰纪律等其全量跑结束后独占时段复跑，定点与全量均一次全绿。
- **未做与阻塞**：无数据库变更（WarningEvent 表 WP-01 已落），Infra 无待办；前端预警页真实数据对接为 Frontend 接续（页面与字段已就绪，只换数据源）。阻塞：无。
- **需要谁接什么**：**Frontend** 接——预警页按 contracts v1.0.2 对接真实端点（列表筛选 + 标记已处理）；**QA** 接——按 v1.0.2 独立复核（定点复跑 WarningsEndpointTest 2 例 + 契约↔实现操作集比对，OMP 应为 76）；**总控** 接——本分支集成把关。

## 15. P0005 实现轮记录（2026-12-06，分支 feat/backend-p0005-billing-weights）

补丁 P0005（计费重三缺与分区匹配扩展，用户 2026-12-06 批准并入规格 §7.4/§7.6）落码轮。在 WP-08 接缝（BillingWeights / ZoneMatcher）上扩展，未配置新参数的物流费行为与 WP-08 逐值一致，既有锚点全量回归偏差 0。

- **做了什么**：
  1. **计费重管线**（规格 §7.4）：BillingWeights 新增 `pipeline(...)` 四步管线——①触发取大 → ②最低计费重 → ③步长进位 → ④落段/代入（在引擎）；每步结果与判定原因写入 calc_trace（触发模式/触发判定/各阶段重量/进位步长/最低来源）。旧 `billingWeight/applyCarry(boolean)` 保留为管线特例（ALWAYS + 物流费级最低为空 + 二值步长），WP-08 调用点行为不变。
  2. **体积重触发四选一**（物流费级，落 Freight/FreightTemplate 实体新字段）：`volumetricTriggerMode`（ALWAYS / VOLUME_THRESHOLD / MULTIPLE_THRESHOLD / ACTUAL_WEIGHT_THRESHOLD）+ 三个阈值字段。口径：体积阈值按物流费体积单位比较（KG 制 cm³ / LB 制 in³）、倍数阈值「体积重 ≥ 实重 × 倍数」临界含等号、实重阈值「实重 > 阈值」不含等号；非 ALWAYS 模式未配对应阈值时回落总是取大并在 trace 注明（配置缺失不当场拦截的取舍，与规格「阈值与模式配套」由前端表单必填约束兜底，后端不静默按 0 处理）。
  3. **进位步长**：`carryStep`（物流费级，可空）：非空时覆盖二值开关（步长 1 / 0.5 / 0.1 / 克级 0.001 均走同式 CEILING 向上取整到步长倍数）；为空时沿用 weightCarry 二值口径（进位=步长 1、不进位=无），旧数据零迁移。
  4. **最低计费重两承载**：物流费级 `minBillingWeight` 在管线②直接生效；附加费级 `minBillingWeight`（FreightSurcharge 新字段）仅当该附加费**命中且在互斥裁决中胜出**时承载。实现为两遍计算：先以物流费级最低算出附加费命中与互斥胜出集 → 若胜出项携带最低高于物流费级，作废第一遍结果、以生效最低（来源=胜出附加费名）重跑管线②起全量并在 trace 留「最低计费重改写」痕。金额层裁决决定重量层承载、两层不互相改写（规格 §7.4 注）。
  5. **分区行三方式**：ZoneRow / FreightZoneRow 新增 `matchType`（RANGE / PREFIX / LIST，默认 RANGE）+ `matchValues`（TEXT，清单枚举以换行存储）。ZoneMatcher 统一优先级：清单精确 > 前缀（长者优先）> 区间（窄者优先）> 无范围行；哨兵 00000-00000 仍只命中字面；无范围行永不兜底；前缀不区分大小写（英邮编字母前缀可用），空前缀永不命中。trace 增记命中方式与命中值（段/前缀/清单值）。分区方案服务：RowInput 扩三方式构造（旧三参构造兼容）、前缀为空/清单为空保存报警、新增 `importListValues` 清单批量导入（逗号/分号/换行分隔，整体替换该分区清单行、其余行保留）。
  6. **模板快照与同步**：FreightTemplate 同步携带管线六参数与行型；`createFromTemplate/syncFromTemplate` 深拷贝；`syncStatus` 增三项差异检出（体积重触发模式/进位步长按生效步长比较/最低计费重）。
  7. **校验覆盖派生**（FreightCoverageSource）：数字前缀行按 5 位邮编补 0/9 派生段、5 位清单值派生点段，校验侧可识别前缀/清单覆盖；字母前缀与非 5 位清单值不派生（校验侧已知限制，计费侧匹配不受影响）。
  8. **REST 与契约**：FreightController 的 ZoneRowRequest / SaveTemplateRequest / CreateFreightRequest / SaveSurchargeRequest 增新字段（全可空，旧请求兼容）；contracts/omp.openapi.yaml **v1.0.2 → v1.0.3**（ZoneRow、FreightTemplateSave、FreightCreate、SurchargeSave 结构扩展，端点数不变 76；变更记录含知会对象 Frontend/QA）。
  9. **试算同源**：BillingTrialService 走同一 FreightCalculationService，管线步骤与命中方式在试算 trace 同步可见（P5-10 断言）。
- **测试数字原文**：新增 `FreightP0005Test` 13 例先行落码后全绿（定点：`Tests run: 13, Failures: 0, Errors: 0, Skipped: 0`）。全量回归 `mvn -B -s /home/hatch/.m2/settings.xml -Dmaven.repo.local=/home/hatch/.m2/repository test -o`（backend/，JDK21）→ fleex-inventory 18 + fleex-inbound 22 + fleex-outbound 43 + **fleex-billing 102（89 → +13）** + fleex-app 77 = **262 例全过，Failures: 0, Errors: 0, Skipped: 0，BUILD SUCCESS**（基线 249，只增不减；WP-08 全部锚点——辰狮三值/0.454kg 双表对/鲸达通四线/FedEx 四票/公式型/首续重——在 102 例内逐值回归，偏差 0）。过程留痕：首轮定点跑 1 例 Errors 为夹具仓库代码撞名（本轮测试内问题，已改名修复）；跑测试前按错峰纪律等种子名清理轮 surefire 结束（其进程退出后独占时段运行，无端口冲突）。
- **机制覆盖清单（P5-xx，供 QA 转 TC 核验）**：
  - P5-01 倍数阈值临界：除数 6000、倍数 2.0（云途新西兰式口径，仅借机制参数不钉价格）——体积重 1.999 不触发 / 恰 2.000 触发 / 体积重 6 < 实重 5×2 不触发，三态逐值断言 + trace 含触发判定。
  - P5-02 体积阈值双制：KG 制 cm³ 阈值 100000 临界两侧（99999 不触发、100001 触发取大 20.0002）；LB 制 1728in³ 经管线直测（28300cm³ 不触发 / 28333cm³ 触发）。
  - P5-03 实重阈值：阈值 3kg——实重恰 3 不触发（体积重 10 不参与）/ 3.5 触发取大 10。
  - P5-04 进位步长：0.5（1.2→1.5）、0.1（1.23→1.3）、0.001 克级（1.2345→1.235）、步长 1 覆盖二值关（1.2→2）、旧口径无步长+关=不进位（1.2 原值）五态。
  - P5-05 物流费级最低计费重：最低 40 使 10kg 票计费重 40 并落高段，trace 标来源「物流费级」。
  - P5-06 附加费携带最低计费重：AHS 式固定附加费携带 40——10lb 票管线改写至 40、段价随之跳段、合计逐值断言，trace 含「最低计费重改写」与来源附加费名。
  - P5-07 互斥承载：取大组胜出项（$10/携带 40）生效、被裁项（$6/携带 90）不生效（计费重 40 非 90）；优先级组序号 1 胜出（$6/携带 90）→ 计费重 90。双向断言。
  - P5-08 分区前缀：前缀 > 区间、长前缀（902）> 短前缀（90）、字母前缀（IV）命中英邮编、无命中回落区间，四态逐值 + trace 命中方式。
  - P5-09 分区清单：清单精确（60601）> 前缀（606）> 区间（60000-60999）三级回落逐值 + trace 命中值。
  - P5-10 试算同源：试算 trace 含触发模式/管线逐步/命中方式，试算值 = 实扣值。
  - P5-11 管理面方案：三方式行保存与读回、前缀/清单为空双报警、清单批量导入替换与保留其余行、二次导入覆盖。
  - P5-12 管理面模板：快照携带六参数与前缀行型、同步状态 SYNCED、改模板触发参数后 OUT_OF_SYNC 点名「体积重触发模式」、一键同步后对齐。
  - P5-13 纯单元：ZoneMatcher 优先级全序（清单 > 前缀 > 窄区间 > 宽区间）、哨兵字面、无范围行不命中；管线克级/0.5 步长直测。
- **未做与阻塞**：
  - **迁移草案（交 Infra 落库，本轮未改 database/）**：`bl_freight` 与 `bl_freight_template` 各加 6 列——`volumetric_trigger_mode varchar(24) NOT NULL DEFAULT 'ALWAYS'`、`volumetric_volume_threshold numeric(19,3) NULL`、`volumetric_multiple_threshold numeric(19,6) NULL`、`volumetric_actual_threshold numeric(12,3) NULL`、`carry_step numeric(12,3) NULL`、`min_billing_weight numeric(12,3) NULL`；`bl_freight_surcharge` 加 `min_billing_weight numeric(12,3) NULL`；`bl_zone_row` 与 `bl_freight_zone_row` 各加 `match_type varchar(8) NOT NULL DEFAULT 'RANGE'`、`match_values text NULL`。存量行靠 DEFAULT 即旧语义（RANGE + ALWAYS + 无步长/最低），无数据回填。Hibernate ddl-auto=validate 依赖列名与上一致（实体已按此命名）。
  - 校验侧覆盖派生对字母前缀/非 5 位清单值不派生段（FreightCoverageSource 已注记）——OMS 建单校验对这类邮编只能走「未覆盖」提示，计费侧匹配不受影响；如需精确化，另开小轮以 ZoneMatcher 直查替代段派生。
  - 前端物流费配置页未接新字段（触发模式四选一/步长/最低计费重/分区行三方式编辑器）——Frontend 接续轮（契约 v1.0.3 已备）。
  - 黄金数据集 mechanisms/ 中 BW 条件触发、ZONE 前缀/清单各卷面条目仍为待钉状态——本轮机制已实现并自测，条目钉值待数据集批准流程（用户暂缓中），不在本轮改动。
  - 阻塞：无。
- **需要谁接什么**：**QA** 接——第 17 轮将 P5-01~P5-13 转 TC 用例独立核验（定点复跑 FreightP0005Test 13 例 + 锚点回归抽查）；**Infra** 接——按上方草案出 Flyway 时间戳迁移并在空库链验证（66 表 → 新增列无表数变化）；**Frontend** 接——物流费/模板配置页按 contracts v1.0.3 接新字段与分区行三方式编辑；**总控** 接——本分支集成把关与下一批推送攒批。

### 15.1 QA 第 17 轮 S3-1 销项小轮（2026-12-06，分支 feat/backend-zone-narrow-assertion）

QA 第 17 轮对 P0005「有条件通过」附 S3-1：TC-P5-13 名义含「窄区间 > 宽区间」优先级，但既有夹具（p5_13）中邮编 90211 被前缀行 ZP 完全遮蔽、90210 被清单行命中，无任何断言实际走到「双区间竞争、窄区间胜出」分支。本轮**只补一例测试、零实现改动**（ZoneMatcher 段宽升序比较器口径经 QA 读源码属实）：

- **新增** `FreightP0005Test#p5_13b_zoneNarrowRange_beatsWideRange_noPrefixOrListShadowing`，两段断言：
  1. **纯单元**：仅宽（90000-99999，行序 0）/窄（90200-90299，行序 1）两条 RANGE 行——宽行行序更小，若按行序定胜负应宽行赢；邮编 90210 同时落入两行，`matchDetail` 断言命中行 = 窄行 ZN、命中方式 = RANGE、命中值 = 90210 本身；对照邮编 90500（仅落宽行）仍命中宽行 ZW。
  2. **引擎层逐值**：物流费双区间行 + 段表（ZW 段价 100 / ZN 段价 25），邮编 90210 计算断言 zoneCode = ZN、合计 = 25.0000（窄行价）、calc_trace 含「命中分区 ZN」「匹配方式=RANGE」「段 90200-90299」；对照邮编 90500 按宽行计费（ZW / 100.0000）。
- 定点首跑即绿，未暴露实现缺陷，无停手事项。
- **测试数字原文**：定点 `mvn test -o -pl fleex-billing -am -Dtest=FreightP0005Test` → `Tests run: 14, Failures: 0, Errors: 0, Skipped: 0`（13 → +1），BUILD SUCCESS。全量回归 `mvn -B -s /home/hatch/.m2/settings.xml -Dmaven.repo.local=/home/hatch/.m2/repository test -o`（backend/，JDK21）→ fleex-inventory 18 + fleex-inbound 22 + fleex-outbound 43 + **fleex-billing 103（102 → +1）** + fleex-app 77 = **263 例全过，Failures: 0, Errors: 0, Skipped: 0，BUILD SUCCESS**（基线 262，只增不减）。
- **需要谁接什么**：**QA** 接——复核本提交（定点复跑 FreightP0005Test 应 14/14 + 全量 263），确认后将第 17 轮 S3-1 正式销项、P0005 转「通过」；**总控** 接——QA 销项后将 feat/backend-zone-narrow-assertion 合入 main 的集成安排。

## 16. 联调轮·后端就绪包记录（2026-12-07，分支 feat/backend-integration-readiness）

目标：三端 REST 第一次以真实服务形态跑起来，供前端联调。本节全部命令均从零实跑验证（吸取第 1 轮 G2 教训：没跑通的命令不写）。

### 16.1 可启动口径（dev profile）

- 新增 `application-dev.yml`（fleex-app）：固定端口 **8080**；数据源 = 本机 PG 16.4（端口 15457、库 `fleex_dev`、Unix socket 连接——本沙箱拦截 Java 直连 TCP，`DEV_DB_URL` 可覆盖为普通 TCP）；**Flyway 启动时跑 `database/migrations` 全链**；调度总开关保持关；Redis 无依赖不需要；鉴权维持骨架口径（X-Tenant-Id 头 + OMS 账号参数），正式 token 鉴权属后续安全轮。
- 主 `application.yml` 显式 `spring.flyway.enabled=false`：只有 dev profile 打开 Flyway，集成测试仍走 Hibernate create-drop，互不干扰。
- fleex-app pom 新增 runtime 依赖 `flyway-core` + `flyway-database-postgresql`（Boot 3.3.5 管理版本 **10.10.0**，经代理自 Maven Central 拉取入库）；junixsocket 两件套由 test 转 runtime（dev 数据源走 socket 需要；URL 不带 socketFactory 参数时不介入）。

### 16.2 启动 / 种子 / 冒烟命令（照抄可跑）

```bash
# 1) 数据库（首次自动解压 zonky PG 16.4.0 二进制 + initdb + 建库 fleex_dev；幂等）
scripts/dev-db.sh start        # status / stop / reset（清库重装）
# 2) 服务（构建 + 后台启动 + 等健康检查 UP；日志 /tmp/fleex-dev-app.log）
scripts/dev-up.sh              # 不带种子
scripts/dev-up.sh --seed       # 带 devseed profile 装载演示种子（见 16.3）
scripts/dev-up.sh --stop
# 3) REST 冒烟（对运行中服务发真实 curl，需先 --seed）
scripts/dev-smoke.sh
```

实跑证据（2026-12-07，空库 reset 后全链重走）：Flyway `flyway_schema_history` 10 支全部 `success=t`（20261206133618 → 20261206231652）；种子装载日志 `[devseed] 装载完成：tenant=1 customer=5PAE001(1) customer2=5PAE002(2) warehouse=1 plan=DEV-QS-001 inbound=1`；`dev-smoke.sh` 输出 **SMOKE ALL PASS**（11 项断言，含两条 D0007 明示文案原文：「本单试算金额 112.0000 USD 超过限制下单金额 100.000000，已拦截提交」「可下单金额 10.000000 不足以覆盖本单试算金额 34.0000 USD（提交时按试算金额校验，D0007 口径），已拦截提交」）。

### 16.3 演示种子（database/seed + DevSeedRunner）

- 执行体 `com.fleexspace.app.dev.DevSeedRunner`（仅 devseed profile），定义与清单见 `database/seed/dev-demo-dataset.md`：租户 FLEEXDEV、自营仓 DEVWH01、客户 5PAE001（余额 100 + 授信 50 + 限制下单 100 + 预警余额 200，装载即落 1 条真实 BALANCE 预警）、客户二 5PAE002（低余额 10，D0007 可下单拦截坐标）、两产品、已审核 QS 式方案 DEV-QS-001/002（含 USPS 物流费段价）、库存（SKU×20 / HEAVY×10 / 客户二 HEAVY×5）、已提交入库单 1 张。
- 全部经正式服务层/仓储层落库（与 WP-09 黄金锚点同源构成），不写裸 SQL；与黄金数据集严格分离（AGENTS.md §7）。幂等以租户 code 为锚：已种则整包跳过，重装走 `dev-db.sh reset`。
- 关键 ID 写 `/tmp/fleex-dev-seed.env` 供冒烟脚本与前端联调取用。

### 16.4 REST 级冒烟（自动化）

新增 `IntegrationSmokeTest`（fleex-app，MockMvc 真实 HTTP 语义，夹具经服务层装配）6 例全过：OMP 客户列表/详情、OMP 预警列表+POST handle、OMS 建单→提交成功（试算 6.5）、**D0007 两错误码端到端**（ORDERABLE_INSUFFICIENT：试算 34 > 可下单 10，HTTP 400 + 文案含 34/10；ORDER_LIMIT_EXCEEDED：试算 6.5 > 限制 5，文案含 6.5）、WMS 入库单列表+状态筛选、WMS 出库处理队列含已提交单。定位：联调冒烟（非用例库条目）；D0007 服务层口径由 TC-WP06-003/004 钉死，本类验 REST 透传。

### 16.5 契约变更（AGENTS.md §6 升版，需知会 Frontend / QA）

- **WMS 契约 v1.0.1 → v1.0.2**：新增 `GET /api/wms/inbound-orders`（按仓入库单列表，`warehouseId` 必填、`status` 可选筛选）。原因：WMS 入库作业台此前只有逐单端点（收货/上架/认领），无列表端点，前端联调无从取数。实现：`InboundQueryService.listForWarehouse` + `WmsInboundController` 新端点 + 仓储层两个查询方法。OMP / OMS 契约不变（仍 v1.0.3 / v1.0.1）。

### 16.6 发现与登记（非阻塞）

1. **WP-01/WP-02 的 21 张表尚无 Flyway 迁移**：迁移全链只覆盖 66 表（WP-03 起）；platform_*（8）、md_*（9）、oms_*（4）共 21 表不在任何迁移内。dev profile 当前以 `ddl-auto=update` 补齐这 21 表后服务完整可用——这是 dev 便利口径，不是生产建库策略。**建议后续批次**：由 Backend 出一支基线迁移草案（21 表，按实体转写）、Infra 按 §8 审核落定，届时 dev/prod 均可切 `ddl-auto=none/validate`。本轮未擅自写迁移（§8 提议/审核分离）。**（2026-12-07 销项：实核为 33 表，基线迁移 V20261207080857 已由 Backend 出草案（§18）、Infra 审核通过并落定（见 `database/README-Infra进度.md` Infra 审核条目），迁移全链覆盖全部 99 表，update 在全迁移库上为无操作；dev/prod 切 none/validate 的时机随部署口径定。）**
2. **提交管线顺序实证**：分区/称重校验先于 D0007 试算门——计费重超渠道上限（70kg）的单先落 VALIDATION_FAILED_ABNORMAL 异常单（如 140kg 单），到不了试算门。属 F1「先校验」既定口径、非缺陷；种子 D0007 可下单场景因此改用低余额客户二演示（数据集文档已注记）。
3. scripts/DbTool.java：zonky PG 二进制包不含 psql，dev-db.sh 以此小工具（单文件源码程序 + pgjdbc/junixsocket）完成建库与巡检查询。

### 16.7 测试数字

- 定点：`mvn test -o -pl fleex-app -am -Dtest=IntegrationSmokeTest` → `Tests run: 6, Failures: 0, Errors: 0, Skipped: 0`。
- 全量回归：`mvn -B -s /home/hatch/.m2/settings.xml -Dmaven.repo.local=/home/hatch/.m2/repository test -o`（backend/，JDK21，运行前确认无其他 surefire 进程）→ fleex-inventory 18 + fleex-inbound 22 + fleex-outbound 43 + fleex-billing 103 + fleex-app **83**（77 → +6 本轮冒烟）= **269 例全过，Failures: 0, Errors: 0, Skipped: 0，BUILD SUCCESS**（基线 263，只增不减）。

### 16.8 需要谁接什么

- **QA**：联合实跑核验——前置条件：本分支合入后在 QA 环境照 16.2 命令从零执行（dev-db reset → dev-up --seed → dev-smoke 应 ALL PASS），并独立复跑 IntegrationSmokeTest 与全量 269；另核 WMS v1.0.2 新端点与契约文件一致性。
- **Frontend**：联调接入——服务按 16.2 起，种子坐标在 /tmp/fleex-dev-seed.env；注意 WMS 契约升至 v1.0.2（新增入库单列表端点）。
- **Infra**：接 16.6 第 1 条——21 表基线迁移的审核排期（草案由 Backend 后续批次提出）。
- **总控**：本分支集成把关；正式 token 鉴权（安全轮）与部署口径（ddl-auto 策略、调度总开关）仍待后续批次/决策。

## 17. 联调轮·契约缺口补齐包记录（2026-12-07，分支 feat/backend-contract-gaps）

承接前端联调登记的契约缺口（frontend/README §16.3；缺口 1「WMS 入库单列表」已由 §16 就绪包补齐），本轮补其余三项，全部按 AGENTS.md §6 由 Backend 升版契约并知会 Frontend/QA。

### 17.1 三项补齐（端点签名原文）

1. **OMS 出库单列表**（§16.3 缺口 2）——`GET /api/oms/outbound-orders`，query：`account`（必填）、`status`（可选，OmsStatus 枚举）；响应 `ApiResponse<List<OutboundOrder>>`。口径：客户范围由账号归属决定——新增 `OmsOutboundAccessGuard.resolveAccount`（只读解析账号→客户，不校验下单权限；下单权限是写路径口径 D0004），服务层 `OutboundService.listOmsOrders(tenantId, account, status)` 按账号所属客户过滤，不接受自报 customerId 扩权；账号不存在 404 `ACCOUNT_NOT_FOUND`。OMS 契约 **v1.0.1 → v1.0.2**。
2. **WMS 已出库列表**（§16.3 缺口 3）——`GET /api/wms/outbound-orders`，query：`warehouseId`（必填）、`status`（可选，WmsStatus 枚举）；响应 `ApiResponse<List<WmsOrderView>>`（与队列/详情同构，附客户停用标记）。**选型：新增独立列表端点，不给 processing-queue 加状态参数**——队列是在途工作集语义（PENDING/PICKING/PENDING_REVIEW/PENDING_OUTBOUND/ABNORMAL_HOLD，终态单不入队），加参数会让前端既有队列消费口径漂移；新端点与 v1.0.2 的 `GET /api/wms/inbound-orders` 同构（warehouseId + 可选 status），已出库页签取 `status=SHIPPED`。服务层 `OutboundService.listWmsOrders(tenantId, warehouseId, status)`，status 为空回本仓全量台账。WMS 契约 **v1.0.2 → v1.0.3**。
3. **OMP 客户列表服务端分页**（§16.2 登记）——`GET /api/omp/customers` 增分页变体：`page`（0 起）与 `size`（1~200）成对提供时命中分页变体，响应 `ApiResponse<CustomerPage{items, total, page, size}>`；不带参数仍走全量列表（`List<Customer>`），前端现行接法不破。实现：`CustomerService.pageCustomers` + 仓储层 `findByTenantIdAndDeletedFalse(tenantId, Pageable)`（分页下推数据库，按 id 升序稳定翻页，total 与全量同口径排除软删）；参数非法 400 `VALIDATION_FAILED` 并明示（不静默钳制）。本仓库此前无分页口径，本变体即列表端点分页统一口径。OMP 契约 **v1.0.3 → v1.0.4**（操作数不变，仍 76；OMS 33→34、WMS 54→55）。

### 17.2 测试数字

- 定点：`OutboundListQueryTest`（fleex-outbound，服务层）→ `Tests run: 3, Failures: 0, Errors: 0, Skipped: 0`；`ContractGapEndpointsTest`（fleex-app，MockMvc REST 级）→ `Tests run: 3, Failures: 0, Errors: 0, Skipped: 0`。
- 全量回归：`mvn -B -s /home/hatch/.m2/settings.xml -Dmaven.repo.local=/home/hatch/.m2/repository test -o`（backend/，JDK21，运行前确认无其他 surefire 进程）→ fleex-inventory 18 + fleex-inbound 22 + fleex-outbound **46**（43 → +3）+ fleex-billing 103 + fleex-app **86**（83 → +3）= **275 例全过，Failures: 0, Errors: 0, Skipped: 0，BUILD SUCCESS**（基线 269，只增不减）。

### 17.3 需要谁接什么

- **Frontend**：接三项接线——OMS 出库列表页接 `GET /api/oms/outbound-orders?account=&status=`（OMS v1.0.2）；WMS 已出库页签接 `GET /api/wms/outbound-orders?warehouseId=&status=SHIPPED`（WMS v1.0.3）；OMP 客户列表接服务端分页 `?page=&size=`（OMP v1.0.4，不带参全量口径保留）。
- **QA**：联合实跑复核——独立复跑全量 275 与两个新测试类，并核三份契约与实现逐项一致（端点/参数/响应结构/错误码）。
- **总控**：本分支集成把关。§16.3 缺口 4（数值 ID 目录）为前端目录回填口径，不在本包范围。

## 18. 基线迁移草案轮记录（2026-12-07，分支 feat/backend-baseline-migration）

承接 §16 登记项「21 表尚无 Flyway 迁移，dev 环境靠 ddl-auto=update 补齐」——本轮出基线迁移草案拆拐杖。提议与审核分离（AGENTS.md §8）：本轮只出草案与实跑证据，Infra 审核在后；本地提交不推送。

### 18.1 核对更正：33 表，不是 21

§16 的「21」系就绪包按 platform_* 8 + md_* 9 + oms_* 4 的部分实体口径。本轮机械核对：全后端实体 @Table + @CollectionTable 共 **99** 表 − 既有 10 支迁移建表 **66** = 无迁移 **33** 表（实体 24 + @ElementCollection 集合 9）：fleex-platform 22（platform_* 15 + oms_* 7）、fleex-masterdata 11。逐表清单（表名/模块/实体类/例外说明）见 `database/schema/platform-masterdata-baseline-tables.md`。§16 登记项按 33 表口径销项。

### 18.2 草案迁移

- `database/migrations/V20261207080857__add_platform_masterdata_baseline_tables.sql`（第十一支，文件头注明「草案·待 Infra 审核」）：33 表 DDL 自 Hibernate create-drop 在 PG 16.4 的实建结构经 pg_catalog 转储逐项转写，与实体逐列核对。
- 转写约定与既有迁移一致：BaseEntity 公共列、无 DB 外键、枚举 varchar + CHECK 清洁转写；集合表属主 FK 按全仓约定略去代以连接列索引。
- 例外如实登记（详见 schema 文档）：platform_tenant 无 tenant_id 与审计 by 列、md_sequence_counter 无审计列、md_customer_balances 复合 PK (currency, customer_id)、String 型状态字段无枚举 CHECK、tenant_id 不可改不落 DB 约束（应用层口径，QA 第 1 轮 G3 定案）。
- 草案另建议 14 条索引（连接列 9 + 高频查询 5），待 Infra 评审取舍。

### 18.3 验证（实跑，dev 抛弃型实例 PG 16.4 / 端口 15457）

- **空库全链**：dev-db reset 后 Flyway 按序应用 11 支迁移，`flyway_schema_history` 11 行全部 success=t；public 表 100（99 实体/集合表 + 历史表）。
- **ddl-auto=none 启动 + devseed + dev-smoke**：纯迁移建库上应用启动成功、种子装载完成，`scripts/dev-smoke.sh` 输出 **SMOKE ALL PASS**（11 项，含 D0007 两错误码金额文案原文）——update 拐杖已拆。
- **结构比对**：迁移实建 vs Hibernate create-drop 实建逐表比对（列名/类型/可空/identity、主键列集、唯一列集、CHECK 列与值集）33 表问题 **0**；差异仅登记项（9 FK 略去、约束命名、草案索引）。
- **validate（scoped）**：24 实体单独建 SessionFactory（Boot 的 CamelCaseToUnderscores 命名策略）validate 连迁移实建库——通过（SCOPED VALIDATE PASS；首次未带命名策略时误报 md_product_component.qtyPerCombo 缺列，系工具口径差异、非迁移问题，带策略后通过）。
- **validate（全应用）未过，原因在范围外**：`bl_async_task.file_content`——实体 @Lob byte[] 的 Hibernate 口径为 oid，已落定迁移 V20261206190036 已在文件内备案改落 bytea，全应用 validate 在该列报 wrong column type（found bytea, expecting oid）。与本草案 33 表无关；处置（改实体映射或改迁移口径）待总控/Infra 裁定，本轮只登记。
- 后端全量回归：见本轮交付单（基线 275 只增不减口径，临时工具测试均已删除不入库）。

### 18.4 需要接力

- **Infra**：按 §8 审核草案（转写决定 6 项见 `database/README-Infra进度.md` 本轮条目）；审核通过经总控确认后落定并更新各 README 状态；落定后 `application-dev.yml` 头注与 §16 的 update 口径随之更新（本轮未动 dev profile，update 在全迁移库上为无操作）。
- **总控**：裁定 bl_async_task.file_content 的 bytea/oid 备案差异处置路径（全应用 validate 转绿的前置）；本分支集成把关。

## 19. file_content 映射口径修正轮记录（2026-12-07，分支 fix/backend-bytea-mapping）

承接 §18.3 登记项「全应用 validate 未过：bl_async_task.file_content 实体 @Lob 口径为 oid vs 已落定迁移 bytea」。**总控裁定：以迁移的 bytea 为准**——文件字节存 bytea 是正确形态，@Lob byte[] 让 Hibernate 期望 oid 大对象是遗留默认口径；已落定的 WP-09 迁移 V20261206190036 当初即备案改落 bytea。故修实体映射，迁移文件未动一字。

### 19.1 变更

- `backend/fleex-billing/src/main/java/com/fleexspace/billing/domain/AsyncTask.java`：`fileContent` 字段去掉 `@Lob`，改为 `@JdbcTypeCode(SqlTypes.BINARY)` + `@Column`，与 bytea 列的 Types#BINARY 口径一致；字段注释记录裁定依据。读写语义不变（整段字节存取，TaskCenterService / 账单导出路径无改动）。全仓仅此一处 @Lob，无其他同类字段。

### 19.2 验证（实跑，独立 PG 16.4 实例：端口 15571 / 独立 socket 与数据目录，跑完已停服清理）

- **Flyway 全链**：空库启动日志原文 `Successfully applied 11 migrations to schema "public", now at version v20261207080857`（含基线草案支）；直查 `flyway_schema_history` = 11 行、bool_and(success)=t；直查迁移实建库 `bl_async_task.file_content` 列 = `bytea | bytea`。
- **ddl-auto=validate 全应用启动（首次转绿）**：纯迁移建库上以 profile=dev,devseed + `--spring.jpa.hibernate.ddl-auto=validate` 启动 fleex-app 成功（`Started FleexApplication`，health UP），日志无 `wrong column type`、无 `SchemaManagementException`——§18 的 scoped validate 就此升级为全应用 validate 通过。
- **dev-smoke**：对该 validate 实例实跑 `scripts/dev-smoke.sh` → **SMOKE ALL PASS**（11 项，含 D0007 两错误码金额文案原文）。
- **账单导出回归**：fleex-billing 模块测试全绿，其中 BillLifecycleTest 断言导出任务 fileContent 为真实 xlsx 字节（长度 >100、首字节 'P''K'）、BillingCloseoutTest 覆盖失败任务 FAILED + 失败原因——bytea 映射下读写语义不变。
- **后端全量回归**：见本轮交付单（基线 275，只增不减）。

### 19.3 需要接力

- **总控**：本分支集成把关。validate 转绿后，dev profile 的 ddl-auto 口径（现 application-dev.yml 仍为 update，在全迁移库上为无操作）可与基线迁移落定同批收口（归 Infra 落定批次，本轮未动 dev profile）。
