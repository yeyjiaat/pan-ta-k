import test from 'node:test'
import assert from 'node:assert/strict'

test('浏览器重载后，训练和个人查询沿用相同的随机 UUID', async () => {
  const { createApi } = await import('./personal.js')
  const items = new Map()
  const storage = { getItem: k => items.get(k), setItem: (k, v) => items.set(k, v) }
  const sent = []
  const fetcher = async (path, options) => {
    sent.push([path, options.method, new Headers(options.headers).get('X-Training-Profile')])
    return Response.json([])
  }
  await (await createApi(storage, fetcher)).request('/sessions', { method: 'POST' })
  await (await createApi(storage, fetcher)).request('/history')
  assert.match(sent[0][2], /^[\da-f]{8}-[\da-f]{4}-4[\da-f]{3}-[89ab][\da-f]{3}-[\da-f]{12}$/i)
  assert.deepEqual(sent[1], ['/api/history', undefined, sent[0][2]])
  assert.equal(sent[0][1], 'POST')
})

test('禁用存储时，本次页面的请求仍共用凭证并提示访问限制', async () => {
  const { createApi } = await import('./personal.js')
  const ids = []
  const blocked = { getItem() { throw new Error('disabled') } }
  const api = await createApi(blocked, async (_, options) => {
    ids.push(new Headers(options.headers).get('X-Training-Profile'))
    return Response.json({})
  })
  await api.request('/history')
  await api.request('/signals')
  assert.equal(api.persistent, false)
  assert.ok(ids[0])
  assert.equal(ids[0], ids[1])
})

test('按上海时间区分实时分钟、过期快照、历史回看以及休市时段', async () => {
  const { tailWindow, snapshotLabel } = await import('./personal.js')
  const minute = '2026-12-04T14:59'
  const now = new Date('2026-12-04T06:59:20Z')
  assert.equal(tailWindow(now).active, true)
  assert.equal(tailWindow(new Date('2026-12-04T07:00:00Z')).active, false)
  assert.equal(tailWindow(new Date('2026-12-05T06:55:00Z')).active, false)
  assert.equal(snapshotLabel(minute, '', now), '本分钟快照')
  assert.equal(snapshotLabel('2026-12-04T14:58', '', now), '过期快照')
  assert.equal(snapshotLabel(minute, minute, now), '历史快照')
  assert.equal(snapshotLabel(minute, '', new Date('2026-12-04T07:00:00Z')), '扫描时段外 · 最近快照')
})

test('按行情、形态样本门槛和匹配分别解释空结果', async () => {
  const { emptyReason, shapeLabel } = await import('./personal.js')
  const result = { minute: '2026-12-04T14:50', covered: 50, samples: 25, qualifiedGroups: 2 }
  assert.match(emptyReason({ ...result, minute: null }), /暂无.*快照/)
  assert.match(emptyReason({ ...result, covered: 0 }), /行情/)
  assert.match(emptyReason({ ...result, samples: 7, qualifiedGroups: 0 }), /至少 10 笔/)
  assert.match(emptyReason({ ...result, samples: 10, matureGroups: 0, qualifiedGroups: 0 }), /样本不足/)
  assert.match(emptyReason({ ...result, matureGroups: 1, qualifiedGroups: 0 }), /胜率.*超过 80%/)
  assert.match(emptyReason(result), /未匹配/)
  assert.equal(shapeLabel('ABOVE_UP'), '价格 ≥ MA20，MACD 柱变大')
  assert.equal(shapeLabel('BELOW_FLAT'), '价格 < MA20，MACD 柱持平')
})

test('同源首次启动在同一把锁内读取和写入浏览器凭证', async () => {
  const { createApi } = await import('./personal.js')
  const items = new Map()
  const store = { getItem: k => items.get(k), setItem: (k, v) => items.set(k, v) }
  const lockNames = []
  let waiting = Promise.resolve()
  const locks = { request(name, action) {
    lockNames.push(name)
    waiting = waiting.then(action)
    return waiting
  } }
  const ids = []
  const fetcher = async (_, options) => {
    ids.push(new Headers(options.headers).get('X-Training-Profile'))
    return Response.json([])
  }
  const first = createApi(store, fetcher, { locks })
  const second = createApi(store, fetcher, { locks })
  assert.equal(items.size, 0, '获得跨标签页锁之前不能生成凭证')
  await Promise.all([(await first).request('/history'), (await second).request('/history')])
  assert.equal(lockNames.length, 2)
  assert.equal(lockNames[0], lockNames[1])
  assert.ok(ids[0])
  assert.equal(ids[0], ids[1])
})

test('超时取消请求且调用方仍可主动取消和重试', { timeout: 1000 }, async () => {
  const { createApi } = await import('./personal.js')
  const pending = (_, { signal }) => new Promise((resolve, reject) => {
    if (signal.aborted) return reject(signal.reason)
    signal.addEventListener('abort', () => reject(signal.reason), { once: true })
  })
  let first = true
  const api = await createApi(null, (...args) => {
    if (first) { first = false; return pending(...args) }
    return Response.json([])
  }, { timeoutMs: 5 })
  await assert.rejects(api.request('/history'), /超时/)
  assert.deepEqual(await api.request('/history'), [])
  const snapshot = await createApi(null, pending, { timeoutMs: 300 })
  const controller = new AbortController()
  const response = snapshot.request('/signals', { signal: controller.signal })
  controller.abort(new Error('切换快照'))
  await assert.rejects(response, /切换快照/)
})
