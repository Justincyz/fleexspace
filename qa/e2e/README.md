# qa/e2e — 浏览器 E2E 套件（B10 页面/UI 卷前置基建）

> 2026-12-08 落地。三端真实浏览器（Chromium）页面套件，与 `qa/automation`
> 的 API（Playwright request）+ Cucumber 回归套件**完全独立、互不影响**：
> `run-all.sh` 默认不含本套件，`WITH_E2E=1` 时追加调用（第 49 轮接入，见文末）。

## 当前状态（2026-12-17，第 79 轮 B13–B17 页面腿，66 例）
- **深挖六十三轮 D-152-01 修复**（2026-12-30）：全仓下拉选择统一抽 helper（`lib/ui.ts`：开浮层重试+`aria-expanded` 浮层归属判定、选项文本精确匹配全等优先、键盘 ArrowDown/Enter 高亮导航优先、DOM click 兜底、生效判定=浮层关闭或标签含目标）；`selectOptionByTestId` 核心改造惠及全部既有调用，新增 `selectFirstOptionByTestId`/`selectDifferentOptionByTestId`/`trySelectFirstOptionByTestId`；改造 omp-round104 成本对账客户下拉（D-152-01 本体）及同类直点 `.el-select-dropdown__item`/`.first().click()` 共 20 spec（round78/88/89/91/92/102/105/106/108/120×3/121/124×2/130、wms coverage×2），spec 内除生效断言外零直点下拉项。受影响 20 spec **29/29 全绿**、helper 重度使用方抽验另跑，断言未弱化；全量 176 待 QA153 复核。
- **深挖六十二轮 D-151-01/02 修复**（2026-12-30）：A20 helper 员工查找改同客户口径按 total 穷尽翻页、未找到返回 null 让 expect.poll 重试等落库（抛错即失败不重试为真因，诊断 total/页数保留）；round124 账单切客户改文本精确选异于当前客户选项 + 键盘 ArrowDown/Enter 优先、标签变化判生效、DOM click 兜底（nth(1) force 无界超时与点同客户/顶栏项为真因）。两 spec 合跑 **7/7 全绿**，断言未弱化；全量 176 待 QA152 复核。
- **E2E 覆盖补齐第二轮**（2026-12-29）：按剩余零覆盖清单新增 omp 预警队列/运维/来源平台/库存库龄分析/个人中心、wms 快捷/销毁/转运三页/个人中心、oms 个人中心/API 信息/退货出库/换标 3 spec 10 例真实点击流，套件 165→**175 分段全绿零隔离**；见 `qa/reports/QA核验报告-E2E覆盖补齐第二轮-20261229.md`。
- **E2E 覆盖补齐**（2026-12-29，Justin：前端完整自动化模拟点击）：盘点三端路由覆盖，新增 oms 产品/箱型、wms 出库链、omp 资金流水 3 spec 5 例真实点击流，套件 160→**165 分段全绿零隔离**；见 `qa/reports/QA核验报告-E2E覆盖盘点与补齐-20261229.md`。
- **第 80 轮附件容量页面腿**（2026-12-18）：`tests/omp-round80-attachment-capacity.spec.ts`（水位面板等级/用量/进度呈现 + 手动巡检摘要）1 例，套件 66→67 全绿零缺陷零隔离；数字见 `qa/reports/QA核验报告-第80轮-附件容量核验.md`。
- **第 81 轮清扫腿页面腿**（2026-12-18）：`tests/omp-round81-sweep.spec.ts` 4 例（入库试算面、OMP 首页无权限呈现、按钮门客户删除无/持节点）+ `tests/wms-round81-sweep.spec.ts` 1 例（WMS 首页无权限呈现），套件 67→72 全绿零缺陷零隔离；数字见 `qa/reports/QA核验报告-第81轮-清扫腿核验.md`。
- **第 82 轮 WP10 深转化页面腿**（2026-12-19）：`tests/omp-round82-deep-conversion.spec.ts` 2 例（TC-WP10-016 打印模板菜单锁藏不展示/直达明示未开放、TC-WP10-013/014 平台行状态水位呈现与同步设置临界三选字段面），套件 72→74 全绿零缺陷零隔离；数字见 `qa/reports/QA核验报告-第82轮-WP10深转化.md`。
- **第 83 轮订单规则页面腿**（2026-12-19）：`tests/oms-round83-rules.spec.ts` 1 例（新建两条落表、上移重排、批量禁用后重新勾选批量删除规则、延时到期应用入口），套件 74→75 全绿零缺陷零隔离；数字见 `qa/reports/QA核验报告-第83轮-规则引擎转化.md`。
- **第 86 轮流水分页页面腿**（2026-12-19）：`tests/oms-round86-fund-pagination.spec.ts` 1 例（账户资产页分页控件共 N 条/每页条数选择器/真实夹具流水回显/无加载错误；frontend §91 real 取数后冒烟资产页锚同步改真实流水夹具 `seedRechargeFlowFixture`），套件 75→76 全绿零缺陷零隔离；数字见 `qa/reports/QA核验报告-第86轮-流水分页.md`。
- **第 88 轮深挖二轮前端腿**（2026-12-19）：`tests/oms-round88-deep2.spec.ts` 2 例（新建入库预报双击提交只发一次 POST 只落一单、列表 403 错误区明示无权限并保留 [FORBIDDEN] 原文；frontend §92），套件 76→78 全绿零缺陷零隔离；数字见 `qa/reports/QA核验报告-第88轮-重复提交与403文案.md`。
- **第 90 轮 D-89-01 去隔离**（2026-12-20）：`tests/omp-round89-deep3.spec.ts` 去 fixme 原断言复跑绿（同文件并发上传 POST 恰 1 次、只落一行附件；frontend §94 按 attachment.id 去重），套件 79+1 隔离→80 passed、零隔离；数字见 `qa/reports/QA核验报告-第90轮-D89-01去隔离.md`。
- **第 91 轮深挖四轮页面腿**（2026-12-20）：`tests/omp-round91-deep4.spec.ts` 1 例（账单页入口进入 OMP 资金流水页、种子客户流水与分页呈现；frontend §95）+ `tests/oms-round91-deep4.spec.ts` 1 例（凭证引用 trim 提交回显、脏离开取消留页、提交后离开不提示），套件 80→82 全绿零缺陷零隔离；数字见 `qa/reports/QA核验报告-第91轮-深挖四轮腿.md`。
- **第 92 轮凭证文件体页面腿**（2026-12-21）：`tests/oms-round92-voucher.spec.ts` 1 例（提交待审充值打开凭证弹窗、上传 PDF 清单回显文件名与下载按钮、无错误区；frontend §96/§97），套件 82→83 全绿零缺陷零隔离；数字见 `qa/reports/QA核验报告-第92轮-凭证黑盒.md`。
- **第 93 轮 PDA 设备管理页面腿**（2026-12-21）：`tests/omp-round93-pda.spec.ts` 1 例（设备列表呈现、签发绑定令牌弹窗二维码+明文+24 小时过期明示、无错误区；backend §128），套件 83→84 全绿零缺陷零隔离；数字见 `qa/reports/QA核验报告-第93轮-PDA黑盒.md`。
- **第 97 轮深挖九轮腿**（2026-12-21）：`tests/omp-round97-deep9.spec.ts` 2 例（客户/仓库编辑弹窗脏离开 + 仓库 real 新建落表/启停失败回滚）+ `tests/oms-round97-deep9.spec.ts` 1 例（店铺新建/编辑弹窗脏离开；frontend §100），**D-97-01** 员工/子账号 real 新建弹窗未接脏守卫 2 例 fixme 隔离，套件 87→90 passed + 2 隔离；数字见 `qa/reports/QA核验报告-第97轮-深挖九轮黑盒.md`。
- **第 98 轮 D-97-01 去隔离**（2026-12-21）：Frontend §101 修复后 omp/oms-round97 两例去 fixme 原断言复跑，E2E 90 passed + 2 隔离 → **92 passed 零隔离**；数字见 `qa/reports/QA核验报告-第98轮-D-97-01去隔离.md`。
- **第 100 轮 D-99-01 去隔离**（2026-12-21）：Backend §132 修复后 Cucumber R99-01 去 @d99-01 原断言复跑 461 零隔离，E2E 维持 **92 passed 零隔离**（无页面面）；数字见 `qa/reports/QA核验报告-第100轮-D-99-01去隔离.md`。
- **第 101 轮池放行并发黑盒**（2026-12-22）：Cucumber 新卷 wp10-round101-pooltx 5 场景（两池并发双放行/放行 vs 拒绝，backend §133）466 零隔离，E2E 维持 **92 passed 零隔离**（无页面面）；数字见 `qa/reports/QA核验报告-第101轮-池放行并发黑盒.md`。
- **第 104 轮 mock-only 页腿**（2026-12-22）：`tests/omp-round104-mockonly.spec.ts` 1 例（成本对账客户回读、角色新建落表、试算提交 real 结果/明示错误、运费设置回读）+ `tests/oms-round104-mockonly.spec.ts` 1 例（异常队列/产品库存 real 回读；frontend §103），旧腿 A17/B3/A16/81 试算按 §103 real 口径适配，套件 96→**98 passed 零隔离**；数字见 `qa/reports/QA核验报告-第104轮-mock-only页黑盒.md`。
- **第 105 轮契约缺口页腿**（2026-12-22）：`tests/omp-round105-gaps.spec.ts` 1 例（角色新建点选回读保存+刷新计数、运费三页签列表 real 回读夹具名称为锚）+ `tests/oms-round105-gaps.spec.ts` 1 例（逐产品全量行表列头/数据行 real 呈现；backend §135/frontend §104），round63 B3/A16 旧腿按 §104 口径适配，套件 98→**100 passed 零隔离**；数字见 `qa/reports/QA核验报告-第105轮-契约缺口黑盒.md`。
- **第 106 轮剩余契约面页腿**（2026-12-22）：`tests/omp-round106-gaps2.spec.ts` 1 例（燃油段回读 1 月在 2 月前、模板段表 4 行分区/重量升序价格对位、附加费编辑 minBillingWeight 10→40 保存刷新保持恰一行；backend §136/frontend §105），round63 两处 + backlog A17 旧腿按 §105 口径适配，套件 100→**101 passed 零隔离**；数字见 `qa/reports/QA核验报告-第106轮-剩余契约面黑盒.md`。
- **第 108 轮深挖十三轮腿**（2026-12-22）：`tests/omp-round108-deep13.spec.ts` 2 例（附加费全字段编辑改名/金额/停用/子行增删保存刷新回读保持、空名拦截、任务中心 real 明示）+ `tests/wms-round108-deep13.spec.ts` 1 例（十一工作站页逐页 real 明示；frontend §106），round106 保存文案按 §106 口径适配，套件 101→**104 passed 零隔离**；数字见 `qa/reports/QA核验报告-第108轮-深挖十三轮黑盒.md`。
- **第 109 轮 WMS 接线页腿**（2026-12-22）：`tests/wms-round109-wms.spec.ts` 3 例（到仓既有认领台账真列表刷新保持、基础数据产品目录尺寸回读无「目录未返回」、波次/上架真列表无错误；frontend §107-§109），wms/omp-round108 旧腿改接线后口径（明示条退役+台账呈现），套件 104→**107 passed 零隔离**；数字见 `qa/reports/QA核验报告-第109轮-WMS工作站页接线黑盒.md`。
- **第 110 轮深挖十四轮页腿**（2026-12-23）：`tests/wms-round110-deep14.spec.ts` 1 例（认领台账分页总数/切 10 条/页翻页换行）+ `tests/omp-round110-deep14.spec.ts` 1 例（非免审客户待审产品尺寸/重量/体积重列呈现、旧注记退役；frontend §110），套件 107→**109 passed 零隔离**；数字见 `qa/reports/QA核验报告-第110轮-深挖十四轮黑盒.md`。
- **第 111 轮深挖十五轮**（2026-12-23）：无页面面，E2E 无新增，套件维持 **109 passed 零隔离**；Cucumber 489 见 `qa/reports/QA核验报告-第111轮-深挖十五轮黑盒.md`。
- **第 112 轮深挖十六轮**（2026-12-23）：无页面面，E2E 无新增，套件维持 **109 passed 零隔离**；Cucumber 496 passed + 1 隔离（D-112-01）见 `qa/reports/QA核验报告-第112轮-深挖十六轮黑盒.md`。
- **第 117 轮深挖十九/二十轮**（2026-12-24）：E2E omp/oms/wms-round117 3 例（客户编辑保存联系邮箱重开回填、OMS 仓库处理中单发起截单恰一次 POST、WMS 收货 real 禁用明示条；frontend §114/§115、backend §145）+ 第 89 轮充值腿清表单适配，套件 112→**115 passed 零隔离**；Cucumber 508 passed 零隔离见 `qa/reports/QA核验报告-第117轮-深挖十九二十轮黑盒.md`。
- **第 118 轮深挖二十一轮**（2026-12-24）：无页面面，E2E 无新增，套件维持 **115 passed 零隔离**；Cucumber 513 passed 零隔离见 `qa/reports/QA核验报告-第118轮-深挖二十一轮黑盒.md`。
- **第 120 轮深挖二十三/二十四轮**（2026-12-25）：E2E omp/oms/wms-round120 4 例（费用项脏弹窗关闭路取消留窗/确认关闭、仓租改类型归属硬拦截、转运切仓取消回滚/确认清产品留重量、盘点实盘脏查询/取消确认；frontend §117），套件 122→**126 passed 零隔离**；Cucumber 517 passed 零隔离见 `qa/reports/QA核验报告-第120轮-深挖二十三二十四轮黑盒.md`。
- **第 121 轮深挖二十五/二十六轮**（2026-12-25）：E2E omp/oms-round121 3 例（汇率弹窗脏关闭确认取消留窗/确认关闭、公告页容量共池标题呈现、凭证容量拒收原文+共池出清提示清单不变；frontend §118）+ 第 102/66 轮旧腿 §118 脏关闭确认适配，套件 126→**129 passed 零隔离**；Cucumber 520 passed 零隔离见 `qa/reports/QA核验报告-第121轮-深挖二十五二十六轮黑盒.md`。
- **第 122 轮深挖二十七轮**（2026-12-25）：无页面面（backend §149 无前端变更），E2E 无新增，套件维持 **129 passed 零隔离**；Cucumber 525 passed 零隔离见 `qa/reports/QA核验报告-第122轮-深挖二十七轮黑盒.md`。
- **第 124 轮深挖三十/三十一轮**（2026-12-25）：omp-round124 3 例（定价锁藏明示、停用预览脏关闭、账单切客户旧响应不回写）+ oms-round124 1 例（凭证上传 busy 锁不串单；frontend §121）已入仓，**D-124-01**（WMS StockView 三处模板 @click 分号被 prettier 删除、vite build 红，深挖31 §122 引入）致 E2E 段未开跑，复跑（2026-12-25/26）整轮 EXIT=0、E2E **136/136** 基线确认 136（§121 锁藏适配 6 例旧 spec + oms-round124 补填金额，见报告复跑节）；Cucumber 534/534 见 `qa/reports/QA核验报告-第124轮-深挖三十三十一轮黑盒.md`。
- **第 125 轮深挖三十二/三十三轮**（2026-12-26）：omp-round125 3 例（回传消息认领列真呈现含租约过期明示、凭证保留期清理面预览门控/非法拦截/真清确认、费用单 real 列表/详情/调整/重算四面；frontend §124/§125）绿，整轮单跑 EXIT=0、E2E **139/139** 基线更新 139；Cucumber 538/538 见 `qa/reports/QA核验报告-第125轮-深挖三十二三十三轮黑盒.md`。
- **第 126 轮深挖三十四轮**（2026-12-26）：omp-round126 2 例（渠道绑仓呈现+启停走更新端点、方案审核+燃油新建追加走端点）+ oms-round126 1 例（改渠道选项走启用目录并提交）+ wms-round126 1 例（退件登记行呈现+登记到仓走动作端点）+ 三处旧锁藏腿适配 §126 接通口径（omp-backlog-a14a21、omp-round124、omp-round95，强度不变；frontend §126）绿，整轮单跑 EXIT=0、E2E **143/143** 基线更新 143；Cucumber 544/544 见 `qa/reports/QA核验报告-第126轮-深挖三十四轮黑盒.md`。
- **第 127 轮深挖三十五/三十六轮**（2026-12-27）：E2E omp/oms/wms-round127 6 例（全局订单页签、OMP 工单监管、UI 换肤首页 testid 冒烟、OMS/WMS 工单、WMS 退件逐行选位次品批量），套件 143→**148 passed + 1 skipped**（D-127-01 次品批量结果面板提交后被清选单卸载不可见，正确断言 fixme 隔离）；Cucumber 550/550 零隔离见 `qa/reports/QA核验报告-第127轮-深挖三十五三十六轮黑盒.md`。
- **第 128 轮深挖三十七轮**（2026-12-27）：E2E omp/oms/wms-round128 4 例（OMP 附件终态禁传+满意度只读、OMP SLA 条件建规则、OMS 附件隔离/上传/满意度评价、WMS 附件隔离/上传/满意度只读）+ D-127-01 去隔离复跑通过，套件 148+1 隔离→**153 passed 零隔离**；Cucumber 555/555 零隔离见 `qa/reports/QA核验报告-第128轮-深挖三十七轮黑盒.md`。
- **第 129 轮深挖三十八/三十九轮**（2026-12-27）：E2E omp/oms-round129 4 例（OMP 绑定令牌列表元数据+撤销确认、OMP 公告详情附件 summary、OMS 首页公告附件 summary 真实呈现、OMS 工单附件 summary），套件 153→**157 passed 零隔离**；Cucumber 560/560 零隔离见 `qa/reports/QA核验报告-第129轮-深挖三十八三十九轮黑盒.md`。
- **第 130 轮深挖四十轮**（2026-12-27）：E2E omp/oms-round130 2 例（OMS 充值凭证 summary 真实呈现与上传后剩余递减、OMP 容量面板三分项呈现）+ omp-round121 标题断言同步三类共池，套件 157→**159 分段全绿零隔离**（wms-round127 负载超时单独复跑绿）；Cucumber 562/562 零隔离见 `qa/reports/QA核验报告-第130轮-深挖四十轮黑盒.md`。
- **第 131 轮深挖四十一轮**（2026-12-27）：E2E omp-round131 1 例（bind-token 清理卡 dry-run 预览门控、天数改动真清禁用、确认真清入参），套件 159→**160 全绿零隔离**（单跑 EXIT=0）；Cucumber 565/565 零隔离见 `qa/reports/QA核验报告-第131轮-深挖四十一轮黑盒.md`。
- **第 123 轮深挖二十八/二十九轮**（2026-12-25）：omp-round123 3 例（令牌按端分键落盘旧共用键不写、角色回读注入 500 保存禁用、列表挂起 30s 超时 NETWORK_ERROR；frontend §119）+ 登录助手令牌键同步分端键、公告附件例发布步补二次确认（断言不变），E2E **132 passed 零隔离**；Cucumber 530 passed 零隔离见 `qa/reports/QA核验报告-第123轮-深挖二十八二十九轮黑盒.md`。
- **第 119 轮深挖二十二轮**（2026-12-25）：E2E omp/oms/wms-round119 7 例（WMS 收货两步式累计增量+完成两击、处置状态集/员工候选目录失败落区、脏守卫四面；frontend §116）+ 第 117 轮收货腿明示条退役适配，套件 115→**122 passed 零隔离**；Cucumber 513 passed 零隔离见 `qa/reports/QA核验报告-第119轮-深挖二十二轮黑盒.md`。
- **第 115 轮移库取消接线**（2026-12-24）：E2E wms-round115 2 例（滞留筛选 0 小时含刚建在途单/1 小时不含、页面取消移库结果明示+已取消筛选呈现终态无动作；frontend §113），套件 110→**112 passed 零隔离**；Cucumber 500 passed 零隔离见 `qa/reports/QA核验报告-第115轮-移库取消接线黑盒.md`。
- **第 114 轮深挖十七轮**（2026-12-24）：E2E omp-round114 1 例（对接页目录面注入 500 连接表仍呈现、错误落区），套件 **110 passed 零隔离**；Cucumber 500 passed 零隔离见 `qa/reports/QA核验报告-第114轮-深挖十七轮黑盒.md`。
- **第 113 轮 D-112-01 去隔离**（2026-12-23）：无页面面，E2E 无新增，套件维持 **109 passed 零隔离**；Cucumber 497 passed 零隔离见 `qa/reports/QA核验报告-第113轮-D-112-01去隔离.md`。
- **第 107 轮深挖十二轮**（2026-12-22）：无页面面，E2E 无新增，套件维持 **101 passed 零隔离**（Cucumber 新卷 wp10-round107-deep12 4 场景 476 全绿）；数字见 `qa/reports/QA核验报告-第107轮-深挖十二轮黑盒.md`。
- **第 103 轮 D-102-01 去隔离**（2026-12-22）：Backend 修复删库区前校验后 omp-round102 探针腿去 fixme 原断言复跑，E2E 95 passed + 1 隔离 → **96 passed 零隔离**；数字见 `qa/reports/QA核验报告-第103轮-D-102-01去隔离.md`。
- **第 102 轮深挖十一轮腿**（2026-12-22）：`tests/omp-round102-deep11.spec.ts` 1 例（库区/库位新建落表/重码拦截/行删除消失、系统虚拟库位删除禁用+REST 直删 400 SYSTEM_OBJECT_PROTECTED）+ `tests/oms-round102-deep11.spec.ts` 2 例（认领页 real 回读真单/页面认领落服务端/刷新保持、店铺 UI 建店填值保留/落表/刷新仍在；frontend §102），**D-102-01** 删下有库位库区 HTTP 200 孤儿化库位 1 例 fixme 隔离，套件 92→95 passed + 1 隔离；数字见 `qa/reports/QA核验报告-第102轮-深挖十一轮黑盒.md`。
- **第 95 轮脏守卫三页腿**（2026-12-21）：`tests/oms-round95-dirtyguard.spec.ts` 2 例（订单规则/产品编辑弹窗改表单脏离开确认、取消留页值保留、确认放行、未改不提示）+ `tests/omp-round95-dirtyguard.spec.ts` 1 例（计价方案编辑弹窗同口径；frontend §99），套件 84→87 全绿零缺陷零隔离；数字见 `qa/reports/QA核验报告-第95轮-脏守卫黑盒.md`。
- **第 89 轮深挖三轮页面腿**（2026-12-20）：`tests/oms-round89-deep3.spec.ts` 1 例（充值双击只发一次 POST 只增一行、成功后再充换新键落第二单；frontend §93）+ `tests/omp-round89-deep3.spec.ts` 1 例 fixme 隔离（**D-89-01**：同文件并发上传 POST 恰 1 次但同 id 附件行重复呈现，待 Frontend 去重修复），套件 78→79 passed + 1 隔离；数字见 `qa/reports/QA核验报告-第89轮-跨客户id与幂等.md`。

