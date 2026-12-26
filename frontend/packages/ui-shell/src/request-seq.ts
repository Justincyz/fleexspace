/**
 * 列表/详情请求序号（深挖三十一轮·前端，销 §121「请求序号系统性
 * 余面」登记）：筛选连点/切客户/切仓/关开另一详情时后发请求使先发
 * 失效，迟到响应不回写当前面（防旧客户数据落新客户页、旧详情串单）。
 * begin() 返回 isCurrent 判定（可附加当前选择条件同判）；页面卸载/
 * 关窗时 invalidate() 使在途全部失效。替代各页手写 let seq 样板。
 */
export interface RequestSeq {
  begin: (extra?: () => boolean) => () => boolean
  invalidate: () => void
}

export function useRequestSeq(): RequestSeq {
  let seq = 0
  return {
    begin(extra?: () => boolean) {
      const mine = ++seq
      return () => mine === seq && (extra ? extra() : true)
    },
    invalidate() {
      seq += 1
    },
  }
}
