# QA 核验报告 · 第 104 轮 mock-only 页黑盒

- 日期：2026-12-22
- 分支：`qa/round104-mockonly`（自 main `3e3488f` 切出）
- 承接：frontend/README §103 mock-only 六页 real 接线 QA 接力腿
- clamd：跑前确认运行（PING/PONG；运行时重启后经 `scripts/clamav-local.sh` 重拉）

## 1. 做了什么

- **E2E 新腿 2 例**（96→98）：
  - `omp-round104-mockonly.spec.ts`：OMP 四页——成本对账客户目录回读+选客户费用单表无错误；角色管理 real 列表回读+新建唯一角色落表回显；费用试算提交后 real 结果或明示错误（不假成功）；运费设置附加费页签回读无错误区。
  - `oms-round104-mockonly.spec.ts`：OMS 两页——异常订单队列（仅 OPEN）表呈现无错误；产品库存汇总+可选产品表回读无错误。
- **旧腿 §103 口径适配 4 处**（real 清空演示的确定性变化，非降标准）：A17 分区/B3 段表单位/A16 段表导入三腿改断言 real-note 明示「不呈演示数据/待后端补列表面」+ 演示表 count 0 + 无错误区；第 81 轮入库试算改断言服务端 real 结果区 `omp-trial-real-inbound-result`。
- Cucumber 无新增（无 REST 面，维持 466）。

## 2. 测试数字

终跑 `WITH_E2E=1 ./run-all.sh` **EXIT=0**：API `21 passed (10.1s)` + Cucumber `466 scenarios (466 passed)` / `4393 steps (4393 passed)` + E2E `98 passed (10.9m)`、`E2E ALL PASS`、`AUTOMATION ALL PASS`。**零产品缺陷、零隔离**，断言未放宽。

过程登记：首跑 Cucumber 5 例 5s 步超时 + E2E 5 例红（4 例为 §103 口径旧腿、1 例为本轮新腿角色新建操作序错误，均已修正）；第二跑被运行时重启中断；第三跑 E2E 98 全绿、Cucumber 6 例 5s 步超时（并行负载、每轮不同场景）；第四跑终跑全绿。

## 3. 覆盖用例

无新增 TC-WP 编号（182 条已收官）；承接 frontend §103 六页 real 回读/处置腿。

## 4. 未做与阻塞

无阻塞。登记维持（frontend §103）：角色权限更新面、分区方案/模板/燃油表列表面、逐产品全量库存行面待后端补契约，页面已明示不呈演示。

## 5. 接续

总控集成 `qa/round104-mockonly`，计数 Cucumber **466** / E2E **98 passed 零隔离**。
