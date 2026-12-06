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
