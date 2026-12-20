import { expect, type Page } from '@playwright/test';

/**
 * 页面对象（轻量）：只封装 testid 定位与到达断言，不封装业务操作。
 * testid 清单来源 frontend/README §13（现行 1275 处）；三端 hash 路由，goto 一律 '/#<path>'；动态 testid 按
 * 种子数据键拼装（如客户代码），不使用文案/样式定位。
 */

export class OmpCustomersPage {
  constructor(private readonly page: Page) {}

  async goto(): Promise<void> {
    await this.page.goto('/#/customer/list');
    await expect(this.page.getByTestId('omp-customer-table')).toBeVisible();
  }

  /** 真实数据回显：种子主客户行（行操作 testid 以客户代码为键）渲染在册。 */
  async expectCustomerRow(customerCode: string): Promise<void> {
    await expect(this.page.getByTestId(`omp-customer-row-edit-${customerCode}`)).toBeVisible();
  }
}

export class OmsOutboundPage {
  constructor(private readonly page: Page) {}

  async goto(): Promise<void> {
    await this.page.goto('/#/service/outbound');
    await expect(this.page.getByTestId('oms-outbound-table')).toBeVisible();
    await expect(this.page.getByTestId('oms-outbound-create')).toBeVisible();
  }
}

export class OmsAccountAssetsPage {
  constructor(private readonly page: Page) {}

  async goto(): Promise<void> {
    await this.page.goto('/#/account/assets');
    await expect(this.page.getByTestId('oms-account-table')).toBeVisible();
  }

  /**
   * 真实数据回显（2026-12-12 首跑按真实页面结构校准；第 86 轮
   * frontend §91 流水改 real 分页取数后校准）：资产页为余额流水表、
   * 币种不在表内列而在币种选择器（默认 USD）；断言选择器回显币种 +
   * 流水表含真实夹具流水号（REST 充值入账落页，非空表/mock 冒充）。
   */
  async expectCurrencyRow(currency: string, flowSerialNo: string): Promise<void> {
    await expect(this.page.getByTestId('oms-account-currency-select')).toContainText(currency);
    await expect(this.page.getByTestId('oms-account-table')).toContainText(flowSerialNo);
  }
}

export class WmsExceptionsPage {
  constructor(private readonly page: Page) {}

  async goto(): Promise<void> {
    await this.page.goto('/#/outbound/exceptions');
    await expect(this.page.getByTestId('wms-exceptions-table')).toBeVisible();
    await expect(this.page.getByTestId('wms-exceptions-register')).toBeVisible();
  }
}

export class WmsDispositionStatesPage {
  constructor(private readonly page: Page) {}

  async goto(): Promise<void> {
    await this.page.goto('/#/internal/disposition-states');
    await expect(this.page.getByTestId('wms-disposition-states-table')).toBeVisible();
  }

  /**
   * 真实数据回显：P0007/D0010 处置状态集内置三态（后端懒种子）逐一在册——
   * 行编辑 testid 以状态 code 为键：BRAND_NEW / REPAIR_RETURN / DISPOSE。
   */
  async expectBuiltinStates(): Promise<void> {
    for (const code of ['BRAND_NEW', 'REPAIR_RETURN', 'DISPOSE']) {
      await expect(this.page.getByTestId(`wms-disposition-states-row-edit-${code}`)).toBeVisible();
    }
  }
}
