# language: zh-CN
# QA 第 129 轮：深挖三十八/三十九轮黑盒（backend §158/§159 +
# frontend §131/§132）。REST 面核验：PDA bind-token 四状态回查
# 与撤销语义、OMP-7.12 菜单授权可见性、工单/公告附件 summary
# 定界与剩余递减。过期/他租户令牌以 DbTool 摆位（同既有先例），
# 断言全走 REST。前端腿在 qa/e2e round129 卷。无新增 TC-WP 编号。

功能: 第 129 轮 深挖三十八三十九轮

  背景:
    假如 演示种子已装载且服务可达

  场景: R129-01 bind-token四状态回查与元数据不回显
    那么 bind-token四状态语义正确

  场景: R129-02 bind-token撤销即失效幂等与拒绝面
    那么 bind-token撤销语义正确

  场景: R129-03 OMP-7.12菜单授权可见性
    那么 PDA菜单授权语义正确

  场景: R129-04 工单附件summary定界与剩余递减
    那么 工单附件summary语义正确

  场景: R129-05 公告附件summary定界与剩余递减
    那么 公告附件summary语义正确
