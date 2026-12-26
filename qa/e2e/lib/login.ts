import { expect, type Page } from '@playwright/test';
import { authTokenStorageKey, DEVICE_ID_STORAGE_KEY, OMS_TRUSTED_DEVICE_ID } from './env';
import { fillByTestId } from './ui';

/**
 * 三端真实登录流（走登录页表单，令牌落 sessionStorage 的现行机制）。
 * 定位一律 data-testid（<端>-login-username-input / -password-input / -submit）。
 */

type End = 'omp' | 'oms' | 'wms';

async function fillLoginForm(page: Page, end: End, account: string, password: string): Promise<void> {
  await page.goto('/#/login');
  // Element Plus 把 testid 直接落在原生 input 上（2026-12-12 首跑实测），
  // 经 fillByTestId 双落点同语义填写，不假设容器结构。
  await fillByTestId(page, `${end}-login-username-input`, account);
  await fillByTestId(page, `${end}-login-password-input`, password);
  await page.getByTestId(`${end}-login-submit`).click();
}

/** 登录成功判据：离开 /login 且 sessionStorage 已落令牌（不靠文案断言）。 */
export async function expectLoggedIn(page: Page, end: End): Promise<void> {
  // 三端均为 hash 路由（createWebHashHistory）：登录后 URL 形如 /login#/home，
  // 路径段恒为首访路径，判据须落在 hash 段离开 #/login（2026-12-12 首跑实测）。
  await expect(page).not.toHaveURL(/#\/login/);
  await expect
    .poll(async () => page.evaluate((key) => window.sessionStorage.getItem(key), authTokenStorageKey(end)), {
      message: '登录后 sessionStorage 应落分端令牌键 fleex-auth-token-<end>',
    })
    .not.toBeNull();
}

/** OMP / WMS 员工登录（bootstrap 自举的 qaauto，两端共用）。 */
export async function loginAsEmployee(page: Page, end: 'omp' | 'wms', account: string, password: string): Promise<void> {
  await fillLoginForm(page, end, account, password);
  await expectLoggedIn(page, end);
}

/**
 * OMS 客户登录：先经 init script 预置种子受信任设备 ID（sessionStorage
 * fleex-device-id），再走登录页——分阶段登录直达 SUCCESS，不触发验证码步。
 * init script 须在页面任何脚本前执行，故每个 OMS 用例在 goto 前调用本函数
 * 准备 context 级脚本（对当前 page 所属 context 生效）。
 */
export async function prepareOmsTrustedDevice(page: Page): Promise<void> {
  await page.context().addInitScript(
    ({ key, deviceId }) => {
      window.sessionStorage.setItem(key, deviceId);
    },
    { key: DEVICE_ID_STORAGE_KEY, deviceId: OMS_TRUSTED_DEVICE_ID },
  );
}

export async function loginAsOmsCustomer(page: Page, account: string, password: string): Promise<void> {
  await fillLoginForm(page, 'oms', account, password);
  await expectLoggedIn(page, 'oms');
}
