// 주문 상태와 주문 입력 검증. 서버 OrderStatus는 PENDING(대기) · COMPLETE(체결) · CANCELED(취소) · REJECTED(거부)다.

export const isOpen = order => order.status === 'PENDING' && order.remaining > 0;

export function cancelResultMessage({id, status}) {
  if (status === 'CANCELED') return `주문 #${id} · 취소 완료`;
  if (status === 'PENDING') return `주문 #${id} · 취소 요청 접수, 확인 중`;
  if (status === 'COMPLETE') return `주문 #${id} · 이미 체결 완료`;
  return `주문 #${id} · 취소 결과를 확인하지 못했어요.`;
}

export function orderStatus(order) {
  if (isOpen(order)) return order.filled > 0 ? '부분 체결' : '미체결';
  if (order.status === 'COMPLETE' || order.filled >= order.quantity) return '체결 완료';
  if (order.status === 'CANCELED') return order.filled > 0 ? '일부 체결 · 잔여 취소' : '취소 완료';
  if (order.status === 'REJECTED') return order.filled > 0 ? '일부 체결 · 잔여 거부' : '주문 거부';
  return order.status;
}

/** 서버가 cancelable=false로 내려 준 주문(엔진 처리 중 등)은 취소할 수 없다. 값이 없는 주문·취소 응답은 미체결이면 허용한다. */
export const canCancel = order => isOpen(order) && order.cancelable !== false;

/** 호가 단위(원). 서버 설정 vstock.bot.market.tick-size와 같다. 가격대와 관계없이 한 단위다. */
export const TICK_SIZE = 10;

/**
 * 입력한 금액 이하에서 가장 가까운 호가로 맞춘다(토스증권처럼 내림). 가장 낮은 호가보다 작으면 가장 낮은 호가.
 * 숫자가 아니거나 0 이하면 null.
 */
export function snapToTick(value, tick = TICK_SIZE) {
  const price = Number(value);
  if (!Number.isFinite(price) || price <= 0) return null;
  return Math.max(tick, Math.floor(price / tick) * tick);
}

/** + / − 버튼: 지금 값에서 한 호가 위·아래. 호가에 맞지 않는 값이면 그 사이의 가까운 호가로 간다. */
export function stepTick(value, direction, tick = TICK_SIZE) {
  const price = Number(value);
  if (!Number.isFinite(price) || price <= 0) return tick;
  const next = direction > 0 ? Math.floor(price / tick) * tick + tick : Math.ceil(price / tick) * tick - tick;
  return Math.max(tick, next);
}

/** 가격제한폭 비율(%). 서버 설정 vstock.bot.market.price-limit-rate(0.30)와 같다. */
export const PRICE_LIMIT_PERCENT = 30;

/**
 * 그날 상·하한가. 서버(MarketRules)와 같이 상한가는 기준가 × 1.3을 호가로 내리고, 하한가는 기준가 × 0.7을 호가로 올린다.
 * 소수 오차가 없도록 정수로 계산한다. 기준가가 없으면 null.
 */
export function priceLimits(basePrice, tick = TICK_SIZE, percent = PRICE_LIMIT_PERCENT) {
  const base = Number(basePrice);
  if (!Number.isSafeInteger(base) || base <= 0) return null;
  const unit = 100 * tick;
  return {
    lower: Math.ceil(base * (100 - percent) / unit) * tick,
    upper: Math.floor(base * (100 + percent) / unit) * tick,
  };
}

/**
 * 주문 가격을 호가로 내린 뒤 상·하한가 안으로 맞춘다. 무엇 때문에 바뀌었는지(reason)도 돌려준다.
 * reason: 'tick' | 'upper' | 'lower' | null(그대로)
 */
export function adjustOrderPrice(value, limits = null, tick = TICK_SIZE) {
  const snapped = snapToTick(value, tick);
  if (snapped == null) return {price: null, reason: null};
  if (limits && snapped > limits.upper) return {price: limits.upper, reason: 'upper'};
  if (limits && snapped < limits.lower) return {price: limits.lower, reason: 'lower'};
  return {price: snapped, reason: snapped === Number(value) ? null : 'tick'};
}

/** 서버 검증(@Positive, 금액 long 범위)과 같은 조건. 잔고·보유 수량은 서버가 409로 판단한다. */
export function validOrder({quantity, price}) {
  const q = Number(quantity), p = Number(price);
  return Number.isSafeInteger(q) && q > 0 && q <= 2147483647
    && Number.isSafeInteger(p) && p > 0 && Number.isSafeInteger(q * p);
}

/** 주문·취소 응답을 목록에 반영하고 최신순으로 정렬한다. 서버 목록 API가 없을 때 이 탭에서 받은 응답만 보여 줄 때 쓴다. */
export function upsertOrder(orders, order) {
  return [order, ...orders.filter(o => o.id !== order.id)].sort((a, b) => b.id - a.id);
}

const pendingKey = session => `vstock-pending-order:${session.userId}`;

export function loadPendingOrder(storage, session) {
  try {
    const intent = JSON.parse(storage?.getItem(pendingKey(session)));
    const order = intent?.order;
    return typeof intent?.key === 'string' && intent.key.trim() && order && validOrder(order)
      && Number.isSafeInteger(order.stockId) && order.stockId > 0 && ['buy', 'sell'].includes(order.side) ? intent : null;
  } catch { return null; }
}

export function savePendingOrder(storage, session, intent) {
  try {
    if (intent) storage?.setItem(pendingKey(session), JSON.stringify(intent));
    else storage?.removeItem(pendingKey(session));
  } catch { /* 저장소를 못 쓰면 메모리에만 둔다 */ }
}
