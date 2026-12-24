import { afterEach, describe, expect, it } from 'vitest'
import { nextTick } from 'vue'
import { flushPromises } from '@vue/test-utils'
import AccountsView from '../views/AccountsView.vue'
import ProfileView from '../views/ProfileView.vue'
import { mountPage, seedSession } from './helpers'
import { session } from '../session'

/**
 * 深挖十七轮·前端：① mock 子账号重置密码点取消不产生未处理 reject
 * （与 OMP 客户重置/OMS 启停同口径）；② 个人中心空字段明示「—」。
 */
afterEach(() => {
  document.body.innerHTML = ''
})

async function settle() {
  await flushPromises()
  await nextTick()
  await new Promise((resolve) => setTimeout(resolve, 60))
  await flushPromises()
}

describe('深挖十七轮·OMS', () => {
  it('子账号重置密码点取消：无成功提示、无未处理 reject', async () => {
    seedSession()
    const unhandled: unknown[] = []
    const onUnhandled = (event: PromiseRejectionEvent) => unhandled.push(event.reason)
    window.addEventListener('unhandledrejection', onUnhandled)
    try {
      const wrapper = await mountPage(AccountsView)
      const btn = wrapper
        .findAll('button')
        .find((b) => b.attributes('data-testid')?.startsWith('oms-accounts-row-reset-password-'))
      expect(btn).toBeTruthy()
      await btn?.trigger('click')
      await settle()
      const box = document.body.querySelector('.el-message-box')
      const cancel = [...(box?.querySelectorAll('button') ?? [])].find(
        (b) => b.textContent?.trim() === '取消',
      )
      expect(cancel).toBeTruthy()
      cancel?.click()
      await settle()
      expect(document.body.textContent).not.toContain('密码已重置（Mock）')
      expect(unhandled).toEqual([])
    } finally {
      window.removeEventListener('unhandledrejection', onUnhandled)
    }
  })

  it('个人中心空字段明示「—」、所属客户不呈空括号', async () => {
    seedSession()
    if (session.result) {
      session.result.profile.email = ''
      session.result.profile.phone = ''
      session.result.profile.customerName = undefined
      session.result.profile.customerCode = undefined
    }
    const wrapper = await mountPage(ProfileView)
    const card = wrapper.find('[data-testid="oms-profile-card"]')
    expect(card.exists()).toBe(true)
    expect(card.text()).toContain('—')
    expect(card.text()).not.toContain('（）')
  })
})
