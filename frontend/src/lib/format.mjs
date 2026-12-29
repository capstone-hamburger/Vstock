export const fmt = value => Math.round(Number(value) || 0).toLocaleString('ko-KR');
export const money = value => `${fmt(value)}원`;
const isNegative = value => value < 0 || Object.is(value, -0);
const negativeRate = (value, sign) => {
  const n = Number(value);
  const finite = Number.isFinite(n) ? n : 0;
  return isNegative(finite) || (finite === 0 && isNegative(Number(sign)));
};
export const pct = (value, sign = value) => {
  const n = Number(value);
  const finite = Number.isFinite(n) ? n : 0;
  return `${negativeRate(finite, sign) ? '-' : '+'}${Math.abs(finite).toFixed(2)}%`;
};
export const change = stock => stock.previousClose > 0 ? (stock.price / stock.previousClose - 1) * 100 : 0;
export const direction = (value, sign = value) => negativeRate(value, sign) ? 'down' : 'up';

/** 하루 안의 초(0~86399) → HH:MM:SS. 발표용 데이터의 가상 시계에 쓴다. */
export const clockTime = value => `${String(Math.floor(value / 3600) % 24).padStart(2, '0')}:${String(Math.floor(value / 60) % 60).padStart(2, '0')}:${String(Math.floor(value) % 60).padStart(2, '0')}`;

const kstParts = new Intl.DateTimeFormat('ko-KR', {
  timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit', day: '2-digit',
  hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23',
});

/** epoch 밀리초 → KST 기준 {date: 'YYYY-MM-DD', time: 'HH:MM:SS'}. 서버 시세 시간대(MarketTime)가 Asia/Seoul이다. */
export function kst(epochMillis) {
  const parts = Object.fromEntries(kstParts.formatToParts(new Date(epochMillis)).map(p => [p.type, p.value]));
  return {date: `${parts.year}-${parts.month}-${parts.day}`, time: `${parts.hour}:${parts.minute}:${parts.second}`};
}

/** 서버의 LocalDateTime 문자열(KST, 예: 2026-12-08T09:01:02.120) → 'MM.DD HH:MM:SS'. 형식이 다르면 그대로 둔다. */
export function serverDateTime(value) {
  const match = /^\d{4}-(\d{2})-(\d{2})T(\d{2}:\d{2}:\d{2})/.exec(value ?? '');
  return match ? `${match[1]}.${match[2]} ${match[3]}` : String(value ?? '');
}
