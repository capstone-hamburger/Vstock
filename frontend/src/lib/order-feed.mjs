// 서버 주문 목록(GET /users/me/orders) 한 갈래의 상태와 재조회 규칙. React와 무관한 순수 객체라 테스트에서 시간을 주입한다.
//
// - 첫 페이지가 기존 목록과 이어지면 '더보기' 범위를 유지하고, 오래된 미체결 주문은 한 구간씩 돌아가며 갱신한다.
// - 재조회는 최소 간격(기본 2초)을 지키고, 진행 중이면 끝난 뒤 한 번만 다시 한다(중복 요청 합치기).
// - force는 주문·취소 직후처럼 간격을 기다리지 않고 바로 다시 받을 때 쓴다.
// - 화면이 숨겨진 동안(isPaused)에는 요청하지 않고, 다시 보이면(resume) 바로 한 번 받는다.
// - 미체결이 없어도 다른 기기에서 낸 주문을 보이게 하려고, 화면이 보이는 동안 느린 주기(10초)로 재조회한다(useOrderPolling).
// - 404는 서버에 아직 API가 없다는 뜻이라 'unavailable'로 둔다.

import {canCancel, isOpen} from './orders.mjs';

export const ORDER_REFRESH_INTERVAL_MS = 2000;
export const ORDER_IDLE_REFRESH_MS = 10000;

export const initialFeedState = Object.freeze({
  status: 'loading', // loading | ready | unavailable | error
  orders: [], nextCursor: null, loaded: false, loadingMore: false, error: '',
});

/** 경계 주문이 안 겹치면 중간에 빠진 주문이 있을 수 있어 새 커서부터 다시 받는다. */
export function mergeFirstPage(current, page) {
  const oldest = page.orders.at(-1)?.id;
  const boundary = current.orders.findIndex(order => order.id === oldest);
  if (!current.loaded || page.nextCursor == null || boundary < 0 || boundary === current.orders.length - 1) {
    return {orders: page.orders, nextCursor: page.nextCursor};
  }
  return {orders: [...page.orders, ...current.orders.slice(boundary + 1)], nextCursor: current.nextCursor};
}

export function findCancelTarget(id, open, all) {
  const pending = open.orders.find(order => order.id === id);
  const order = all.orders.find(order => order.id === id);
  if (order && !isOpen(order)) return order;
  // 조회한 미체결 범위에서 사라진 주문은 전체 목록에 예전 값이 남아도 취소할 수 없다.
  if (open.loaded && (open.nextCursor == null || id >= open.nextCursor)) return pending;
  return pending ?? order;
}

export async function verifyCancellation(order, load) {
  // 커서는 해당 ID 미만을 반환하므로 대상 주문 하나만 확인한다.
  const {orders: [latest]} = await load({cursor: order.id + 1, size: 1});
  if (latest?.id !== order.id || !canCancel(latest)) throw new Error('지금은 이 주문을 취소할 수 없어요. 주문 상태를 확인해 주세요.');
  if (latest.remaining !== order.remaining) throw new Error('주문 잔량이 바뀌었어요. 남은 수량을 다시 확인해 주세요.');
}

/** '더보기'로 받은 다음 페이지를 뒤에 붙인다. 그사이 재조회로 이미 들어온 주문은 건너뛴다. */
export function appendPage(current, page) {
  const known = new Set(current.orders.map(order => order.id));
  return {orders: [...current.orders, ...page.orders.filter(order => !known.has(order.id))], nextCursor: page.nextCursor};
}

export const isSessionLost = error => error?.status === 401 || error?.code === 'USER_MISMATCH';

/**
 * @param load ({cursor, size?}) => Promise<{orders, nextCursor}>
 * @param keep 이 목록에 남길 주문인지 (미체결 목록이면 isOpen). 주문·취소 응답을 바로 반영할 때 쓴다.
 */