- **第 79 轮 B13–B17 页面腿**（2026-12-17）：`tests/omp-round79-b13-b17.spec.ts`（B13 公告详情消毒渲染注入不执行、B14 仓租费锁藏菜单不展示/直达未开放/仓租表页签保留）+ `tests/oms-round79-b13-b16.spec.ts`（B13 登录弹窗与首页公告区消毒渲染、B16③ 转运/出库异常/充值三页整页门无节点收口与管理员对照）共 4 例，套件 62→66 全绿零缺陷零隔离；数字与首跑套件口径定性见 `qa/reports/QA核验报告-第79轮-B13至B17核验.md`。

- **浏览器已解锁**：Playwright Chromium 经 Justin 2026-12-12 批准下载
  （`~/.cache/ms-playwright/chromium_headless_shell-1255`），三端冒烟
  首跑打通。首跑定位三处套件自身口径修正（非产品缺陷、断言未放宽）：
  ① Element Plus 把 testid 直接落在原生 `<input>` 上，登录填写改
  `lib/ui.ts` 双落点同语义；② 三端 hash 路由，goto 一律 `/#<path>`、
  登录判据落在 hash 段；③ OMS 资产页为余额流水表、币种在选择器，
  冒烟断言按真实页面结构等强校准（币种选择器回显 + 种子充值单号
  流水回显）。
