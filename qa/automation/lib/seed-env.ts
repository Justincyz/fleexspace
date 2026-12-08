import * as fs from 'node:fs';

/**
 * 种子坐标加载：DevSeedRunner 装载演示种子后把关键 ID 写到
 * /tmp/fleex-dev-seed.env（见 backend/README-后端进度.md §16.3、
 * database/seed/dev-demo-dataset.md）。路径可用 FLEEX_SEED_ENV_FILE 覆盖。
 *
 * 文件格式与 scripts/dev-smoke.sh 消费的同一份：KEY=value 逐行。
 */
export interface SeedEnv {
  TENANT_ID: number;
  CUSTOMER_ID: number;
  CUSTOMER_CODE: string;
  CUSTOMER2_ID: number;
  WAREHOUSE_ID: number;
  PRODUCT_ID_SKU: number;
  PRODUCT_ID_HEAVY: number;
  PRODUCT_ID_HEAVY2: number;
  INBOUND_ID: number;
  OMS_ACCOUNT: string;
  OMS_ACCOUNT2: string;
  /** 种子为演示账号预置的设备信任 deviceId（backend/README §24）；老种子文件可能没有此键，故可选。 */
  OMS_DEVICE_ID?: string;
  /**
   * QA 夹具客户三坐标（backend/README §26：无报价方案/余额 −0.1200/设备信任预置，
   * TC-WP06-005 专用）。老种子文件可能没有这些键，故可选——用到时由 step 断言存在。
   */
  CUSTOMER3_ID?: number;
  CUSTOMER3_CODE?: string;
  PRODUCT_ID_SKU3?: number;
  OMS_ACCOUNT3?: string;
  /**
   * 仅次品库存夹具产品坐标（backend/README §28：DEV-SKU-DEFECT，次品 ×5、
   * 正品可用 0，TC-WP05-002 专用）。老种子文件可能没有此键，故可选——
   * 用到时由 step 断言存在。
   */
  PRODUCT_ID_DEFECT?: number;
  [key: string]: string | number | undefined;
}

let cached: SeedEnv | undefined;

export function loadSeedEnv(): SeedEnv {
  if (cached) return cached;
  const file = process.env.FLEEX_SEED_ENV_FILE ?? '/tmp/fleex-dev-seed.env';
  if (!fs.existsSync(file)) {
    throw new Error(
      `缺少种子坐标文件 ${file}：先在仓库根执行 scripts/dev-up.sh --seed 装载演示种子（见 qa/automation/README.md）`,
    );
  }
  const raw: Record<string, string> = {};
  for (const line of fs.readFileSync(file, 'utf8').split('\n')) {
    const m = line.match(/^([A-Z0-9_]+)=(.*)$/);
    if (m) raw[m[1]] = m[2].trim();
  }
  const num = (k: string): number => {
    const v = Number(raw[k]);
    if (!raw[k] || Number.isNaN(v)) throw new Error(`种子坐标 ${k} 缺失或非数字（文件 ${file}）`);
    return v;
  };
  const str = (k: string): string => {
    if (!raw[k]) throw new Error(`种子坐标 ${k} 缺失（文件 ${file}）`);
    return raw[k];
  };
  cached = {
    TENANT_ID: num('TENANT_ID'),
    CUSTOMER_ID: num('CUSTOMER_ID'),
    CUSTOMER_CODE: str('CUSTOMER_CODE'),
    CUSTOMER2_ID: num('CUSTOMER2_ID'),
    WAREHOUSE_ID: num('WAREHOUSE_ID'),
    PRODUCT_ID_SKU: num('PRODUCT_ID_SKU'),
    PRODUCT_ID_HEAVY: num('PRODUCT_ID_HEAVY'),
    PRODUCT_ID_HEAVY2: num('PRODUCT_ID_HEAVY2'),
    INBOUND_ID: num('INBOUND_ID'),
    OMS_ACCOUNT: str('OMS_ACCOUNT'),
    OMS_ACCOUNT2: str('OMS_ACCOUNT2'),
    OMS_DEVICE_ID: raw['OMS_DEVICE_ID'] || undefined,
    CUSTOMER3_ID: raw['CUSTOMER3_ID'] ? num('CUSTOMER3_ID') : undefined,
    CUSTOMER3_CODE: raw['CUSTOMER3_CODE'] || undefined,
    PRODUCT_ID_SKU3: raw['PRODUCT_ID_SKU3'] ? num('PRODUCT_ID_SKU3') : undefined,
    OMS_ACCOUNT3: raw['OMS_ACCOUNT3'] || undefined,
    PRODUCT_ID_DEFECT: raw['PRODUCT_ID_DEFECT'] ? num('PRODUCT_ID_DEFECT') : undefined,
  };
  return cached;
}