export function createOrderFeed({
  load, keep = () => true, onChange = () => {}, onSessionLost = () => {}, isPaused = () => false,
  minIntervalMs = ORDER_REFRESH_INTERVAL_MS, now = () => Date.now(),
  setTimer = (fn, ms) => setTimeout(fn, ms), clearTimer = id => clearTimeout(id),
}) {
  let state = initialFeedState;
  let revision = 0, recheckCursor = null;
  let running = false, inFlight = null, queued = null, timer = null, lastStart = -Infinity;

  function set(patch) {
    state = {...state, ...patch};
    if (running) onChange(state);
  }

  function fail(error) {
    if (isSessionLost(error)) { onSessionLost(error); return; }
    if (error?.status === 404) { set({status: 'unavailable', error: ''}); return; }
    set({status: state.orders.length ? 'ready' : 'error', error: error?.message || '주문 내역을 불러오지 못했어요.'});
  }

  async function recheckOlder(firstCount) {
    const older = state.orders.slice(firstCount);
    let start = older.findIndex(order => isOpen(order) && (recheckCursor == null || order.id < recheckCursor));
    if (start < 0) start = older.findIndex(isOpen);
    if (start < 0 || isPaused()) return;

    const cursor = state.orders[firstCount + start - 1].id;
    const version = revision;
    const page = await load({cursor, size: Math.min(100, older.length - start)});
    if (!running || version !== revision) return;
    recheckCursor = page.nextCursor;
    const before = state.orders.filter(order => order.id >= cursor);
    const after = page.nextCursor == null ? [] : state.orders.filter(order => order.id < page.nextCursor);
    set({orders: [...before, ...page.orders, ...after], nextCursor: after.length ? state.nextCursor : page.nextCursor});
  }

  function fetchFirstPage() {
    lastStart = now();
    const version = revision;
    inFlight = load({cursor: null})
      .then(page => {
        if (!running || version !== revision) return;
        revision++;
        set({...mergeFirstPage(state, page), status: 'ready', loaded: true, error: ''});
        return recheckOlder(page.orders.length);
      })
      .catch(error => { if (running) fail(error); })
      .finally(() => {
        inFlight = null;
        const next = queued;
        queued = null;
        if (next && running) refresh(next);
      });
    return inFlight;
  }

  function refresh({force = false} = {}) {
    if (!running) return Promise.resolve();
    if (isPaused()) return Promise.resolve();
    if (inFlight) {
      // 진행 중인 응답은 이 요청을 부른 변경보다 먼저 시작됐을 수 있어 끝난 뒤 한 번 더 받는다.
      queued = {force: force || Boolean(queued?.force)};
      return inFlight;
    }
    const wait = force ? 0 : lastStart + minIntervalMs - now();
    if (wait > 0) {
      if (timer === null) timer = setTimer(() => { timer = null; refresh({force: true}); }, wait);
      return Promise.resolve();
    }
    if (timer !== null) { clearTimer(timer); timer = null; }
    return fetchFirstPage();
  }

  async function loadMore() {
    if (!running || state.loadingMore || state.nextCursor == null) return;
    set({loadingMore: true, error: ''});
    // 갱신과 겹쳤다면 새 커서로 한 번만 다시 시도한다.
    for (let attempt = 0; attempt < 2 && state.nextCursor != null; attempt++) {
      const version = revision, cursor = state.nextCursor;
      const current = () => version === revision && cursor === state.nextCursor;
      try {
        const page = await load({cursor});
        if (!running) return;
        if (current()) {
          set(appendPage(state, page));
          break;
        }
      } catch (error) {
        if (!running) return;
        if (current() || isSessionLost(error)) {
          fail(error);
          break;
        }
      }
      if (isPaused()) break;
    }
    if (running) set({loadingMore: false});
  }

  /** 주문·취소 응답을 다음 재조회 전에 바로 반영한다. */
  function apply(order) {
    revision++;
    const rest = state.orders.filter(o => o.id !== order.id);
    const orders = keep(order) ? [order, ...rest].sort((a, b) => b.id - a.id) : rest;
    set({orders});
  }

  /**
   * 주문 알림 스트림으로 받은 주문을 반영한다. 아직 받지 않은 오래된 페이지의 주문은 그 페이지를 받을 때 오므로
   * 넣지 않는다(넣으면 페이지 경계가 어긋난다). 첫 페이지를 받기 전이면 곧 받을 목록에 맡긴다.
   * @returns 반영했는지
   */
  function applyEvent(order) {
    if (!state.loaded) return false;
    const known = state.orders.some(o => o.id === order.id);
    const oldest = state.orders.at(-1)?.id;
    if (!known && state.nextCursor != null && oldest != null && order.id < oldest) return false;
    apply(order);
    return true;
  }

  return {
    get state() { return state; },
    start() {
      running = true;
      onChange(state);
      return refresh({force: true});
    },
    stop() {
      running = false;
      if (timer !== null) { clearTimer(timer); timer = null; }
      queued = null;
    },
    /** 탭에 다시 돌아왔을 때. 숨겨진 동안 다른 기기에서 바뀐 주문이 있을 수 있어 간격을 기다리지 않고 받는다. */
    resume() {
      return refresh({force: true});
    },
    refresh, loadMore, apply, applyEvent,
  };
}
