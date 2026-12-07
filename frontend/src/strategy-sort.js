export function sortStrategyRuns(runs, field, direction) {
  const value = field === 'winRate'
    ? run => run.closed > 0 ? run.wins / run.closed : null
    : run => run.returnPct

  return [...runs].sort((a, b) => {
    const left = value(a)
    const right = value(b)
    // 无有效统计的记录在两个方向都排最后，同值保留接口顺序。
    if (!Number.isFinite(left)) return Number.isFinite(right) ? 1 : 0
    if (!Number.isFinite(right)) return -1
    return direction === 'ascending' ? left - right : right - left
  })
}
