// 서버 주문 목록(GET /users/me/orders) 한 갈래의 상태와 재조회 규칙. React와 무관한 순수 객체라 테스트에서 시간을 주입한다.
//
// - 첫 페이지 재조회는 이미 '더보기'로 불러온 오래된 주문을 유지한다.
// - 재조회는 최소 간격(기본 2초)을 지키고, 진행 중이면 끝난 뒤 한 번만 다시 한다(중복 요청 합치기).
// - force는 주문·취소 직후처럼 간격을 기다리지 않고 바로 다시 받을 때 쓴다.
// - 화면이 숨겨진 동안(isPaused)에는 요청하지 않고, 다시 보이면(resume) 바로 한 번 받는다.
// - 미체결이 없어도 다른 기기에서 낸 주문을 보이게 하려고, 화면이 보이는 동안 느린 주기(10초)로 재조회한다(useOrderPolling).
// - 404는 서버에 아직 API가 없다는 뜻이라 'unavailable'로 둔다.

export const ORDER_REFRESH_INTERVAL_MS = 2000;
export const ORDER_IDLE_REFRESH_MS = 10000;

export const initialFeedState = Object.freeze({
  status: 'loading', // loading | ready | unavailable | error
  orders: [], nextCursor: null, loaded: false, loadingMore: false, error: '',
});

/** 재조회한 첫 페이지와 이미 불러온 목록을 합친다. 첫 페이지보다 오래된 주문은 그대로 두고 커서도 유지한다. */
export function mergeFirstPage(current, page) {
  if (!current.loaded || page.nextCursor == null || !page.orders.length) {
    return {orders: page.orders, nextCursor: page.nextCursor};
  }
  const oldest = page.orders.at(-1).id;
  const older = current.orders.filter(order => order.id < oldest);
  return older.length ? {orders: [...page.orders, ...older], nextCursor: current.nextCursor} : {orders: page.orders, nextCursor: page.nextCursor};
}

/** '더보기'로 받은 다음 페이지를 뒤에 붙인다. 그사이 재조회로 이미 들어온 주문은 건너뛴다. */
export function appendPage(current, page) {
  const known = new Set(current.orders.map(order => order.id));
  return {orders: [...current.orders, ...page.orders.filter(order => !known.has(order.id))], nextCursor: page.nextCursor};
}

export const isSessionLost = error => error?.status === 401 || error?.code === 'USER_MISMATCH';

/**
 * @param load ({cursor}) => Promise<{orders, nextCursor}>
 * @param keep 이 목록에 남길 주문인지 (미체결 목록이면 isOpen). 주문·취소 응답을 바로 반영할 때 쓴다.
 */
export function createOrderFeed({
  load, keep = () => true, onChange = () => {}, onSessionLost = () => {}, isPaused = () => false,
  minIntervalMs = ORDER_REFRESH_INTERVAL_MS, now = () => Date.now(),
  setTimer = (fn, ms) => setTimeout(fn, ms), clearTimer = id => clearTimeout(id),
}) {
  let state = initialFeedState;
  let running = false, inFlight = null, queued = null, timer = null, lastStart = -Infinity;

  function set(patch) {
    state = {...state, ...patch};
    if (running) onChange(state);
  }

  function fail(error) {
    if (isSessionLost(error)) { onSessionLost(error); return; }
    if (error?.status === 404) { set({status: 'unavailable', error: ''}); return; }
    set({status: state.loaded ? 'ready' : 'error', error: error?.message || '주문 내역을 불러오지 못했어요.'});
  }

  function fetchFirstPage() {
    lastStart = now();
    inFlight = load({cursor: null})
      .then(page => { if (running) set({...mergeFirstPage(state, page), status: 'ready', loaded: true, error: ''}); })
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
    try {
      const page = await load({cursor: state.nextCursor});
      if (running) set({...appendPage(state, page), loadingMore: false});
    } catch (error) {
      if (!running) return;
      set({loadingMore: false});
      fail(error);
    }
  }

  /** 주문·취소 응답을 다음 재조회 전에 바로 반영한다. */
  function apply(order) {
    const rest = state.orders.filter(o => o.id !== order.id);
    const orders = keep(order) ? [order, ...rest].sort((a, b) => b.id - a.id) : rest;
    set({orders});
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
    refresh, loadMore, apply,
  };
}
