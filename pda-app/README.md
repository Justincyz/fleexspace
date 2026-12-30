# 飞思博 PDA 扫描端（Flutter，一期）

> Justin 2026-12-20 批准开始 PDA 开发，Flutter 路线（一套代码跑安卓 PDA + 员工手机）。
> 设计：`开发文档/PDA联动设计-20261220.md`（原生路线结论由 Justin Flutter 指示取代，
> 业务口径/接口面/离线分级不变）；契约：`contracts/wms.openapi.yaml` **v1.0.27**
> （扫码面 6 端点已并入正式契约，QA93 黑盒零缺陷）。落档互引 frontend/README §96/§98。

## 已落地

- **登录**：WMS 员工账号（`POST /api/wms/auth/login`，与桌面 WMS 同账号体系，
  信封 `{code,message,data}` 解包、错误码透传明示）。
- **双通道扫码**：
  - PDA 硬件广播：原生 `MainActivity.kt` 动态注册四厂商 action
    （优博讯 `SCANRESULT` / 新大陆 `SCANNER_RESULT` / Zebra DataWedge 自定义 /
    Honeywell Data Intent 自定义），EventChannel 透传，Dart 适配层
    `lib/src/vendor_profiles.dart` 收口为统一 `ScanEvent`。
  - 摄像头：ML Kit 条码扫描页（13 码制，免费离线），扫到回 `ScanEvent(source=CAMERA)`。
  - 手工录入兜底通道（QA 注入等价物）。
- **一期五作业页骨架**：到仓/收货/上架/拣货/打包复核——扫码 → `scan/resolve` 解析呈现
  （扫错码明示）→ `scan/actions` 提交（clientActionId 幂等）→ 三态回执声震色反馈。
- **离线队列**：可离线作业断网入队、首页待同步计数 + `sync/batch` 补传逐条回执，
  拒绝落清单明示不静默丢弃；复核必须在线断网阻断（设计 §6 分级）。
- **API 客户端**：扫码面 6 端点全接（设备注册/心跳/resolve/actions/sync/tasks），
  双因子头（Bearer 令牌 + `X-Pda-Device-Id`/`X-Pda-Device-Credential`，
  脚手架期误用单头 `X-Device-Credential` 已修正并单测钉住）。
- **设备注册页**（2026-12-21 深化）：扫 OMP 绑定二维码（摄像头/扳机广播/手工粘贴，
  明文/JSON/URL 三形态防御解析，乱码明示不提交）→ 设备信息预填（原生
  manufacturer/model/ANDROID_ID，厂商映射契约枚举）→ 注册 → 凭证落安全存储；
  首页绑定状态卡（未绑定阻断作业入口、已绑定可解绑）、登录恢复绑定
  （服务器/租户不一致不串用凭证）、心跳 + 强制升级明示。
- **凭证安全存储**：自写 platform channel（零第三方依赖）——Android
  AndroidKeyStore AES-GCM 加密存 filesDir，密钥不出 Keystore；iOS Keychain
  待工程补全接同 channel。
- **离线队列文件存储接线**：应用私有目录 JSON、原子写（tmp+改名）、
  损坏文件隔离改名 `.bad-<ts>` 留痕不静默清零、补传内部分批 ≤200。
- **作业页深化**：`JobFlow` 状态机——收货/拣货数量步进（>0 才可提交）、
  上架库位码二次扫（扫错码明示不推进、未扫库位不许提交）、
  复核逐件计数带 qty；断网解析失败可离线作业仍入队、复核阻断。

## 环境与验证（2026-12-20 如实登记）

- Flutter SDK 已装 `~/workspace/tools/flutter`（stable，Dart 3.14.3）。
- **阻塞**：`flutter pub get / analyze / test` 需访问 pub.dev 拉依赖
  （http/camera/google_mlkit_barcode_scanning/flutter_lints），批准卡
  2026-12-20、2026-12-21 两次超时未过，**flutter analyze/test 未能实跑**，
  不得称全绿。批准后首步：
  `cd pda-app && flutter pub get && flutter analyze && flutter test`。
  本包因此零新增依赖：安全存储/应用目录/设备信息走自写 channel。
- 已实跑替代验证（2026-12-21）：`dart format lib test` 11 文件通过；
  纯 Dart 核心 harness（四厂商解析/令牌三形态/绑定存取/文件队列落盘+
  损坏隔离/分批补传 200+50/上架库位状态机/数量闸/复核计数）**ALL PASS**。
  正式单测 `test/pda_core_test.dart` 已扩至 14 例（含双因子头钉住、
  文件队列、状态机），待 pub get 后跑。

## 2026-12-30 推进（设计 §11）

- **任务包预下载** `lib/src/task_package.dart`：tasks/next 快照落本地
  （原子写/损坏隔离/换仓不串用/4 小时陈旧判定），断网呈现缓存明示时刻。
- **回放退避** `ReplayPolicy`+`OfflineQueue.flushWithRetry`：断网失败
  5s→10s…封顶 5 分钟重试；业务拒绝不重试落拒绝清单；耗尽保留队列。
- 正式单测扩至 17 例；纯 Dart harness 9 断言 ALL PASS。
  `flutter analyze/test` 2026-12-30 再试仍卡环境（pub 依赖未落、
  gradle-wrapper 解包失败），**未实跑不冒充**。
- 称重动作不在现契约枚举，登记待契约扩 `WEIGH_RECORD`。

## 登记未做（接续清单）

1. pub get 后 analyze/test 全绿 + 修可能的插件版本/API 漂移（camera/ML Kit）；
   2026-12-21 再次尝试 pub.dev 网络批准超时（见下）。
2. Zebra DataWedge profile 编程创建、Honeywell Data Intent 开启步骤真机复核；
   优博讯 extra key 真机复核（设计 §9）；安全存储 channel 真机复核
   （Keystore 加密/读回/解绑清除）。
3. 拣货清单呈现、任务队列页（tasks/next 已接客户端未呈现）、
   拒绝清单页（队列已落盘，首页仅计数+补传）。
4. Android 真机/APK 构建（需 Android SDK 环境）、iOS 工程补全（当前仅
   Info.plist/AppDelegate 骨架，`flutter create --platforms=ios .` 补齐，
   含 Keychain 安全存储 channel）。
5. QA 广播注入自动化腿（adb broadcast 各厂商 action）+ 注册页扫码绑定腿。
