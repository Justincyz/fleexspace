# QA 核验报告 · 第 89 轮 跨客户 id 与幂等

日期：2026-12-20。范围：backend/README §122 深挖三轮（OMS id 型端点归属 + 充值幂等键，契约 OMS v1.0.36）+ frontend/README §93 幂等键前端接（状态 account / 充值意图键 / 上传 FormData 去重）黑盒转化。基线 Cucumber 439 / E2E 78。clamd 跑前确认运行（PING→PONG，运行时重启后重新拉起），全量错峰。

## 1. 做了什么

- **Cucumber 新卷** `wp10-round89-deep3.feature`（3 场景，439→442）：
  - R89-01 跨客户 id 404：演示客户建入库/出库草稿，客户二令牌以 path id 操作入库状态/提交/取消、出库提交/取消/改邮编六动作面一律 404 不泄露存在性；本客户状态查询（account 必填新口径）正常、两单可正常取消清理，证明单据未被动过。
  - R89-02 充值幂等语义：同键同载荷重试回原单、列表按流水号恰一单；同键异载荷 409 `DUPLICATE_CODE` 且仍恰一单；未携带幂等键两次各落一单。造景单收尾 OMP 驳回，不入账。
  - R89-03 并发同键：五路并发同键同载荷全回同一 id、列表恰一单。
- **E2E 新 spec** `oms-round89-deep3.spec.ts`（1 例，78→79）：充值页双击提交只发一次 POST（带 Idempotency-Key）只增一行；成功后同载荷再充换新键、落第二单。
- **E2E 新 spec** `omp-round89-deep3.spec.ts`（1 例，fixme 隔离，见 §4 D-89-01）：同文件在途并发选两次（路由延迟放大在途窗口）只发一次上传 POST、只落一份附件行。
- **既有套件适配**：`api-client.omsInboundStatus` 补 `?account=`（§122 状态面 account 必填新契约，既有 wp04 状态回读同步，断言未放宽）；新增 `submitRechargeIdempotent` 带键入口。

## 2. 测试数字

- 首跑 `WITH_E2E=1 ./run-all.sh` 中途运行时重启中断（/tmp 清空、clamd 停）；重启 clamd 后整轮重跑：API `21 passed` + Cucumber `442 scenarios (442 passed)` / `4345 steps` + E2E `79 passed / 1 failed`——失败即 omp-round89 上传行数（D-89-01，见 §4），其余全绿。
- D-89-01 以 `test.fixme` 隔离（断言保持恰一行正确行为、未放宽）后终跑 `WITH_E2E=1 ./run-all.sh` **EXIT=0**：API `21 passed (6.9s)` + Cucumber `442 scenarios (442 passed)` / `4345 steps (4345 passed)` + E2E `79 passed (6.9m)` / `1 skipped`（fixme 隔离）、`E2E ALL PASS`、`AUTOMATION ALL PASS`。两轮 Cucumber 数字一致。

## 3. 覆盖用例

无新增 TC-WP 编号（182 条已收官）；承接 backend §122 / frontend §93 黑盒腿：跨客户 id 404、充值幂等双击/重试/并发只落一单、成功后再充第二单、上传并发只发一次（行呈现缺陷隔离）。

## 4. 未做与阻塞

- **D-89-01（新缺陷，隔离）**：同文件在途并发选两次，附件 POST 恰 1 次（服务端只落一份、inFlightUploads 合并生效），但两路 pending 各自 append 同一 attachment，公告编辑器呈现两行同 id 附件行（`uploadPendingAttachment` 完成追加未按 attachment.id 去重）。`omp-round89-deep3` 以 test.fixme 隔离，断言不放宽；待 Frontend 修复（追加前按 id 去重或合并路不重复呈现）后去隔离复跑。
- 账单确认跨客户面未另造景（需账单生成链，backend §122 八动作面中本轮覆盖入库三面 + 出库三面；账单确认同 ForCustomer 包装口径，登记未冒充）。
- OMP 权限节点全覆盖扩围维持登记（B16 定案外，待总控/Justin 口径）。

## 5. 需要谁接什么

- **总控**：集成 `qa/round89-deep3`，计数 Cucumber **442** / E2E **79 passed + 1 fixme 隔离（D-89-01）**。
- **Frontend**：修 D-89-01（合并上传双路 append 同 id 去重），修后 QA 去 fixme 复跑 omp-round89。

落档证据：本报告 + FEATURE-MAP wp10-round89 行 + qa/automation/README 第 89 轮条目 + qa/e2e/README 第 89 轮条目 + feature/spec 头注，互引 backend/README §122、frontend/README §93、契约 OMS v1.0.36。
