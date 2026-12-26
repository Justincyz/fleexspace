import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { resetSharedLocalPdaDeviceStore } from '@fleex/shared'
import PdaDevicesView from '../views/PdaDevicesView.vue'
import { mountPage, seedSession } from './helpers'

/**
 * OMP PDA 设备管理页（backend §128，契约 OMP v1.0.52）mock 面：
 * 设备列表呈现、签发令牌弹窗（二维码 + 明文一次 + 过期明示）、
 * 停用经确认落状态。
 */
// PDA 仓单例（深挖三十轮）跨用例隔离
beforeEach(() => resetSharedLocalPdaDeviceStore())

afterEach(() => {
  document.body.innerHTML = ''
})

async function settle() {
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await nextTick()
}

describe('OMP PDA 设备管理页', () => {
  it('种子设备列表呈现 + 签发弹窗二维码/明文 + 停用确认落状态', async () => {
    seedSession({ profile: { account: 'omp-admin' } as never })
    const wrapper = await mountPage(PdaDevicesView)
    expect(wrapper.find('[data-testid="omp-pda-devices-table"]').exists()).toBe(true)
    expect(wrapper.text()).toContain('UROVO-2026-001')
    expect(wrapper.text()).toContain('ZEBRA-2026-003')
    expect(wrapper.find('[data-testid="omp-pda-devices-error"]').exists()).toBe(false)

    await wrapper.find('[data-testid="omp-pda-devices-issue-button"]').trigger('click')
    await settle()
    const plaintext = document.body.querySelector(
      '[data-testid="omp-pda-devices-token-plaintext"]',
    )
    expect(plaintext?.textContent?.trim()).toMatch(/^[A-Za-z0-9_-]{43}$/)
    expect(
      document.body.querySelector('[data-testid="omp-pda-devices-token-qr"]'),
    ).not.toBeNull()
    expect(document.body.textContent).toContain('24 小时、一次性')
    document.body.querySelector<HTMLButtonElement>('.el-dialog__headerbtn')?.click()
    await settle()

    const toggle = wrapper.find('[data-testid="omp-pda-devices-row-toggle-7001"]')
    expect(toggle.text()).toBe('停用')
    await toggle.trigger('click')
    await settle()
    const confirmBtn = document.body.querySelector(
      '[data-testid="omp-pda-devices-toggle-dialog-confirm"]',
    )
    expect(confirmBtn).toBeTruthy()
    ;(confirmBtn as HTMLButtonElement).click()
    await settle()
    await new Promise((resolve) => setTimeout(resolve, 400))
    await settle()
    expect(wrapper.find('[data-testid="omp-pda-devices-row-toggle-7001"]').text()).toBe('启用')
  })
})
