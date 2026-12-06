const profileKey = 'pantak-training-profile'
const uuid = /^[\da-f]{8}-[\da-f]{4}-4[\da-f]{3}-[89ab][\da-f]{3}-[\da-f]{12}$/i

function newProfile() {
  if (crypto.randomUUID) return crypto.randomUUID()
  const bytes = crypto.getRandomValues(new Uint8Array(16))
  bytes[6] = (bytes[6] & 15) | 64
  bytes[8] = (bytes[8] & 63) | 128
  const hex = Array.from(bytes, n => n.toString(16).padStart(2, '0')).join('')
  return [hex.slice(0, 8), hex.slice(8, 12), hex.slice(12, 16), hex.slice(16, 20), hex.slice(20)].join('-')
}

function loadProfile(storage) {
  let id
  try {
    id = storage.getItem(profileKey)
    if (!uuid.test(id)) {
      id = newProfile()
      storage.setItem(profileKey, id)
    }
    return { id, persistent: true }
  } catch {
    return { id: id || newProfile(), persistent: false }
  }
}

export async function createApi(storage, fetcher = fetch, { locks = globalThis.navigator?.locks, timeoutMs = 45000 } = {}) {
  let profile
  if (locks && storage) {
    try {
      profile = await locks.request(profileKey, () => loadProfile(storage))
    } catch { /* 浏览器拒绝使用跨标签锁时，沿用本地凭证。 */ }
  }
  profile ??= loadProfile(storage)

  async function request(path, options = {}) {
    const headers = new Headers(options.headers)
    headers.set('X-Training-Profile', profile.id)
    const controller = new AbortController()
    const external = options.signal
    const abort = () => controller.abort(external.reason)
    if (external?.aborted) abort()
    else external?.addEventListener('abort', abort, { once: true })
    const timer = setTimeout(() => controller.abort(new Error('请求超时，请刷新或重试')), timeoutMs)
    try {
      const response = await fetcher('/api' + path, { ...options, headers, cache: 'no-store', signal: controller.signal })
      const payload = await response.json().catch(() => null)
      if (controller.signal.aborted) throw controller.signal.reason
      if (!response.ok || !payload) {
        const failure = new Error(payload?.message ?? '服务暂时不可用，请重试')
        failure.status = response.status
        throw failure
      }
      return payload
    } catch (failure) {
      throw controller.signal.aborted ? controller.signal.reason : failure
    } finally {
      clearTimeout(timer)
      external?.removeEventListener('abort', abort)
    }
  }
  return { persistent: profile.persistent, request }
}

const shanghaiClock = new Intl.DateTimeFormat('en-GB', {
  timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit',
  hour: '2-digit', minute: '2-digit', weekday: 'short', hourCycle: 'h23',
})

export function tailWindow(now) {
  const parts = Object.fromEntries(shanghaiClock.formatToParts(now).map(({ type, value }) => [type, value]))
  const time = parts.hour + ':' + parts.minute
  const minute = parts.year + '-' + parts.month + '-' + parts.day + 'T' + time
  const active = !['Sun', 'Sat'].includes(parts.weekday) && time >= '14:50' && time < '15:00'
  return { minute, active }
}

export function snapshotLabel(minute, selected, now) {
  if (selected) return '历史快照'
  if (!minute) return '暂无扫描快照'
  const window = tailWindow(now)
  if (!window.active) return '扫描时段外 · 最近快照'
  return minute.slice(0, 16) === window.minute ? '本分钟快照' : '过期快照'
}

export function emptyReason(result) {
  if (!result.minute) return '暂无扫描快照。'
  if (!result.covered) return '本次没有可用于匹配的行情。'
  if (!result.qualifiedGroups) {
    if (result.matureGroups === 0 || result.samples < 10) return '个人样本不足。每种形态至少 10 笔去重平仓才能参与匹配。'
    return '样本数达标的形态中，暂无历史胜率严格高于 80% 的形态。'
  }
  return '这次扫描的有效行情未匹配到达标的个人买点形态。'
}

export function shapeLabel(shape) {
  const [position, change] = shape.split('_')
  const direction = { UP: '变大', DOWN: '变小', FLAT: '持平' }[change]
  if (!['ABOVE', 'BELOW'].includes(position) || !direction) return shape
  return '价格 ' + (position === 'ABOVE' ? '≥' : '<') + ' MA20，MACD 柱' + direction
}

export function signedPercent(value) {
  return (value > 0 ? '+' : '') + value.toFixed(2) + '%'
}
