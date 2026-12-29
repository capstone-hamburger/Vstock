import test from 'node:test';
import assert from 'node:assert/strict';
import {pct, direction} from '../src/lib/format.mjs';

test('수익률은 -0과 미세 음수를 -0.00%로 표시하고 정확한 0과 양수는 +를 유지한다', () => {
  assert.equal(pct(-0), '-0.00%');
  assert.equal(pct(-0.001), '-0.00%');
  assert.equal(pct(-1.23), '-1.23%');
  assert.equal(pct(0), '+0.00%');
  assert.equal(pct(0.001), '+0.00%');
  assert.equal(pct(1.23), '+1.23%');
});

test('수익률이 0으로 반올림되어도 손익 부호가 음수면 -0.00%와 하락 방향으로 표시한다', () => {
  assert.equal(pct(0, -80), '-0.00%');
  assert.equal(pct(0, 0), '+0.00%');
  assert.equal(pct(0, 80), '+0.00%');
  assert.equal(direction(-0), 'down');
  assert.equal(direction(0, -80), 'down');
  assert.equal(direction(0), 'up');
  assert.equal(direction(0, 0), 'up');
});
