import * as fs from 'node:fs';

/**
 * QA 自动化员工凭据加载：bootstrap-employee.mjs 自举建员工后把凭据写到
 * /tmp/fleex-qa-employee.env（KEY=value 逐行，格式与种子坐标文件同口径）。
 * 路径可用 FLEEX_QA_EMPLOYEE_ENV_FILE 覆盖。
 *
 * 种子（DevSeedRunner）只建 OMS 客户账号、不建平台员工；员工账号由自举
 * 脚本经 OMP「建角色/建员工」端点创建（legacy 过渡开态），见 README。
 */
export interface EmployeeEnv {
  QA_EMP_ACCOUNT: string;
  QA_EMP_PASSWORD: string;
  [key: string]: string;
}

let cached: EmployeeEnv | undefined;

export function loadEmployeeEnv(): EmployeeEnv {
  if (cached) return cached;
  const file = process.env.FLEEX_QA_EMPLOYEE_ENV_FILE ?? '/tmp/fleex-qa-employee.env';
  if (!fs.existsSync(file)) {
    throw new Error(
      `缺少 QA 员工凭据文件 ${file}：先对 legacy 过渡开态的 dev 服务执行 node bootstrap-employee.mjs 自举员工账号（run-all.sh 全量模式自动执行，见 qa/automation/README.md）`,
    );
  }
  const raw: Record<string, string> = {};
  for (const line of fs.readFileSync(file, 'utf8').split('\n')) {
    const m = line.match(/^([A-Z0-9_]+)=(.*)$/);
    if (m) raw[m[1]] = m[2].trim();
  }
  for (const k of ['QA_EMP_ACCOUNT', 'QA_EMP_PASSWORD']) {
    if (!raw[k]) throw new Error(`QA 员工凭据 ${k} 缺失（文件 ${file}）`);
  }
  cached = raw as EmployeeEnv;
  return cached;
}
