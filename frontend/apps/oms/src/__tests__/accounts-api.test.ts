import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { flushPromises } from '@vue/test-utils'
import { ElSelect } from 'element-plus'
import { MOCK_API_CREDENTIALS, MOCK_OMS_ROLES } from '@fleex/shared'
import AccountsView from '../views/AccountsView.vue'
import ApiInfoView from '../views/ApiInfoView.vue'
import { mountPage, seedSession } from './helpers'

beforeEach(() => {
  seedSession({ account: 'musetest' })
})
afterEach(() => {
  document.body.innerHTML = ''
})

describe('OMS 账号管理（第 1 波 #10）', () => {
  it('子账号列表含仓库范围与本人联系方式（F5 口径）', async () => {
    const wrapper = await mountPage(AccountsView, { tab: 'accounts' })
    const text = wrapper.text()
    expect(text).toContain('musetestsub01')
    expect(text).toContain('MUSEZIYING')
    expect(text).toContain('sub01@musetest.example')
  })

  it('下单能力随角色走（F13 定案 A）：只看角色不可、操作员角色可', async () => {
    const wrapper = await mountPage(AccountsView, { tab: 'roles' })
    const text = wrapper.text()
    expect(text).toContain('MUSETEST子账号角色')
    expect(text).toContain('未授予')
    expect(text).toContain('已授予（可下单）')
  })

  it('新建子账号未选角色被拦截并提示（TC-WP01-003）', async () => {
    const wrapper = await mountPage(AccountsView, { tab: 'accounts' })
    const createButton = wrapper.findAll('button').find((b) => b.text() === '新建子账号')
    await createButton?.trigger('click')
    await flushPromises()
    // 先填账号，越过第一道「子账号不能为空」校验
    const accountInput = document.body.querySelector<HTMLInputElement>('.el-dialog input')
    if (accountInput) {
      accountInput.value = 'f14sub001'
      accountInput.dispatchEvent(new Event('input', { bubbles: true }))
    }
    // 清空角色（新建弹窗默认预选第一个角色），再提交应被「角色不能为空」拦截
    const roleSelect = wrapper
      .findAllComponents(ElSelect)
      .find((s) => s.props('modelValue') === MOCK_OMS_ROLES[0]?.id)
    await roleSelect?.vm.$emit('update:modelValue', '')
    await flushPromises()
    const saveButton = Array.from(document.body.querySelectorAll('button')).find(
      (b) => b.textContent === '保存',
    ) as HTMLButtonElement
    saveButton.click()
    await new Promise((r) => setTimeout(r, 0))
    await flushPromises()
    expect(document.body.textContent).toContain('角色不能为空')
    // 拦截后弹窗保持打开、子账号未被创建
    expect(document.body.querySelector('.el-dialog')?.textContent).toContain('新建子账号')
    expect(wrapper.text()).not.toContain('f14sub001')
  })
})

describe('OMS API 信息（第 1 波 #11）', () => {
  it('展示 App Key 与凭证元信息，Secret 只显示掩码、永不回显明文（§4.5）', async () => {
    const wrapper = await mountPage(ApiInfoView)
    const text = wrapper.text()
    expect(text).toContain('AK5PAE001DEMOKEY')
    // 掩码形态（主数据簇接线包对齐后端 ApiKeyView 口径）：固定掩码 ******** +
    // 长度标注，明文全串不得出现（不再用首尾 2 位形态）
    expect(text).toContain('********')
    expect(text).toContain(`长度 ${MOCK_API_CREDENTIALS[0]?.appSecret.length ?? 0}`)
    // 负断言针对 Mock 真实 Secret 全串（旧断言字符串与真实值不一致、恒真空转，QA 第 4 轮 S3-1）
    const realSecret = MOCK_API_CREDENTIALS[0]?.appSecret ?? ''
    expect(realSecret.length).toBeGreaterThan(8)
    expect(text).not.toContain(realSecret)
    expect(text).toContain('客户创建时系统自动生成')
  })
})
