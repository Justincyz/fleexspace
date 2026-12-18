import { describe, expect, it } from 'vitest'
import type { MenuNode } from '@fleex/shared'
import { findMenuByPath, isLockedMenuPath, splitShellMenus } from '../shell-menu'

const menus: MenuNode[] = [
  { code: 'a.home', title: '首页', path: '/home' },
  {
    code: 'a.group',
    title: '组',
    children: [
      { code: 'a.group.one', title: '一', path: '/one' },
      { code: 'a.group.locked', title: '锁定', path: '/locked', locked: true },
    ],
  },
  { code: 'a.settings', title: '设置', path: '/settings', placement: 'topbar' },
]

describe('shell-menu（ShellView 壳逻辑抽取）', () => {
  it('findMenuByPath 递归命中子节点，未命中 undefined', () => {
    expect(findMenuByPath(menus, '/one')?.code).toBe('a.group.one')
    expect(findMenuByPath(menus, '/nope')).toBeUndefined()
  })
  it('isLockedMenuPath 只认套餐锁定节点', () => {
    expect(isLockedMenuPath(menus, '/locked')).toBe(true)
    expect(isLockedMenuPath(menus, '/one')).toBe(false)
    expect(isLockedMenuPath(menus, '/nope')).toBe(false)
  })
  it('splitShellMenus 顶栏与侧栏分流保序', () => {
    const { sidebar, topbar } = splitShellMenus(menus)
    expect(sidebar.map((n) => n.code)).toEqual(['a.home', 'a.group'])
    expect(topbar.map((n) => n.code)).toEqual(['a.settings'])
  })
})
