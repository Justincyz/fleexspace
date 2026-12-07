# seed — 基础种子数据

初始化系统所需的基础数据（币种、国家、计量单位、系统字典等），可按版本维护。

规则：
- 只放系统运行必需的基础数据；测试场景数据放 `fixtures/`。
- **黄金数据集禁止混入本目录**（见 `golden-dataset/` 与 AGENTS.md §6）。
- 种子脚本须可重复执行（幂等），不依赖执行顺序之外的隐含状态。

当前状态：
- 联调演示数据集（2026-12-07，联调轮）：定义见 `dev-demo-dataset.md`；执行体为后端
  DevSeedRunner（devseed profile），经 `scripts/dev-up.sh --seed` 装载。演示数据经服务层
  落库（非裸 SQL），与黄金数据集严格分离。