- **B10 第一批已转化**（第 48 轮）：G1 `tests/oms-b10-g1.spec.ts`
  （TC-WP01-006 菜单腿/首页卡片腿/正对照/子账号管理面 4 例绿；
  直链腿曾发现缺陷 **D-48-01**（S2），Frontend 修复后第 50 轮
  去 fixme 真浏览器复跑转绿并销项，TC-WP01-006 转全转）；
  G2 `tests/wms-b10-g2.spec.ts`（处置状态两面筛选/自定义态新增停用/
  次品弃置申请拦截入队驳回/退件处置落点切换 4 例绿）。
- **三缺陷销项**（第 51 轮）：D-49-01 移库页、D-49-02 账单页接
  real + 生成日期面、D-50-01 首页预警接 real 三处修复合入后，
  三例去 fixme 原断言真浏览器复跑全绿销项（TC-WP03-006 选择器
  腿 / TC-WP09-005 日期腿 / TC-WP07-023 预警腿）；套件 skipped
  归零。首跑另暴露 G1 菜单腿 2 例被首页余额预警模态弹窗拦截
  （种子预警余额 200 > 可下单 150，D-50-01 修复后真触发）——
  G1 局部先确认弹窗再点菜单（弹窗断言在 G5 卷，不放 login
  helper 以免掩盖），断言未放宽。
