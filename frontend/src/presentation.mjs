// 발표용 가상 데이터. 실제 서버와 연결하지 않는 ?presentation= 화면에서만 쓴다.
import {aggregateCandles} from './lib/chart.mjs';

const date = '2026-11-13';
const day = 750;
const kstMidnight = value => Date.parse(value + 'T00:00:00+09:00') / 1000;
const openingTime = kstMidnight(date);
const start = 9 * 60;
const minuteCount = 300;
const trend = [0, 15, 5, 32, 56, 43, 37, 70, 88, 75, 108, 99, 124];

export function createPresentationCompetitions() {
  const participants = [
    ['가치투자자', 14.82, 'official'],
    ['파란고래', 11.64, 'official'],
    ['발표 계정', 8.36, 'official'],
    ['시장산책', 5.21, 'official'],
    ['분할매수', -1.72, 'official'],
    ['주식새싹', 4.28, 'late'],
    ['소소한투자', 2.15, 'late'],
    ['배당연습', -0.87, 'late'],
  ];
  const starts = ['2026-11-02', '2026-09-01', '2026-06-01', '2026-01-02'];
  const ends = ['2026-11-30', '2026-11-30', '2026-11-30', '2026-12-31'];
  const tradingDays = [10, 51, 112, 207];
  return [1, 3, 6, 12].map((months, index) => {
    const rows = participants.map(([name, performance, cohort], position) => {
      const returnPct = Number((performance * (1 + index * 0.32)).toFixed(2));
      return {
        entry: position + 1, rank: cohort === 'official' ? position + 1 : position - 4,
        name, cohort, returnPct, equity: Math.round(10000000 * (1 + returnPct / 100)),
        days: cohort === 'official' ? tradingDays[index] : 5 - (position - 5), isUser: position === 2,
      };
    });
    return {
      id: `presentation-${months}`, months, label: months === 12 ? '1년 투자대회' : `${months}개월 투자대회`,
      edition: 1, status: 'active', joined: true, startDate: starts[index], endDate: ends[index],
      participantCount: rows.length, leaderboard: rows,
    };
  });
}

function sampleStock({symbol, name, sector, color, previousClose, trendScale = 1}, seed) {
  function random() {
    seed = (Math.imul(1664525, seed) + 1013904223) >>> 0;
    return seed / 2 ** 32;
  }
  const tick = 10;
  const opening = previousClose + 120;
  let close = opening;
  let drift = 0;
  const history = Array.from({length: minuteCount}, (_, index) => {
    const open = close;
    const position = (index + 1) * (trend.length - 1) / minuteCount;
    const segment = Math.min(Math.floor(position), trend.length - 2);
    const target = trend[segment] + (trend[segment + 1] - trend[segment]) * (position - segment);
    drift = drift * 0.77 + (random() - 0.5) * 9;
    close = opening + Math.round(target * trendScale + drift) * tick;
    const high = Math.max(open, close) + Math.floor(random() * 4) * tick;
    const low = Math.min(open, close) - Math.floor(random() * 4) * tick;
    const volume = 65 + Math.round(random() ** 2 * 540 + Math.abs(close - open) * 2
      + 320 * (1 - index / minuteCount) ** 4);
    return {time: openingTime + (start + index) * 60, open, high, low, close, volume, seq: 0};
  });
  const dailyCandle = history.reduce((candle, bar) => ({
    ...candle, close: bar.close, high: Math.max(candle.high, bar.high),
    low: Math.min(candle.low, bar.low), volume: candle.volume + bar.volume,
  }), {date, day, open: opening, high: opening, low: opening, close: opening, volume: 0});

  const dailyHistory = [];
  const cursor = new Date(date + 'T00:00:00Z');
  let nextOpen = previousClose;
  for (let offset = 1; offset <= day - 1; offset++) {
    cursor.setUTCDate(cursor.getUTCDate() - 1);
    if (cursor.getUTCDay() === 0 || cursor.getUTCDay() === 6) continue;
    const pastClose = offset === 1 ? previousClose : nextOpen;
    const open = pastClose + Math.round((random() - 0.53) * 110) * tick;
    dailyHistory.push({
      time: kstMidnight(cursor.toISOString().slice(0, 10)), open, close: pastClose, seq: 0,
      high: Math.max(open, pastClose) + Math.round(random() * 42) * tick,
      low: Math.min(open, pastClose) - Math.round(random() * 42) * tick,
      volume: 90000 + Math.round(random() * 230000),
    });
    nextOpen = open;
  }
  const daily = [...dailyHistory.reverse(), {time: openingTime, open: dailyCandle.open, high: dailyCandle.high,
    low: dailyCandle.low, close: dailyCandle.close, volume: dailyCandle.volume, seq: 0}];
  return {
    symbol, name, sector, color, previousClose, price: close,
    session: {traded: true, high: dailyCandle.high, low: dailyCandle.low, volume: dailyCandle.volume},
    candles: {'1m': history, '10m': aggregateCandles(history, '10m'), '1h': aggregateCandles(history, '1h'),
      '1d': daily, '1M': aggregateCandles(daily, '1M')},
  };
}

export function createPresentationState(marketOverview = false) {
  const stockSpecs = [
    {symbol: 'NVSC', name: '네오반도체', sector: '반도체', color: '#5759ea', previousClose: 90300},
    {symbol: 'ORBT', name: '오르빗테크', sector: 'IT', color: '#6c8ef5', previousClose: 64900},
    {symbol: 'GNEN', name: '그린에너지', sector: '에너지', color: '#8fc57d', previousClose: 56200},
  ];
  if (marketOverview) stockSpecs.push(
    {symbol: 'FINX', name: '핀엑스금융', sector: '금융', color: '#f0ab50', previousClose: 45100, trendScale: 0.25},
    {symbol: 'TLNK', name: '텔링크', sector: '통신', color: '#67b99c', previousClose: 33000, trendScale: -0.26},
  );
  const stocks = stockSpecs.map((stock, index) => ({...sampleStock(stock, index + 17), id: index + 1}));

  const books = Object.fromEntries(stocks.map(({id, price}) => [id, {
    asks: [420, 860, 315, 1240, 725].map((quantity, index) => ({price: price + (index + 1) * 10, quantity})),
    bids: [1320, 590, 1770, 650, 1045].map((quantity, index) => ({price: price - (index + 1) * 10, quantity})),
  }]));
  const orders = [
    {id: 3, stockId: 1, side: 'buy', price: stocks[0].price - 30, quantity: 20, filled: 5, remaining: 15, status: 'PENDING'},
    {id: 2, stockId: 2, side: 'sell', price: stocks[1].price + 40, quantity: 12, filled: 0, remaining: 12, status: 'PENDING'},
    {id: 1, stockId: 3, side: 'buy', price: stocks[2].price - 80, quantity: 8, filled: 8, remaining: 0, status: 'COMPLETE'},
  ];
  return {
    calendarDate: date, now: (start + minuteCount) * 60, stocks, books, orders,
    account: {availableCash: 9820000, reservedCash: orders[0].price * orders[0].remaining,
      holdings: [{stockId: 1, available: 28}, {stockId: 2, available: 14}]},
  };
}
