import { test } from 'node:test'
import assert from 'node:assert/strict'
import { chartPoint, dragOffset, zoomWindow } from './chart-window.js'

test('dragging right reveals earlier bars without moving beyond the revealed history', () => {
  assert.equal(dragOffset(3, 42, 10, 80, 60), 7)
  assert.equal(dragOffset(3, 400, 10, 80, 60), 20)
  assert.equal(dragOffset(3, -400, 10, 80, 60), 0)
})

test('zooming keeps the bar under the pointer in the same place away from the boundaries', () => {
  const before = 100 - 20 - 60 + 0.4 * 60
  const { count, offset } = zoomWindow(100, 60, 20, 0.4, -100)
  assert.ok(count < 60)
  assert.ok(Math.abs(100 - offset - count + 0.4 * count - before) <= 0.5)
})

test('zooming is clamped to available bars and a readable minimum', () => {
  assert.equal(zoomWindow(80, 80, 0, 0.5, 100).count, 80)
  assert.equal(zoomWindow(80, 12, 0, 0.5, -100).count, 12)
})

test('hover coordinates track both axes even when the SVG scales them differently', () => {
  const bounds = { left: 100, top: 20, width: 465, height: 702 }
  const viewBox = { width: 930, height: 468 }
  assert.deepEqual(chartPoint(250, 200, bounds, viewBox), { x: 300, y: 120 })
  assert.deepEqual(chartPoint(250, 350, bounds, viewBox), { x: 300, y: 220 })
})
