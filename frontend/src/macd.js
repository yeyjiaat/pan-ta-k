// 用每根日 K 的收盘价递推，先计算整段已揭示行情，再截取显示窗口。
export function calculateMacd(candles) {
  let fast = candles[0]?.close ?? 0
  let slow = fast
  let signal = 0
  let previousHistogram
  return candles.map(({ close }) => {
    fast += (close - fast) * 2 / 13
    slow += (close - slow) * 2 / 27
    const dif = fast - slow
    signal += (dif - signal) * 2 / 10
    const hist = 2 * (dif - signal)
    let arrow = ''
    if (hist > previousHistogram) arrow = '↑'
    if (hist < previousHistogram) arrow = '↓'
    previousHistogram = hist
    return { dif, signal, hist, arrow }
  })
}

const signed = new Intl.NumberFormat('en-US', {
  signDisplay: 'exceptZero', useGrouping: false, maximumSignificantDigits: 5,
})

export function signedIndicator(value) {
  return signed.format(value)
}
