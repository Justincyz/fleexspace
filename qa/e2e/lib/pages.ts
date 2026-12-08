import { expect, type Page } from '@playwright/test';

/**
 * 页面对象（轻量）：只封装 testid 定位与到达断言，不封装业务操作。
 * testid 清单来源 frontend/README §13（现行 881 处）；动态 testid 按
 * 种子数据键拼装（如客户代码），不使用文案/样式定位。
 */

export class OmpCustomersPage {
  constructor(private readonly page: Page) {}

  async goto(): Promise<void> {
    await this.page.goto('/customer/list');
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
    await this.page.goto('/service/outbound');
    await expect(this.page.getByTestId('oms-outbound-table')).toBeVisible();
    await expect(this.page.getByTestId('oms-outbound-create')).toBeVisible();
  }
}

export class OmsAccountAssetsPage {
  constructor(private readonly page: Page) {}

  async goto(): Promise<void> {
    await this.page.goto('/account/assets');
    await expect(this.page.getByTestId('oms-account-table')).toBeVisible();
  }

  /** 真实数据回显：种子主客户 USD 余额行渲染（断言对象为 testid 表格内容）。 */
  async expectCurrencyRow(currency: string): Promise<void> {
    await expect(this.page.getByTestId('oms-account-table')).toContainText(currency);
  }
}

export class WmsExceptionsPage {
  constructor(private readonly page: Page) {}

  async goto(): Promise<void> {
    await this.page.goto('/outbound/exceptions');
    await expect(this.page.getByTestId('wms-exceptions-table')).toBeVisible();
    await expect(this.page.getByTestId('wms-exceptions-register')).toBeVisible();
  }
}

export class WmsDispositionStatesPage {
  constructor(private readonly page: Page) {}

  async goto(): Promise<void> {
    await this.page.goto('/internal/disposition-states');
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