- **B10 第二批已转化**（第 49 轮）：G3 `tests/wms-b10-g3.spec.ts`
  （异常件队列登记入队→详情留痕→处置出清回读 / 类型筛选 /
  未选落点拦截 3 例绿；TC-WP03-006 移库选择器腿缺陷 **D-49-01**
  已于第 51 轮销项）；G4 `tests/omp-b10-g4.spec.ts`（费用项
  DISPOSITION_QTY 时 dispositionAction 输入出现/必填拦截/保存
  回读 1 例绿；TC-WP09-005 日期腿缺陷 **D-49-02** 已于第 51 轮
  销项）。
- **B10 第三批已转化**（第 50 轮）：G5 `tests/oms-b10-g5.spec.ts`
  （TC-WP07-023 首页预警腿缺陷 **D-50-01** 已于第 51 轮销项）；
  G6 `tests/oms-b10-g6.spec.ts`（TC-WP02-001 停用仓不进三处
  业务下拉 3 例绿）；G7 第一批（TC-WP10-017 深链 2 例 +
  TC-WP10-003 页签计数 1 例绿）。
- **G7 第二批**（第 51 轮）：TC-WP10-002 页面腿转化绿（REST
  提交后 OMS 列表行状态即时翻「仓库处理中」，无滞后旧值）；
  G7 其余条目逐条可行性登记见第 51 轮报告 §3（首页卡缺
  testid 004/006/007、平台层 010–014、悬空菜单节点观察项
  015/016 等，未转不冒充）。
