// 일별 자산 기록 차트 계산. 화면 컴포넌트와 분리해 테스트한다.

/**
 * 자산 기록(날짜 오름차순)에 오늘 실시간 총자산을 붙인다. 오늘 기록이 이미 있으면(폐장 뒤) 실시간 값으로 바꾼다.
 * today: 'YYYY-MM-DD'(KST), totalAsset: 실시간 총자산(없으면 붙이지 않는다).
 */
export function withToday(history, today, totalAsset) {
  const points = history.map(point => ({date: point.date, totalAsset: point.totalAsset}));
  if (!Number.isFinite(totalAsset)) return points;
  if (points.at(-1)?.date === today) points.pop();
  points.push({date: today, totalAsset, live: true});
  return points;
}

/**
 * 점들 → SVG 좌표. 값 범위의 위아래에 여백을 두고, 값이 하나뿐이면 가운데 수평선으로 그린다.
 * 반환: {line: 'x,y x,y …', area, min, max, coords: [{x, y, ...point}]}
 */
export function equityGeometry(points, {width = 600, height = 180, pad = 12} = {}) {
  if (!points.length) return {line: '', area: '', min: 0, max: 0, coords: []};
  const values = points.map(point => point.totalAsset);
  const min = Math.min(...values), max = Math.max(...values);
  const span = max - min || Math.max(1, Math.abs(max) * 0.01);
  const low = min - span * 0.15, high = max + span * 0.15;
  const x = index => points.length === 1 ? width / 2 : pad + index * (width - pad * 2) / (points.length - 1);
  const y = value => max === min ? height / 2 : pad + (high - value) / (high - low) * (height - pad * 2);
  const coords = points.map((point, index) => ({...point, x: round(x(index)), y: round(y(point.totalAsset))}));
  const line = coords.map(c => `${c.x},${c.y}`).join(' ');
  const area = coords.length > 1 ? `${coords[0].x},${height} ${line} ${coords.at(-1).x},${height}` : '';
  return {line, area, min, max, coords};
}

const round = value => Math.round(value * 10) / 10;
