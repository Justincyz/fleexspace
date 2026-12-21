# QA 核验报告 · 第 93 轮 PDA 黑盒

日期：2026-12-21。依据：backend/README §127（PDA 扫码面后端一期）+ §128（OMP 设备管理面）+ frontend OMP PDA 设备管理页，契约 WMS v1.0.27 / OMP v1.0.52。基线：Cucumber 447 / E2E 83。

## 1. 核验范围

- **签发→注册→心跳**（Cucumber R93-01）：未知仓库签发绑定令牌 404；OMP 签发一次性令牌（明文回一次）→ WMS 注册换设备凭证（绑签发仓库、凭证仅回一次）→ 心跳回 `forceUpgrade=false` + `latestVersion`；令牌复用注册 400（一次性）；OMP 设备列表回读本设备在列、enabled=true，不含 `credentialHash`、不回凭证明文。
- **凭证守卫与幂等补传**（Cucumber R93-02）：无设备凭证 / 错凭证 / 绑仓不一致解析一律 403；未知码解析 `UNKNOWN` + found=false 明示不报错；ARRIVAL_SCAN 未匹配 `NEEDS_CONFIRM`，同 clientActionId 重发回原回执 `duplicate=true`；离线批量补传 2 条逐条同序回执（含重复标记）；任务队列回数组。
- **停用即断**（Cucumber R93-03）：停用后心跳与解析一律 403，启用后心跳恢复；不存在设备停用/启用 404（他租户同口径不泄露存在性）。
- **页面腿**（E2E omp-round93-pda 1 例）：OMP PDA 设备管理页列表呈现、无错误区；签发绑定令牌弹窗二维码 + 明文（≥20 字符）+ 24 小时过期明示。

造景：种子仓签发注册 dummy 设备（序列号 RUN 后缀唯一），收尾停用清理（停用代删除口径）。clamd 跑前确认运行（PING/PONG）。

## 2. 测试数字

终跑 `WITH_E2E=1 ./run-all.sh`（qa/automation）**EXIT=0**：API `21 passed (7.0s)` + Cucumber `450 scenarios (450 passed)` / `4361 steps (4361 passed)` + E2E `84 passed (7.5m)`、`E2E ALL PASS`、`AUTOMATION ALL PASS`。**零产品缺陷、零隔离**，断言未放宽。Cucumber 447→450（新卷 wp10-round93-pda 3 场景），E2E 83→84（omp-round93 1 例）。

过程登记：首跑 Cucumber 450/450 全绿、E2E 83 passed + 1 failed——既有 oms-round89 双击充值例行数断言（期望 before+1=1、实际 3，种子行异步回读时序），非 PDA 面、R93 新例首跑即绿；整轮重跑终跑全绿，未改断言未放宽。

## 3. 覆盖用例

无新增 TC-WP 编号（182 条已收官）；承接 backend §127/§128 PDA 扫码面与设备管理面黑盒腿（签发/注册/心跳/凭证守卫 403/令牌一次性/动作幂等/离线补传/停用 403/设备页）。

## 4. 未做与阻塞

无阻塞。登记维持：PDA 权限节点未在权限树登记（backend §128 登记，待总控/Justin 口径）；绑定令牌列表/吊销面未建（24h 一次性过期自清）；Flutter 扫描端真机广播口径待真机复核（PDA 设计登记），本轮黑盒以 REST 双因子面为准、不冒充真机验证。

## 5. 接续

总控集成 `qa/round93-pda`，计数 Cucumber **450** / E2E **84**、零隔离。
