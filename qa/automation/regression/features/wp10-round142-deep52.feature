# language: zh-CN
# QA 第 142 轮：深挖五十二轮黑盒（backend §172，D-141-01 修复）。
# REST 面核验：custom token 真实录入成功路真库跑通（backing
# ACTIVE 形状补齐、重录不轮换、解绑 DISABLED）；backing 不可
# 经 ERP 连接面审核/轮换/改状态（守卫明示拒绝）。R141-02 造景
# 同批改回真实录入路。无新增 TC-WP 编号。

功能: 第 142 轮 深挖五十二轮

  背景:
    假如 演示种子已装载且服务可达

  场景: R142-01 custom token 真实录入成功 backing 形状补齐
    那么 custom token 录入成功语义正确

  场景: R142-02 backing 守卫拒绝 ERP 面误用
    那么 backing 守卫拒绝语义正确
