import { ref } from 'vue'

/**
 * 登录弹窗串行闸（E2E 第 64/65/68/72 轮偶发超时根因修复）：
 * 壳层公告弹窗与首页余额预警弹窗原各自 onMounted 异步打开、无协调，
 * 打开顺序竞态使后开者的 overlay 拦截先开者按钮（点击被拦截重试至超时）。
 * 口径：公告登录弹窗优先；预警弹窗须等公告待确认集处置完
 * （无待确认 / 全部确认 / 点「稍后」关闭）才打开，两弹窗永不同时在场。
 * 状态：pending=公告待确认集尚未拉完或弹窗在场；done=可放行后续弹窗。
 * 初始 pending（进应用即占闸）；登录/登出重置，防跨账号残留。
 */
export const announcementGate = ref<'pending' | 'done'>('pending')

export function resetAnnouncementGate(): void {
  announcementGate.value = 'pending'
}

export function releaseAnnouncementGate(): void {
  announcementGate.value = 'done'
}