- **G7 首页卡批**（第 53 轮）：首页统计卡 testid 合入后新增
  三端 `*-b10-g7-home-cards.spec.ts` 共 6 例——OMS 首页三卡/
  库存公式/资产逐币种/口径注与出库选品只列正品可用 SKU
  2 例绿，OMP 四卡范围 1 例绿，WMS 队列/进度卡范围 1 例绿；
  发现 **D-53-01（S2）** 审核通过入库预报不计入 OMS 首页
  在途、**D-53-02（S2）** real WMS 首页当前仓库卡因空时区
  渲染抛错整卡消失，两例按正确行为保留并 fixme 隔离；
  两缺陷修复全链合入后第 54 轮去 fixme 原断言真浏览器
  复跑全绿销项（在途增量例首跑暴露同 hash goto 不重挂载
  的套件口径，按 G5 先例 reload 后断言，断言值不变）。
  TC-WP10-004/006/007 当时均维持部分转（real 可用 SKU 呈现、
  OMP/WMS 同名库存指标等缺口见第 53 轮报告）；第 58 轮随
  WP-10 盘点 #1–#5 落地扩数值断言后 004/007 转全转、006
  剩余 C 类 #6–#8 待拍板（见下条）。
  本轮 `run-e2e.sh` 构建前端时补注入种子
  `VITE_CUSTOMER_ID` / `VITE_WAREHOUSE_ID` 联调上下文，
  否则 OMS 出库可选产品 real 页恒空集。
