# QA 核验报告 · 第 73 轮 · 弹窗串行闸 E2E 复跑

日期：2026-12-16；分支 qa/round73-popup-gate（自 main 9c29b11）；基线 Cucumber 401 / E2E 57。

## 1. 审核对象

frontend §79 双弹窗串行闸（758e24b）：OMS 公告登录弹窗与首页余额预警弹窗原各自 onMounted 异步打开竞态，后开者 overlay 拦截先开者按钮，致 E2E `oms-announcement-attachments` 第 64/65/68/72 轮同型偶发超时。修复为 dialogGate 串行闸（公告优先、预警等放行），E2E spec 顺序同步（先处置公告、再处置预警）。

QA 审核 spec 顺序改动：仅处置顺序调整，断言（弹窗隐藏、overlay 退场、附件下载字节一致）强度不变，未加长超时掩盖。审核通过。

## 2. 复跑数字（原文）

`WITH_E2E=1 ./run-all.sh` 终跑 EXIT=0：API `21 passed (6.8s)` + Cucumber `401 scenarios (401 passed)` / `4263 steps (4263 passed)` + E2E `57 passed (5.0m)`、`E2E ALL PASS`、`AUTOMATION ALL PASS`。OMS 公告附件例 `✓ 24 [oms] 首页公告区附件下载字节一致 (7.5s)` 首跑即绿，偶发消除。零产品缺陷、零隔离。

过程注记：首轮全量被运行时重启中断（/tmp 日志丢失、clamd 停摆），重起 clamd 后整轮重跑取证，断言未放宽。

## 3. 未覆盖登记

偶发为竞态型，单轮全绿 + 组件级串行例（frontend §79）双证；后续轮次持续观察，不再登记为已知偶发。
