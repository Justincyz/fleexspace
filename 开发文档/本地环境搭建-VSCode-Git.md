# 本地环境搭建 — VS Code + Git（M1 Mac）

为领星复刻项目准备，2026-12-03。背景：2026-12-03 10:46 用户问「开始写代码时，如何在我本地安装编程工具，VS Code 是否可行」；Muse 当时已答复分工——代码主战场在 Muse 环境（Python 3.12、Node 24、git 已有），用户 Mac 只做审代码、跑起来看的窗口，安装须用户自己动手（Muse 无 Mac 终端权限，且装软件要输管理员密码）。

本指南不依赖「自用还是做产品」的方向决定，装好后两种方向都能用；技术栈定下来后再补扩展和本地启动说明。

## 适用机器

- 用户的 YC MBP M1（M1 MacBook Pro，Apple Silicon），见领星复刻配对记录。
- 选 **Apple Silicon** 版 VS Code，不要选 Intel 版；拿不准就选 Universal 版。

## 步骤 1 — 装 VS Code（约 5 分钟）

1. 打开 https://code.visualstudio.com/download （官网，免费；VS Code 不在 Mac App Store 上架，App Store 里同名应用不是官方版）。
2. 下载 **Mac for Apple silicon**（约 268 MB），需要 macOS 12.0 或以上。
3. 打开下载的 .dmg，把 **Visual Studio Code.app 拖进「应用程序」**文件夹。
4. 第一次打开时 macOS 可能弹 Gatekeeper 提示，点「打开」即可；要输管理员密码时输你自己的 Mac 密码。

## 步骤 2 — 检查 Git（约 2 分钟）

1. 在 Mac 上打开「终端」（Terminal，Spotlight 搜 Terminal）。
2. 依次运行：
   ```bash
   git --version
   code --version
   ```
3. 预期：`git --version` 有输出即可（macOS 自带 Git；若提示安装开发者工具，按提示装 Xcode Command Line Tools）。
4. 若 `code --version` 提示找不到命令：在 VS Code 里按 `Cmd+Shift+P`，运行 **Shell Command: Install 'code' command in PATH**，再重开终端重试。

## 步骤 3 — 把仓库 clone 下来（约 3 分钟）

仓库：私有仓库 **Justincyz/fleexspace**（用户 2026-12-01 自建；内有 README + 「开发文档/」文件夹，33 份领星复刻文档已同步）。

```bash
cd ~/Documents
git clone https://github.com/Justincyz/fleexspace.git
code fleexspace
```

- clone 私有仓库时会弹 GitHub 登录：用你自己的 GitHub 账号 **Justincyz** 登录即可，不要把密码发给 Muse。
- 以后 Muse 每推一次新代码，你在 VS Code 里点左下角同步 / 运行 `git pull` 就能看到 diff、批注、提意见。

## 步骤 4 — 验证装好了

- VS Code 能打开，左侧能看到 `fleexspace` 文件夹和里面的「开发文档/」。
- 终端里 `git --version` 和 `code --version` 都有输出。
- 以上三项都过，本地审代码的环境就绪。

## 之后再补（等方向和技术栈定了）

- 按定下的技术栈装对应扩展和本地运行环境，届时在仓库里放一份本地启动说明（装什么、什么命令）。
- 跑不通时把终端报错原文发给 Muse，Muse 改完再推。

## 注意事项

- Muse 不代装、不代输管理员密码、不代填 GitHub 密码。
- 不要用额外的 token 额度跑领星任务（用户 2026-11-21 重申的额度规则）；本指南不涉及。