- **公告附件页面腿**（第 55 轮，D0014）：`omp-announcement-
  attachments.spec.ts`（草稿上传呈现/移除/再上传/下载字节
  一致/发布后详情追溯，主体为具公告权限员工夹具）+
  `oms-announcement-attachments.spec.ts`（弹窗确认后首页
  公告区下载字节一致，收尾废弃夹具公告）。弹窗 overlay
  残留拦截点击的套件口径修正见第 55 轮报告。
- **对接管理页面腿**（第 56 轮，D0015）：`omp-integration.
  spec.ts` 2 例（连接登记开通凭证一次呈现→订单池放行/拒绝；
  接口异常出清→死信重放送达，主体为具 OMP-11.7 权限员工
  夹具，回调替身固定端口 18444）。后端启动补 preferIPv4Stack
  与 OMS 公告弹窗自动关闭竞态修正见第 56 轮报告。
- **三端首页真实数据扩断言**（第 58 轮，WP-10 盘点 #1–#5）：
  OMS real 可用 SKU 缺席断言转数值（approvedProductCount 真源
  + 已审核无库存产品双口径增量）、OMP 全租户标注 + 四卡真实
  数/拆分 + 两值口径名、WMS 五队列 + 两值逐值一致且建设进度
  卡退役缺席；Cucumber home-summary 卷增量核验同批落地。
  TC-WP10-004/007 转全转，006 维持部分转（C 类 #6 区间单量/
  #7 费用卡/#8 人效待 Justin 拍板）。
- **首页区间单量/费用卡扩断言**（第 59 轮，WP-10 盘点
  #6/#7，D0016）：三端 home-cards 既有例内扩区间卡腿——
  默认近 7 日、自定义过去区间、逐币种费用、已产生/已结算
  切换、重置，数值与三端 `/home/range` REST 真源逐值一致
  （共享 helper `lib/home-range.ts`）；OMP 另扩错误区注入腿。
  Cucumber home-range 卷增量核验同批落地。TC-WP10-006
  剩余腿转全转，#8 人效按裁定本期不做。
- **预报池页签例**（第 60 轮，盘点 A2）：omp-integration
  增 1 例——双筛选（类型×状态命中/滤除）、详情抽屉、放行
  回填 IB 单号与终态拒绝禁用、运营拒绝、接口异常页双
  落点呈现（预报池 # 不混订单池 #）；Cucumber
  integration-exec 卷同批落地。盘点 A1/A2/A3 QA 接续销项。
- **试算页逐箱例**（第 61 轮，盘点 A12）：omp-trial-box-weights
  增 1 例——默认锚点总计 6.5000、合法逐箱进试算、负值
  拦截明示；Cucumber backlog-a7a12 卷同批落地。盘点
  A7/A8/A11/A12 QA 接续销项。
- **A14–A21 页面腿**（第 62 轮，盘点 A14/A15/A17/A18/
  A19/A20/A21）：omp/oms-backlog-a14a21 增 6 例——
  确认框 testid 定位与缩短有效期确认（TC-WP07-017
  页面腿，方案页签 mock 面）、分区行增删、箱/退货
  库存页查询、新建客户选负责员工与新建员工选角色
  落库回读、OMS 详情异常表、OMS 通用费用明细页；
  Cucumber backlog-a5a21 卷同批落地。盘点 A5/A14/
  A15/A17/A18/A19/A20/A21 QA 接续销项。
