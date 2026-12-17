import { describe, expect, it } from 'vitest'
import { sanitizeAnnouncementHtml } from '../announcements'
import { collectMenuCodes, filterMenus, isHiddenMenuPath } from '../permissions'
import { OMP_MENUS, buildLoginResultFromEmployeeMe } from '../mock'

describe('B13 公告正文消毒渲染（D0019）', () => {
  it('白名单富文本保留，脚本/事件属性/javascript: 链接过滤', () => {
    const out = sanitizeAnnouncementHtml(
      '<p onclick="x()">你好<strong>世界</strong></p><script>alert(1)</script>' +
        '<a href="javascript:alert(1)">坏链</a><a href="https://example.com" target="_blank">好链</a>' +
        '<img src=x onerror=alert(1)><iframe src="https://evil.example"></iframe>',
    )
    expect(out).toContain('<p>你好<strong>世界</strong></p>')
    expect(out).not.toContain('script')
    expect(out).not.toContain('onclick')
    expect(out).not.toContain('javascript:')
    expect(out).not.toContain('onerror')
    expect(out).not.toContain('iframe')
    expect(out).toContain('href="https://example.com"')
    expect(out).toContain('rel="noopener noreferrer"')
  })

  it('白名单外标签剥壳留文本，style 属性过滤', () => {
    const out = sanitizeAnnouncementHtml('<div style="color:red"><marquee>滚动</marquee><br>第二行</div>')
    expect(out).not.toContain('marquee')
    expect(out).not.toContain('style=')
    expect(out).toContain('滚动')
    expect(out).toContain('<br>')
  })
})

describe('B14 仓租费占位锁藏（D0019）', () => {
  it('权限节点保留但菜单不展示、直达明示未开放', () => {
    expect(collectMenuCodes(OMP_MENUS)).toContain('omp.pricing.rent')
    const all = new Set(collectMenuCodes(OMP_MENUS))
    expect(collectMenuCodes(filterMenus(OMP_MENUS, all))).not.toContain('omp.pricing.rent')
    expect(isHiddenMenuPath('/pricing/rent')).toBe(true)
  })
})

describe('B16① /me 仓库币种消费（D0019）', () => {
  it('装配消费下发 currency，缺字段防御置空', () => {
    const result = buildLoginResultFromEmployeeMe(
      {
        end: 'omp',
        account: 'a',
        name: '甲',
        roleId: 1,
        roleName: '运营',
        permissions: [],
        warehouses: [
          { id: 1, code: 'WH1', name: '一仓', timezone: 'UTC', currency: 'EUR' },
          { id: 2, code: 'WH2', name: '二仓', timezone: 'UTC' },
        ],
        customers: [],
      },
      { menus: [], pageEntries: [] },
      'tok',
    )
    expect(result.warehouses[0].currency).toBe('EUR')
    expect(result.warehouses[1].currency).toBe('')
  })
})
