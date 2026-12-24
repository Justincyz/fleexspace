import { afterEach, describe, expect, it } from 'vitest'
import ProfileView from '../views/ProfileView.vue'
import { mountPage, seedSession } from './helpers'
import { session } from '../session'

/** 深挖十七轮·前端：个人中心空字段明示「—」不呈空白（三端同口径）。 */
afterEach(() => {
  document.body.innerHTML = ''
})

describe('深挖十七轮·WMS', () => {
  it('个人中心空字段明示「—」', async () => {
    seedSession()
    if (session.result) {
      session.result.profile.email = ''
      session.result.profile.phone = ''
    }
    const wrapper = await mountPage(ProfileView)
    const card = wrapper.find('[data-testid="wms-profile-card"]')
    expect(card.exists()).toBe(true)
    expect(card.text()).toContain('—')
  })
})
