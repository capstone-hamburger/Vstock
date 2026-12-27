import test from 'node:test';
import assert from 'node:assert/strict';
import {equityGeometry, withToday} from '../src/lib/equity.mjs';

test('자산 기록에 오늘 실시간 값을 붙이고 오늘 기록이 있으면 바꾼다', () => {
  const history = [{date: '2026-12-25', totalAsset: 100}, {date: '2026-12-26', totalAsset: 110}];
  assert.deepEqual(withToday(history, '2026-12-27', 120).map(p => [p.date, p.totalAsset, Boolean(p.live)]),
    [['2026-12-25', 100, false], ['2026-12-26', 110, false], ['2026-12-27', 120, true]]);
  assert.deepEqual(withToday(history, '2026-12-26', 115).map(p => p.totalAsset), [100, 115]);
  assert.equal(withToday(history, '2026-12-27', undefined).length, 2);
});

test('차트 좌표는 처음과 끝이 가장자리에 오고 높은 값이 위에 있다', () => {
  const {coords, min, max, area} = equityGeometry([{totalAsset: 100}, {totalAsset: 200}, {totalAsset: 150}], {width: 100, height: 50, pad: 10});
  assert.deepEqual([coords[0].x, coords.at(-1).x], [10, 90]);
  assert.ok(coords[1].y < coords[0].y);
  assert.deepEqual([min, max], [100, 200]);
  assert.ok(area.startsWith('10,50 '));
});

test('값이 모두 같거나 하나뿐이면 가운데 수평선이다', () => {
  assert.deepEqual(equityGeometry([{totalAsset: 5}, {totalAsset: 5}], {width: 100, height: 50}).coords.map(c => c.y), [25, 25]);
  assert.equal(equityGeometry([{totalAsset: 5}], {width: 100, height: 50}).coords[0].x, 50);
  assert.equal(equityGeometry([]).line, '');
});