- **B1/B3/B5/A16 页面腿**（第 63 轮，D0017 B1/B3/B5 +
  盘点 A16）：omp/oms/wms-round63-b1b5 增 7 例——
  悬空菜单锁藏不展示 + 直达明示未开放、单位标注
  抽验、三端看板勾选与端过滤、xlsx 段表矩阵式落表
  与长表式原子失败定位；Cucumber round63-b1b5 卷
  同批落地（ClamAV + 看板数据面）。后端强制 clamav
  provider，跑全量前确认本机 clamd 运行。
- **平台层骨架页面腿**（第 64 轮，D0017 B2）：
  omp-platform 增 2 例——登记弹窗七平台选项、待授权行
  未授权同步动作禁用、发起授权未配置凭证明示
  PLATFORM_NOT_CONFIGURED 落错误区、同步设置比例钳制
  与保存呈现、映射维护落表、同步记录弹窗、解绑确认后
  已解绑禁用；Cucumber round64-platform 卷同批落地
  （数据面 + D-64-01 缺陷隔离腿）。QA 栈只注入测试用
  webhook secret、应用凭证未配置口径同 automation。
- 套件现行规模：冒烟 3 + G1 5 + G2 4 + G3 4 + G4 2 + G5 1
  + G6 3 + G7 10 + 公告附件 2 + 对接管理 3 + 试算逐箱 1
  + A14–A21 页面腿 6 + B1/B3/B5/A16 页面腿 7
  + 平台层页面腿 2 + A26/A29 残腿页面腿 2
  = **55 例**；第 65 轮 wms-round65-residual 两例绿
  （A26 异常件登记选择器停用库位排除——隔离仓夹具、
  停用态 DbTool 直写；A29 WMS 首页供数失败错误区注入
  与切仓重拉）；数字原文见第 65 轮报告。

## 启动方式

```bash
cd qa/e2e
./run-e2e.sh              # 全量：建栈 → 跑冒烟 → 停栈（一条命令）
SKIP_STACK=1 ./run-e2e.sh # 打已在跑的 E2E 栈（配合 KEEP_STACK 调试）
KEEP_STACK=1 ./run-e2e.sh # 全量但跑完保留栈
./run-e2e.sh --stop       # 停本栈（后端 + 三站点 + 专用 PG）
npm test                  # 仅跑 Playwright（栈须已就绪）
```

前置：Node ≥ 20、JDK/Maven 环境与 `scripts/dev-up.sh` 一致；首次运行自动
`npm install`（本工程）与前端依赖/构建。

## 架构与口径

| 环节 | 口径 |
|---|---|
| 后端 | 自管进程（独立 PID/日志于 `.runtime/`，不经 dev-up.sh 固定 PID 文件）；端口 **18082**；profile `dev,devseed`；种子坐标写 `.runtime/seed.env`（`FLEEX_SEED_ENV_FILE` 覆盖，不碰共享 `/tmp/fleex-dev-seed.env`） |
| 数据库 | `scripts/dev-db.sh` 环境覆盖起**专用 PG**：端口 **15461**、库 `fleex_e2e`、数据目录 `/tmp/fleex-e2e-pgdata`，每轮 reset 重建 |
| 鉴权 | 与 run-all.sh 同纪律：legacy 开态仅供员工自举（复用 `qa/automation/bootstrap-employee.mjs`，凭据落 `.runtime/employee.env`），随后**严格模式**（`legacy-header-mode=false`）重启 + 无令牌 401 探针，探针不过拒绝跑套件 |
| 前端 | 三端以 `VITE_API_MODE=real`、`VITE_API_BASE=''`（同源相对基址）、`VITE_TENANT_ID` / `VITE_CUSTOMER_ID` / `VITE_WAREHOUSE_ID`（取种子坐标；后两者为前端既有联调期数值 ID 上下文，第 53 轮补注入）生产构建；产物经 `server/serve.mjs` 静态托管（OMP **5183** / OMS **5184** / WMS **5185**），`/api` 由站点**同源反向代理**转发后端——后端无 CORS 配置，浏览器零跨域（纯测试基建，不动产品口径） |
| 登录 | 走真实登录页（testid 表单），令牌落 `sessionStorage`（`fleex-auth-token`）后以「离页 + 令牌在册」为成功判据；OMS 分阶段登录经 init script 预置种子受信任设备 ID（`fleex-device-id` = 种子 `AUTOMATION_DEVICE_ID`，与 API 套件 loginOms 同口径，产品验证链不变） |
| 定位 | 一律 `data-testid`（清单 frontend/README §13，现行 1334 处）；动态 testid 按种子数据键拼装（如客户代码）；禁止文案/样式定位。Element Plus 把 testid 落在原生 input 上，填写经 `lib/ui.ts` 双落点同语义；el-select 浮层选项无 testid，以 testid 打开浮层后按数据键文本（状态 code / SKU）选定。真实数据回显断言的定位对象仍是 testid 元素 |
| 凭据 | 源文件不写口令字面量：员工凭据运行时读 `.runtime/employee.env`，OMS 演示口令读 `DevSeedRunner` 种子常量定义（单一事实源） |

## 资源隔离口径（与 API 套件 / dev 环境错峰）

| 资源 | dev / run-all.sh | 本套件 |
|---|---|---|
| 后端端口 | 8080 | 18082 |
| PG | 15457 / fleex_dev / `/tmp/fleex-dev-pgdata` | 15461 / fleex_e2e / `/tmp/fleex-e2e-pgdata` |
| PID / 日志 / 坐标 | `/tmp/fleex-dev-app.*`、`/tmp/fleex-dev-seed.env` | `qa/e2e/.runtime/*` |
| 前端站点 | vite dev 5173/5174/5175（联调人工用） | 静态托管 5183/5184/5185 |
| 员工凭据文件 | `/tmp/fleex-qa-employee.env` | `.runtime/employee.env` |

