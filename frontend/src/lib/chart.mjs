// 차트 데이터 처리. 봉의 time은 서버와 같이 봉 시작 시각(epoch 초)이다.
import {kst} from './format.mjs';

/** 서버 CandleInterval과 같은 간격. [코드, 버튼 이름, 봉 길이(초, 월봉은 근사)] */
export const chartPeriods = [['1m', '1분'], ['10m', '10분'], ['1h', '1시간'], ['1d', '일'], ['1M', '월']];
const intradaySeconds = {'1m': 60, '10m': 600, '1h': 3600};

export const periodLabel = period => chartPeriods.find(([key]) => key === period)?.[1] || period;

function validCandle(candle) {
  return candle && Number.isSafeInteger(candle.time)
    && ['open', 'high', 'low', 'close'].every(key => Number.isSafeInteger(candle[key]) && candle[key] > 0)
    && Number.isSafeInteger(candle.volume) && candle.volume >= 0
    && candle.high >= Math.max(candle.open, candle.close) && candle.low <= Math.min(candle.open, candle.close);
}

/**
 * REST 스냅샷 이후의 소켓 봉을 합친다. 같은 time의 봉은 통째로 교체한다.
 * 서버 규칙: REST 응답의 seq보다 작거나 같은 seq의 소켓 메시지는 이미 반영된 값이라 버린다.
 * @returns {{candles, seq}} 바뀐 것이 없으면 입력과 같은 객체를 돌려준다.
 */
export function mergeCandle(series, candle, limit = 1000) {
  if (!validCandle(candle) || !Number.isSafeInteger(candle.seq) || candle.seq <= series.seq) return series;
  const candles = series.candles.filter(c => c.time !== candle.time);
  candles.push(candle);
  candles.sort((a, b) => a.time - b.time);
  return {candles: candles.slice(-limit), seq: candle.seq};
}

/** REST 응답 → 차트 시리즈. seq는 응답 안 봉들의 최대 seq(진행 중 봉만 0보다 크다). */
export function seriesFromResponse(response) {
  const candles = response.candles.filter(validCandle);
  return {candles, seq: candles.reduce((max, c) => Math.max(max, c.seq || 0), 0)};
}

/** 1분봉을 더 긴 간격으로 합친다. 발표용 가상 데이터처럼 1분봉만 있을 때 쓴다. */
export function aggregateCandles(minuteCandles, period) {
  const result = new Map();
  for (const candle of minuteCandles.filter(validCandle).sort((a, b) => a.time - b.time)) {
    const time = bucketStart(candle.time, period);
    const previous = result.get(time);
    if (!previous) result.set(time, {...candle, time});
    else {
      previous.high = Math.max(previous.high, candle.high);
      previous.low = Math.min(previous.low, candle.low);
      previous.close = candle.close;
      previous.volume += candle.volume;
    }
  }
  return [...result.values()];
}

/** KST 기준 봉 시작 시각(epoch 초). */
export function bucketStart(epochSeconds, period) {
  if (intradaySeconds[period]) return Math.floor(epochSeconds / intradaySeconds[period]) * intradaySeconds[period];
  const offset = 9 * 3600;
  const local = new Date((epochSeconds + offset) * 1000);
  const start = period === '1M'
    ? Date.UTC(local.getUTCFullYear(), local.getUTCMonth(), 1)
    : Date.UTC(local.getUTCFullYear(), local.getUTCMonth(), local.getUTCDate());
  return start / 1000 - offset;
}

/** 축·툴팁 표시용 시각. full=true면 날짜까지, 'axis'면 날짜가 바뀌는 차트의 축 표기. */
export function chartTime(candle, period, full = false) {
  const {date, time} = kst(candle.time * 1000);
  const dotted = date.replaceAll('-', '.');
  if (intradaySeconds[period]) {
    const hm = time.slice(0, 5);
    if (full === 'axis') return `${dotted.slice(5)} ${hm}`;
    return full ? `${dotted} ${hm}` : hm;
  }
  if (period === '1M') return dotted.slice(0, 7);
  return full === true ? dotted : dotted.slice(2);
}

/** 차트 데이터가 여러 날짜에 걸쳐 있는지. 축 표기 형식을 고를 때 쓴다. */
export const spansDays = candles => candles.length > 1 && kst(candles[0].time * 1000).date !== kst(candles.at(-1).time * 1000).date;

/** 서버 LocalDateTime 문자열(KST, 예: 2027-01-04T09:00:00) → epoch 초. 형식이 다르면 null. */
export function serverTimeToEpoch(value) {
  const match = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})(?::(\d{2}))?/.exec(value ?? '');
  if (!match) return null;
  const [, year, month, day, hour, minute, second] = match.map(part => Number(part ?? 0));
  return Date.UTC(year, month - 1, day, hour, minute, second) / 1000 - 9 * 3600;
}

/** epoch 초 → 서버 LocalDateTime 문자열(KST). 서버에 기간(from·to)을 넘길 때 쓴다. */
export function epochToServerTime(epochSeconds) {
  const {date, time} = kst(epochSeconds * 1000);
  return `${date}T${time}`;
}

/**
 * 뉴스를 공개 시각이 속한 봉에 붙인다. 그 시간에 체결이 없어 봉이 없으면 그 뒤 첫 봉에 붙인다.
 * 첫 봉보다 앞이거나 마지막 봉보다 뒤(아직 체결 없음)인 뉴스는 뺀다.
 * @returns {{index: number, items: object[]}[]} index(봉 위치) 오름차순. 같은 봉의 뉴스는 공개 순서대로
 */
export function newsMarkers(candles, news, period) {
  if (!candles.length) return [];
  const byIndex = new Map();
  const timed = news.map(item => ({item, time: serverTimeToEpoch(item.publishedAt)}))
    .filter(({time}) => time !== null).sort((a, b) => a.time - b.time);
  for (const {item, time} of timed) {
    const start = bucketStart(time, period);
    if (start < candles[0].time) continue;
    const index = candles.findIndex(candle => candle.time >= start);
    if (index < 0) continue;
    if (!byIndex.has(index)) byIndex.set(index, []);
    byIndex.get(index).push(item);
  }
  return [...byIndex.entries()].sort((a, b) => a[0] - b[0]).map(([index, items]) => ({index, items}));
}

/**
 * 화면에서 동그라미가 겹치는 뉴스 표시를 하나로 묶는다. 1분마다 뉴스가 나오면 이웃한 봉의 표시가 겹쳐 읽을 수 없다.
 * 앞 표시와의 거리(봉 간격 dx × 봉 차이)가 gap보다 가까우면 같은 묶음이다. 묶음은 마지막 봉 자리에 그리고 뉴스 수를 합친다.
 * @returns {{index: number, indices: number[], items: object[]}[]}
 */
export function clusterMarkers(markers, dx, gap = 18) {
  const clusters = [];
  for (const marker of markers) {
    const last = clusters.at(-1);
    if (last && (marker.index - last.index) * dx < gap) {
      last.index = marker.index;
      last.indices.push(marker.index);
      last.items.push(...marker.items);
    } else {
      clusters.push({index: marker.index, indices: [marker.index], items: [...marker.items]});
    }
  }
  return clusters;
}
