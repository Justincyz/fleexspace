# language: zh-CN
# QA 第 63 轮：B1/B3/B4/B5 + A16 核验（REST 数据面；页面腿归
# E2E omp/oms/wms-round63-b1b5）。口径 = D0017 五项定案 +
# frontend/README §72（A16 xlsx）/§73（B1 锁藏/B3 单位标注）/
# §74（B5 前端勾选）+ backend/README §91（B5 字段目录 47 字段，
# 契约 OMP v1.0.36 / OMS v1.0.31 / WMS v1.0.24）+ database/
# README ClamAV 节（B4 自建 clamd，provider=clamav 时
# require-scan 强制生效）。本轮起 run-all 两栈后端带
# FLEEX_ANNOUNCEMENT_ATTACHMENT_SCAN_PROVIDER=clamav（本机
# clamd 127.0.0.1:3310），旧附件卷 NOT_SCANNED 断言按 B4
# 口径改 PASSED（附件不再以未扫描形态上线）。
# 造景：看板配置以演示账号/种子仓为归属，场景末恢复默认勾选
# 形态（PUT 回默认可见集）；ClamAV 公告标题 RUN 后缀、场景内
# 废弃清理；fail-closed 腿停 clamd 后上传拒收、随即重启 clamd
# 并复验放行（停/起走 scripts/clamav-local.sh）。

功能: 第 63 轮 B4 病毒扫描 + B5 看板字段目录

  背景:
    假如 演示种子已装载且服务可达

  场景: R63-01 ClamAV 扫描——正常附件 PASSED、EICAR 隔离 QUARANTINED 且发布拦截
    那么 正常附件扫描通过且 EICAR 附件隔离不可发布

  场景: R63-02 ClamAV fail-closed——停 clamd 上传拒收不留行、重启后恢复放行
    那么 停扫描服务上传被拒收且重启后扫描恢复

  场景: R63-03 看板目录三端——47 字段同源、端过滤、公式与人效口径明示
    那么 三端看板目录完整且公式人效口径明示

  场景: R63-04 看板勾选保存——顺序显隐参数持久、非法重复不适用三路 400、归属隔离
    那么 看板勾选保存排序参数与归属隔离正确

  场景: R63-05 看板取值——三端范围、公式逐值、逐币种、人效未采集
    那么 三端看板取值范围与公式逐值正确