两套件可先后独立运行；**不要同时全量运行**（后端构建与 PG 二进制解压等
共享机器资源，且并行 QA 包有既定错峰纪律）。

## 冒烟场景（基建验证，非 B10 正式转化）

| 文件 | 链路 | 真实数据回显断言 |
|---|---|---|
| `tests/omp.spec.ts` | 员工登录 → 客户列表 | 种子主客户行（行 testid 以 `CUSTOMER_CODE` 为键）在册 |
| `tests/oms.spec.ts` | 客户主账号登录 → 出库单列表 → 账户资产 | 资产表含种子主客户 USD 余额行 |
| `tests/wms.spec.ts` | 员工登录 → 异常件队列 → 处置状态配置 | P0007/D0010 内置三态 `BRAND_NEW / REPAIR_RETURN / DISPOSE` 行在册（后端懒种子经真实 API 落页） |

## B10 转化路线图（26 条 TC-WP10 页面集 + 各卷 UI 腿）

第一批 G1/G2（第 48 轮）、第二批 G3/G4（第 49 轮）、第三批 G5/G6/G7 第一批（第 50 轮）、三缺陷销项 + G7 第二批（第 51 轮）已于 2026-12-12 转化落地；G7 首页卡批（第 53 轮）新增 6 例（4 绿 + D-53-01/D-53-02 两例 fixme，第 54 轮销项全绿）。G7 其余条目可行性登记见第 51/53 轮报告。分组与前置 testid 状态：

| 组 | 内容（来源） | testid 就绪 | 备注 |
|---|---|---|---|
| G1 OMS 账号/下单守卫 | TC-WP01-006 UI 三腿（无下单权限子账号：菜单隐藏 / 直链拦截 / 卡片不可达）；子账号管理面（账号簇新页） | ✅ 已转化（第 48 轮） | 菜单/卡片/直链/正对照/管理面全绿；D-48-01 第 50 轮去 fixme 复跑销项。夹具 = REST 建角色/子账号 + 设备信任行例外（lib/api.ts） |
| G2 WMS 处置簇 | 处置状态配置页 / 退件次品处置面 / 次品弃置单面（P0007 新面，页面级复核） | ✅ 已转化（第 48 轮，4 例绿） | 两面筛选/自定义态新增停用/弃置拦截入队驳回/退件落点切换 |
| G3 WMS 入库/库存 | TC-WP03-006 目标库位选择器腿（只列可用库位）；异常件队列页全量 | ✅ 已转化（第 49 轮，D-49-01 第 51 轮销项） | 异常件队列 3 例 + 移库选择器腿 1 例全绿（`wms-transfer-target-location-select` 只列启用库位、不含系统虚拟位） |
| G4 OMP 计费页 | TC-WP09-005 账单生成日期选择器「选择今日」腿；费用项 `dispositionAction` 输入（`omp-pricing-fee-disposition-action-input`） | ✅ 已转化（第 49 轮，D-49-02 第 51 轮销项） | dispositionAction 面 1 例 + 日期腿 1 例全绿（`omp-bill-generate-date-picker` 允许选今日、文本填入更新内部值） |
| G5 OMS 预警呈现 | TC-WP07-023 OMS 首页预警弹窗 / 红标腿 | ✅ 已转化（第 50 轮，D-50-01 第 51 轮销项） | REST 阈值 999999 触发红标 + 弹窗、确认后红标保留、清除阈值刷新消失，1 例绿 |
| G6 主数据下拉 | TC-WP02-001 业务下拉腿（停用仓不进业务下拉）等各页下拉呈现 | ✅ 已转化（第 50 轮，3 例绿） | 转运建单仓库选择器/入库仓库筛选/异常件仓库筛选，启用仓+种子仓在列、停用仓不在列 |
| G7 TC-WP10 页面集其余 | WP-10 卷 18 条中未被 G1–G6 吸收者 | 🔶 首页卡批已转化（第 53 轮，累计 10 例绿；D-53 双缺陷第 54 轮销项） | TC-WP10-017 深链 2 例 + 003 页签计数 1 例 + 002 状态即时一致 1 例 + 004/006/007 首页卡/选品/三端范围 6 例绿（含 D-53-01 在途增量与 D-53-02 WMS 当前仓库卡，第 54 轮去 fixme 销项）。004/007 第 58 轮转全转、006 剩余腿（#6/#7）第 59 轮转全转（#8 人效按 D0016 本期不做）；008–016 等登记见第 53 轮报告（平台层后续期、悬空菜单节点待总控定夺） |

## run-all.sh 接入形态（第 49 轮落地）

- `qa/automation/run-all.sh` 已增可选段：`WITH_E2E=1` 时在 Playwright
  API + Cucumber 全绿后追加调用 `qa/e2e/run-e2e.sh`（独立栈、独立
  报告），E2E 失败同样使 run-all 非零退出；**默认关**——E2E 从零
  全栈约 7 分 40 秒（第 49 轮实测：后端构建/种子/三端生产构建约
  4 分 40 秒 + Playwright 本体 3.0 分钟），显著拉长收尾门，夜间
  回归（Jenkins 分工提案）再考虑默认开。
- 开启时 run-all 先停 dev 后端再跑 E2E（两栈不并行全量，资源隔离
  口径不变）；互扰验证数字见第 49 轮报告。
